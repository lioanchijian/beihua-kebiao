package com.buct.one.data.sync

import android.content.Context
import com.buct.one.data.model.CardSnapshot
import com.buct.one.data.model.DomainSlice
import com.buct.one.data.session.CardSessionVault
import com.buct.one.data.source.card.EcardAuthException
import com.buct.one.data.source.card.EcardClient
import com.buct.one.data.source.card.EcardParser
import com.buct.one.data.source.card.EcardSessionExpiredException
import com.buct.one.data.store.CardStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.resume

/**
 * 校园卡（ecard.buct.edu.cn）独立同步服务。
 * 与统一身份认证（sidportal）生命周期完全解耦，单域串行刷新并在失败时严格保留旧快照。
 */
class CardSyncService private constructor(
    private val appContext: Context,
    private val store: CardStore,
    private val client: EcardClient
) {
    private val syncMutex = Mutex()
    private val autoLoginMutex = Mutex()

    private val _cardState = MutableStateFlow(store.read(EcardParser.PARSER_VERSION))
    val cardState: StateFlow<DomainSlice<CardSnapshot>> = _cardState.asStateFlow()

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    private val _hasSession = MutableStateFlow(CardSessionVault.hasSession(appContext))
    val hasSession: StateFlow<Boolean> = _hasSession.asStateFlow()

    private val _hasSavedPassword = MutableStateFlow(CardSessionVault.hasSavedPassword(appContext))
    val hasSavedPassword: StateFlow<Boolean> = _hasSavedPassword.asStateFlow()

    init {
        restoreSessionIfPresent()
    }

    fun canAutoSync(): Boolean = _hasSession.value || _hasSavedPassword.value

    /**
     * 首次进入工具箱时尝试用教务学籍里的身份证后 6 位自动登录校园卡。
     * 只有教务会话有效、能拿到完整身份证号时才尝试；失败不写任何错误状态，交给手动登录。
     */
    suspend fun tryAutoLogin(): Result<CardSnapshot>? = withContext(Dispatchers.IO) {
        // 网络切换和页面恢复可能同时触发，只允许一条自动登录链在跑，避免连续试密码。
        if (!autoLoginMutex.tryLock()) return@withContext null
        try {
        val um = com.buct.course.manager.UserManager.getInstance()
        val accountKey = um.currentAccountStorageKey
        val legacyAccountKey = um.currentAccountKey
        val accountKeys = listOf(accountKey, legacyAccountKey).filter { it.isNotBlank() }.distinct()
        val idserial = um.studentId.orEmpty()
            .ifBlank { um.username.orEmpty() }
            .ifBlank { accountKey.substringAfter("::", "") }
            .ifBlank { accountKey.substringAfterLast("__", "") }
            .ifBlank { Regex("\\d{6,}").find(accountKey)?.value.orEmpty() }

        // 已有会话 / 已记住密码：先续期；失败再尝试 EcardStore 里的页面密码。
        if (_hasSession.value || _hasSavedPassword.value) {
            val refreshed = refresh()
            if (refreshed.isSuccess) return@withContext refreshed
            android.util.Log.w("CardAutoLogin", "已有凭据续期失败: ${refreshed.exceptionOrNull()?.message}")
        }

        // 校园卡页面(EcardRoute)一直把密码存在 com.buct.course.ecard.EcardStore，
        // 这里以前只读 CardSessionVault，两套键空间对不上，导致“明明登录过却不自动登录”。
        // 历史版本还换过 accountKey，因此把本机所有已存密码都作为候选逐个试一次。
        val candidatePasswords = buildList {
            accountKeys.forEach { key ->
                com.buct.course.ecard.EcardStore.rememberedPassword(appContext, key)
                    ?.takeIf { it.isNotBlank() }?.let(::add)
            }
            com.buct.one.data.session.CardSessionVault.read(appContext)
                ?.rememberedPassword?.takeIf { it.isNotEmpty() }?.let(::add)
            addAll(com.buct.course.manager.CredentialStore.loadAll(appContext))
            // 最后兜底：部分年份一卡通默认密码仍是学号后六位；只试一次，失败立即回退身份证流程。
            idserial.takeLast(6).takeIf { it.length == 6 }?.let(::add)
        }.distinct()
        if (idserial.isNotBlank()) {
            for (pwd in candidatePasswords) {
                val result = loginAndSync(idserial, pwd.toCharArray(), rememberPassword = true)
                if (result.isSuccess) return@withContext result
                android.util.Log.w("CardAutoLogin", "候选密码自动登录失败: ${result.exceptionOrNull()?.message}")
            }
        }

        val school = um.currentSchool ?: return@withContext null
        var idCard = accountKeys.firstNotNullOfOrNull { key ->
            com.buct.course.ecard.EcardStore.rememberedIdCard(appContext, key)
        }
            ?: runCatching {
                com.buct.course.academic.AcademicGatewayFactory.fetchStudentIdCard(school, accountKey)
            }.onFailure {
                com.buct.course.util.DiagLog.w("CardAuto", "教务身份证失败: ${it.javaClass.simpleName}: ${it.message}")
            }.getOrNull()

        // 教务会话过期时，先用本机保存的统一认证密码静默重登一次，再读学籍页拿身份证。
        // 北化走的是 BuctSsoLoginManager（sidportal），不是 AcademicGatewayFactory 的适配器。
        if (idCard.isNullOrBlank()) {
            val academicPassword = com.buct.course.manager.CredentialStore
                .load(appContext, legacyAccountKey)
                ?: com.buct.course.manager.CredentialStore.load(appContext, accountKey)
            if (!academicPassword.isNullOrBlank() && idserial.isNotBlank()) {
                val cookie = runCatching {
                    withTimeoutOrNull(35_000L) {
                        suspendCancellableCoroutine<String?> { cont ->
                            com.buct.course.login.BuctSsoLoginManager().login(
                                school,
                                idserial,
                                academicPassword,
                                object : com.buct.course.login.PasswordLoginCallback {
                                    override fun onSuccess(cookie: String) {
                                        if (cont.isActive) cont.resume(cookie)
                                    }
                                    override fun onInvalidCredentials() {
                                        if (cont.isActive) cont.resume(null)
                                    }
                                    override fun onCaptchaRequired(bytes: ByteArray) {
                                        if (cont.isActive) cont.resume(null)
                                    }
                                    override fun onCaptchaInvalid() {
                                        if (cont.isActive) cont.resume(null)
                                    }
                                    override fun onError(message: String) {
                                        if (cont.isActive) cont.resume(null)
                                    }
                                }
                            )
                        }
                    }
                }.onFailure {
                    com.buct.course.util.DiagLog.w("CardAuto", "统一认证密码重登失败: ${it.message}")
                }.getOrNull()
                if (!cookie.isNullOrBlank()) {
                    com.buct.course.academic.AcademicGatewayFactory.importCookie(
                        school, accountKey, cookie, replace = true, username = idserial
                    )
                    idCard = runCatching {
                        com.buct.course.academic.AcademicGatewayFactory
                            .fetchStudentIdCard(school, accountKey)
                    }.onFailure {
                        com.buct.course.util.DiagLog.w("CardAuto", "重登后教务身份证仍失败: ${it.message}")
                    }.getOrNull()
                }
            }
        }

        // 教务会话过期时用保存的密码静默重登一次（与主界面续期同一套），
        // 成功后再读学籍页；研究生/需要短信二次验证时保持单独弹窗，不在这里硬闯。
        if (idCard.isNullOrBlank() && idserial.isNotBlank() &&
            com.buct.course.utils.SessionRenewer.canRenew()
        ) {
            val renewed = withTimeoutOrNull(25_000L) {
                suspendCancellableCoroutine { cont ->
                    com.buct.course.utils.SessionRenewer.request(um.sessionState.token) { result ->
                        if (cont.isActive) {
                            cont.resume(result is com.buct.course.utils.SessionRecoveryResult.Recovered)
                        }
                    }
                }
            } ?: false
            if (renewed) {
                idCard = runCatching {
                    com.buct.course.academic.AcademicGatewayFactory.fetchStudentIdCard(school, accountKey)
                }.onFailure {
                    com.buct.course.util.DiagLog.w("CardAuto", "续期后教务身份证仍失败: ${it.message}")
                }.getOrNull()
            }
        }

        // 教务会话失效时，用财务 TGC 会话里的学籍身份证兜底（同一个统一认证，不再让用户手输）。
        // cwmh 的 jump.aspx 经 WebVPN 会被网关判成未登录，因此只试一次，失败立即走本地迁移密码。
        if (idCard.isNullOrBlank() && idserial.isNotBlank()) {
            idCard = runCatching {
                com.buct.course.portal.PortalSessionBootstrap.ensureFinance(idserial, force = true).getOrThrow()
                com.buct.course.finance.FinanceClient.fetchStudentIdCard()
            }.onFailure {
                com.buct.course.util.DiagLog.w(
                    "CardAuto",
                    "财务学籍兜底失败: ${it.message} / ${com.buct.course.finance.FinanceClient.lastFailure()}"
                )
            }.getOrNull()
        }
        if (idCard.isNullOrBlank()) {
            com.buct.course.util.DiagLog.w("CardAuto", "身份证为空，跳过自动登录（school=${school.id}, account=$accountKey）")
            return@withContext null
        }
        com.buct.course.ecard.EcardStore.saveIdCard(appContext, accountKey, idCard)
        if (idserial.isBlank() || idCard.length < 6) return@withContext null
        val password = com.buct.course.ecard.EcardClient.defaultPasswordFor(idCard)
            ?: idCard.takeLast(6)
        android.util.Log.i("CardAutoLogin", "拿到身份证后六位，尝试自动登录 idserial=$idserial")
        loginAndSync(idserial, password.toCharArray(), rememberPassword = true)
            .onSuccess {
                com.buct.course.util.DiagLog.i("CardAuto", "自动登录成功 idserial=$idserial 余额分=${it.account.balanceFen}")
            }
            .onFailure {
                com.buct.course.util.DiagLog.w("CardAuto", "自动登录失败: ${it.message}")
            }
        } finally {
            autoLoginMutex.unlock()
        }
    }

    /**
     * 使用学工号与校园卡查询密码原生登录并同步实时余额与近期消费流水。
     * 仅在登录校验成功后按需通过 Android Keystore（AES-GCM）在本机加密记住密码；
     * 传入的 CharArray 密码无论成功失败均立即清零。
     */
    suspend fun loginAndSync(
        idserial: String,
        password: CharArray,
        rangeDays: Int = 30,
        pageSize: Int = 20,
        rememberPassword: Boolean = true
    ): Result<CardSnapshot> = withContext(Dispatchers.IO) {
        val loginChars = password.copyOf()
        try {
            syncMutex.withLock {
                _syncing.value = true
                try {
                    val cleanId = idserial.trim()
                    client.login(cleanId, loginChars)
                    val acctypeMap = client.fetchAcctypeMap()
                    val account = client.fetchAccountInfo(cleanId, acctypeMap)
                    val (startDate, endDate) = computeRecentRange(rangeDays)
                    val page = client.fetchTransactions(
                        idserial = cleanId,
                        startDate = startDate,
                        endDate = endDate,
                        tradeType = "-1",
                        pageNumber = 0,
                        pageSize = pageSize
                    )
                    val (cookie, rsaKey) = client.exportSession()
                    val pwdToSave = if (rememberPassword) String(password) else ""
                    CardSessionVault.save(
                        context = appContext,
                        cookie = cookie,
                        idserial = cleanId,
                        rsaPublicKey = rsaKey,
                        rememberedPassword = pwdToSave,
                        preserveExistingPassword = false
                    )
                    // 与 EcardRoute 共用一份“记住的密码”，否则工具箱自动登录和校园卡页面会各存各的。
                    if (pwdToSave.isNotEmpty()) {
                        com.buct.course.ecard.EcardStore.savePassword(
                            appContext,
                            com.buct.course.manager.UserManager.getInstance().currentAccountStorageKey,
                            pwdToSave
                        )
                    }
                    _hasSession.value = true
                    _hasSavedPassword.value = pwdToSave.isNotEmpty()

                    val snapshot = CardSnapshot(
                        account = account,
                        transactions = page.items,
                        queryStartDate = startDate,
                        queryEndDate = endDate,
                        totalCount = page.totalCount,
                        hasMore = page.hasMore
                    )
                    val committed = store.commitSuccess(
                        snapshot = snapshot,
                        parserVersion = EcardParser.PARSER_VERSION,
                        nowMillis = System.currentTimeMillis()
                    )
                    _cardState.value = committed
                    Result.success(snapshot)
                } catch (e: EcardAuthException) {
                    val failed = store.commitFailure(
                        e.message ?: "校园卡登录失败",
                        EcardParser.PARSER_VERSION
                    )
                    _cardState.value = failed
                    Result.failure(e)
                } catch (e: Exception) {
                    val failed = store.commitFailure(
                        e.message ?: "校园卡同步失败",
                        EcardParser.PARSER_VERSION
                    )
                    _cardState.value = failed
                    Result.failure(e)
                } finally {
                    _syncing.value = false
                }
            }
        } finally {
            loginChars.fill('\u0000')
            password.fill('\u0000')
        }
    }

    /**
     * 复用加密会话刷新实时账户余额与指定日期区间第一页流水。
     * 若服务端会话已过期且本机保存了加密凭据，则静默重登续期一次后重试；
     * 若遇认证失败立即清除本机保存密码防止多次误试锁卡，所有失败路径均严格保留旧余额与旧流水。
     */
    suspend fun refresh(
        startDate: String? = null,
        endDate: String? = null,
        tradeType: String = "-1",
        pageSize: Int = 20
    ): Result<CardSnapshot> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            _syncing.value = true
            try {
                val stored = CardSessionVault.read(appContext)
                if (stored == null) {
                    _hasSession.value = false
                    _hasSavedPassword.value = false
                    val failed = store.commitFailure("请先登录校园卡查询平台", EcardParser.PARSER_VERSION)
                    _cardState.value = failed
                    return@withContext Result.failure(IllegalStateException(failed.lastError))
                }

                val (defaultStart, defaultEnd) = computeRecentRange(30)
                val qStart = startDate?.trim()?.ifBlank { defaultStart } ?: defaultStart
                val qEnd = endDate?.trim()?.ifBlank { defaultEnd } ?: defaultEnd

                val (account, page) = executeWithCardSession(stored) {
                    val acctypeMap = client.fetchAcctypeMap()
                    val acc = client.fetchAccountInfo(stored.idserial, acctypeMap)
                    val tradePage = client.fetchTransactions(
                        idserial = stored.idserial,
                        startDate = qStart,
                        endDate = qEnd,
                        tradeType = tradeType,
                        pageNumber = 0,
                        pageSize = pageSize
                    )
                    acc to tradePage
                }

                persistRefreshedCookieIfChanged(stored.idserial)

                val snapshot = CardSnapshot(
                    account = account,
                    transactions = page.items,
                    queryStartDate = qStart,
                    queryEndDate = qEnd,
                    totalCount = page.totalCount,
                    hasMore = page.hasMore
                )
                val committed = store.commitSuccess(
                    snapshot = snapshot,
                    parserVersion = EcardParser.PARSER_VERSION,
                    nowMillis = System.currentTimeMillis()
                )
                _cardState.value = committed
                runCatching { com.buct.course.widget.WidgetProviders.refreshBalance(appContext) }
                Result.success(snapshot)
            } catch (e: EcardAuthException) {
                val failed = store.commitFailure(
                    e.message ?: "校园卡密码校验失败，请重新登录",
                    EcardParser.PARSER_VERSION
                )
                _cardState.value = failed
                Result.failure(e)
            } catch (e: EcardSessionExpiredException) {
                CardSessionVault.clearSessionOnly(appContext)
                client.clearSession()
                _hasSession.value = false
                _hasSavedPassword.value = CardSessionVault.hasSavedPassword(appContext)
                val failed = store.commitFailure(
                    e.message ?: "校园卡会话已过期，请重新登录",
                    EcardParser.PARSER_VERSION
                )
                _cardState.value = failed
                Result.failure(e)
            } catch (e: Exception) {
                val failed = store.commitFailure(
                    e.message ?: "刷新校园卡数据失败",
                    EcardParser.PARSER_VERSION
                )
                _cardState.value = failed
                Result.failure(e)
            } finally {
                _syncing.value = false
            }
        }
    }

    /**
     * 加载下一页消费流水并合并去重到当前快照（支持会话过期时基于本机加密密码自动重登）。
     */
    suspend fun loadMore(
        startDate: String,
        endDate: String,
        tradeType: String = "-1",
        nextPage: Int,
        pageSize: Int = 20
    ): Result<CardSnapshot> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            _syncing.value = true
            try {
                val stored = CardSessionVault.read(appContext)
                if (stored == null) {
                    _hasSession.value = false
                    _hasSavedPassword.value = false
                    return@withContext Result.failure(EcardSessionExpiredException("校园卡会话已过期，请重新登录"))
                }
                val prev = _cardState.value.data
                    ?: return@withContext Result.failure(IllegalStateException("请先刷新校园卡数据"))

                val page = executeWithCardSession(stored) {
                    client.fetchTransactions(
                        idserial = stored.idserial,
                        startDate = startDate,
                        endDate = endDate,
                        tradeType = tradeType,
                        pageNumber = nextPage,
                        pageSize = pageSize
                    )
                }
                persistRefreshedCookieIfChanged(stored.idserial)

                val merged = (prev.transactions + page.items).distinctBy { it.id }
                val updated = prev.copy(
                    transactions = merged,
                    queryStartDate = startDate,
                    queryEndDate = endDate,
                    totalCount = maxOf(prev.totalCount, page.totalCount),
                    hasMore = page.hasMore
                )
                val committed = store.commitSuccess(
                    snapshot = updated,
                    parserVersion = EcardParser.PARSER_VERSION,
                    nowMillis = System.currentTimeMillis()
                )
                _cardState.value = committed
                Result.success(updated)
            } catch (e: EcardAuthException) {
                val failed = store.commitFailure(
                    e.message ?: "校园卡密码校验失败，请重新登录",
                    EcardParser.PARSER_VERSION
                )
                _cardState.value = failed
                Result.failure(e)
            } catch (e: EcardSessionExpiredException) {
                CardSessionVault.clearSessionOnly(appContext)
                client.clearSession()
                _hasSession.value = false
                _hasSavedPassword.value = CardSessionVault.hasSavedPassword(appContext)
                val failed = store.commitFailure(
                    e.message ?: "校园卡会话已过期，请重新登录",
                    EcardParser.PARSER_VERSION
                )
                _cardState.value = failed
                Result.failure(e)
            } catch (e: Exception) {
                val failed = store.commitFailure(
                    e.message ?: "加载更多流水失败",
                    EcardParser.PARSER_VERSION
                )
                _cardState.value = failed
                Result.failure(e)
            } finally {
                _syncing.value = false
            }
        }
    }

    private fun <T> executeWithCardSession(
        stored: CardSessionVault.StoredCardSession,
        block: () -> T
    ): T {
        if (!stored.hasActiveCookie) {
            if (!stored.hasSavedPassword) {
                throw EcardSessionExpiredException("请先登录校园卡查询平台")
            }
            attemptSilentRelogin(stored)
            return block()
        }
        client.restoreSession(stored.cookie, stored.rsaPublicKey)
        return try {
            block()
        } catch (expired: EcardSessionExpiredException) {
            if (!stored.hasSavedPassword) throw expired
            attemptSilentRelogin(stored)
            block()
        }
    }

    private fun attemptSilentRelogin(stored: CardSessionVault.StoredCardSession) {
        if (!stored.hasSavedPassword) {
            throw EcardSessionExpiredException("校园卡会话已过期，请重新登录")
        }
        val pwdChars = stored.rememberedPassword.toCharArray()
        try {
            client.login(stored.idserial, pwdChars)
            val (cookie, rsaKey) = client.exportSession()
            if (cookie.isBlank()) {
                throw EcardSessionExpiredException("校园卡自动重登未获取到有效会话")
            }
            CardSessionVault.save(
                context = appContext,
                cookie = cookie,
                idserial = stored.idserial,
                rsaPublicKey = rsaKey,
                preserveExistingPassword = true
            )
            _hasSession.value = true
            _hasSavedPassword.value = true
        } catch (e: EcardAuthException) {
            CardSessionVault.clear(appContext)
            client.clearSession()
            _hasSession.value = false
            _hasSavedPassword.value = false
            throw EcardAuthException("已保存的校园卡密码已失效，请重新输入（${e.message ?: "认证失败"}）")
        } finally {
            pwdChars.fill('\u0000')
        }
    }

    private fun persistRefreshedCookieIfChanged(idserial: String) {
        val current = CardSessionVault.read(appContext)
        val (latestCookie, latestKey) = client.exportSession()
        if (latestCookie.isNotBlank() &&
            (current == null || latestCookie != current.cookie || latestKey != current.rsaPublicKey)
        ) {
            CardSessionVault.save(
                context = appContext,
                cookie = latestCookie,
                idserial = idserial,
                rsaPublicKey = latestKey,
                preserveExistingPassword = true
            )
        }
        _hasSession.value = CardSessionVault.hasSession(appContext)
        _hasSavedPassword.value = CardSessionVault.hasSavedPassword(appContext)
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            CardSessionVault.clear(appContext)
            client.clearSession()
            store.clear()
            _hasSession.value = false
            _hasSavedPassword.value = false
            _cardState.value = store.read(EcardParser.PARSER_VERSION)
        }
    }

    fun getSavedAccountId(): String = CardSessionVault.read(appContext)?.idserial.orEmpty()

    private fun restoreSessionIfPresent() {
        val stored = CardSessionVault.read(appContext)
        if (stored != null && stored.hasActiveCookie) {
            client.restoreSession(stored.cookie, stored.rsaPublicKey)
            _hasSession.value = true
        } else {
            _hasSession.value = false
        }
        _hasSavedPassword.value = stored?.hasSavedPassword == true
    }

    companion object {
        @Volatile
        private var instance: CardSyncService? = null

        fun getInstance(context: Context): CardSyncService {
            return instance ?: synchronized(this) {
                instance ?: CardSyncService(
                    appContext = context.applicationContext,
                    store = CardStore(context.applicationContext),
                    client = EcardClient()
                ).also { instance = it }
            }
        }

        fun computeRecentRange(days: Int): Pair<String, String> {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
            val endCal = Calendar.getInstance()
            val startCal = (endCal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_MONTH, -(days.coerceIn(1, 31) - 1))
            }
            return fmt.format(startCal.time) to fmt.format(endCal.time)
        }

        fun computeCurrentMonthRange(): Pair<String, String> {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
            val endCal = Calendar.getInstance()
            val startCal = (endCal.clone() as Calendar).apply {
                set(Calendar.DAY_OF_MONTH, 1)
            }
            return fmt.format(startCal.time) to fmt.format(endCal.time)
        }
    }
}

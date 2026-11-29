package com.buct.course.ui.route

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.buct.course.academic.AcademicGatewayFactory
import com.buct.course.ecard.EcardAccount
import com.buct.course.ecard.EcardAuthException
import com.buct.course.ecard.EcardClient
import com.buct.course.ecard.EcardSessionExpiredException
import com.buct.course.ecard.EcardStore
import com.buct.course.ecard.EcardTransaction
import com.buct.course.finance.FinanceClient
import com.buct.course.login.BuctWebVpn
import com.buct.course.manager.UserManager
import com.buct.course.model.SchoolConfig
import com.buct.course.portal.PortalSsoManager
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCard
import com.buct.course.ui.system.SystemCompactSegmentedControl
import com.buct.course.ui.system.SystemEmptyState
import com.buct.course.ui.system.SystemLoadingState
import com.buct.course.ui.system.SystemPrimaryButton
import com.buct.course.ui.system.SystemSecondaryButton
import com.buct.course.ui.system.SystemSectionHeader
import com.buct.course.ui.system.SystemStatStrip
import com.buct.course.ui.system.SystemStatusBadge
import com.buct.course.ui.system.SystemTone
import com.buct.course.utils.SessionRenewer
import com.buct.course.utils.SessionRecoveryResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 没有可用会话、也没有记住的密码：需要用户在页面上登录一次。 */
private class EcardLoginRequiredException : IOException("请登录校园卡")

/** 拿到了身份证号，但默认密码被校园卡拒绝：用户改过密码，必须手输。 */
private class EcardDefaultPasswordRejectedException :
    IOException("校园卡密码不是身份证后六位，请输入校园卡密码")

/** 学工号：优先教务学籍里的学号，其次登录名。 */
private fun ecardUserId(um: UserManager, accountKey: String): String =
    um.studentId.orEmpty().ifBlank { um.username.orEmpty() }.ifBlank { accountKey.substringAfter("::", "") }

/**
 * 拿身份证号（校园卡默认密码 = 后六位）。两条路，都不需要用户操作：
 *
 * A. 本地 TGC → 财务 cwmh/cwcx `getStudentInfo.sfzh`（TGC 来自用户登录 App 那一次，持久化在 WebVPN 的 prefs）
 * B. 教务学籍页（教务恰好登录着的时候一跳就拿到）
 *
 * 都拿不到返回 null。这里不触发教务续期，避免校园卡被教务登录流程拖住。
 */
private suspend fun obtainIdCard(context: android.content.Context, school: SchoolConfig?, accountKey: String, idserial: String): String? = withContext(Dispatchers.IO) {
    // 教务学籍页优先：金智学籍能直接给出完整身份证号，不依赖财务会话。
    school?.let { s ->
        runCatching { withTimeoutOrNull(12_000) { AcademicGatewayFactory.fetchStudentIdCard(s, accountKey) } }
            .onFailure { Diag.log(context, "身份证/教务失败：$it") }
            .getOrNull()?.let { id ->
                Diag.log(context, "身份证/教务成功")
                return@withContext id
            }
    }

    runCatching {
        withTimeoutOrNull(25_000) {
            val (tgc, rest) = PortalSsoManager.parseTgc(BuctWebVpn.sidCookies())
            Diag.log(context, "身份证/A：本地 TGC ${if (tgc.isBlank()) "没有" else "有"}")
            if (tgc.isBlank()) return@withTimeoutOrNull null
            FinanceClient.onDebug = { Diag.log(context, it) }
            if (!FinanceClient.hasSession()) FinanceClient.login(tgc, rest, idserial)
            Diag.log(context, "身份证/A：财务已登录，读学籍")
            FinanceClient.fetchStudentIdCard()
        }
    }.onFailure { Diag.log(context, "身份证/A 失败：$it") }
        .getOrNull()?.let { Diag.log(context, "身份证/A 成功"); return@withContext it }

    school?.let {
        runCatching { withTimeoutOrNull(10_000) { AcademicGatewayFactory.fetchStudentIdCard(it, accountKey) } }
            .onFailure { log ->
                Diag.log(context, "身份证/B（教务）失败：$log")
                runCatching {
                    val session = AcademicGatewayFactory.sessionStore()
                        .session(it.id, accountKey, it.fullBasePath)
                    val names = session.cookieHeader().split("; ").map { c -> c.substringBefore('=') }
                    Diag.log(context, "教务诊断：cookie名=$names")
                    val http = com.buct.course.academic.AcademicHttpTransport(it, session)
                    for (probe in listOf("xtgl/index_cxYhxxIndex.html?gnmkdm=index", "framework/xsMainV.htmlx", "xtgl/index_initMenu.html")) {
                        val r = http.get(http.appUrl(probe))
                        Diag.log(context, "教务诊断：$probe → HTTP ${r.code} 登录页=${com.buct.course.academic.AcademicHtml.isLoginPage(r.text)} len=${r.text.length} url=${r.url.take(90)}")
                    }
                    val page = http.get(http.appUrl("xsxxxggl/xsgrxxwh_cxXsgrxx.html?gnmkdm=N100801"))
                    Diag.log(context, "教务诊断：学籍页 HTTP ${page.code} len=${page.text.length} " +
                        "含身份证号=${com.buct.course.academic.StudentIdCardFetcher.extract(page.text) != null} " +
                        "是登录页=${com.buct.course.academic.AcademicHtml.isLoginPage(page.text)} " +
                        "片段=${page.text.replace("\\s+".toRegex(), " ").take(160)}")
                }
            }
            .getOrNull()?.let { id -> Diag.log(context, "身份证/B 成功"); return@withContext id }
    }
    Diag.log(context, "身份证：两条路都没拿到")
    null
}

/**
 * 自动登录的最后一步：拿到身份证号 → 默认密码（字母换 1）登录校园卡。
 *
 * @return 登录成功时返回实际用过的密码（供调用方记住），失败返回 null
 */
private suspend fun loginWithDefaultPassword(
    context: android.content.Context,
    school: SchoolConfig?,
    accountKey: String,
    idserial: String
): String? = withContext(Dispatchers.IO) {
    // 先用本机存过的身份证号，完全不依赖教务/财务/WebVPN；只有没存过才去在线取。
    val idCard = EcardStore.rememberedIdCard(context, accountKey)
        ?: runCatching { obtainIdCard(context, school, accountKey, idserial) }.getOrNull()
        ?: return@withContext null
    // 身份证号只落本机，供以后冷启动直接推导默认密码
    EcardStore.saveIdCard(context, accountKey, idCard)
    EcardClient.clearSession()
    if (!EcardClient.loginWithIdCard(idserial, idCard)) throw EcardDefaultPasswordRejectedException()
    Diag.log(context, "校园卡：默认密码登录成功")
    EcardClient.defaultPasswordFor(idCard)
}

private const val TAG = "PortalAuto"

/**
 * 自动登录链路的诊断日志。
 *
 * 这台测试机的 logcat 基本不出应用日志，所以 debug 包同时把每一步追加到 App 私有目录的
 * `portal_auto.log`，用 `adb shell run-as com.buct.course cat files/portal_auto.log` 读取。
 * release 包不写文件。
 */
private object Diag {
    private const val FILE = "portal_auto.log"

    fun clear(context: android.content.Context) {
        if (!com.buct.course.BuildConfig.DEBUG) return
        runCatching { java.io.File(context.filesDir, FILE).writeText("") }
    }

    fun log(context: android.content.Context, message: String) {
        Log.w(TAG, message)
        if (!com.buct.course.BuildConfig.DEBUG) return
        runCatching {
            val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.CHINA).format(Date())
            java.io.File(context.filesDir, FILE).appendText("$time $message\n")
        }
    }
}

/**
 * 读取校园卡：余额 + 近三个月流水。
 *
 * 自动登录，依次尝试：
 * 1. 内存里的会话；没有就用上次保存的会话（[EcardStore.readSession]）
 * 2. 记住的查询密码（[EcardStore.rememberedPassword]）
 * 3. 教务学籍页的身份证号 → 默认密码（[loginWithDefaultPassword]），成功后记住密码
 * 4. 都不行（用户改过校园卡密码）→ 抛 [EcardLoginRequiredException]，页面显示登录表单
 *
 * 校外访问由 [EcardClient] 内部的 WebVPN 降级处理。
 */
private suspend fun loadEcard(
    context: android.content.Context,
    accountKey: String,
    defaultId: String,
    school: SchoolConfig?
): Pair<EcardAccount, List<EcardTransaction>> = withContext(Dispatchers.IO) {
    val stored = EcardStore.readSession(context, accountKey)
    val vault = com.buct.one.data.session.CardSessionVault.read(context)
    val idserial = stored?.idserial?.takeIf { it.isNotBlank() }
        ?: vault?.idserial?.takeIf { it.isNotBlank() }
        ?: defaultId
    if (idserial.isBlank()) throw EcardLoginRequiredException()
    if (!EcardClient.hasSession() && stored != null) {
        EcardClient.restoreSession(stored.cookie, stored.publicKey)
    }

    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
    val end = fmt.format(Date())
    val start = fmt.format(Calendar.getInstance().apply { add(Calendar.MONTH, -3) }.time)
    var password: CharArray? = null
    try {
        for (attempt in 0..1) {
            val hadSession = EcardClient.hasSession()
            try {
                if (!hadSession) {
                    Diag.log(context, "校园卡：无会话，准备登录（第${attempt + 1}轮）")
                    val savedCandidates = buildList {
                        EcardStore.rememberedPassword(context, accountKey)
                            ?.takeIf { it.isNotEmpty() }?.let(::add)
                        vault?.rememberedPassword?.takeIf { it.isNotEmpty() }?.let(::add)
                        EcardStore.rememberedIdCard(context, accountKey)
                            ?.let { EcardClient.defaultPasswordFor(it) }?.let(::add)
                        addAll(com.buct.course.manager.CredentialStore.loadAll(context))
                    }.distinct()
                    var loggedIn = false
                    for (saved in savedCandidates) {
                        password = saved.toCharArray()
                        try {
                            EcardClient.login(idserial, password!!)
                            EcardStore.savePassword(context, accountKey, saved)
                            password!!.fill('\u0000')
                            password = null
                            loggedIn = true
                            break
                        } catch (e: EcardAuthException) {
                            password?.fill('\u0000')
                            password = null
                        }
                    }
                    if (!loggedIn) {
                        val saved = school?.let { loginWithDefaultPassword(context, it, accountKey, idserial) }
                            ?: throw EcardLoginRequiredException()
                        EcardStore.savePassword(context, accountKey, saved)
                        password = saved.toCharArray()
                        EcardClient.login(idserial, password!!)
                        password!!.fill('\u0000')
                        password = null
                    }
                    Diag.log(context, "校园卡：登录接口通过")
                }
                Diag.log(context, "校园卡：登录成功，读余额与流水")
                val acc = EcardClient.fetchAccount(idserial)
                val page = EcardClient.fetchTransactions(idserial, startDate = start, endDate = end, pageSize = 30)
                Diag.log(context, "校园卡：读取成功 余额=${acc.balanceYuan} 流水=${page.items.size}条")
                // cookie 可能轮换过，每次成功都存一下
                EcardStore.saveSession(context, accountKey, idserial)
                return@withContext acc to page.items
            } catch (e: EcardSessionExpiredException) {
                // 旧会话在服务端已失效：清掉，下一轮用记住的密码重登一次；刚登录完就被拒就不死循环
                EcardClient.clearSession()
                EcardStore.clearSession(context, accountKey)
                if (attempt == 1 || !hadSession) throw EcardLoginRequiredException()
            } catch (e: EcardAuthException) {
                // 记住的密码已经不对了：忘掉它，让用户重新输入
                EcardClient.clearSession()
                EcardStore.savePassword(context, accountKey, null)
                throw e
            }
        }
        throw EcardLoginRequiredException()
    } finally {
        password?.fill('\u0000')
    }
}

/**
 * 校园卡：余额 + 卡信息 + 消费流水（参照 buct-one 的 EcardActivity）。
 *
 * 校园卡系统（ecard.buct.edu.cn）没接统一身份认证，查询密码默认是身份证后六位。
 * 首次需要登录一次；勾选「记住密码」后，以后打开自动登录，不再依赖教务会话。
 */
@Composable
fun EcardRoute(onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val um = UserManager.getInstance()
    val accountKey = um.currentAccountStorageKey
    val defaultId = remember(accountKey) { ecardUserId(um, accountKey) }
    // 教务登录状态后来恢复（自动续期成功）时 token 会变，这里跟着再试一次自动登录
    val sessionToken = um.sessionState.state.collectAsState().value.token

    var loading by remember(accountKey) { mutableStateOf(true) }
    var renewing by remember(accountKey) { mutableStateOf(false) }
    var renewalAttempts by remember(accountKey) { mutableIntStateOf(0) }
    var needLogin by remember(accountKey) { mutableStateOf(false) }
    var error by remember(accountKey) { mutableStateOf<String?>(null) }
    var account by remember(accountKey) { mutableStateOf<EcardAccount?>(null) }
    var transactions by remember(accountKey) { mutableStateOf<List<EcardTransaction>>(emptyList()) }
    var filter by rememberSaveable(accountKey) { mutableIntStateOf(0) }
    var reloadTick by remember(accountKey) { mutableIntStateOf(0) }

    // 登录表单
    var idInput by rememberSaveable(accountKey) { mutableStateOf(defaultId) }
    var passwordInput by rememberSaveable(accountKey) { mutableStateOf("") }
    var passwordVisible by rememberSaveable(accountKey) { mutableStateOf(false) }
    var rememberPassword by rememberSaveable(accountKey) { mutableStateOf(true) }
    var busy by remember(accountKey) { mutableStateOf(false) }
    var formError by remember(accountKey) { mutableStateOf("") }

    LaunchedEffect(accountKey, reloadTick, sessionToken) {
        // 只在首次进入时清空诊断文件，续期后的自动重试要接着往下记
        if (renewalAttempts == 0) Diag.clear(context)
        Diag.log(context, "开始：学号=$defaultId 本地TGC=${if (BuctWebVpn.sidCookies().isBlank()) "无" else "有"} " +
            "内存会话=${EcardClient.hasSession()} 记住的密码=${EcardStore.rememberedPassword(context, accountKey) != null} " +
            "已存会话=${EcardStore.readSession(context, accountKey) != null}")
        loading = true
        error = null
        try {
            val (acc, list) = loadEcard(context, accountKey, defaultId, um.currentSchool)
            account = acc
            transactions = list
            needLogin = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: EcardLoginRequiredException) {
            // 会话、记住的密码、本地 TGC / 教务都拿不到密码：用已保存的密码静默重新登一次统一认证
            // （与 MainActivity 自动续期同一套），拿到新 TGC 后自动重试；仍然不行才让用户手输
            // 每次进入页面最多触发一次，否则「续期成功 → 重试失败 → 再续期」会死循环
            if (renewalAttempts == 0 && SessionRenewer.canRenew()) {
                renewalAttempts++
                renewing = true
                Diag.log(context, "校园卡：本地凭据不够，静默重新登录统一认证")
                SessionRenewer.request(um.sessionState.token) { result ->
                    renewing = false
                    Diag.log(context, "校园卡：统一认证续期结果=$result")
                    if (result is SessionRecoveryResult.Recovered) reloadTick++ else needLogin = true
                }
            } else {
                Diag.log(context, "校园卡：需要手动登录（续期次数=$renewalAttempts，canRenew=${SessionRenewer.canRenew()}）")
                needLogin = true
            }
        } catch (e: EcardDefaultPasswordRejectedException) {
            Diag.log(context, "校园卡：默认密码被拒，需要手动输入")
            formError = e.message.orEmpty()
            needLogin = true
        } catch (e: EcardAuthException) {
            Diag.log(context, "校园卡：密码被拒 ${e.message}")
            formError = e.message ?: "登录失败"
            needLogin = true
        } catch (e: Exception) {
            Diag.log(context, "校园卡：读取失败 ${e.javaClass.simpleName}: ${e.message}")
            error = e.message ?: "读取失败"
        } finally {
            loading = false
        }
    }

    /** 用表单里的学号 + 密码登录，成功后保存并重查。 */
    fun submitLogin() {
        if (busy || idInput.isBlank() || passwordInput.isEmpty()) return
        busy = true
        formError = ""
        val id = idInput.trim()
        val pwd = passwordInput.toCharArray()
        passwordInput = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    EcardClient.clearSession()
                    EcardClient.login(id, pwd)
                    EcardStore.savePassword(context, accountKey, if (rememberPassword) String(pwd) else null)
                    EcardStore.saveSession(context, accountKey, id)
                }
            }
            pwd.fill('\u0000')
            busy = false
            result.onFailure { formError = it.message ?: "登录失败，请重试" }
            result.onSuccess { reloadTick++ }
        }
    }

    /** 表单上的便利按钮：自动那一步没成（比如当时教务没登上）时，手动再试一次默认密码。 */
    fun tryDefaultPassword() {
        if (busy) return
        busy = true
        formError = ""
        val id = defaultId
        scope.launch {
            val school = um.currentSchool
            val used = school?.let { loginWithDefaultPassword(context, it, accountKey, id) }
            if (used != null) EcardStore.savePassword(context, accountKey, used)
            busy = false
            if (used != null) reloadTick++
            else formError = "未能用身份证后六位登录，请手动输入校园卡密码"
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(
                start = if (onBack != null) 4.dp else PagePadding,
                end = PagePadding,
                top = 8.dp,
                bottom = 8.dp
            )
        ) {
            if (onBack != null) {
                androidx.compose.material3.IconButton(onClick = onBack) {
                    androidx.compose.material3.Icon(
                        imageVector = androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "返回"
                    )
                }
            }
            Text(
                text = "校园卡",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
            if (busy) {
                Text(
                    text = "登录中…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp)
                )
            }
        }
        when {
            um.isDemoMode -> Box(Modifier.weight(1f)) {
                SystemEmptyState(title = "演示账号", message = "演示模式没有校园卡数据，登录自己的账号后即可查看")
            }
            loading -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                SystemLoadingState("正在读取校园卡…")
            }
            renewing -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                SystemLoadingState("正在自动登录校园卡…")
            }
            needLogin -> Box(Modifier.weight(1f)) {
                EcardLoginForm(
                    idInput = idInput,
                    onIdChange = { idInput = it },
                    passwordInput = passwordInput,
                    onPasswordChange = { passwordInput = it },
                    passwordVisible = passwordVisible,
                    onToggleVisible = { passwordVisible = !passwordVisible },
                    rememberPassword = rememberPassword,
                    onRememberChange = { rememberPassword = it },
                    busy = busy,
                    formError = formError,
                    onSubmit = { submitLogin() },
                    onTryDefault = { tryDefaultPassword() }
                )
            }
            error != null -> Box(Modifier.weight(1f)) {
                SystemEmptyState(
                    title = "读取失败",
                    message = error!!,
                    action = {
                        SystemPrimaryButton(text = "重试", onClick = { reloadTick++ })
                    }
                )
            }
            account != null -> {
                val acc = account!!
                val filtered = when (filter) {
                    1 -> transactions.filter { it.amountYuan < 0 }
                    2 -> transactions.filter { it.amountYuan > 0 }
                    else -> transactions
                }
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = PagePadding, end = PagePadding, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item { BalanceCard(acc) }
                    item { CardInfoCard(acc) }
                    item {
                        SystemSectionHeader(
                            title = "消费流水",
                            subtitle = "近三个月 · 共 ${transactions.size} 条"
                        )
                    }
                    item {
                        SystemCompactSegmentedControl(
                            options = listOf("全部", "消费", "充值"),
                            selectedIndex = filter,
                            onSelect = { filter = it }
                        )
                    }
                    if (filtered.isEmpty()) {
                        item {
                            Text(
                                text = "这个范围内没有记录",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        }
                    }
                    items(filtered) { tx -> TransactionRow(tx) }
                    item {
                        SystemSecondaryButton(
                            text = "重新登录校园卡",
                            onClick = {
                                EcardClient.clearSession()
                                needLogin = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EcardLoginForm(
    idInput: String,
    onIdChange: (String) -> Unit,
    passwordInput: String,
    onPasswordChange: (String) -> Unit,
    passwordVisible: Boolean,
    onToggleVisible: () -> Unit,
    rememberPassword: Boolean,
    onRememberChange: (Boolean) -> Unit,
    busy: Boolean,
    formError: String,
    onSubmit: () -> Unit,
    onTryDefault: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = PagePadding, vertical = 8.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "登录校园卡",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "校园卡系统未接入统一身份认证，默认查询密码为本人身份证后六位（含字母时用数字 1 代替）" +
                "；凭据经 AES+RSA 加密直连校方服务器，记住密码后仅加密存于本机。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp)
        )
        OutlinedTextField(
            value = idInput,
            onValueChange = onIdChange,
            label = { Text("学号") },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = passwordInput,
            onValueChange = onPasswordChange,
            label = { Text("校园卡查询密码") },
            singleLine = true,
            enabled = !busy,
            visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                androidx.compose.material3.TextButton(onClick = onToggleVisible) {
                    Text(if (passwordVisible) "隐藏" else "显示")
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
        )
        Text(
            text = "默认查询密码为身份证后六位，若含字母（如 X）请用 1 代替",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = rememberPassword, onCheckedChange = onRememberChange, enabled = !busy)
            Text("记住密码（加密存于本机）", style = MaterialTheme.typography.bodyMedium)
        }
        if (formError.isNotBlank()) {
            Text(
                text = formError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }
        SystemPrimaryButton(
            text = "登录并查询",
            onClick = onSubmit,
            enabled = !busy && idInput.isNotBlank() && passwordInput.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        )
        SystemSecondaryButton(
            text = "试试身份证后六位",
            onClick = onTryDefault,
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
        )
        Text(
            text = "身份证号只保存在本机（加密），首次读到后会自动用后六位登录，以后不再重复询问。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

@Composable
private fun BalanceCard(acc: EcardAccount) {
    SystemCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "余额",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "¥%.2f".format(acc.balanceYuan),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold
                )
            }
            SystemStatusBadge(
                text = acc.statusLabel,
                tone = if (acc.cardStatus == "1") SystemTone.Success else SystemTone.Warning
            )
        }
        SystemStatStrip(
            items = listOf(
                "单笔限额" to "¥%.0f".format(acc.singleLimitYuan),
                "累计限额" to "¥%.0f".format(acc.cumulativeLimitYuan),
                "卡号" to acc.cardNo.takeLast(4)
            )
        )
    }
}

@Composable
private fun CardInfoCard(acc: EcardAccount) {
    SystemCard {
        InfoRow("持卡人", acc.name)
        InfoRow("卡类型", acc.cardTypeName)
        InfoRow("开卡日期", acc.createdAt.ifBlank { "—" })
        InfoRow("有效期", acc.effectiveDate.ifBlank { "—" })
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun TransactionRow(tx: EcardTransaction) {
    SystemCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = tx.merchant.ifBlank { tx.type },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = tx.time,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = (if (tx.amountYuan > 0) "+" else "") + "%.2f".format(tx.amountYuan),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (tx.amountYuan > 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface
                )
                tx.balanceYuan?.let {
                    Text(
                        text = "余额 %.2f".format(it),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

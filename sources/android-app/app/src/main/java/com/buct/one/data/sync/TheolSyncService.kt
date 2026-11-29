package com.buct.one.data.sync

import android.content.Context
import com.buct.course.widget.WidgetProviders
import com.buct.one.data.model.BlacklistedCourse
import com.buct.one.data.model.DomainSlice
import com.buct.one.data.model.ImportedTaskDraft
import com.buct.one.data.model.LocalTodoItem
import com.buct.one.data.model.TheolCourseInfo
import com.buct.one.data.model.TheolCourseUnit
import com.buct.one.data.model.TheolDownloadedFile
import com.buct.one.data.model.TheolFilterPrefs
import com.buct.one.data.model.TheolHomeworkDetail
import com.buct.one.data.model.TheolHomeworkItem
import com.buct.one.data.model.TheolResourceItem
import com.buct.one.data.model.TheolResourcePage
import com.buct.one.data.model.TheolSnapshot
import com.buct.one.data.model.TheolTestDetail
import com.buct.one.data.model.TheolTestItem
import com.buct.one.data.session.SidPortalSessionVault
import com.buct.one.data.source.theol.TheolClient
import com.buct.one.data.source.theol.TheolParser
import com.buct.one.data.store.TheolStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 北化在线（THEOL）与本地待办同步服务。
 * 串行执行同步（并发度 = 1），自动复用教务统一身份认证（sidportal）根凭证实现免二次登录，
 * 并在失败时严格保留旧快照。
 */
class TheolSyncService private constructor(
    private val appContext: Context,
    private val store: TheolStore,
    private val client: TheolClient
) {
    private val syncMutex = Mutex()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var backgroundJob: Job? = null
    private val syncGeneration = AtomicLong(0L)
    private val detailCache = ConcurrentHashMap<String, TheolHomeworkDetail>()
    private val testDetailCache = ConcurrentHashMap<String, TheolTestDetail>()
    private val resourceCache = ConcurrentHashMap<String, TheolResourcePage>()
    private val unitCache = ConcurrentHashMap<String, List<TheolCourseUnit>>()
    @Volatile
    private var lastRestoredPair: Pair<String, String>? = null

    private val _theolState = MutableStateFlow(store.readTheol(TheolParser.PARSER_VERSION))
    val theolState: StateFlow<DomainSlice<TheolSnapshot>> = _theolState.asStateFlow()

    private val _todosState = MutableStateFlow(store.readLocalTodos())
    val todosState: StateFlow<List<LocalTodoItem>> = _todosState.asStateFlow()

    private val _filterPrefs = MutableStateFlow(store.readFilterPrefs())
    val filterPrefs: StateFlow<TheolFilterPrefs> = _filterPrefs.asStateFlow()

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    private val _backgroundSyncing = MutableStateFlow(false)
    val backgroundSyncing: StateFlow<Boolean> = _backgroundSyncing.asStateFlow()

    init {
        restoreEncryptedSession()
        detailCache.putAll(store.readHomeworkDetails())
        testDetailCache.putAll(store.readTestDetails())
    }

    fun hasSavedSsoSession(): Boolean = SidPortalSessionVault.hasAnyCookie(appContext)

    /**
     * 只续期统一认证会话，不拉作业/不写快照。
     * 供前台 SessionKeeper 周期调用：TGC 失效时用本地加密保存的学号密码静默重登一次，
     * 成功后把新的 sidportal / MEOL Cookie 写回 [SidPortalSessionVault]，其它模块直接复用。
     */
    suspend fun renewSsoSession(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                restoreEncryptedSession()
                val ok = ensureSessionActiveWithAutoRelogin(
                    forceSso = force,
                    bypassCooldown = true
                )
                if (ok) persistEncryptedSession()
                ok
            }.getOrDefault(false)
        }
    }


    fun canAutoSync(): Boolean = hasSavedSsoSession() || SsoSilentRelogin.hasSavedCredentials(appContext)

    private suspend fun ensureSessionActiveWithAutoRelogin(
        forceSso: Boolean = false,
        bypassCooldown: Boolean = false
    ): Boolean {
        restoreEncryptedSession()
        if (!forceSso && client.isSessionRecentlyVerified()) return true
        if (client.ensureSessionActive(forceSso = forceSso)) return true
        val sidBefore = SidPortalSessionVault.readCookies(appContext).first
        val relogined = SsoSilentRelogin.attemptRelogin(
            context = appContext,
            sidSnapshotBefore = sidBefore,
            bypassCooldown = bypassCooldown
        ) { username, passwordChars ->
            val ok = client.loginWithCredentials(username, passwordChars).isSuccess
            if (ok) persistEncryptedSession()
            ok
        }
        if (!relogined) return false
        restoreEncryptedSession()
        return client.isSessionRecentlyVerified() || client.ensureSessionActive(forceSso = true)
    }

    /**
     * 尝试复用已有统一身份认证（sidportal）或 MEOL 会话静默同步北化在线作业，凭证过期时自动尝试静默重登：
     * 阶段一（前台秒出）：优先拉取待办提醒页课程，立刻展示未交作业与测验；
     * 阶段二（后台静默）：在后台逐门补齐在修课程列表中的已提交历史作业与测验，期间不阻塞查看详情或下载附件。
     */
    suspend fun refreshIfSessionValid(userInitiated: Boolean = false): Result<DomainSlice<TheolSnapshot>> = withContext(Dispatchers.IO) {
        backgroundJob?.cancel()
        val gen = syncGeneration.incrementAndGet()
        _backgroundSyncing.value = false
        var pendingPhase: TheolClient.PendingPhaseResult? = null
        val phase1Result = syncMutex.withLock {
            _syncing.value = true
            try {
                // 每次同步前检查加密库是否有来自教务登录页的最新凭证
                restoreEncryptedSession()
                val probedReminder = client.probeReminderHtml()
                if (probedReminder == null &&
                    !ensureSessionActiveWithAutoRelogin(forceSso = true, bypassCooldown = userInitiated)
                ) {
                    val failed = store.commitFailure("北化在线会话未建立，请重新登录教务系统或点击右上角登录", TheolParser.PARSER_VERSION)
                    _theolState.value = failed
                    return@withLock Result.failure(IllegalStateException(failed.lastError))
                }
                persistEncryptedSession()
                val phase = try {
                    client.fetchPendingPhaseSnapshot(
                        nowMillis = System.currentTimeMillis(),
                        prefetchedReminderHtml = probedReminder
                    )
                } catch (e: Exception) {
                    if (SsoSilentRelogin.isAuthFailure(e) &&
                        ensureSessionActiveWithAutoRelogin(forceSso = true, bypassCooldown = userInitiated)
                    ) {
                        persistEncryptedSession()
                        client.fetchPendingPhaseSnapshot(
                            nowMillis = System.currentTimeMillis(),
                            prefetchedReminderHtml = null
                        )
                    } else {
                        throw e
                    }
                }
                pendingPhase = phase
                val committed = commitMergedPhase1(phase.snapshot)
                Result.success(committed)
            } catch (e: Exception) {
                val failed = store.commitFailure(e.message ?: "同步失败", TheolParser.PARSER_VERSION)
                _theolState.value = failed
                Result.failure(e)
            } finally {
                _syncing.value = false
            }
        }
        val phase = pendingPhase
        if (phase1Result.isSuccess && phase != null &&
            (phase.remainingHwCourses.isNotEmpty() || phase.remainingTestCourses.isNotEmpty())
        ) {
            launchBackgroundCatalogSync(gen, phase.remainingHwCourses, phase.remainingTestCourses)
        }
        phase1Result
    }

    /** 原生登录北化在线并立刻同步一次（密码使用 CharArray，登录完即清零） */
    suspend fun loginAndSync(username: String, passwordChars: CharArray): Result<DomainSlice<TheolSnapshot>> =
        withContext(Dispatchers.IO) {
            backgroundJob?.cancel()
            val gen = syncGeneration.incrementAndGet()
            _backgroundSyncing.value = false
            var pendingPhase: TheolClient.PendingPhaseResult? = null
            val phase1Result = syncMutex.withLock {
                _syncing.value = true
                try {
                    val loginResult = client.loginWithCredentials(username, passwordChars)
                    if (loginResult.isFailure) {
                        val msg = loginResult.exceptionOrNull()?.message ?: "北化在线登录失败"
                        val failed = store.commitFailure(msg, TheolParser.PARSER_VERSION)
                        _theolState.value = failed
                        return@withLock Result.failure(loginResult.exceptionOrNull() ?: IllegalStateException(msg))
                    }
                    SsoSilentRelogin.resetCooldown()
                    persistEncryptedSession()
                    val phase = client.fetchPendingPhaseSnapshot(System.currentTimeMillis())
                    pendingPhase = phase
                    val committed = commitMergedPhase1(phase.snapshot)
                    Result.success(committed)
                } catch (e: Exception) {
                    val failed = store.commitFailure(e.message ?: "同步失败", TheolParser.PARSER_VERSION)
                    _theolState.value = failed
                    Result.failure(e)
                } finally {
                    passwordChars.fill('\u0000')
                    _syncing.value = false
                }
            }
            val phase = pendingPhase
            if (phase1Result.isSuccess && phase != null &&
                (phase.remainingHwCourses.isNotEmpty() || phase.remainingTestCourses.isNotEmpty())
            ) {
                launchBackgroundCatalogSync(gen, phase.remainingHwCourses, phase.remainingTestCourses)
            }
            phase1Result
        }

    private fun commitMergedPhase1(phase1Snapshot: TheolSnapshot): DomainSlice<TheolSnapshot> {
        // 第一阶段只抓“待办里的课”，不能直接覆盖本地快照，否则历史作业会在后台补齐前整段消失。
        val previous = _theolState.value.data
        val homeworks = LinkedHashMap<String, TheolHomeworkItem>()
        previous?.homeworks?.forEach { homeworks[it.hwtid] = it }
        phase1Snapshot.homeworks.forEach { homeworks[it.hwtid] = it }
        val tests = LinkedHashMap<String, TheolTestItem>()
        previous?.tests?.forEach { tests["${it.lid}:${it.testId}"] = it }
        phase1Snapshot.tests.forEach { tests["${it.lid}:${it.testId}"] = it }
        val courses = LinkedHashMap<String, TheolCourseInfo>()
        previous?.courses?.forEach { courses[it.lid] = it }
        phase1Snapshot.courses.forEach { courses[it.lid] = it }
        val merged = phase1Snapshot.copy(
            homeworks = homeworks.values.toList(),
            tests = tests.values.toList(),
            courses = courses.values.toList()
        )
        val complete = phase1Snapshot.failedCourseCount == 0
        val reason = if (complete) null else "${phase1Snapshot.failedCourseCount} 门课程抓取失败"
        val committed = store.commitSuccess(
            snapshot = merged,
            parserVersion = TheolParser.PARSER_VERSION,
            nowMillis = System.currentTimeMillis(),
            complete = complete,
            incompleteReason = reason
        )
        _theolState.value = committed
        notifyTodoWidget()
        return committed
    }

    /**
     * 后台串行静默补齐在修课程目录里的已提交作业与历史测验：
     * 每处理一门课短时持锁后立刻释放，确保用户在 UI 点看作业详情或下载附件时零卡顿。
     */
    private fun launchBackgroundCatalogSync(
        gen: Long,
        remainingHwCourses: List<TheolCourseInfo>,
        remainingTestCourses: List<TheolCourseInfo>
    ) {
        backgroundJob?.cancel()
        backgroundJob = backgroundScope.launch {
            _backgroundSyncing.value = true
            try {
                var dirty = false
                var processed = 0
                val prefsSnapshot = _filterPrefs.value

                for (course in remainingHwCourses) {
                    if (!isActive || syncGeneration.get() != gen) return@launch
                    if (prefsSnapshot.isCourseBlacklisted(course.lid, course.courseName)) continue

                    val fetchedItems = syncMutex.withLock {
                        if (syncGeneration.get() != gen) return@withLock null
                        runCatching {
                            restoreEncryptedSession()
                            client.fetchSingleCatalogCourseHomeworksFast(course, System.currentTimeMillis())
                        }.getOrNull()
                    }

                    if (syncGeneration.get() != gen) return@launch
                    if (!fetchedItems.isNullOrEmpty()) {
                        mergeBackgroundResult(newHomeworks = fetchedItems, newTests = emptyList())
                        dirty = true
                    }
                    processed++
                    if (dirty && processed % 3 == 0) {
                        persistCurrentBackgroundSnapshot()
                        dirty = false
                    }
                    delay(40)
                }

                for (course in remainingTestCourses) {
                    if (!isActive || syncGeneration.get() != gen) return@launch
                    if (prefsSnapshot.isCourseBlacklisted(course.lid, course.courseName)) continue

                    val fetchedTests = syncMutex.withLock {
                        if (syncGeneration.get() != gen) return@withLock null
                        runCatching {
                            restoreEncryptedSession()
                            client.fetchSingleCourseTestsSafe(course)
                        }.getOrNull()
                    }

                    if (syncGeneration.get() != gen) return@launch
                    if (!fetchedTests.isNullOrEmpty()) {
                        mergeBackgroundResult(newHomeworks = emptyList(), newTests = fetchedTests)
                        dirty = true
                    }
                    processed++
                    if (dirty && processed % 4 == 0) {
                        persistCurrentBackgroundSnapshot()
                        dirty = false
                    }
                    delay(30)
                }

                if (dirty && syncGeneration.get() == gen) {
                    persistCurrentBackgroundSnapshot()
                }
            } catch (_: CancellationException) {
            } finally {
                if (syncGeneration.get() == gen) {
                    _backgroundSyncing.value = false
                }
            }
        }
    }

    private fun mergeBackgroundResult(
        newHomeworks: List<TheolHomeworkItem>,
        newTests: List<TheolTestItem>
    ) {
        val currentSlice = _theolState.value
        val cur = currentSlice.data ?: return
        val hwMap = LinkedHashMap<String, TheolHomeworkItem>()
        for (hw in cur.homeworks) hwMap[hw.hwtid] = hw
        var changed = false
        for (hw in newHomeworks) {
            val prev = hwMap.put(hw.hwtid, hw)
            if (prev != hw) changed = true
        }
        val testMap = LinkedHashMap<String, TheolTestItem>()
        for (t in cur.tests) testMap["${t.lid}:${t.testId}"] = t
        for (t in newTests) {
            val prev = testMap.put("${t.lid}:${t.testId}", t)
            if (prev != t) changed = true
        }
        if (!changed) return

        val nextSnapshot = TheolSnapshot(
            homeworks = client.sortHomeworks(hwMap.values.toList()),
            tests = client.sortTests(testMap.values.toList()),
            failedCourseCount = cur.failedCourseCount,
            courses = cur.courses
        )
        _theolState.value = currentSlice.copy(data = nextSnapshot)
    }

    private suspend fun persistCurrentBackgroundSnapshot() {
        syncMutex.withLock {
            val cur = _theolState.value.data ?: return@withLock
            val complete = cur.failedCourseCount == 0
            val reason = if (complete) null else "${cur.failedCourseCount} 门课程抓取失败"
            val committed = store.commitSuccess(
                snapshot = cur,
                parserVersion = TheolParser.PARSER_VERSION,
                nowMillis = System.currentTimeMillis(),
                complete = complete,
                incompleteReason = reason
            )
            _theolState.value = committed
            notifyTodoWidget()
            persistEncryptedSession()
        }
    }

    /** 原生拉取单条作业详情（自动激活课程上下文、持久化刷新后的 Cookie 并做内存+磁盘缓存） */
    suspend fun fetchHomeworkDetail(
        item: TheolHomeworkItem,
        forceRefresh: Boolean = false
    ): Result<TheolHomeworkDetail> = fetchDetailCached(
        key = item.hwtid,
        cache = detailCache,
        forceRefresh = forceRefresh,
        persistCache = { store.writeHomeworkDetails(it) }
    ) {
        client.fetchHomeworkDetail(item, System.currentTimeMillis())
    }

    /** 原生拉取单条在线测验详情（自动激活课程上下文、持久化刷新后的 Cookie 并做内存+磁盘缓存） */
    suspend fun fetchTestDetail(
        item: TheolTestItem,
        forceRefresh: Boolean = false
    ): Result<TheolTestDetail> = fetchDetailCached(
        key = item.testId,
        cache = testDetailCache,
        forceRefresh = forceRefresh,
        persistCache = { store.writeTestDetails(it) }
    ) {
        client.fetchTestDetail(item, System.currentTimeMillis())
    }

    private suspend fun <T : Any> fetchDetailCached(
        key: String,
        cache: ConcurrentHashMap<String, T>,
        forceRefresh: Boolean,
        persistCache: (Map<String, T>) -> Unit,
        fetcher: () -> T
    ): Result<T> {
        if (!forceRefresh) {
            cache[key]?.let { return Result.success(it) }
        }
        return withContext(Dispatchers.IO) {
            syncMutex.withLock {
                if (!forceRefresh) {
                    cache[key]?.let { return@withLock Result.success(it) }
                }
                try {
                    restoreEncryptedSession()
                    if (!ensureSessionActiveWithAutoRelogin(bypassCooldown = true)) {
                        return@withLock Result.failure(
                            IllegalStateException("北化在线会话未建立，请重新登录教务系统或点击右上角登录")
                        )
                    }
                    val detail = try {
                        fetcher()
                    } catch (e: Exception) {
                        if (SsoSilentRelogin.isAuthFailure(e) &&
                            ensureSessionActiveWithAutoRelogin(forceSso = true, bypassCooldown = true)
                        ) {
                            fetcher()
                        } else {
                            throw e
                        }
                    }
                    persistEncryptedSession()
                    cache[key] = detail
                    persistCache(cache)
                    Result.success(detail)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }
    }

    /**
     * 为即将打开的 WebView 准备干净的会话并按需激活指定课程上下文，
     * 返回新鲜的 (sidportalCookie, meolCookie)。
     */
    suspend fun prepareCourseWebSession(
        courseLid: String,
        targetIsCourseHome: Boolean = false
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                restoreEncryptedSession()
                if (!ensureSessionActiveWithAutoRelogin(bypassCooldown = true)) {
                    return@withLock Result.failure(
                        IllegalStateException("北化在线会话未建立，请先同步或重新登录")
                    )
                }
                val cleanLid = courseLid.trim()
                if (!targetIsCourseHome && cleanLid.isNotBlank() && !client.isCourseContextFresh(cleanLid)) {
                    if (!client.enterCourseContext(cleanLid)) {
                        if (!ensureSessionActiveWithAutoRelogin(forceSso = true, bypassCooldown = true) ||
                            !client.enterCourseContext(cleanLid, force = true)
                        ) {
                            return@withLock Result.failure(
                                IllegalStateException("无法进入课程上下文，请重新登录后重试")
                            )
                        }
                    }
                }
                persistEncryptedSession()
                Result.success(
                    client.exportCookieHeader("sidportal.buct.edu.cn") to
                        client.exportCookieHeader("course.buct.edu.cn")
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    suspend fun fetchCourseUnits(
        lid: String,
        forceRefresh: Boolean = false
    ): Result<List<TheolCourseUnit>> {
        val cleanLid = lid.trim()
        if (!forceRefresh) {
            unitCache[cleanLid]?.let { return Result.success(it) }
        }
        return withContext(Dispatchers.IO) {
            syncMutex.withLock {
                if (!forceRefresh) {
                    unitCache[cleanLid]?.let { return@withLock Result.success(it) }
                }
                try {
                    restoreEncryptedSession()
                    if (!ensureSessionActiveWithAutoRelogin(bypassCooldown = true)) {
                        return@withLock Result.failure(
                            IllegalStateException("请先登录教务统一身份认证（sidportal）")
                        )
                    }
                    val units = try {
                        client.fetchCourseUnits(cleanLid)
                    } catch (e: Exception) {
                        if (SsoSilentRelogin.isAuthFailure(e) &&
                            ensureSessionActiveWithAutoRelogin(forceSso = true, bypassCooldown = true)
                        ) {
                            client.fetchCourseUnits(cleanLid)
                        } else {
                            throw e
                        }
                    }
                    persistEncryptedSession()
                    unitCache[cleanLid] = units
                    Result.success(units)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }
    }

    suspend fun fetchUnitResources(
        lid: String,
        courseName: String,
        unit: TheolCourseUnit,
        forceRefresh: Boolean = false
    ): Result<TheolResourcePage> {
        val cleanLid = lid.trim()
        val cacheKey = "unit:$cleanLid:${unit.columnId}"
        if (!forceRefresh) {
            resourceCache[cacheKey]?.let { return Result.success(it) }
        }
        return withContext(Dispatchers.IO) {
            syncMutex.withLock {
                if (!forceRefresh) {
                    resourceCache[cacheKey]?.let { return@withLock Result.success(it) }
                }
                try {
                    restoreEncryptedSession()
                    if (!ensureSessionActiveWithAutoRelogin(bypassCooldown = true)) {
                        return@withLock Result.failure(
                            IllegalStateException("请先登录教务统一身份认证（sidportal）")
                        )
                    }
                    val page = try {
                        client.fetchUnitResources(cleanLid, courseName, unit)
                    } catch (e: Exception) {
                        if (SsoSilentRelogin.isAuthFailure(e) &&
                            ensureSessionActiveWithAutoRelogin(forceSso = true, bypassCooldown = true)
                        ) {
                            client.fetchUnitResources(cleanLid, courseName, unit)
                        } else {
                            throw e
                        }
                    }
                    persistEncryptedSession()
                    resourceCache[cacheKey] = page
                    Result.success(page)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }
    }

    suspend fun fetchCourseResources(
        lid: String,
        courseName: String,
        folderUrl: String? = null,
        folderTitle: String? = null,
        forceRefresh: Boolean = false
    ): Result<TheolResourcePage> {
        val cacheKey = "${lid.trim()}:${folderUrl.orEmpty().trim()}"
        if (!forceRefresh) {
            resourceCache[cacheKey]?.let { return Result.success(it) }
        }
        return withContext(Dispatchers.IO) {
            syncMutex.withLock {
                if (!forceRefresh) {
                    resourceCache[cacheKey]?.let { return@withLock Result.success(it) }
                }
                try {
                    restoreEncryptedSession()
                    if (!ensureSessionActiveWithAutoRelogin(bypassCooldown = true)) {
                        return@withLock Result.failure(
                            IllegalStateException("请先登录教务统一身份认证（sidportal）")
                        )
                    }
                    val page = try {
                        client.fetchCourseResources(lid, courseName, folderUrl, folderTitle)
                    } catch (e: Exception) {
                        if (SsoSilentRelogin.isAuthFailure(e) &&
                            ensureSessionActiveWithAutoRelogin(forceSso = true, bypassCooldown = true)
                        ) {
                            client.fetchCourseResources(lid, courseName, folderUrl, folderTitle)
                        } else {
                            throw e
                        }
                    }
                    persistEncryptedSession()
                    resourceCache[cacheKey] = page
                    Result.success(page)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }
    }

    suspend fun refreshFullCourseCatalog(userInitiated: Boolean = false): Result<List<TheolCourseInfo>> =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                _syncing.value = true
                try {
                    restoreEncryptedSession()
                    if (!ensureSessionActiveWithAutoRelogin(bypassCooldown = userInitiated)) {
                        return@withLock Result.failure(
                            IllegalStateException("请先登录教务统一身份认证（sidportal）")
                        )
                    }
                    val fullCourses = try {
                        client.fetchFullLessonCatalog()
                    } catch (e: Exception) {
                        if (SsoSilentRelogin.isAuthFailure(e) &&
                            ensureSessionActiveWithAutoRelogin(forceSso = true, bypassCooldown = userInitiated)
                        ) {
                            client.fetchFullLessonCatalog()
                        } else {
                            throw e
                        }
                    }
                    persistEncryptedSession()
                    if (fullCourses.isNotEmpty()) {
                        val cur = _theolState.value.data
                        val mergedMap = LinkedHashMap<String, TheolCourseInfo>()
                        for (c in fullCourses) mergedMap.putIfAbsent(c.lid, c)
                        cur?.courses.orEmpty().forEach { c -> mergedMap.putIfAbsent(c.lid, c) }
                        val mergedList = mergedMap.values.toList()
                        val nextSnapshot = (cur ?: TheolSnapshot()).copy(courses = mergedList)
                        val complete = nextSnapshot.failedCourseCount == 0
                        val reason = if (complete) null else "${nextSnapshot.failedCourseCount} 门课程抓取失败"
                        val committed = store.commitSuccess(
                            snapshot = nextSnapshot,
                            parserVersion = TheolParser.PARSER_VERSION,
                            nowMillis = System.currentTimeMillis(),
                            complete = complete,
                            incompleteReason = reason
                        )
                        _theolState.value = committed
                    }
                    Result.success(fullCourses)
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    _syncing.value = false
                }
            }
        }

    suspend fun downloadResourceFile(
        lid: String,
        resource: TheolResourceItem
    ): Result<TheolDownloadedFile> {
        val referer = resource.previewUrl.ifBlank {
            "${TheolClient.MEOL_BASE}/meol/common/script/listview.jsp?groupid=4&lid=${lid.trim()}&folderid=0"
        }
        return downloadAttachment(
            url = resource.url,
            suggestedName = resource.name,
            courseLid = lid,
            referer = referer
        )
    }

    /**
     * 使用已认证的北化在线会话原生下载课程作业或网页附件到应用私有缓存目录。
     */
    suspend fun downloadAttachment(
        url: String,
        suggestedName: String,
        courseLid: String,
        referer: String? = null
    ): Result<TheolDownloadedFile> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                restoreEncryptedSession()
                if (!ensureSessionActiveWithAutoRelogin(bypassCooldown = true)) {
                    return@withContext Result.failure(
                        IllegalStateException("请先登录教务统一身份认证（sidportal）")
                    )
                }
                val file = try {
                    client.downloadAttachment(
                        url = url,
                        suggestedName = suggestedName,
                        courseLid = courseLid,
                        cacheRootDir = appContext.cacheDir,
                        referer = referer
                    )
                } catch (e: Exception) {
                    if (SsoSilentRelogin.isAuthFailure(e) &&
                        ensureSessionActiveWithAutoRelogin(forceSso = true, bypassCooldown = true)
                    ) {
                        client.downloadAttachment(
                            url = url,
                            suggestedName = suggestedName,
                            courseLid = courseLid,
                            cacheRootDir = appContext.cacheDir,
                            referer = referer
                        )
                    } else {
                        throw e
                    }
                }
                persistEncryptedSession()
                Result.success(file)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    fun addLocalTodo(
        title: String,
        courseName: String,
        deadlineMillis: Long?,
        priority: Int = 1
    ) {
        val item = LocalTodoItem(
            id = UUID.randomUUID().toString(),
            title = title.trim(),
            courseName = courseName.trim(),
            deadlineMillis = deadlineMillis,
            priority = priority.coerceIn(0, 2),
            createdAt = System.currentTimeMillis()
        )
        val updated = listOf(item) + _todosState.value
        store.writeLocalTodos(updated)
        _todosState.value = updated
        notifyTodoWidget()
    }

    @Synchronized
    fun upsertImportedTodos(drafts: List<ImportedTaskDraft>): Pair<Int, Int> {
        if (drafts.isEmpty()) return 0 to 0
        val current = _todosState.value.toMutableList()
        val newItems = mutableListOf<LocalTodoItem>()
        val now = System.currentTimeMillis()
        var added = 0
        var updatedCount = 0

        for ((idx, draft) in drafts.withIndex()) {
            val cleanTitle = draft.title.trim()
            if (cleanTitle.isBlank()) continue
            val cleanCourse = draft.cleanCourseName.ifBlank { draft.courseName }.trim()
            val mergedNote = buildList {
                if (draft.location.isNotBlank()) add("地点: ${draft.location.trim()}")
                if (draft.scope.isNotBlank() && draft.scope != "全体") add("适用: ${draft.scope.trim()}")
                if (draft.note.isNotBlank()) add(draft.note.trim())
            }.joinToString(" · ")

            val existingIdx = if (draft.importKey.isNotBlank()) {
                current.indexOfFirst { !it.deleted && it.importKey == draft.importKey }
            } else -1

            if (existingIdx >= 0) {
                val prev = current[existingIdx]
                val next = prev.copy(
                    title = cleanTitle,
                    courseName = cleanCourse,
                    deadlineMillis = draft.deadlineMillis,
                    submitWay = draft.submitWay.trim(),
                    note = mergedNote,
                    linkUrl = draft.linkUrl.trim()
                )
                if (next != prev) {
                    current[existingIdx] = next
                    updatedCount++
                }
            } else {
                newItems += LocalTodoItem(
                    id = UUID.randomUUID().toString(),
                    title = cleanTitle,
                    courseName = cleanCourse,
                    deadlineMillis = draft.deadlineMillis,
                    priority = if (draft.taskType == "测验") 2 else 1,
                    createdAt = now + idx,
                    submitWay = draft.submitWay.trim(),
                    note = mergedNote,
                    linkUrl = draft.linkUrl.trim(),
                    importKey = draft.importKey
                )
                added++
            }
        }
        if (newItems.isNotEmpty()) {
            current.addAll(0, newItems)
        }
        if (added > 0 || updatedCount > 0) {
            store.writeLocalTodos(current)
            _todosState.value = current
            notifyTodoWidget()
        }
        return added to updatedCount
    }

    fun toggleTodoCompleted(id: String) {
        val updated = _todosState.value.map {
            if (it.id == id) it.copy(completed = !it.completed) else it
        }
        store.writeLocalTodos(updated)
        _todosState.value = updated
        notifyTodoWidget()
    }

    fun softDeleteTodo(id: String) {
        val updated = _todosState.value.map {
            if (it.id == id) it.copy(deleted = true) else it
        }
        store.writeLocalTodos(updated)
        _todosState.value = updated
        notifyTodoWidget()
    }

    fun restoreTodo(id: String) {
        val updated = _todosState.value.map {
            if (it.id == id) it.copy(deleted = false) else it
        }
        store.writeLocalTodos(updated)
        _todosState.value = updated
        notifyTodoWidget()
    }

    @Synchronized
    private fun updateFilterPrefs(transform: (TheolFilterPrefs) -> TheolFilterPrefs) {
        val updated = transform(_filterPrefs.value)
        store.writeFilterPrefs(updated)
        _filterPrefs.value = updated
        notifyTodoWidget()
    }

    private fun notifyTodoWidget() {
        runCatching { WidgetProviders.refreshTodo(appContext) }

    }

    fun hideHomework(hwtid: String) {
        if (hwtid.isBlank()) return
        updateFilterPrefs { it.copy(hiddenHomeworkIds = it.hiddenHomeworkIds + hwtid) }
    }

    fun restoreHomework(hwtid: String) {
        updateFilterPrefs { it.copy(hiddenHomeworkIds = it.hiddenHomeworkIds - hwtid) }
    }

    fun restoreAllHiddenHomeworks() {
        updateFilterPrefs { it.copy(hiddenHomeworkIds = emptySet()) }
    }

    fun hideTest(lid: String, testId: String) {
        val key = "$lid:$testId"
        updateFilterPrefs { it.copy(hiddenTestKeys = it.hiddenTestKeys + key) }
    }

    fun restoreAllHiddenTests() {
        updateFilterPrefs { it.copy(hiddenTestKeys = emptySet()) }
    }

    fun blacklistCourse(lid: String, courseName: String) {
        val trimmedName = courseName.trim()
        val trimmedLid = lid.trim()
        val key = trimmedLid.ifBlank { "name:$trimmedName" }
        if (key == "name:") return
        updateFilterPrefs { prefs ->
            val exists = prefs.blacklistedCourses.any {
                it.key == key ||
                    (trimmedLid.isNotBlank() && it.lid == trimmedLid) ||
                    (trimmedName.isNotBlank() && it.courseName == trimmedName)
            }
            if (exists) prefs
            else prefs.copy(
                blacklistedCourses = prefs.blacklistedCourses + BlacklistedCourse(
                    key = key,
                    lid = trimmedLid,
                    courseName = trimmedName
                )
            )
        }
    }

    fun unblacklistCourse(key: String) {
        updateFilterPrefs { prefs ->
            prefs.copy(blacklistedCourses = prefs.blacklistedCourses.filterNot { it.key == key })
        }
    }

    private fun persistEncryptedSession() {
        val sidCookies = client.exportCookieHeader("sidportal.buct.edu.cn")
        val meolCookies = client.exportCookieHeader("course.buct.edu.cn")
        val currentPair = sidCookies to meolCookies
        if (lastRestoredPair != currentPair) {
            SidPortalSessionVault.saveAll(appContext, sidCookies, meolCookies)
            lastRestoredPair = currentPair
        }
    }

    private fun restoreEncryptedSession() {
        val currentPair = SidPortalSessionVault.readCookies(appContext)
        if (lastRestoredPair == currentPair) return
        val (sidCookies, meolCookies) = currentPair
        if (sidCookies.isNotBlank()) {
            client.importCookies("sidportal.buct.edu.cn", sidCookies)
        }
        if (meolCookies.isNotBlank()) {
            client.importCookies("course.buct.edu.cn", meolCookies)
        }
        client.invalidateSessionCache()
        resourceCache.clear()
        unitCache.clear()
        lastRestoredPair = currentPair
    }

    companion object {
        const val WEB_USER_AGENT: String = TheolClient.USER_AGENT

        @Volatile
        private var instance: TheolSyncService? = null

        fun getInstance(context: Context): TheolSyncService {
            return instance ?: synchronized(this) {
                instance ?: TheolSyncService(
                    appContext = context.applicationContext,
                    store = TheolStore(context.applicationContext),
                    client = TheolClient()
                ).also { instance = it }
            }
        }
    }
}

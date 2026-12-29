package com.buct.course.ui.screen

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Assignment
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.manager.UserManager
import com.buct.course.manager.SyncSettings
import com.buct.course.toolbox.homework.TheolCourseRepository
import com.buct.course.toolbox.homework.scheduledLessons
import com.buct.course.toolbox.ToolboxModules
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.homework.HomeworkRepository
import com.buct.course.toolbox.homework.HomeworkSnapshot
import com.buct.course.toolbox.homework.HomeworkStore
import com.buct.course.toolbox.homework.HomeworkTableImporter
import com.buct.course.toolbox.homework.LocalHomeworkTask
import com.buct.course.toolbox.homework.isExpired
import com.buct.course.toolbox.homework.isFinished
import com.buct.course.toolbox.homework.isRelevant
import com.buct.course.toolbox.theol.TheolHomeworkItem
import com.buct.course.toolbox.theol.TheolTestItem
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.LiquidButton
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCompactSegmentedControl
import com.buct.course.ui.system.SystemIconButton
import com.buct.course.ui.system.SystemSecondaryButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private enum class HomeworkTab(val label: String) {
    PENDING("待交"),
    ALL("全部作业"),
    TESTS("测验"),
    COURSES("课程")
}

/**
 * 作业与测验：北化在线原生同步 + 本地补录/表格导入。
 * 不套 WebView；在线作业的提交仍跳到学校原页面，避免伪造提交状态。
 */
@Composable
fun HomeworkScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    HomeworkScreen(onBack) { courses, progress, onCourse ->
        val user = UserManager.getInstance()
        TheolCourseRepository(context, user.studentId.ifBlank { user.username }, user.accountPassword)
            .load(courses, reuseFresh = true, onProgress = progress, onCourse = onCourse)
    }
}

@Composable
internal fun HomeworkScreen(onBack: () -> Unit, loadCourses: TheolCourseLoader) {
    val context = LocalContext.current
    val syncEnabled = SyncSettings.enabled(context)
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val accountKey = manager.currentAccountStorageKey
    val store = remember(accountKey) { HomeworkStore(context, accountKey) }
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val scheduleCourses = remember(accountKey) { scheduledLessons(context, accountKey) }

    val browser = remember(accountKey, scheduleCourses) { TheolBrowserState() }
    val listScroll = rememberScrollState()
    val course = browser.selected
    val detailScroll = androidx.compose.runtime.key(accountKey, course?.scheduleName, browser.lid, browser.tab) {
        rememberScrollState()
    }
    var online by remember(accountKey) { mutableStateOf(store.readSnapshot()) }
    var tasks by remember(accountKey) { mutableStateOf(store.readTasks()) }
    var loading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }
    var addTitle by remember { mutableStateOf("") }
    var addCourse by remember { mutableStateOf("") }
    var addDeadline by remember { mutableStateOf("") }
    var addNote by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    var webPage by remember(accountKey) { mutableStateOf<Triple<String, String, String>?>(null) }
    var mutedCourses by remember(accountKey) { mutableStateOf(store.readMutedCourses()) }
    var muteDraft by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showMute by remember { mutableStateOf(false) }

    fun isMuted(courseName: String): Boolean {
        val name = courseName.trim()
        return name.isNotBlank() && mutedCourses.contains(name)
    }

    BackHandler(enabled = course != null && webPage == null, onBack = browser::close)
    webPage?.let { (title, url, lid) ->
        TheolWebScreen(
            title = title,
            url = url,
            courseLid = lid.takeIf { it.isNotBlank() },
            onBack = { webPage = null }
        )
        return
    }

    val templateSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { output ->
                output.write(("\uFEFF$HOMEWORK_IMPORT_TEMPLATE").toByteArray(Charsets.UTF_8))
            } ?: error("无法写入文件")
            message = "模板已保存。用 Excel/WPS 填好课程、作业、截止时间后再导入。"
        }.onFailure {
            error = "模板保存失败：${it.message ?: "无法写入文件"}"
        }
    }

    fun saveTasks(next: List<LocalHomeworkTask>) {
        tasks = next
        store.saveTasks(next)
    }

    suspend fun sync(includeHistory: Boolean = false, reuseFresh: Boolean = false) {
        if (loading || !SyncSettings.enabled(context)) return
        loading = true
        error = null
        message = null
        val repo = HomeworkRepository(
            context = context,
            store = store,
            username = manager.studentId.ifBlank { manager.username },
            password = manager.accountPassword
        )
        repo.refresh(
            includeHistory = includeHistory,
            reuseFresh = reuseFresh,
            onProgress = { text -> mainHandler.post { progress = text } },
            onSnapshot = { snapshot -> mainHandler.post { online = snapshot } }
        )
            .onSuccess { snapshot ->
                online = snapshot
                val now = System.currentTimeMillis()
                val currentHw = snapshot.homeworks.count { it.isRelevant(now) }
                val currentTests = snapshot.tests.count { it.isRelevant(now) }
                message = "本学期找到 $currentHw 项作业、$currentTests 项测验"
            }
            .onFailure { error = it.message ?: "北化在线同步失败，请稍后重试" }
        loading = false
        progress = ""
    }

    LaunchedEffect(accountKey, syncEnabled) {
        if (syncEnabled && online.needsRefresh()) {
            try {
                sync(reuseFresh = true)
            } finally {
                loading = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val name = queryDisplayName(context, uri) ?: "任务表.xlsx"
            val bytes = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            if (bytes == null) {
                error = "导入失败：无法读取文件"
                return@launch
            }
            val imported = withContext(Dispatchers.Default) {
                runCatching { HomeworkTableImporter.parse(bytes, name) }
            }.getOrElse {
                error = "导入失败：${it.message ?: "表格格式不支持"}"
                return@launch
            }
            val existing = tasks.map { "${it.courseName}|${it.title}|${it.deadlineMillis}" }.toSet()
            val fresh = imported.filter { "${it.courseName}|${it.title}|${it.deadlineMillis}" !in existing }
            if (fresh.isEmpty()) {
                message = "表格里没有新增任务（${imported.size} 行已存在或无法识别）"
            } else {
                saveTasks(tasks + fresh)
                message = "已从 $name 导入 ${fresh.size} 项任务"
            }
        }
    }

    if (tab == HomeworkTab.COURSES.ordinal) {
        LoadTheolCourses(scheduleCourses, browser, online, loading, syncEnabled, loadCourses)
    }

    GlassPageScaffold(
        title = course?.scheduleName ?: "作业与测验",
        subtitle = if (course == null) "北化在线同步 · 本地补录 · 表格导入" else {
            val room = course.classrooms.singleOrNull { browser.lid == null || it.lid == browser.lid }
            when {
                browser.lid != null && room == null -> "原课堂已变更"
                room != null && room.teacher.isNotBlank() -> "主讲教师  ${room.teacher}"
                room != null -> course.labelFor(room.lid).ifBlank { "北化在线" }
                else -> "全部 ${course.classrooms.size} 个课堂"
            }
        },
        onBack = if (course == null) onBack else browser::close,
        actions = {
            if (course != null) return@GlassPageScaffold
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "同步北化在线", onClick = { scope.launch { sync() } }, enabled = syncEnabled)
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(if (course == null) listScroll else detailScroll)
                .padding(
                    start = PagePadding,
                    end = PagePadding,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 96.dp
                ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (course != null) {
                TheolCourseDetail(browser) { title, url, lid -> webPage = Triple(title, url, lid) }
                return@Column
            }
            error?.let { ToolboxErrorCard(it) }
            message?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF34C759),
                    lineHeight = 18.sp
                )
            }
            val incomplete = online.partial || error != null || online.syncedAt <= 0
            if (!loading && online.partial) {
                val warning = if (online.incompleteSources) "部分课程或待办尚未同步，请稍后重试。"
                    else "${online.failedCourseCount} 门课程有内容暂时无法读取，已保留上次记录。"
                Text(warning,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (loading) {
                ToolboxCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(10.dp))
                        Text(progress.ifBlank { "正在同步北化在线…" }, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            val now = System.currentTimeMillis()
            val relevantHomeworks = online.homeworks.filter { it.isRelevant(now) }
            val relevantTests = online.tests.filter { it.isRelevant(now) }
            val pendingHwAll = relevantHomeworks.filter { !it.isFinished() && !it.isExpired(now) }
            val pendingTestsAll = relevantTests.filter { !it.isFinished() && !it.isExpired(now) }
            val pendingHw = pendingHwAll.filterNot { isMuted(it.courseName) }
            val pendingTests = pendingTestsAll.filterNot { isMuted(it.courseName) }
            val localPending = tasks.count { !it.completed && !isMuted(it.courseName) }
            val mutedPendingCount = (pendingHwAll.size - pendingHw.size) +
                (pendingTestsAll.size - pendingTests.size) +
                tasks.count { !it.completed && isMuted(it.courseName) }
            val pending = pendingHw.size + pendingTests.size + localPending
            LaunchedEffect(accountKey, pending, pendingHw.size, pendingTests.size, incomplete, loading) {
                if (loading) return@LaunchedEffect
                ToolboxPreviewStore.put(
                    context = context,
                    accountKey = manager.currentAccountKey,
                    moduleId = ToolboxModules.HOMEWORK,
                    primary = "$pending 项",
                    secondary = if (incomplete) "待交 · 部分课程未同步" else "待交 · 作业 ${pendingHw.size} · 测验 ${pendingTests.size}"
                )
            }
            HomeworkSummaryCard(
                syncEnabled = syncEnabled,
                pending = pending,
                allHomeworks = relevantHomeworks.size + tasks.size,
                tests = relevantTests.size,
                unfinished = pending,
                loading = loading,
                incomplete = incomplete,
                onScanAll = { scope.launch { sync(includeHistory = true) } },
                syncedAt = online.syncedAt
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SystemSecondaryButton(
                    text = "手动添加",
                    onClick = {
                        addError = null
                        showAdd = true
                    },
                    modifier = Modifier.weight(1f),
                    leadingIcon = {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                )
                SystemSecondaryButton(
                    text = "导入表格",
                    onClick = {
                        picker.launch(
                            arrayOf(
                                "text/csv",
                                "text/comma-separated-values",
                                "text/plain",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                "application/vnd.ms-excel"
                            )
                        )
                    },
                    modifier = Modifier.weight(1f),
                    leadingIcon = {
                        Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = {
                    muteDraft = mutedCourses
                    showMute = true
                }) {
                    Text(if (mutedCourses.isEmpty()) "课程提醒" else "课程提醒（${mutedCourses.size}）")
                }
                TextButton(onClick = { templateSaver.launch("beihua_homework_template.csv") }) {
                    Text("下载导入模板（CSV）")
                }
            }

            SystemCompactSegmentedControl(
                options = HomeworkTab.entries.map { it.label },
                selectedIndex = tab,
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth()
            )

            when (HomeworkTab.entries[tab]) {
                HomeworkTab.PENDING -> {
                    val pendingHwSorted = pendingHw.sortedBy { it.deadlineMillis ?: Long.MAX_VALUE }
                    val pendingTestsSorted = pendingTests.sortedBy { it.endTimeMillis ?: Long.MAX_VALUE }
                    val pendingTasks = tasks
                        .filter { !it.completed && !isMuted(it.courseName) }
                        .sortedBy { it.deadlineMillis ?: Long.MAX_VALUE }
                    if (pendingHwSorted.isEmpty() && pendingTasks.isEmpty() && pendingTestsSorted.isEmpty()) {
                        ToolboxEmptyCard(
                            if (mutedPendingCount > 0) "待交任务都已设为不提示。可在“全部作业”里查看。"
                            else if (loading) "正在查询待交任务…"
                            else if (incomplete) "已读取的课程暂无待交任务，部分课程仍需核对。"
                            else "本学期没有待交任务。可以手动添加，或从老师发的表格导入。"
                        )
                    } else {
                        if (pendingHwSorted.isNotEmpty()) {
                            ToolboxSectionTitle("待交作业", "${pendingHwSorted.size} 项")
                            pendingHwSorted.forEach { item ->
                                HomeworkOnlineCard(item, teacher = online.courseTeachers[item.lid].orEmpty()) { title, url -> webPage = Triple(title, url, item.lid) }
                            }
                        }
                        if (pendingTestsSorted.isNotEmpty()) {
                            ToolboxSectionTitle("待完成测验", "${pendingTestsSorted.size} 项")
                            pendingTestsSorted.forEach { item ->
                                HomeworkTestCard(item, teacher = online.courseTeachers[item.lid].orEmpty()) { title, url -> webPage = Triple(title, url, item.lid) }
                            }
                        }
                        if (pendingTasks.isNotEmpty()) {
                            ToolboxSectionTitle("本地任务", "${pendingTasks.size} 项")
                            pendingTasks.forEach { task ->
                                LocalHomeworkCard(
                                    task = task,
                                    onToggle = {
                                        saveTasks(tasks.map { if (it.id == task.id) it.copy(completed = !it.completed) else it })
                                    },
                                    onDelete = { saveTasks(tasks.filterNot { it.id == task.id }) }
                                )
                            }
                        }
                    }
                    if (mutedPendingCount > 0) {
                        Text(
                            text = "已静音 $mutedPendingCount 项待交任务；在“课程提醒”里可以恢复。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                HomeworkTab.ALL -> {
                    val homeworks = relevantHomeworks.sortedBy { it.deadlineMillis ?: Long.MAX_VALUE }
                    val locals = tasks.sortedBy { it.deadlineMillis ?: Long.MAX_VALUE }
                    if (homeworks.isEmpty() && locals.isEmpty()) {
                        ToolboxEmptyCard(if (loading || incomplete) "暂未读到作业，可在总览中补查全部课程。" else "本学期还没有作业。")
                    } else {
                        if (homeworks.isNotEmpty()) {
                            ToolboxSectionTitle("北化在线", "${homeworks.size} 项")
                            homeworks.forEach { item ->
                                HomeworkOnlineCard(
                                    item = item,
                                    teacher = online.courseTeachers[item.lid].orEmpty(),
                                    muted = isMuted(item.courseName)
                                ) { title, url -> webPage = Triple(title, url, item.lid) }
                            }
                        }
                        if (locals.isNotEmpty()) {
                            ToolboxSectionTitle("本地任务", "${locals.size} 项")
                            locals.forEach { task ->
                                LocalHomeworkCard(
                                    task = task,
                                    muted = isMuted(task.courseName),
                                    onToggle = {
                                        saveTasks(tasks.map { if (it.id == task.id) it.copy(completed = !it.completed) else it })
                                    },
                                    onDelete = { saveTasks(tasks.filterNot { it.id == task.id }) }
                                )
                            }
                        }
                    }
                }

                HomeworkTab.TESTS -> {
                    val tests = relevantTests.sortedBy { it.endTimeMillis ?: Long.MAX_VALUE }
                    if (tests.isEmpty()) {
                        ToolboxEmptyCard(if (loading || incomplete) "暂未读到测验，可在总览中补查全部课程。" else "本学期北化在线没有返回测验。")
                    } else {
                        ToolboxSectionTitle("在线测验", "${tests.size} 项")
                        tests.forEach { item ->
                            HomeworkTestCard(
                                item = item,
                                teacher = online.courseTeachers[item.lid].orEmpty(),
                                muted = isMuted(item.courseName)
                            ) { title, url -> webPage = Triple(title, url, item.lid) }
                        }
                    }
                }

                HomeworkTab.COURSES -> {
                    TheolCourseBrowser(scheduleCourses, browser, loading, syncEnabled) { scope.launch { sync() } }
                }
            }

            Text(
                text = "默认同步待办、课表匹配课程和北化在线首页。仍缺作业时可补查全部课程。只显示本学期记录，提交请在学校原页面操作。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("添加本地任务") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = addTitle,
                        onValueChange = { addTitle = it },
                        label = { Text("任务内容") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = false,
                        maxLines = 3
                    )
                    OutlinedTextField(
                        value = addCourse,
                        onValueChange = { addCourse = it },
                        label = { Text("课程（可不填）") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = addDeadline,
                        onValueChange = { addDeadline = it },
                        label = { Text("截止时间（如 2026-12-10 20:00）") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
                    )
                    OutlinedTextField(
                        value = addNote,
                        onValueChange = { addNote = it },
                        label = { Text("备注（可不填）") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = false,
                        maxLines = 2
                    )
                    addError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val title = addTitle.trim()
                    if (title.isBlank()) {
                        addError = "请填写任务内容"
                        return@Button
                    }
                    val deadline = parseHomeworkDeadline(addDeadline)
                    if (addDeadline.isNotBlank() && deadline == null) {
                        addError = "截止时间格式无法识别，请用 2026-12-10 20:00"
                        return@Button
                    }
                    saveTasks(
                        tasks + LocalHomeworkTask(
                            id = UUID.randomUUID().toString(),
                            title = title,
                            courseName = addCourse.trim(),
                            deadlineMillis = deadline,
                            note = addNote.trim(),
                            createdAt = System.currentTimeMillis()
                        )
                    )
                    addTitle = ""
                    addCourse = ""
                    addDeadline = ""
                    addNote = ""
                    addError = null
                    showAdd = false
                    message = "已添加本地任务"
                }) { Text("保存任务") }
            },
            dismissButton = {
                TextButton(onClick = { showAdd = false }) { Text("取消") }
            }
        )
    }

    if (showMute) {
        val nowForMute = System.currentTimeMillis()
        val courseOptions = buildSet {
            online.homeworks.filter { it.isRelevant(nowForMute) }
                .map { it.courseName.trim() }.filter { it.isNotBlank() }.forEach(::add)
            online.tests.filter { it.isRelevant(nowForMute) }
                .map { it.courseName.trim() }.filter { it.isNotBlank() }.forEach(::add)
            tasks.map { it.courseName.trim() }.filter { it.isNotBlank() }.forEach(::add)
        }.sorted()
        AlertDialog(
            onDismissRequest = { showMute = false },
            title = { Text("课程提醒") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "勾选后，该课程的待交作业和测验不再出现在“待交”和未完成统计里；“全部作业”里仍可查看和提交。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp
                    )
                    if (courseOptions.isEmpty()) {
                        Text(
                            text = "当前没有可设置的课程。先同步一次北化在线，或手动添加带课程名的任务。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    courseOptions.forEach { course ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    muteDraft = if (muteDraft.contains(course)) {
                                        muteDraft - course
                                    } else {
                                        muteDraft + course
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = muteDraft.contains(course),
                                onCheckedChange = { checked ->
                                    muteDraft = if (checked) muteDraft + course else muteDraft - course
                                }
                            )
                            Text(
                                text = course,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    mutedCourses = muteDraft
                    store.saveMutedCourses(muteDraft)
                    showMute = false
                    message = if (muteDraft.isEmpty()) "已恢复全部课程提醒" else "已静音 ${muteDraft.size} 门课程"
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showMute = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun HomeworkSummaryCard(
    syncEnabled: Boolean,
    pending: Int,
    allHomeworks: Int,
    tests: Int,
    unfinished: Int,
    syncedAt: Long,
    loading: Boolean,
    incomplete: Boolean,
    onScanAll: () -> Unit
) {
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Assignment, null, tint = Color(0xFFFF9F0A), modifier = Modifier.size(24.dp))
            Spacer(Modifier.size(9.dp))
            Column(Modifier.weight(1f)) {
                Text("作业总览", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        !syncEnabled -> "在线同步已关闭，显示本机记录"
                        loading -> "同步中…"
                        syncedAt <= 0 -> "尚未同步北化在线"
                        incomplete -> "部分同步 ${formatHomeworkTime(syncedAt)}"
                        else -> "上次同步 ${formatHomeworkTime(syncedAt)}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onScanAll, enabled = syncEnabled && !loading) { Text("补查全部课程") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HomeworkMetric("待交", pending, Color(0xFFFF9F0A), Modifier.weight(1f))
            HomeworkMetric("全部作业", allHomeworks, Color(0xFF0A84FF), Modifier.weight(1f))
            HomeworkMetric("测验", tests, Color(0xFFAF52DE), Modifier.weight(1f))
            HomeworkMetric("未完成", unfinished, Color(0xFFFF453A), Modifier.weight(1f))
        }
    }
}

@Composable
private fun HomeworkMetric(label: String, value: Int, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(value.toString(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun onlineCourseLabel(courseName: String, teacher: String): String =
    listOf(courseName, teacher).filter(String::isNotBlank).joinToString(" · ")

@Composable
internal fun HomeworkOnlineCard(
    item: TheolHomeworkItem,
    teacher: String = "",
    muted: Boolean = false,
    onOpen: (String, String) -> Unit
) {
    val label = onlineCourseLabel(item.courseName, teacher)
    val finished = item.isFinished()
    val submitting = !finished && item.canSubmit && !item.isExpired() && item.submitHref.isNotBlank()
    val link = if (submitting) item.submitHref else item.detailHref.ifBlank { item.resultHref }
    ToolboxCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (label.isNotBlank()) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = Color(0xFF0A84FF))
                }
                Text(
                    item.title.ifBlank { "未命名作业" },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.size(8.dp))
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ToolboxBadge(
                    when {
                        finished -> "已完成"
                        submitting -> "可提交"
                        item.isExpired() -> "已截止"
                        else -> "待交"
                    },
                    when {
                        finished -> Color(0xFF34C759)
                        submitting -> Color(0xFFFF9F0A)
                        else -> Color(0xFF8E8E93)
                    }
                )
                if (muted) ToolboxBadge("已静音", Color(0xFF8E8E93))
            }
        }
        if (item.deadline.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Schedule, null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(5.dp))
                Text("截止 ${item.deadline}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (item.status.isNotBlank() || item.score.isNotBlank()) {
            Text(
                listOf(item.status.takeIf { it.isNotBlank() }, item.score.takeIf { it.isNotBlank() }?.let { "得分 $it" })
                    .filterNotNull().joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (link.isNotBlank()) {
            LiquidButton(onClick = { onOpen(label.ifBlank { "北化在线" }, link) }, minHeight = 40.dp) {
                Text(if (submitting) "去提交" else "查看作业", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
internal fun HomeworkTestCard(
    item: TheolTestItem,
    teacher: String = "",
    muted: Boolean = false,
    onOpen: (String, String) -> Unit
) {
    val label = onlineCourseLabel(item.courseName, teacher)
    val finished = item.isFinished()
    val link = if (finished) item.resultHref.ifBlank { item.testUrl } else item.testUrl
    ToolboxCard {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (label.isNotBlank()) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = Color(0xFFAF52DE))
                }
                Text(item.title.ifBlank { "未命名测验" }, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.size(8.dp))
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ToolboxBadge(if (finished) "已完成" else "待完成", if (finished) Color(0xFF34C759) else Color(0xFFFF9F0A))
                if (muted) ToolboxBadge("已静音", Color(0xFF8E8E93))
            }
        }
        if (item.startTime.isNotBlank() || item.endTime.isNotBlank()) {
            Text(
                "开放 ${item.startTime.ifBlank { "—" }} ~ ${item.endTime.ifBlank { "—" }}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (item.duration.isNotBlank() || item.allowedAttempts.isNotBlank()) {
            Text(
                listOf(item.duration.takeIf { it.isNotBlank() }?.let { "时长 $it" },
                    item.allowedAttempts.takeIf { it.isNotBlank() }?.let { "次数 $it" }).filterNotNull().joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (link.isNotBlank()) {
            LiquidButton(onClick = { onOpen(label.ifBlank { "北化在线测验" }, link) }, minHeight = 40.dp) {
                Text(if (finished) "查看结果" else "进入测验", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun LocalHomeworkCard(
    task: LocalHomeworkTask,
    muted: Boolean = false,
    onToggle: () -> Unit,
    onDelete: () -> Unit
) {
    ToolboxCard {
        Row(verticalAlignment = Alignment.Top) {
            Checkbox(checked = task.completed, onCheckedChange = { onToggle() })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (task.courseName.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(task.courseName, style = MaterialTheme.typography.labelMedium, color = Color(0xFF34C759))
                        if (muted) {
                            Spacer(Modifier.size(6.dp))
                            ToolboxBadge("已静音", Color(0xFF8E8E93))
                        }
                    }
                }
                Text(
                    task.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (task.completed) androidx.compose.ui.text.style.TextDecoration.LineThrough else null
                )
                if (task.deadlineMillis != null) {
                    Text(
                        "截止 ${formatHomeworkTime(task.deadlineMillis)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (task.note.isNotBlank()) {
                    Text(task.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TextButton(onClick = onDelete) { Text("删除") }
        }
    }
}

private const val HOMEWORK_IMPORT_TEMPLATE =
    "课程（必填）,作业/任务（必填）,截止时间（例 2026-12-10 23:59）,备注（选填）\r\n" +
        ",,,\r\n" +
        ",,,\r\n"

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
}

private fun formatHomeworkTime(millis: Long): String =
    SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(millis))

private fun parseHomeworkDeadline(raw: String): Long? {
    if (raw.isBlank()) return null
    val text = raw.trim()
    val formats = listOf(
        "yyyy-MM-dd HH:mm", "yyyy-MM-dd HH:mm:ss", "yyyy/MM/dd HH:mm",
        "yyyy/MM/dd", "yyyy-MM-dd", "M月d日 HH:mm", "M月d日"
    )
    formats.forEach { pattern ->
        val parsed = runCatching {
            SimpleDateFormat(pattern, Locale.CHINA).apply { isLenient = true }.parse(text)
        }.getOrNull()
        if (parsed != null) return parsed.time
    }
    return null
}

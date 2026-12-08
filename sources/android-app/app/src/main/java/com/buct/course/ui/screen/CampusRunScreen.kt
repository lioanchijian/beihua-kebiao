package com.buct.course.ui.screen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.buct.course.manager.UserManager
import com.buct.course.service.CampusRunService
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.run.CampusRunAccount
import com.buct.course.toolbox.run.CampusRunClient
import com.buct.course.toolbox.run.CampusRunDraft
import com.buct.course.toolbox.run.CampusRunPoint
import com.buct.course.toolbox.run.CampusRunRecord
import com.buct.course.toolbox.run.CampusRunRule
import com.buct.course.toolbox.run.CampusRunSnapshot
import com.buct.course.toolbox.run.CampusRunState
import com.buct.course.toolbox.run.CampusRunStore
import com.buct.course.toolbox.run.CampusRunTracker
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 校园跑独立模块：原生 GPS 记录 + 学校阳光跑上传 + 同学多账号。
 *
 * 不再打开任何 H5/WebView；跑步轨迹、里程、配速、上传都在原生层完成。
 */
@Composable
fun CampusRunScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { CampusRunStore(context) }
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val runState by CampusRunTracker.state.collectAsState()
    val appStudentNo = remember {
        val manager = UserManager.getInstance().apply { init(context) }
        manager.studentId.ifBlank { manager.username }
    }

    var accounts by remember { mutableStateOf(store.accounts()) }
    var selectedStudentNo by remember { mutableStateOf(store.selectedStudentNo()) }
    val account = accounts.firstOrNull { it.studentNo == selectedStudentNo }
        ?: accounts.firstOrNull { it.studentNo == appStudentNo }
        ?: accounts.firstOrNull()

    var rule by remember { mutableStateOf<CampusRunRule?>(null) }
    var snapshot by remember { mutableStateOf<CampusRunSnapshot?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var showAccountDialog by remember { mutableStateOf(false) }
    var showLoginDialog by remember { mutableStateOf(false) }
    var showTargetDialog by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<CampusRunAccount?>(null) }
    var loggingIn by remember { mutableStateOf(false) }
    var loginError by remember { mutableStateOf<String?>(null) }
    var autoLoginAttempted by rememberSaveable { mutableStateOf(false) }
    var pendingDraft by remember { mutableStateOf<CampusRunDraft?>(null) }
    var uploading by remember { mutableStateOf(false) }
    var uploadError by remember { mutableStateOf<String?>(null) }

    suspend fun load(target: CampusRunAccount?) {
        if (target == null) {
            rule = null
            snapshot = null
            loading = false
            return
        }
        loading = true
        error = null
        rule = null
        snapshot = null
        var ruleResult: Result<CampusRunRule>? = null
        var snapshotResult: Result<CampusRunSnapshot>? = null
        withContext(Dispatchers.IO) {
            val client = CampusRunClient()
            ruleResult = runCatching { client.fetchRunParam(target) }
            snapshotResult = runCatching { client.fetchRecords(target) }
        }
        ruleResult?.onSuccess { rule = it }
        snapshotResult?.onSuccess { snapshot = it }
        val messages = buildList {
            ruleResult?.exceptionOrNull()?.let { add("规则：${it.message ?: "加载失败"}") }
            snapshotResult?.exceptionOrNull()?.let { add("记录：${it.message ?: "加载失败"}") }
        }
        error = messages.joinToString("\n").ifBlank { null }
        loading = false
    }

    LaunchedEffect(account?.studentNo) {
        load(account)
    }

    LaunchedEffect(snapshot, account?.studentNo) {
        val data = snapshot ?: return@LaunchedEffect
        val studentNo = account?.studentNo ?: appStudentNo
        val target = store.targetFor(studentNo, data.termLabel)
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = "campusrun",
            primary = "${data.currentCount} 次",
            secondary = "本学期 · 目标 $target 次"
        )
    }

    fun doLogin(studentNo: String, password: String) {
        if (loggingIn) return
        loggingIn = true
        loginError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                CampusRunClient().login(studentNo, password)
            }
            if (result.success && result.account != null) {
                store.saveAccount(result.account!!)
                accounts = store.accounts()
                selectedStudentNo = result.account.studentNo
                showLoginDialog = false
                loginError = null
            } else {
                loginError = result.message
            }
            loggingIn = false
        }
    }

    // 第一次进入校园跑时，直接用当前登录账号的学号 + 默认密码 123456 登录；
    // 失败才显示密码框让用户改密码，不需要重新输学号。
    LaunchedEffect(appStudentNo, accounts.size, autoLoginAttempted) {
        if (!autoLoginAttempted &&
            appStudentNo.isNotBlank() &&
            accounts.none { it.studentNo == appStudentNo }
        ) {
            autoLoginAttempted = true
            doLogin(appStudentNo, "123456")
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            val acc = account
            val currentRule = rule
            if (acc != null && currentRule != null) {
                CampusRunTracker.reset()
                CampusRunService.start(context, acc, currentRule)
                scope.launch(Dispatchers.IO) {
                    runCatching { CampusRunClient().notifyRunStart(acc) }
                }
            }
        } else {
            error = "需要定位权限才能记录校园跑。请到系统设置中开启定位。"
        }
    }

    fun startRun() {
        val acc = account
        val currentRule = rule
        if (acc == null) {
            error = "请先登录校园跑账号"
            return
        }
        if (currentRule == null) {
            error = "跑步规则尚未加载"
            return
        }
        if (!isRuleWindowOpen(currentRule)) {
            error = "当前不在学校规定的跑步时间内"
            return
        }
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val hasLocation = permissions.take(2).any {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        if (!hasLocation) {
            locationPermissionLauncher.launch(permissions.toTypedArray())
            return
        }
        CampusRunTracker.reset()
        CampusRunService.start(context, acc, currentRule)
        scope.launch(Dispatchers.IO) {
            runCatching { CampusRunClient().notifyRunStart(acc) }
        }
    }

    fun finishRun() {
        CampusRunService.stop(context)
        CampusRunTracker.stop()
        val draft = CampusRunTracker.draft()
        if (draft != null) {
            uploadError = null
            pendingDraft = draft
        }
    }

    fun upload(draft: CampusRunDraft) {
        if (uploading) return
        uploading = true
        uploadError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                CampusRunClient().uploadRun(draft.account, draft)
            }
            uploading = false
            if (result.success) {
                Toast.makeText(context, result.message.ifBlank { "上传成功" }, Toast.LENGTH_SHORT).show()
                pendingDraft = null
                CampusRunTracker.reset()
                load(account)
            } else {
                uploadError = result.message
            }
        }
    }

    val handleBack: () -> Unit = {
        if (runState.running) {
            Toast.makeText(context, "跑步在后台继续，可在通知栏查看", Toast.LENGTH_SHORT).show()
        }
        onBack()
    }

    GlassPageScaffold(
        title = if (runState.running) "校园跑中" else "校园跑",
        subtitle = if (runState.running) "原生 GPS 记录中" else "阳光跑 · 原生 GPS · 同学多账号",
        onBack = handleBack,
        actions = {
            if (runState.running) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(
                        Modifier
                            .size(8.dp)
                            .background(Color(0xFFFF453A), CircleShape)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text("记录中", style = MaterialTheme.typography.labelMedium, color = Color(0xFFFF453A))
                }
            } else if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "刷新校园跑数据", onClick = {
                    scope.launch { load(account) }
                })
            }
        }
    ) { padding ->
        if (runState.running) {
            LiveRunContent(
                state = runState,
                onFinish = { finishRun() },
                modifier = Modifier.padding(
                    start = PagePadding,
                    end = PagePadding,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 24.dp
                )
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = PagePadding,
                        end = PagePadding,
                        top = padding.calculateTopPadding() + 8.dp,
                        bottom = padding.calculateBottomPadding() + 24.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (error != null) {
                    ToolboxErrorCard(error!!)
                }
                if (account == null) {
                    ToolboxCard {
                        Text(
                            "登录校园跑",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (appStudentNo.isNotBlank()) {
                                "正在用当前登录学号自动登录，密码默认 123456；密码不对时只需改密码。添加同学请用账号卡里的“添加同学”。"
                            } else {
                                "请输入学号和红蜻蜓密码（默认 123456）。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LoginForm(
                            initialStudentNo = appStudentNo,
                            submitting = loggingIn,
                            error = loginError,
                            studentNoReadOnly = appStudentNo.isNotBlank(),
                            onLogin = { no, pwd -> doLogin(no, pwd) }
                        )
                    }
                } else {
                    AccountCard(
                        account = account,
                        accounts = accounts,
                        onSwitch = { showAccountDialog = true },
                        onAdd = {
                            loginError = null
                            showLoginDialog = true
                        }
                    )
                    RuleCard(rule = rule)
                    StatsCard(
                        account = account,
                        snapshot = snapshot,
                        target = snapshot?.let { store.targetFor(account.studentNo, it.termLabel) } ?: 50,
                        onEditTarget = { showTargetDialog = true }
                    )
                    StartCard(
                        account = account,
                        rule = rule,
                        snapshot = snapshot,
                        onStart = { startRun() }
                    )
                    RecordsCard(snapshot = snapshot)
                    Text(
                        "跑步时请保持定位权限开启；锁屏后前台服务会继续记录。结束后的数据由你确认是否上传到学校平台。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showAccountDialog) {
        AccountDialog(
            accounts = accounts,
            selectedStudentNo = account?.studentNo,
            onSelect = {
                selectedStudentNo = it
                store.select(it)
                showAccountDialog = false
            },
            onAdd = {
                showAccountDialog = false
                loginError = null
                showLoginDialog = true
            },
            onRemove = { removeTarget = it },
            onDismiss = { showAccountDialog = false }
        )
    }

    if (showLoginDialog) {
        AlertDialog(
            onDismissRequest = { if (!loggingIn) showLoginDialog = false },
            title = { Text("添加同学") },
            text = {
                LoginForm(
                    initialStudentNo = "",
                    submitting = loggingIn,
                    error = loginError,
                    onLogin = { no, pwd -> doLogin(no, pwd) }
                )
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showLoginDialog = false }, enabled = !loggingIn) {
                    Text("取消")
                }
            }
        )
    }

    if (showTargetDialog && snapshot != null && account != null) {
        TargetDialog(
            current = store.targetFor(account.studentNo, snapshot!!.termLabel),
            onDismiss = { showTargetDialog = false },
            onSave = {
                store.setTarget(account.studentNo, snapshot!!.termLabel, it)
                showTargetDialog = false
            }
        )
    }

    removeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("移除账号") },
            text = { Text("从本机移除 ${target.displayName}（${target.studentNo}）？不会影响学校平台数据。") },
            confirmButton = {
                TextButton(onClick = {
                    store.removeAccount(target.studentNo)
                    accounts = store.accounts()
                    if (selectedStudentNo == target.studentNo) {
                        selectedStudentNo = accounts.firstOrNull()?.studentNo
                    }
                    removeTarget = null
                }) { Text("移除") }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("取消") }
            }
        )
    }

    pendingDraft?.let { draft ->
        UploadDialog(
            draft = draft,
            minDistance = rule?.minDistanceMeters(draft.account.gender) ?: 2000.0,
            uploading = uploading,
            error = uploadError,
            onUpload = { upload(draft) },
            onDiscard = {
                pendingDraft = null
                uploadError = null
                CampusRunTracker.reset()
            }
        )
    }
}

@Composable
private fun LoginForm(
    initialStudentNo: String,
    submitting: Boolean,
    error: String?,
    studentNoReadOnly: Boolean = false,
    onLogin: (String, String) -> Unit
) {
    var studentNo by remember { mutableStateOf(initialStudentNo) }
    var password by remember { mutableStateOf("123456") }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (studentNoReadOnly && initialStudentNo.isNotBlank()) {
            ToolboxInfoRow("当前学号", initialStudentNo)
        } else {
            OutlinedTextField(
                value = studentNo,
                onValueChange = { studentNo = it.filter { ch -> ch.isDigit() }.take(20) },
                label = { Text("学号") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )
        }
        OutlinedTextField(
            value = password,
            onValueChange = { password = it.take(64) },
            label = { Text("密码") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp)
        )
        if (error != null) {
            Text(
                error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Button(
            onClick = { onLogin(studentNo.trim(), password.ifBlank { "123456" }) },
            enabled = !submitting && studentNo.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (submitting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.size(8.dp))
                Text("登录中…")
            } else {
                Text("登录并保存")
            }
        }
    }
}

@Composable
private fun AccountCard(
    account: CampusRunAccount,
    accounts: List<CampusRunAccount>,
    onSwitch: () -> Unit,
    onAdd: () -> Unit
) {
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    account.displayName.take(1),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    account.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "学号 ${account.studentNo}" + if (account.college.isNotBlank()) " · ${account.college}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!account.loginTokenValid) {
                ToolboxBadge("需重登", MaterialTheme.colorScheme.error)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TextButton(onClick = onSwitch, modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.SwapHoriz, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("切换账号")
            }
            TextButton(onClick = onAdd, modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.PersonAdd, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("添加同学")
            }
        }
        Text(
            "本机已保存 ${accounts.size} 个账号，每位同学用自己的学号和密码登录。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RuleCard(rule: CampusRunRule?) {
    ToolboxCard {
        ToolboxSectionTitle("阳光跑规则")
        if (rule == null) {
            Text(
                "正在读取学校跑步规则…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@ToolboxCard
        }
        ToolboxInfoRow("项目", rule.eventName.ifBlank { "阳光跑" })
        ToolboxInfoRow("日期", rule.dateRangeText)
        ToolboxInfoRow("时间", rule.timeRangeText)
        ToolboxInfoRow(
            "最低距离",
            "男生 ${formatDistance(rule.maleMinDistanceMeters)} · 女生 ${formatDistance(rule.femaleMinDistanceMeters)}"
        )
        ToolboxInfoRow(
            "配速范围",
            "男生 ${formatSpeedRange(rule.maleSpeedMin, rule.maleSpeedMax)}",
            secondaryValue = "女生 ${formatSpeedRange(rule.femaleSpeedMin, rule.femaleSpeedMax)}"
        )
        ToolboxInfoRow("每日上限", "${rule.maxTimesPerDay} 次")
        val open = isRuleWindowOpen(rule)
        Text(
            if (open) "当前在可跑时间内" else "当前不在可跑时间内",
            style = MaterialTheme.typography.labelMedium,
            color = if (open) Color(0xFF34C759) else MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun StatsCard(
    account: CampusRunAccount,
    snapshot: CampusRunSnapshot?,
    target: Int,
    onEditTarget: () -> Unit
) {
    val count = snapshot?.currentCount ?: 0
    val progress = if (target > 0) (count.toFloat() / target).coerceIn(0f, 1f) else 0f
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ToolboxSectionTitle("本学期进度", snapshot?.termLabel ?: "未加载")
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onEditTarget) { Text("改目标") }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                count.toString(),
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                " / $target 次",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp)
            )
            Spacer(Modifier.weight(1f))
            Text(
                if (count >= target) "已达标" else "还差 ${target - count} 次",
                style = MaterialTheme.typography.labelMedium,
                color = if (count >= target) Color(0xFF34C759) else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
        )
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(
                "有效记录 ${snapshot?.validCount ?: 0} 条",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "累计 ${formatDistance(snapshot?.totalDistanceMeters ?: 0.0)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StartCard(
    account: CampusRunAccount,
    rule: CampusRunRule?,
    snapshot: CampusRunSnapshot?,
    onStart: () -> Unit
) {
    val windowOpen = rule?.let { isRuleWindowOpen(it) } ?: false
    val todayCount = snapshot?.let { todayValidCount(it) } ?: 0
    val dailyLimit = rule?.maxTimesPerDay ?: 2
    val canStart = rule != null && windowOpen && todayCount < dailyLimit
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.DirectionsRun,
                contentDescription = null,
                tint = Color(0xFFFF6B35),
                modifier = Modifier.size(30.dp)
            )
            Spacer(Modifier.size(10.dp))
            Column(Modifier.weight(1f)) {
                Text("原生 GPS 校园跑", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "跑步过程中请保持手机有电，锁屏后仍会记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (rule != null) {
            val min = rule.minDistanceMeters(account.gender)
            Text(
                "本次至少 ${formatDistance(min)} 才会计入成绩；当前账号：${account.displayName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Button(
            onClick = onStart,
            enabled = canStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF6B35))
        ) {
            Icon(Icons.Outlined.DirectionsRun, null)
            Spacer(Modifier.size(8.dp))
            Text("开始校园跑", fontWeight = FontWeight.SemiBold)
        }
        if (!windowOpen) {
            Text(
                "当前不在学校规定的跑步时间，开始按钮已锁定。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        } else if (todayCount >= dailyLimit) {
            Text(
                "今天已完成 $todayCount 次，达到每日上限 $dailyLimit 次。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun RecordsCard(snapshot: CampusRunSnapshot?) {
    ToolboxCard {
        ToolboxSectionTitle("最近跑步记录", snapshot?.latestRecord?.dateText.orEmpty())
        val records = snapshot?.records?.take(6).orEmpty()
        if (records.isEmpty()) {
            Text(
                "还没有跑步记录。完成一次并上传后会显示在这里。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            records.forEachIndexed { index, record ->
                if (index > 0) {
                    Spacer(Modifier.height(2.dp))
                }
                RecordRow(record)
            }
        }
    }
}

@Composable
private fun RecordRow(record: CampusRunRecord) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (record.isSuccess) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = if (record.isSuccess) Color(0xFF34C759) else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                record.dateText.ifBlank { "未知时间" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                recordStatusText(record) + " · " + formatDistance(record.distanceMeters),
                style = MaterialTheme.typography.bodySmall,
                color = if (record.isSuccess) Color(0xFF34C759) else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            record.durationText.ifBlank { formatDuration(record.durationSeconds) },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LiveRunContent(
    state: CampusRunState,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    var fullScreenMap by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ToolboxCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.DirectionsRun,
                    null,
                    tint = Color(0xFFFF6B35),
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.size(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        state.account?.displayName ?: "校园跑",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "学号 ${state.account?.studentNo.orEmpty()} · ${state.rule?.eventName ?: "阳光跑"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    "● 记录中",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFFF453A)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    String.format(Locale.US, "%.2f", state.distanceKm),
                    style = MaterialTheme.typography.displayMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    " km",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "配速 ${formatPace(state.paceSecondsPerKm)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                MetricChip(Icons.Outlined.Timer, "用时", formatDuration(state.elapsedMs / 1000))
                MetricChip(Icons.Outlined.Speed, "速度", String.format(Locale.US, "%.2f m/s", state.currentSpeedMps))
                MetricChip(Icons.Outlined.Face, "刷脸", state.faceCount.toString())
            }
        }

        FaceGateCard(state)

        if (!fullScreenMap) {
            CampusRunMapCard(
                points = state.points,
                title = "实时轨迹",
                height = 300.dp,
                onExpand = { fullScreenMap = true }
            )
        } else {
            CampusRunFullScreenMap(
                points = state.points,
                distanceText = String.format(Locale.US, "%.2f", state.distanceKm),
                paceText = formatPace(state.paceSecondsPerKm),
                durationText = formatDuration(state.elapsedMs / 1000),
                speedText = String.format(Locale.US, "%.2f m/s", state.currentSpeedMps),
                faceCount = state.faceCount,
                onDismiss = { fullScreenMap = false }
            )
        }

        ToolboxCard {
            val min = state.rule?.minDistanceMeters(state.account?.gender.orEmpty()) ?: 2000.0
            val progress = (state.distanceMeters / min).coerceIn(0.0, 1.0).toFloat()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "最低距离 ${formatDistance(min)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.weight(1f))
                Text(
                    if (state.distanceMeters >= min) "已达标" else "还差 ${formatDistance(min - state.distanceMeters)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (state.distanceMeters >= min) Color(0xFF34C759) else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.GpsFixed,
                    null,
                    tint = when {
                        state.mockWarning -> MaterialTheme.colorScheme.error
                        state.gpsWaiting -> Color(0xFFFF9F0A)
                        state.lastAccuracyM > 30f -> Color(0xFFFF9F0A)
                        else -> Color(0xFF34C759)
                    },
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    when {
                        state.mockWarning -> "检测到模拟定位，本次不会记录"
                        state.gpsWaiting -> "正在等待 GPS 信号，请到开阔处"
                        state.lastAccuracyM > 0 -> "GPS 精度 ${state.lastAccuracyM.toInt()} 米"
                        else -> "GPS 已锁定"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        state.error?.let { ToolboxErrorCard(it) }

        Button(
            onClick = onFinish,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
        ) {
            Icon(Icons.Outlined.Flag, null)
            Spacer(Modifier.size(8.dp))
            Text("结束跑步", fontWeight = FontWeight.SemiBold)
        }
        Text(
            "结束后由你确认是否上传；低于最低距离仍上传会被学校平台记为不达标。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun FaceGateCard(state: CampusRunState) {
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Face,
                null,
                tint = Color(0xFFFF6B35),
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.size(8.dp))
            Text(
                "刷脸闸机",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                "${state.faceCount} 次",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (state.faceCount >= 2) Color(0xFF34C759) else Color(0xFFFF9F0A)
            )
        }
        Text(
            "记录来自学校刷脸闸机，经过闸机后约几秒自动出现。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (state.gatePasses.isEmpty()) {
            Text(
                if (state.faceError.isNullOrBlank()) {
                    "还没有刷脸通过记录。"
                } else {
                    "暂时同步不到闸机记录：${state.faceError}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            state.gatePasses.takeLast(8).reversed().forEach { pass ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "闸机 ${pass.machineSn}",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.size(12.dp))
                    Text(
                        pass.timeText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            if (state.gatePasses.size > 8) {
                Text(
                    "仅显示最近 8 条，共 ${state.gatePasses.size} 条。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (state.faceCount < 2) {
            Text(
                "学校要求至少 2 次刷脸，当前 ${state.faceCount} 次。",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFFF9F0A)
            )
        }
    }
}

@Composable
private fun MetricChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.size(4.dp))
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun TrackCanvas(points: List<CampusRunPoint>, modifier: Modifier = Modifier) {
    val trackColor = MaterialTheme.colorScheme.primary
    val startColor = Color(0xFF34C759)
    val endColor = Color(0xFFFF453A)
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val surface = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(surface)
    ) {
        if (points.size < 2) {
            Text(
                "等待 GPS 轨迹…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        Canvas(Modifier.fillMaxSize().padding(18.dp)) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas
            for (i in 1..3) {
                val x = w * i / 4f
                drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                val y = h * i / 4f
                drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
            }
            if (points.size < 2) return@Canvas
            val latitudes = points.map { it.latGcj }
            val longitudes = points.map { it.lngGcj }
            val minLat = latitudes.minOrNull() ?: return@Canvas
            val maxLat = latitudes.maxOrNull() ?: return@Canvas
            val minLng = longitudes.minOrNull() ?: return@Canvas
            val maxLng = longitudes.maxOrNull() ?: return@Canvas
            val latSpan = (maxLat - minLat).coerceAtLeast(1e-6)
            val lngSpan = (maxLng - minLng).coerceAtLeast(1e-6)
            val scale = minOf(w / lngSpan, h / latSpan) * 0.86
            val offsetX = (w - lngSpan * scale) / 2.0
            val offsetY = (h - latSpan * scale) / 2.0
            fun px(lng: Double): Float = (offsetX + (lng - minLng) * scale).toFloat()
            fun py(lat: Double): Float = (offsetY + (maxLat - lat) * scale).toFloat()
            val path = Path()
            points.forEachIndexed { index, point ->
                val x = px(point.lngGcj)
                val y = py(point.latGcj)
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, trackColor, style = Stroke(width = 5f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            points.firstOrNull()?.let {
                drawCircle(startColor, radius = 7f, center = Offset(px(it.lngGcj), py(it.latGcj)))
            }
            points.lastOrNull()?.let {
                drawCircle(Color.White, radius = 10f, center = Offset(px(it.lngGcj), py(it.latGcj)))
                drawCircle(endColor, radius = 7f, center = Offset(px(it.lngGcj), py(it.latGcj)))
            }
        }
    }
}

@Composable
private fun UploadDialog(
    draft: CampusRunDraft,
    minDistance: Double,
    uploading: Boolean,
    error: String?,
    onUpload: () -> Unit,
    onDiscard: () -> Unit
) {
    val reached = draft.distanceMeters >= minDistance
    AlertDialog(
        onDismissRequest = { if (!uploading) onDiscard() },
        title = { Text(if (reached) "本次跑步已完成" else "本次距离不足") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolboxInfoRow("本次距离", formatDistance(draft.distanceMeters))
                ToolboxInfoRow("用时", formatDuration(draft.durationSeconds))
                ToolboxInfoRow("平均配速", formatPace(draft.paceSecondsPerKm))
                ToolboxInfoRow("有效轨迹点", draft.points.count { it.isCountable }.toString())
                ToolboxInfoRow("刷脸闸机", "${draft.faceCount} 次")
                if (draft.faceCount < 2) {
                    Text(
                        "刷脸次数过少：仅 ${draft.faceCount} 次，学校要求至少 2 次，可能被判不达标。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (!reached) {
                    Text(
                        "学校要求至少 ${formatDistance(minDistance)} 才计入成绩。仍然上传会被记录为不达标，建议这次不上传。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (error != null) {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (uploading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                        Text("正在上传到学校平台…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onUpload,
                enabled = !uploading,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (reached) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            ) {
                Icon(Icons.Outlined.CloudUpload, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text(if (reached) "上传到学校" else "仍然上传")
            }
        },
        dismissButton = {
            TextButton(onClick = onDiscard, enabled = !uploading) {
                Text(if (reached) "暂不上传" else "仅保存本次")
            }
        }
    )
}

@Composable
private fun TargetDialog(
    current: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit
) {
    var value by remember { mutableStateOf(current.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本学期目标次数") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "学校目标次数以体育平台为准；这里只用于本机进度显示。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.filter { ch -> ch.isDigit() }.take(3) },
                    label = { Text("目标次数") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    value.toIntOrNull()?.let { if (it in 1..300) onSave(it) }
                }
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun AccountDialog(
    accounts: List<CampusRunAccount>,
    selectedStudentNo: String?,
    onSelect: (String) -> Unit,
    onAdd: () -> Unit,
    onRemove: (CampusRunAccount) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("切换校园跑账号") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (accounts.isEmpty()) {
                    Text("还没有保存的账号", style = MaterialTheme.typography.bodySmall)
                }
                accounts.forEach { account ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(account.studentNo) }
                            .padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                account.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "学号 ${account.studentNo}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (account.studentNo == selectedStudentNo) {
                            Icon(
                                Icons.Outlined.Check,
                                "当前账号",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(onClick = { onRemove(account) }) {
                            Icon(
                                Icons.Outlined.DeleteOutline,
                                "移除账号",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
                TextButton(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.PersonAdd, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("添加同学账号")
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

private fun formatDistance(meters: Double): String = when {
    meters >= 1000 -> String.format(Locale.US, "%.2f km", meters / 1000.0)
    else -> String.format(Locale.US, "%.0f m", meters)
}

private fun formatSpeedRange(min: Double, max: Double): String =
    String.format(Locale.US, "%.2f-%.2f m/s", min, max)

private fun formatDuration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
    else String.format(Locale.US, "%02d:%02d", m, sec)
}

private fun formatPace(secondsPerKm: Long): String {
    if (secondsPerKm <= 0) return "--'--\""
    return String.format(Locale.US, "%d'%02d\"", secondsPerKm / 60, secondsPerKm % 60)
}

private fun recordStatusText(record: CampusRunRecord): String = when {
    record.isSuccess -> "已计入"
    record.serverResponse.contains("距离") -> "距离不达标"
    record.serverResponse.contains("timeout", true) -> "超时"
    record.serverResponse.isBlank() -> "未通过"
    else -> record.serverResponse
}

private fun todayValidCount(snapshot: CampusRunSnapshot): Int {
    val cal = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val start = cal.timeInMillis / 1000
    return snapshot.records.count { it.beginAtSeconds >= start && it.isSuccess }
}

private fun isRuleWindowOpen(rule: CampusRunRule): Boolean {
    return try {
        if (rule.startDate.isBlank() || rule.endDate.isBlank()) return true
        val dateTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val start = dateTime.parse("${rule.startDate} ${rule.startTime.ifBlank { "00:00:00" }}")
            ?: return true
        val end = dateTime.parse("${rule.endDate} ${rule.endTime.ifBlank { "23:59:59" }}")
            ?: return true
        val now = Date()
        if (now.before(start) || now.after(end)) return false
        val allowed = rule.weekRange.split(";").mapNotNull { it.trim().toIntOrNull() }
        if (allowed.isNotEmpty()) {
            val calendar = Calendar.getInstance()
            val ruleDay = (calendar.get(Calendar.DAY_OF_WEEK) + 6) % 7
            if (ruleDay !in allowed) return false
        }
        true
    } catch (_: Exception) {
        true
    }
}

package com.buct.course.ui.screen

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.School
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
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
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.tygl.HongQingTingClient
import com.buct.course.toolbox.tygl.TyglClient
import com.buct.course.toolbox.tygl.TyglExerciseColumn
import com.buct.course.toolbox.tygl.TyglExerciseTerm
import com.buct.course.toolbox.tygl.TyglSnapshot
import com.buct.course.toolbox.toolboxNumber
import com.buct.course.toolbox.withToolboxSso
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCompactSegmentedControl
import com.buct.course.ui.system.SystemIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 体测与体育原生只读页：体测成绩、阳光跑计划、体育课成绩、理论考试信息。
 */
@Composable
fun TyglScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val runTargetPrefs = remember { context.getSharedPreferences("tygl_run_targets", Context.MODE_PRIVATE) }
    val studentId = manager.studentId.ifBlank { manager.username }
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<TyglSnapshot?>(null) }
    var hongQingTing by remember { mutableStateOf<HongQingTingClient.Summary?>(null) }
    var hongQingTingError by remember { mutableStateOf<String?>(null) }
    var targetDialogTerm by remember { mutableStateOf<TyglExerciseTerm?>(null) }
    var targetInput by remember { mutableStateOf("50") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }

    suspend fun load() {
        loading = true
        error = null
        hongQingTingError = null
        runCatching {
            val client = TyglClient()
            withToolboxSso(
                context = context,
                username = manager.studentId.ifBlank { manager.username },
                password = manager.accountPassword,
                importCookies = client::importSidPortalCookies,
                authenticateWithSso = client::authenticateWithSso,
                loginWithSidCredentials = client::loginWithSidCredentials,
                exportCookies = client::exportSidPortalCookieHeader
            ) { client.fetchFullSnapshot() }
        }.onSuccess { snapshot = it }
            .onFailure { error = it.message ?: "体测数据加载失败" }
        val currentStudentId = manager.studentId.ifBlank { manager.username }
        runCatching {
            withContext(Dispatchers.IO) {
                HongQingTingClient().fetchSummary(currentStudentId)
            }
        }.onSuccess { hongQingTing = it }
            .onFailure { hongQingTingError = it.message ?: "红蜻蜓成绩读取失败" }
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    LaunchedEffect(snapshot, hongQingTing) {
        val fitness = snapshot?.fitnessRecords?.firstOrNull() ?: return@LaunchedEffect
        val fitnessScore = fitness.totalScore ?: fitness.totalScoreText.toDoubleOrNull()
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = "tygl",
            primary = toolboxNumber(fitnessScore, digits = 1),
            secondary = "体测 · 阳光跑 ${toolboxNumber(hongQingTing?.score, digits = 1)} 分"
        )
    }

    GlassPageScaffold(
        title = "体育",
        subtitle = "体测、阳光跑与体育课",
        onBack = onBack,
        actions = {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "刷新体育数据", onClick = {
                    scope.launch { load() }
                })
            }
        }
    ) { padding ->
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
            error?.let { ToolboxErrorCard(it) }
            val data = snapshot
            if (data == null) {
                if (loading) ToolboxLoadingCard("正在登录体育平台并读取体测数据…")
                else ToolboxEmptyCard("暂无体育数据。请点右上角刷新重试。")
            } else {
                ToolboxCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.FitnessCenter,
                            contentDescription = null,
                            tint = Color(0xFF34C759),
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(Modifier.size(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = data.profile.studentName.ifBlank { "体育档案" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = listOf(data.profile.collegeName, data.profile.className, data.profile.gradeName)
                                    .filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (data.profile.studentId.isNotBlank()) ToolboxInfoRow("学号", data.profile.studentId)
                    if (data.profile.gender.isNotBlank()) ToolboxInfoRow("性别", data.profile.gender)
                    if (data.profile.isTested.isNotBlank()) ToolboxInfoRow("体测状态", data.profile.isTested)
                    if (data.profile.specialNote.isNotBlank()) {
                        Text(
                            text = data.profile.specialNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 18.sp
                        )
                    }
                }

                SystemCompactSegmentedControl(
                    options = listOf("体测", "阳光跑", "体育课"),
                    selectedIndex = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.fillMaxWidth()
                )

                if (tab == 0) {
                ToolboxSectionTitle("体测成绩", "${data.fitnessRecords.size} 次")
                if (data.fitnessRecords.isEmpty()) {
                    ToolboxEmptyCard("暂无体测记录。")
                } else {
                    data.fitnessRecords.take(3).forEach { record ->
                        ToolboxCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = record.yearLabel.ifBlank { record.yearKey.ifBlank { "体测" } },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = record.totalScoreText.ifBlank { record.totalScore?.toString().orEmpty() }
                                        .ifBlank { "—" } + if (record.level.isNotBlank()) " · ${record.level}" else "",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF34C759)
                                )
                            }
                            if (record.heightText.isNotBlank() || record.weightText.isNotBlank()) {
                                ToolboxInfoRow("身高 / 体重", "${record.heightText.ifBlank { "—" }} / ${record.weightText.ifBlank { "—" }}")
                            }
                            if (record.updatedAt.isNotBlank()) ToolboxInfoRow("更新时间", record.updatedAt)
                            record.items.take(12).forEach { item ->
                                ToolboxInfoRow(
                                    item.name,
                                    listOf(item.rawResult, item.scoreText.ifBlank { item.score?.toString().orEmpty() }, item.level)
                                        .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "—" }
                                )
                            }
                            record.prescriptions.take(4).forEach { p ->
                                if (p.diagnosis.isNotBlank() || p.prescription.isNotBlank()) {
                                    ToolboxInfoRow("运动处方", "${p.diagnosis} ${p.prescription}".trim())
                                }
                            }
                        }
                    }
                }
                }

                if (tab == 1) {
                ToolboxSectionTitle("阳光跑")
                val currentTerm = data.exerciseTerms.firstOrNull()
                currentTerm?.let { term ->
                    val metrics = exerciseMetrics(term, data.exerciseColumns)
                    val runMetrics = metrics.filter { it.first.contains("阳光跑") }
                    val fallbackProgress = parseExerciseProgress(
                        (metrics.firstOrNull { it.first.contains("阳光") || it.first.contains("跑") }
                            ?: metrics.firstOrNull())?.second.orEmpty()
                    )
                    val completed = if (runMetrics.isNotEmpty()) {
                        runMetrics.sumOf { parseExerciseProgress(it.second).completed ?: 0.0 }
                    } else {
                        fallbackProgress.completed
                    }
                    val storedTarget = runTargetPrefs
                        .getString("${studentId}_${term.academicYear}_${term.term}", null)
                        ?.toDoubleOrNull()
                    val target = fallbackProgress.target ?: storedTarget ?: 50.0
                    ToolboxCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.DirectionsRun,
                                contentDescription = null,
                                tint = Color(0xFF34C759),
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(Modifier.size(8.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "本学期课外锻炼",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${term.academicYear} 学年 · 第 ${term.term} 学期",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = {
                                    targetInput = formatCount(target)
                                    targetDialogTerm = term
                                }
                            ) { Text("改目标") }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            TyglRunStat(
                                label = "已完成",
                                value = completed?.let { formatCount(it) } ?: "—",
                                unit = "次",
                                tint = Color(0xFF34C759),
                                modifier = Modifier.weight(1f)
                            )
                            TyglRunStat(
                                label = "目标",
                                value = formatCount(target),
                                unit = "次",
                                tint = Color(0xFF0A84FF),
                                modifier = Modifier.weight(1f)
                            )
                            TyglRunStat(
                                label = "还差",
                                value = completed?.let {
                                    formatCount((target - it).coerceAtLeast(0.0))
                                } ?: "—",
                                unit = "次",
                                tint = Color(0xFFFF9F0A),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = "目标默认按 50 次/学期估算，可点“改目标”按体育老师或红蜻蜓要求调整；已完成次数取学校阳光跑记录。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 18.sp
                        )
                        metrics.forEach { (label, value) ->
                            ToolboxInfoRow(label, "$value 次")
                        }
                    }
                }

                data.exerciseTerms.drop(1).take(6).forEach { term ->
                    val metrics = exerciseMetrics(term, data.exerciseColumns)
                    ToolboxCard {
                        Text(
                            text = "${term.academicYear} 学年 · 第 ${term.term} 学期",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        metrics.forEach { (label, value) -> ToolboxInfoRow(label, "$value 次") }
                    }
                }

                data.runPlan?.let { plan ->
                    ToolboxCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.DirectionsRun,
                                contentDescription = null,
                                tint = Color(0xFFFF9F0A),
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.size(8.dp))
                            Text(
                                text = plan.projectName.ifBlank { "阳光跑计划" },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (plan.dateRange.isNotBlank()) ToolboxInfoRow("日期", plan.dateRange)
                        if (plan.timeRange.isNotBlank()) ToolboxInfoRow("时间", plan.timeRange)
                        if (plan.distanceLimit.isNotBlank()) ToolboxInfoRow("距离", plan.distanceLimit)
                        if (plan.paceLimit.isNotBlank()) ToolboxInfoRow("配速", plan.paceLimit)
                        if (plan.weekDays.isNotBlank()) ToolboxInfoRow("星期", plan.weekDays)
                    }
                } ?: ToolboxEmptyCard("暂无阳光跑计划。")

                ToolboxSectionTitle("红蜻蜓平台成绩")
                ToolboxCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.DirectionsRun,
                            contentDescription = null,
                            tint = Color(0xFFFF453A),
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(Modifier.size(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "健康云 · 红蜻蜓",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "只读成绩，跑步请用独立校园跑",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    hongQingTing?.let { summary ->
                        ToolboxInfoRow(
                            "平台成绩",
                            summary.score?.let { formatCount(it) } ?: summary.note.ifBlank { "—" }
                        )
                        summary.lastRunAtSeconds?.let { seconds ->
                            ToolboxInfoRow(
                                "最近记录",
                                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                                    .format(Date(seconds * 1000L))
                            )
                        }
                        if (summary.note.isNotBlank()) {
                            Text(
                                text = summary.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                lineHeight = 18.sp
                            )
                        }
                    }
                    hongQingTingError?.let {
                        Text(
                            text = "红蜻蜓成绩读取失败：$it",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFF453A),
                            lineHeight = 18.sp
                        )
                    }
                    Text(
                        text = "校园跑已独立为单独模块：工具箱 → 运动 → 校园跑。它使用原生 GPS 记录并直接上传学校阳光跑平台，不再打开网页。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp
                    )
                }
                }

                if (tab == 2) {
                ToolboxSectionTitle("体育课成绩", "${data.peCourses.size} 条")
                if (data.peCourses.isEmpty()) {
                    ToolboxEmptyCard("暂无体育课成绩。")
                } else {
                    data.peCourses.take(8).forEach { course ->
                        ToolboxCard {
                            Text(
                                text = course.courseName.ifBlank { "体育课" },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            ToolboxInfoRow("学期", listOf(course.academicYear, course.term)
                                .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "—" })
                            ToolboxInfoRow("成绩", listOf(course.actualScore, course.actualLevel)
                                .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "—" })
                            if (course.teacher.isNotBlank()) ToolboxInfoRow("教师", course.teacher)
                        }
                    }
                }

                data.examInfo?.let { exam ->
                    ToolboxSectionTitle("理论考试")
                    ToolboxCard {
                        if (exam.currentTerm.isNotBlank()) ToolboxInfoRow("学期", exam.currentTerm)
                        if (exam.peClass.isNotBlank()) ToolboxInfoRow("班级", exam.peClass)
                        exam.remainingAttempts?.let { ToolboxInfoRow("剩余次数", "$it 次") }
                        if (exam.bestScore.isNotBlank()) ToolboxInfoRow("最好成绩", exam.bestScore)
                        if (exam.notice.isNotBlank()) {
                            Text(
                                text = exam.notice,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }
                }
            }
        }
    }

    targetDialogTerm?.let { term ->
        val parsed = targetInput.toDoubleOrNull()
        AlertDialog(
            onDismissRequest = { targetDialogTerm = null },
            title = { Text("设置阳光跑目标") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${term.academicYear} 学年 · 第 ${term.term} 学期")
                    OutlinedTextField(
                        value = targetInput,
                        onValueChange = { value ->
                            targetInput = value.filter { it.isDigit() || it == '.' }.take(5)
                        },
                        label = { Text("目标次数") },
                        suffix = { Text("次") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (parsed != null && parsed > 0) {
                            runTargetPrefs.edit()
                                .putString("${studentId}_${term.academicYear}_${term.term}", parsed.toString())
                                .apply()
                            targetDialogTerm = null
                        }
                    },
                    enabled = parsed != null && parsed > 0
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { targetDialogTerm = null }) { Text("取消") }
            }
        )
    }
}

private data class ExerciseProgress(
    val completed: Double?,
    val target: Double?
)

private fun exerciseMetrics(
    term: TyglExerciseTerm,
    columns: List<TyglExerciseColumn>
): List<Pair<String, String>> {
    if (columns.isEmpty()) return term.countsByCode.entries.map { it.key to it.value }
    return columns.map { column -> column.label to (term.countsByCode[column.code] ?: "0") }
}

private fun parseExerciseProgress(raw: String): ExerciseProgress {
    val numbers = Regex("\\d+(?:\\.\\d+)?").findAll(raw)
        .mapNotNull { it.value.toDoubleOrNull() }
        .toList()
    return when {
        numbers.size >= 2 -> ExerciseProgress(numbers[0], numbers[1])
        numbers.size == 1 -> ExerciseProgress(numbers[0], null)
        else -> ExerciseProgress(null, null)
    }
}

private fun formatCount(value: Double): String {
    return if (value % 1.0 == 0.0) value.toInt().toString()
    else String.format(Locale.CHINA, "%.1f", value)
}

@Composable
private fun TyglRunStat(
    label: String,
    value: String,
    unit: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = tint,
            maxLines = 1
        )
        Text(
            text = if (unit.isNotBlank()) "$label · $unit" else label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

package com.buct.course.ui.screen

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
import androidx.compose.material.icons.outlined.Assignment
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.sjcx.SjcxClient
import com.buct.course.toolbox.sjcx.SjcxLectureBatchItem
import com.buct.course.toolbox.sjcx.SjcxMyLectureItem
import com.buct.course.toolbox.sjcx.SjcxSnapshot
import com.buct.course.toolbox.toolboxNumber
import com.buct.course.toolbox.withToolboxSso
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 实践教学原生只读页：实验报告、实验排课、开放讲座、学分记录。
 *
 * 上传报告、报名讲座属于会改变平台状态的操作，工具箱只展示，不静默提交。
 */
@Composable
fun SjcxScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<SjcxSnapshot?>(null) }
    var sjcxClient by remember { mutableStateOf<SjcxClient?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var actionMessage by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        loading = true
        error = null
        runCatching {
            val client = SjcxClient()
            val result = withToolboxSso(
                context = context,
                username = manager.studentId.ifBlank { manager.username },
                password = manager.accountPassword,
                importCookies = client::importSidPortalCookies,
                authenticateWithSso = client::authenticateWithSso,
                loginWithSidCredentials = client::loginWithSidCredentials,
                exportCookies = client::exportSidPortalCookieHeader
            ) { client.fetchFullSnapshot() }
            sjcxClient = client
            result
        }.onSuccess { snapshot = it }
            .onFailure { error = it.message ?: "实践教学加载失败" }
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    LaunchedEffect(snapshot) {
        val data = snapshot ?: return@LaunchedEffect
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = "sjcx",
            primary = toolboxNumber(data.totalCredit, digits = 1),
            secondary = "学分 · 报告 ${data.reports.size} 份"
        )
    }

    fun registerLecture(lecture: SjcxLectureBatchItem) {
        val client = sjcxClient ?: run {
            actionMessage = "实践教学会话未建立，请刷新后重试"
            return
        }
        if (actionBusy) return
        actionBusy = true
        actionMessage = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { client.registerLecture(lecture.id) }
            }.onSuccess {
                actionMessage = it
                load()
            }.onFailure {
                actionMessage = "报名失败：${it.message ?: it.javaClass.simpleName}"
            }
            actionBusy = false
        }
    }

    fun cancelLecture(myLecture: SjcxMyLectureItem) {
        val client = sjcxClient ?: run {
            actionMessage = "实践教学会话未建立，请刷新后重试"
            return
        }
        if (actionBusy) return
        actionBusy = true
        actionMessage = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { client.cancelLectureRegistration(myLecture.creProjectStuId) }
            }.onSuccess {
                actionMessage = it
                load()
            }.onFailure {
                actionMessage = "取消报名失败：${it.message ?: it.javaClass.simpleName}"
            }
            actionBusy = false
        }
    }

    GlassPageScaffold(
        title = "实践教学",
        subtitle = "实验、讲座与学分",
        onBack = onBack,
        actions = {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "刷新实践教学", onClick = {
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
            actionMessage?.let {
                ToolboxCard {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp
                    )
                }
            }
            val data = snapshot
            if (data == null) {
                if (loading) ToolboxLoadingCard("正在登录实践教学并读取实验数据…")
                else ToolboxEmptyCard("暂无实践教学数据。请点右上角刷新重试。")
            } else {
                ToolboxCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.Assignment,
                            contentDescription = null,
                            tint = Color(0xFFAF52DE),
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(Modifier.size(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "实践教学 · ${data.yearterm.ifBlank { "当前学期" }}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "第 ${data.currentWeek} 周 · 累计 ${String.format(Locale.CHINA, "%.1f", data.totalCredit)} 学分",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    ToolboxInfoRow("实验报告", "${data.reports.size} 份")
                    ToolboxInfoRow("已排实验", "${data.schedules.size} 节")
                    ToolboxInfoRow("开放讲座", "${data.openLectures.size} 场")
                    if (data.noSignCount > 0) {
                        ToolboxInfoRow("未签到", "${data.noSignCount} 次", Color(0xFFFF453A))
                    }
                }

                ToolboxSectionTitle("实验报告", "${data.reports.size} 份")
                if (data.reports.isEmpty()) {
                    ToolboxEmptyCard("暂无实验报告任务。")
                } else {
                    data.reports.take(20).forEach { report ->
                        ToolboxCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.School,
                                    contentDescription = null,
                                    tint = Color(0xFF0A84FF),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    text = report.expName.ifBlank { report.courseName.ifBlank { "实验报告" } },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.weight(1f))
                                ToolboxBadge(
                                    report.stateLabel,
                                    when (report.state) {
                                        3 -> Color(0xFF34C759)
                                        4 -> Color(0xFFFF453A)
                                        2 -> Color(0xFF0A84FF)
                                        else -> Color(0xFFFF9F0A)
                                    }
                                )
                            }
                            if (report.courseName.isNotBlank()) ToolboxInfoRow("课程", report.courseName)
                            if (report.uploadedDocName.isNotBlank()) ToolboxInfoRow("已交文件", report.uploadedDocName)
                            if (report.opinion.isNotBlank()) ToolboxInfoRow("评语", report.opinion)
                        }
                    }
                }

                ToolboxSectionTitle("实验排课", "${data.schedules.size} 节")
                if (data.schedules.isEmpty()) {
                    ToolboxEmptyCard("暂无实验排课。")
                } else {
                    data.schedules.take(24).forEach { item ->
                        ToolboxCard {
                            Text(
                                text = item.expName.ifBlank { item.courseName.ifBlank { "实验课" } },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            ToolboxInfoRow("时间", "第${item.week}周 ${item.weekDayLabel} ${item.jcText}")
                            ToolboxInfoRow("地点", item.roomName.ifBlank { "—" })
                            ToolboxInfoRow("教师", item.teacherName.ifBlank { "—" })
                            if (item.seatNumber.isNotBlank()) ToolboxInfoRow("座位", item.seatNumber)
                        }
                    }
                }

                ToolboxSectionTitle("开放讲座", "${data.openLectures.size} 场")
                if (data.openLectures.isEmpty()) {
                    ToolboxEmptyCard("暂无开放讲座。")
                } else {
                    data.openLectures.take(20).forEach { lecture ->
                        val myLecture = data.myLectures.firstOrNull { it.projectId == lecture.projectId }
                        ToolboxCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.Event,
                                    contentDescription = null,
                                    tint = Color(0xFFFF9F0A),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    text = lecture.projectName.ifBlank { "实践讲座" },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.size(8.dp))
                                when {
                                    myLecture != null -> ToolboxBadge(
                                        myLecture.pendingName.ifBlank { "已报名" },
                                        Color(0xFF34C759)
                                    )
                                    lecture.isFull -> ToolboxBadge("已满", Color(0xFFFF453A))
                                }
                            }
                            ToolboxInfoRow("地点", lecture.place.ifBlank { "—" })
                            if (lecture.speaker.isNotBlank()) ToolboxInfoRow("主讲", lecture.speaker)
                            if (lecture.batch.isNotBlank()) ToolboxInfoRow("批次", lecture.batch)
                            if (lecture.lectureBeginTime.isNotBlank()) {
                                SjcxInfoBlock("时间", lecture.lectureBeginTime)
                            }
                            if (lecture.signupBeginTime.isNotBlank() || lecture.signupEndTime.isNotBlank()) {
                                SjcxInfoBlock(
                                    "报名时间",
                                    "${lecture.signupBeginTime.ifBlank { "—" }} ~ ${lecture.signupEndTime.ifBlank { "—" }}"
                                )
                            }
                            ToolboxInfoRow("名额", "${lecture.registrationNum}/${lecture.totalNum}")
                            if (myLecture != null) {
                                TextButton(
                                    onClick = { cancelLecture(myLecture) },
                                    enabled = !actionBusy && !myLecture.isRecognized
                                ) {
                                    Text(
                                        when {
                                            myLecture.isRecognized -> "已认定学分，不能取消"
                                            myLecture.experience.isNotBlank() -> "已提交心得，取消报名"
                                            else -> "取消报名"
                                        }
                                    )
                                }
                            } else {
                                Button(
                                    onClick = { registerLecture(lecture) },
                                    enabled = !actionBusy && !lecture.isFull,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (actionBusy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                        Spacer(Modifier.size(6.dp))
                                    }
                                    Text(if (lecture.isFull) "名额已满" else "报名这场讲座")
                                }
                            }
                        }
                    }
                }

                ToolboxSectionTitle("我的讲座报名", "${data.myLectures.size} 场")
                if (data.myLectures.isEmpty()) {
                    ToolboxEmptyCard("还没有报名记录。")
                } else {
                    data.myLectures.take(20).forEach { my ->
                        ToolboxCard {
                            Text(
                                text = my.projectName.ifBlank { "实践讲座" },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (my.batchName.isNotBlank()) ToolboxInfoRow("批次", my.batchName)
                            if (my.place.isNotBlank()) ToolboxInfoRow("地点", my.place)
                            if (my.beginTime.isNotBlank()) ToolboxInfoRow("时间", my.beginTime)
                            ToolboxInfoRow("状态", my.pendingName.ifBlank { "—" })
                            if (my.experience.isNotBlank()) ToolboxInfoRow("心得", my.experience)
                            TextButton(
                                onClick = { cancelLecture(my) },
                                enabled = !actionBusy && !my.isRecognized
                            ) {
                                Text(if (my.isRecognized) "已认定学分，不能取消" else "取消报名")
                            }
                        }
                    }
                }

                if (data.creditRecords.isNotEmpty()) {
                    ToolboxSectionTitle("学分记录", "${data.creditRecords.size} 条")
                    data.creditRecords.take(20).forEach { record ->
                        ToolboxCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = record.projectName.ifBlank { record.standardName.ifBlank { "实践学分" } },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = String.format(Locale.CHINA, "%.1f 学分", record.credit),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF34C759)
                                )
                            }
                            if (record.typeName.isNotBlank()) ToolboxInfoRow("类型", record.typeName)
                            if (record.pendingName.isNotBlank()) ToolboxInfoRow("状态", record.pendingName)
                            if (record.addTime.isNotBlank()) ToolboxInfoRow("时间", record.addTime)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SjcxInfoBlock(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            lineHeight = 20.sp
        )
    }
}

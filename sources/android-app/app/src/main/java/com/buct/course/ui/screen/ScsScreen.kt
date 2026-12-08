package com.buct.course.ui.screen

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.scs.ScsCategoryDetail
import com.buct.course.toolbox.scs.ScsClient
import com.buct.course.toolbox.scs.ScsEvalItem
import com.buct.course.toolbox.scs.ScsSnapshot
import com.buct.course.toolbox.scs.ScsTermScore
import com.buct.course.toolbox.scs.previousTermScore
import com.buct.course.toolbox.scs.summaryTermLabel
import com.buct.course.toolbox.toolboxNumber
import com.buct.course.toolbox.withToolboxSso
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCompactSegmentedControl
import com.buct.course.ui.system.SystemIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 第二课堂（五育）原生只读页：当前学期、五育得分、活动记录。
 *
 * 自评提交需要上传证明材料，属于写操作；这里只展示官方已同步的评定结果，
 * 不在工具箱里做静默提交。
 */
@Composable
fun ScsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<ScsSnapshot?>(null) }
    var scsClient by remember { mutableStateOf<ScsClient?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var editingItem by remember { mutableStateOf<ScsEvalItem?>(null) }
    var editingCategory by remember { mutableStateOf<ScsCategoryDetail?>(null) }
    var editingDetail by remember { mutableStateOf<com.buct.course.toolbox.scs.ScsItemSelfEvalDetail?>(null) }
    var editingLoading by remember { mutableStateOf(false) }
    var selfEvalBusy by remember { mutableStateOf(false) }
    var selfEvalMessage by remember { mutableStateOf<String?>(null) }
    val drafts = remember { mutableStateMapOf<Long, ScsDraft>() }

    suspend fun load() {
        loading = true
        error = null
        runCatching {
            val client = ScsClient()
            val result = withToolboxSso(
                context = context,
                username = manager.studentId.ifBlank { manager.username },
                password = manager.accountPassword,
                importCookies = client::importSidPortalCookies,
                authenticateWithSso = client::authenticateWithSso,
                loginWithSidCredentials = client::loginWithSidCredentials,
                exportCookies = client::exportSidPortalCookieHeader
            ) { client.fetchFullSnapshot() }
            scsClient = client
            result
        }.onSuccess { snapshot = it }
            .onFailure { error = it.message ?: "第二课堂加载失败" }
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    val currentTerm: ScsTermScore? = snapshot?.let { data ->
        val window = data.currentWindow
        data.terms.firstOrNull {
            window != null && it.yearId == window.yearId && it.termId == window.termId
        } ?: data.terms.firstOrNull { it.details.isNotEmpty() }
    }

    val summaryTerm = snapshot?.previousTermScore()
    LaunchedEffect(summaryTerm?.yearId, summaryTerm?.termId, summaryTerm?.totalScore) {
        val term = summaryTerm ?: return@LaunchedEffect
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = "scs",
            primary = toolboxNumber(term.totalScore, digits = 1),
            secondary = "上学期 · ${term.summaryTermLabel()}"
        )
    }

    fun openItem(item: ScsEvalItem, category: ScsCategoryDetail) {
        val client = scsClient ?: run {
            selfEvalMessage = "第二课堂会话未建立，请刷新后重试"
            return
        }
        val term = currentTerm ?: run {
            selfEvalMessage = "当前没有可填报的自评学期"
            return
        }
        editingItem = item
        editingCategory = category
        editingDetail = null
        editingLoading = true
        selfEvalMessage = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    client.fetchItemSelfEvalDetail(
                        yearId = term.yearId,
                        termId = term.termId,
                        studentId = snapshot?.studentId.orEmpty(),
                        itemId = item.id
                    )
                }
            }.onSuccess { editingDetail = it }
                .onFailure { selfEvalMessage = it.message ?: "自评细则加载失败" }
            editingLoading = false
        }
    }

    fun batchSubmitDrafts() {
        val client = scsClient ?: run {
            selfEvalMessage = "第二课堂会话未建立，请刷新后重试"
            return
        }
        val term = currentTerm ?: run {
            selfEvalMessage = "当前没有可填报的自评学期"
            return
        }
        val targets = drafts.values.filter { it.score != null || it.mark.isNotBlank() }
        if (targets.isEmpty()) {
            selfEvalMessage = "还没有已保存的草稿。先打开自评项填写分数或材料，再保存草稿。"
            return
        }
        scope.launch {
            selfEvalBusy = true
            selfEvalMessage = null
            var success = 0
            var failed = 0
            var lastError = ""
            targets.forEach { draft ->
                submitScsDraft(context, client, snapshot?.studentId.orEmpty(), term, draft)
                    .onSuccess {
                        success++
                        drafts.remove(draft.itemId)
                    }
                    .onFailure {
                        failed++
                        lastError = it.message ?: it.javaClass.simpleName
                    }
            }
            selfEvalBusy = false
            selfEvalMessage = buildString {
                append("批量提交完成：成功 $success 项")
                if (failed > 0) append("，失败 $failed 项：$lastError")
            }
            if (success > 0) load()
        }
    }

    fun exportZip() {
        val term = currentTerm ?: run {
            selfEvalMessage = "当前没有可导出的自评学期"
            return
        }
        if (term.details.isEmpty()) {
            selfEvalMessage = "当前学期没有可导出的自评细则，请刷新后重试"
            return
        }
        scope.launch {
            selfEvalBusy = true
            selfEvalMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    exportScsZip(context, term, drafts.toMap())
                }
            }.onSuccess { file ->
                selfEvalMessage = "材料 ZIP 已生成：${file.absolutePath}"
                shareScsZip(context, file)
            }.onFailure {
                selfEvalMessage = "导出失败：${it.message ?: it.javaClass.simpleName}"
            }
            selfEvalBusy = false
        }
    }


    val editing = editingItem
    if (editing != null && editingCategory != null && currentTerm != null) {
        BackHandler { editingItem = null }
        ScsSelfEvalEditor(
            term = currentTerm,
            studentId = snapshot?.studentId.orEmpty(),
            category = editingCategory!!,
            item = editing,
            detail = editingDetail,
            loadingDetail = editingLoading,
            draft = drafts[editing.id],
            client = scsClient,
            onBack = { editingItem = null },
            onSavedDraft = { drafts[it.itemId] = it },
            onSubmitted = {
                drafts.remove(editing.id)
                editingItem = null
                tab = 1
                scope.launch { load() }
            }
        )
        return
    }

    GlassPageScaffold(
        title = "第二课堂",
        subtitle = "五育综测与活动记录",
        onBack = onBack,
        actions = {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "刷新第二课堂", onClick = {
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
                if (loading) ToolboxLoadingCard("正在登录第二课堂并同步五育数据…")
                else ToolboxEmptyCard("暂无第二课堂数据。请点右上角刷新重试。")
            } else {
                ScsIdentityCard(data)
                SystemCompactSegmentedControl(
                    options = listOf("成绩与活动", "自评申报"),
                    selectedIndex = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.fillMaxWidth()
                )
                if (tab == 0) {
                    data.currentWindow?.let { ScsWindowCard(it) }
                    val terms = data.terms
                    if (terms.isEmpty()) {
                        ToolboxEmptyCard("暂无学期评定数据。")
                    } else {
                        ToolboxSectionTitle("历学期评定", "${terms.size} 个学期")
                        terms.forEach { ScsTermCard(it) }
                    }
                    ToolboxSectionTitle("活动记录", "${data.activities.size} 条")
                    if (data.activities.isEmpty()) {
                        ToolboxEmptyCard("暂无活动记录。")
                    } else {
                        data.activities.take(30).forEach { activity ->
                            ToolboxCard {
                                Text(
                                    text = activity.title.ifBlank { "第二课堂活动" },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                ToolboxInfoRow("类别", activity.categoryName.ifBlank { "—" })
                                if (activity.startTime.isNotBlank()) {
                                    ToolboxInfoRow("时间", listOf(activity.startTime, activity.endTime)
                                        .filter { it.isNotBlank() }.joinToString(" ~ "))
                                }
                                if (activity.location.isNotBlank()) ToolboxInfoRow("地点", activity.location)
                                if (activity.score.isNotBlank()) ToolboxInfoRow("得分", activity.score)
                                if (activity.status.isNotBlank()) ToolboxInfoRow("状态", activity.status)
                            }
                        }
                    }
                } else {
                    if (currentTerm == null) {
                        ToolboxEmptyCard("当前没有可填报的自评学期。")
                    } else {
                        ScsSelfEvalPanel(
                            term = currentTerm,
                            drafts = drafts,
                            busy = selfEvalBusy,
                            message = selfEvalMessage,
                            onOpenItem = { item, category -> openItem(item, category) },
                            onBatchSubmit = { batchSubmitDrafts() },
                            onExportZip = { exportZip() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScsIdentityCard(data: ScsSnapshot) {
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.School,
                contentDescription = null,
                tint = Color(0xFFFF9F0A),
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.size(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = data.studentName.ifBlank { "第二课堂" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = listOf(data.collegeName, data.className, data.gradeName)
                        .filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (data.studentId.isNotBlank()) ToolboxInfoRow("学号", data.studentId)
    }
}

@Composable
private fun ScsWindowCard(window: com.buct.course.toolbox.scs.ScsCurrentEvalWindow) {
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.EmojiEvents,
                contentDescription = null,
                tint = if (window.isOpen) Color(0xFF34C759) else Color(0xFF8E8E93),
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.size(8.dp))
            Text(
                text = "自评窗口",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            ToolboxBadge(
                if (window.isOpen) "已开放" else "未开放",
                if (window.isOpen) Color(0xFF34C759) else Color(0xFF8E8E93)
            )
        }
        Text(
            text = listOf(window.yearName, window.termName).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium
        )
        if (window.startTime.isNotBlank() || window.endTime.isNotBlank()) {
            ToolboxInfoRow("时间", "${window.startTime} ~ ${window.endTime}")
        }
        if (window.message.isNotBlank()) {
            Text(
                text = window.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }
}

@Composable
private fun ScsTermCard(term: ScsTermScore) {
    val placeholder = term.totalScore == null
    val dims = term.details.associateBy { it.typeId }
    val totalMax = listOf(1, 2, 3, 4, 5).sumOf { typeId ->
        dims[typeId]?.maxTotalScore ?: defaultScsMax(typeId)
    }
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = listOf(term.yearName, term.termName).filter { it.isNotBlank() }.joinToString(" · ")
                    .ifBlank { "学期评定" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (placeholder) {
                Spacer(Modifier.size(8.dp))
                ToolboxBadge("未评定", Color(0xFF8E8E93))
            }
        }
        if (!placeholder) {
            // 总分单独占一行，避免长学期名把“522.0 / 600.0”挤成两行。
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "总分",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = "${formatScore(term.totalScore)} / ${formatScore(totalMax)} 分",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF0A84FF),
                    maxLines = 1,
                    softWrap = false
                )
            }
            // 五育条只显示当前得分；上限放到下面的明细行，避免窄列里换行。
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ScsDim("德", term.moral, Modifier.weight(1f))
                ScsDim("智", term.academic, Modifier.weight(1f))
                ScsDim("体", term.physical, Modifier.weight(1f))
                ScsDim("美", term.aesthetics, Modifier.weight(1f))
                ScsDim("劳", term.labor, Modifier.weight(1f))
            }
            term.details.filter { it.totalScore != null }.forEach { detail ->
                val detailMax = detail.maxTotalScore
                    ?: dims[detail.typeId]?.maxTotalScore
                    ?: defaultScsMax(detail.typeId)
                ToolboxInfoRow(
                    detail.title.ifBlank { "维度" },
                    "${formatScore(detail.totalScore)} / ${formatScore(detailMax)}"
                )
            }
        }
    }
}

private fun defaultScsMax(typeId: Int): Double = when (typeId) {
    1 -> 180.0
    2 -> 120.0
    else -> 100.0
}

@Composable
private fun ScsDim(label: String, value: Double?, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = if (value == null) "—" else formatScore(value),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
    }
}

private fun formatScore(value: Double?): String =
    value?.let { String.format(Locale.CHINA, "%.1f", it) } ?: "—"

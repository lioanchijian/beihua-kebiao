package com.buct.course.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.core.content.FileProvider
import com.buct.course.toolbox.scs.ScsCategoryDetail
import com.buct.course.toolbox.scs.ScsClient
import com.buct.course.toolbox.scs.ScsEvalItem
import com.buct.course.toolbox.scs.ScsItemSelfEvalDetail
import com.buct.course.toolbox.scs.ScsSelfEvalSubmitPayload
import com.buct.course.toolbox.scs.ScsTermScore
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCompactSegmentedControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 第二课堂自评草稿：只存本机内存，提交或退出页面后不保留。 */
data class ScsDraft(
    val itemId: Long,
    val typeId: Int,
    val title: String,
    val score: Double? = null,
    val mark: String = "",
    val journalName: String = "",
    val laborHours: Double? = null,
    val imageUris: List<String> = emptyList(),
    val certificateUrls: List<String> = emptyList()
)

@Composable
fun ScsSelfEvalPanel(
    term: ScsTermScore,
    drafts: Map<Long, ScsDraft>,
    busy: Boolean,
    message: String?,
    onOpenItem: (ScsEvalItem, ScsCategoryDetail) -> Unit,
    onBatchSubmit: () -> Unit,
    onExportZip: () -> Unit
) {
    ToolboxCard {
        Text(
            text = "自评申报",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = listOf(term.yearName, term.termName).filter { it.isNotBlank() }
                .joinToString(" · ").ifBlank { "当前学期" },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = "打开每一项填写分数、说明和证明图片。可先保存草稿，最后批量提交；也可以直接导出按项目分文件夹的材料 ZIP。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 18.sp
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onBatchSubmit, enabled = !busy && drafts.isNotEmpty()) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.size(6.dp))
                }
                Text("批量提交 ${drafts.size} 项")
            }
            TextButton(onClick = onExportZip, enabled = !busy) {
                Text(if (busy) "处理中…" else "导出材料 ZIP")
            }
        }
        if (drafts.isNotEmpty()) {
            Text(
                text = "已保存草稿：${drafts.size} 项。批量提交只提交有分数或说明的草稿。",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF34C759)
            )
        }
        message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }

    if (term.details.isEmpty()) {
        ToolboxEmptyCard("当前学期没有返回自评细则，可能是自评窗口未开放或接口暂不可用。")
        return
    }

    var selectedDimension by rememberSaveable(term.yearId, term.termId) { mutableIntStateOf(0) }
    val dimensionOptions = listOf("全部", "德", "智", "体", "美", "劳")
    SystemCompactSegmentedControl(
        options = dimensionOptions,
        selectedIndex = selectedDimension,
        onSelect = { selectedDimension = it },
        modifier = Modifier.fillMaxWidth()
    )

    val filteredCategories = term.details.filter { category ->
        selectedDimension == 0 || category.typeId == selectedDimension
    }
    if (filteredCategories.isEmpty()) {
        ToolboxEmptyCard("这个维度当前没有自评项。")
        return
    }

    filteredCategories.forEach { category ->
        ToolboxSectionTitle(
            category.title.ifBlank { "自评维度" },
            "${category.items.size} 项 · ${formatSelfEvalScore(category.totalScore)} / ${formatSelfEvalScore(category.maxTotalScore)}"
        )
        category.items.forEach { item ->
            val draft = drafts[item.id]
            ToolboxCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenItem(item, category) }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.shortDesc.ifBlank { item.description.take(24).ifBlank { "自评项" } },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.size(8.dp))
                    if (draft != null) {
                        ToolboxBadge("草稿", Color(0xFFFF9F0A))
                    } else if (item.score != null) {
                        ToolboxBadge("${formatSelfEvalScore(item.score)} 分", Color(0xFF0A84FF))
                    } else {
                        ToolboxBadge("待填", Color(0xFF8E8E93))
                    }
                }
                if (item.description.isNotBlank()) {
                    Text(
                        text = item.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 18.sp
                    )
                }
                val requirements = buildList {
                    if (item.reasonRequired) add("需说明")
                    if (item.imageRequired) add("需图片")
                    if (item.journalNameRequired) add("需期刊")
                    if (item.laborHoursItem) add("需工时")
                }
                if (requirements.isNotEmpty()) {
                    Text(
                        text = requirements.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFF9F0A)
                    )
                }
                if (draft != null && (draft.score != null || draft.mark.isNotBlank())) {
                    Text(
                        text = "草稿：" + listOfNotNull(
                            draft.score?.let { "${formatSelfEvalScore(it)} 分" },
                            draft.mark.takeIf { it.isNotBlank() }?.let { "说明已填" },
                            draft.imageUris.takeIf { it.isNotEmpty() }?.let { "${it.size} 张图片" }
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF34C759)
                    )
                }
            }
        }
    }
}

@Composable
fun ScsSelfEvalEditor(
    term: ScsTermScore,
    studentId: String,
    category: ScsCategoryDetail,
    item: ScsEvalItem,
    detail: ScsItemSelfEvalDetail?,
    loadingDetail: Boolean,
    draft: ScsDraft?,
    client: ScsClient?,
    onBack: () -> Unit,
    onSavedDraft: (ScsDraft) -> Unit,
    onSubmitted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scoreText by remember(item.id, draft?.score) {
        mutableStateOf(
            draft?.score?.let { formatSelfEvalScore(it) }
                ?: detail?.itemScore?.let { formatSelfEvalScore(it) }
                ?: item.score?.let { formatSelfEvalScore(it) }
                ?: ""
        )
    }
    var markText by remember(item.id, draft?.mark) { mutableStateOf(draft?.mark.orEmpty()) }
    var journalText by remember(item.id, draft?.journalName) {
        mutableStateOf(draft?.journalName.orEmpty())
    }
    var laborText by remember(item.id, draft?.laborHours) {
        mutableStateOf(draft?.laborHours?.let { formatSelfEvalScore(it) }.orEmpty())
    }
    var imageUris by remember(item.id, draft?.imageUris) {
        mutableStateOf(draft?.imageUris.orEmpty())
    }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val availableScores = (detail?.optionalScores ?: item.optionalScores)
        .filter { it > 0.0 }
        .distinct()
        .sorted()

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            imageUris = (imageUris + uris.map { it.toString() }).distinct().take(6)
        }
    }

    fun buildDraft(): ScsDraft = ScsDraft(
        itemId = item.id,
        typeId = item.typeId,
        title = item.shortDesc.ifBlank { item.description.take(30) },
        score = scoreText.trim().replace(',', '.').toDoubleOrNull(),
        mark = markText.trim(),
        journalName = journalText.trim(),
        laborHours = laborText.trim().replace(',', '.').toDoubleOrNull(),
        imageUris = imageUris,
        certificateUrls = detail?.records.orEmpty().flatMap { it.certificates }.distinct()
    )

    fun validate(value: ScsDraft): String? {
        if (value.score == null && item.reasonRequired) return "这一项要求填写说明和分数"
        if (item.reasonRequired && value.mark.isBlank()) return "这一项要求填写申报说明"
        if (item.journalNameRequired && value.journalName.isBlank()) return "这一项要求填写期刊名称"
        if (item.imageRequired && value.imageUris.isEmpty() &&
            value.certificateUrls.isEmpty()
        ) return "这一项要求上传证明图片"
        if (value.imageUris.size > 6) return "最多上传 6 张证明图片"
        return null
    }

    fun submit() {
        val targetClient = client ?: run {
            message = "第二课堂会话未建立，请返回刷新后重试"
            return
        }
        val value = buildDraft()
        validate(value)?.let {
            message = it
            return
        }
        busy = true
        message = null
        scope.launch {
            submitScsDraft(context, targetClient, studentId, term, value)
                .onSuccess {
                    message = "已提交到学校第二课堂，正在刷新…"
                    onSubmitted()
                }
                .onFailure {
                    message = "提交失败：${it.message ?: it.javaClass.simpleName}"
                }
            busy = false
        }
    }

    GlassPageScaffold(
        title = "自评申报",
        subtitle = category.title.ifBlank { item.shortDesc },
        onBack = onBack
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = PagePadding,
                    end = PagePadding,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 96.dp
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            ToolboxCard {
                Text(
                    text = item.shortDesc.ifBlank { "自评项" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (item.description.isNotBlank()) {
                    Text(
                        text = item.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 19.sp
                    )
                }
                val maxScore = detail?.itemMaxScore
                    ?: item.itemMaxScore?.takeIf { it > 0.0 }
                    ?: availableScores.maxOrNull()
                val selectedScore = detail?.itemScore ?: item.score
                ToolboxInfoRow(
                    "分值",
                    when {
                        selectedScore != null && maxScore != null ->
                            "已选 ${formatSelfEvalScore(selectedScore)} / 上限 ${formatSelfEvalScore(maxScore)}"
                        availableScores.isNotEmpty() ->
                            "最高 ${formatSelfEvalScore(availableScores.maxOrNull())} 分 · ${availableScores.size} 档可选"
                        selectedScore != null -> formatSelfEvalScore(selectedScore)
                        else -> "—"
                    }
                )
                if (detail?.unSubmitReason?.isNotBlank() == true) {
                    Text(
                        text = detail.unSubmitReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFF9F0A)
                    )
                }
            }

            if (loadingDetail) {
                ToolboxLoadingCard("正在读取官方自评细则…")
            }

            detail?.records?.takeIf { it.isNotEmpty() }?.let { records ->
                ToolboxCard {
                    Text(
                        text = "已有申报记录",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    records.take(5).forEach { record ->
                        ToolboxInfoRow(
                            record.auditStatus.ifBlank { "记录" },
                            listOfNotNull(
                                record.score?.let { "${formatSelfEvalScore(it)} 分" },
                                record.mark.takeIf { it.isNotBlank() },
                                record.createTime.takeIf { it.isNotBlank() }
                            ).joinToString(" · ").ifBlank { "—" }
                        )
                        if (record.teacherComments.isNotBlank()) {
                            Text(
                                text = "审核意见：${record.teacherComments}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            ToolboxCard {
                Text(
                    text = "填写申报",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (availableScores.isNotEmpty()) {
                    Text(
                        text = "选择分值",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        availableScores.forEach { score ->
                            FilterChip(
                                selected = scoreText.toDoubleOrNull() == score,
                                onClick = { scoreText = formatSelfEvalScore(score) },
                                label = { Text("${formatSelfEvalScore(score)} 分") }
                            )
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = scoreText,
                        onValueChange = { scoreText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("得分") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                }

                OutlinedTextField(
                    value = markText,
                    onValueChange = { markText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (item.reasonRequired) "申报说明（必填）" else "申报说明") },
                    minLines = 3,
                    maxLines = 6
                )
                if (detail?.journalNameRequired == true || item.journalNameRequired) {
                    OutlinedTextField(
                        value = journalText,
                        onValueChange = { journalText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("期刊/成果名称（必填）") },
                        singleLine = true
                    )
                }
                if (detail?.laborHoursItem == true || item.laborHoursItem) {
                    OutlinedTextField(
                        value = laborText,
                        onValueChange = { laborText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("劳育工时") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                }

                Text(
                    text = "证明图片（最多 6 张，单张 4 MB 以内）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { picker.launch("image/*") },
                    enabled = !busy && imageUris.size < 6
                ) {
                    Icon(Icons.Outlined.AttachFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("选择图片")
                }
                imageUris.forEachIndexed { index, uri ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${index + 1}. ${displayName(context, Uri.parse(uri))}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(onClick = {
                            imageUris = imageUris.filterIndexed { i, _ -> i != index }
                        }) {
                            Icon(Icons.Outlined.Delete, contentDescription = "移除", modifier = Modifier.size(17.dp))
                            Spacer(Modifier.size(3.dp))
                            Text("移除")
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(
                        onClick = {
                            onSavedDraft(buildDraft())
                            message = "草稿已保存，可继续填写下一项"
                        },
                        enabled = !busy
                    ) { Text("保存草稿") }
                    Button(onClick = ::submit, enabled = !busy) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.size(6.dp))
                        }
                        Text("提交到学校")
                    }
                }
                message?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp
                    )
                }
            }
        }
    }
}

suspend fun submitScsDraft(
    context: Context,
    client: ScsClient,
    studentId: String,
    term: ScsTermScore,
    draft: ScsDraft
): Result<Unit> = runCatching {
    val uploaded = withContext(Dispatchers.IO) {
        draft.imageUris.map { raw ->
            val uri = Uri.parse(raw)
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("无法读取图片：${displayName(context, uri)}")
            if (bytes.size > 4 * 1024 * 1024) {
                throw IllegalStateException("${displayName(context, uri)} 超过 4 MB")
            }
            val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
            client.uploadCertificateImage(
                fileName = displayName(context, uri).ifBlank { "scs_${System.currentTimeMillis()}.jpg" },
                mimeType = mime,
                bytes = bytes
            )
        }
    }
    withContext(Dispatchers.IO) {
        client.submitSelfEval(
            studentId,
            ScsSelfEvalSubmitPayload(
                yearId = term.yearId,
                termId = term.termId,
                itemId = draft.itemId,
                score = draft.score,
                laborHours = draft.laborHours,
                mark = draft.mark,
                journalName = draft.journalName,
                certificateUrls = (draft.certificateUrls + uploaded).distinct()
            )
        )
    }
}

fun exportScsZip(
    context: Context,
    term: ScsTermScore,
    drafts: Map<Long, ScsDraft>
): File {
    val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "scs_materials")
    root.mkdirs()
    val termLabel = sanitizeScsName("${term.yearName}_${term.termName}").ifBlank { "current" }
    val zipFile = File(root, "scs_materials_${termLabel}.zip")
    ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { output ->
        output.putNextEntry(ZipEntry("README.txt"))
        output.write(
            """
            第二课堂自评材料包
            学期：${term.yearName} ${term.termName}
            导出时间：${System.currentTimeMillis()}
            说明：每个自评项一个文件夹，包含说明.txt和已选择的证明图片。
            """.trimIndent().toByteArray(Charsets.UTF_8)
        )
        output.closeEntry()

        term.details.forEachIndexed { categoryIndex, category ->
            val categoryDir = "%02d_%s".format(
                categoryIndex + 1,
                sanitizeScsName(category.title).ifBlank { "维度" }
            )
            category.items.forEachIndexed { itemIndex, item ->
                val itemDir = "$categoryDir/%02d_%s".format(
                    itemIndex + 1,
                    sanitizeScsName(item.shortDesc.ifBlank { item.description }).take(40).ifBlank { "自评项" }
                )
                val draft = drafts[item.id]
                val text = buildString {
                    appendLine("项目：${item.shortDesc}")
                    appendLine("说明：${item.description}")
                    appendLine("维度：${category.title}")
                    appendLine("分值：${formatSelfEvalScore(draft?.score ?: item.score)} / ${formatSelfEvalScore(item.itemMaxScore)}")
                    if (draft?.mark?.isNotBlank() == true) appendLine("申报说明：${draft.mark}")
                    if (draft?.journalName?.isNotBlank() == true) appendLine("期刊/成果：${draft.journalName}")
                    if (draft?.laborHours != null) appendLine("劳育工时：${draft.laborHours}")
                    appendLine("学校状态：${if (draft == null) "未填写草稿" else "草稿已保存"}")
                }
                output.putNextEntry(ZipEntry("$itemDir/说明.txt"))
                output.write(text.toByteArray(Charsets.UTF_8))
                output.closeEntry()

                draft?.imageUris?.forEachIndexed { imageIndex, raw ->
                    val uri = Uri.parse(raw)
                    val name = displayName(context, uri).ifBlank { "image_${imageIndex + 1}.jpg" }
                    val entryName = "$itemDir/图片/${imageIndex + 1}_${sanitizeScsName(name)}"
                    val bytes = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }.getOrNull() ?: return@forEachIndexed
                    output.putNextEntry(ZipEntry(entryName))
                    output.write(bytes)
                    output.closeEntry()
                }
            }
        }
    }
    return zipFile
}

fun shareScsZip(context: Context, file: File) {
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull() ?: return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "导出第二课堂材料"))
    }
}

private fun displayName(context: Context, uri: Uri): String {
    if (uri.scheme == "file") return File(uri.path.orEmpty()).name
    return runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull().orEmpty()
}

private fun sanitizeScsName(raw: String): String = raw
    .replace(Regex("""[\\/:*?"<>|\s]+"""), "_")
    .trim('_', '.')
    .take(60)

private fun formatSelfEvalScore(value: Double?): String =
    value?.let {
        if (it % 1.0 == 0.0) it.toInt().toString()
        else String.format(Locale.CHINA, "%.1f", it)
    } ?: "—"

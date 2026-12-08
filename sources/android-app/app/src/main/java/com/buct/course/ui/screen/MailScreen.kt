package com.buct.course.ui.screen

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.mail.MailAttachment
import com.buct.course.toolbox.mail.MailClient
import com.buct.course.toolbox.mail.MailDownloadedFile
import com.buct.course.toolbox.mail.MailMessageDetail
import com.buct.course.toolbox.mail.MailMessageSummary
import com.buct.course.toolbox.mail.MailSnapshot
import com.buct.course.toolbox.withToolboxSso
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 校内邮箱原生页：收件箱、未读、正文与附件列表。
 *
 * 只读：打开邮件会同步已读状态；不在这里做删除/移动，避免误触。
 */
@Composable
fun MailScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<MailSnapshot?>(null) }
    var mailClient by remember { mutableStateOf<MailClient?>(null) }
    var detail by remember { mutableStateOf<MailMessageDetail?>(null) }
    var renderedHtml by remember { mutableStateOf("") }
    var mailBaseUrl by remember { mutableStateOf("https://mail.buct.edu.cn") }
    var mailCookieHeader by remember { mutableStateOf("") }
    var linkUrl by remember { mutableStateOf<String?>(null) }
    var downloadingPartId by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadingDetail by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        loading = true
        error = null
        runCatching {
            val client = MailClient()
            withToolboxSso(
                context = context,
                username = manager.studentId.ifBlank { manager.username },
                password = manager.accountPassword,
                importCookies = client::importSidPortalCookies,
                authenticateWithSso = client::authenticateWithSso,
                loginWithSidCredentials = client::loginWithSidCredentials,
                exportCookies = client::exportSidPortalCookieHeader
            ) { client.fetchFullSnapshot(pageSize = 30) }.also { mailClient = client }
        }.onSuccess { snapshot = it }
            .onFailure { error = it.message ?: "校内邮箱加载失败" }
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    LaunchedEffect(snapshot) {
        val data = snapshot ?: return@LaunchedEffect
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = "mail",
            primary = "${data.unreadTotal} 封",
            secondary = "未读 · 收件箱 ${data.inboxTotal} 封"
        )
    }

    fun open(item: MailMessageSummary) {
        if (loadingDetail) return
        loadingDetail = true
        error = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val client = mailClient ?: throw IllegalStateException("邮箱会话已过期，请返回后刷新")
                    val loaded = client.readMessage(item.id)
                    runCatching { client.setMessageRead(item.id, true) }
                    val html = buildMailHtml(context, client, loaded)
                    Triple(loaded, html, client)
                }.also { (_, _, client) ->
                    snapshot = snapshot?.let { current ->
                        current.copy(inboxMessages = current.inboxMessages.map { message ->
                            if (message.id == item.id) message.copy(isRead = true) else message
                        })
                    }
                    mailBaseUrl = client.currentMailBaseUrl()
                    mailCookieHeader = client.exportMailCookieHeader()
                }
            }.onSuccess { (loaded, html, _) ->
                detail = loaded
                renderedHtml = html
            }
                .onFailure {
                    android.util.Log.e("MailScreen", "open message ${item.id} failed", it)
                    error = it.message ?: it.cause?.message ?: it.javaClass.simpleName
                }
            loadingDetail = false
        }
    }

    fun downloadAttachment(attachment: MailAttachment) {
        if (downloadingPartId != null) return
        val message = detail ?: return
        val client = mailClient ?: run {
            error = "邮箱会话已过期，请返回后刷新"
            return
        }
        downloadingPartId = attachment.partId
        error = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    client.downloadAttachment(
                        messageId = message.id,
                        attachment = attachment,
                        cacheRootDir = File(context.cacheDir, "mail_attachments")
                    )
                }
            }.onSuccess { downloaded ->
                Toast.makeText(context, "已下载 ${downloaded.fileName}", Toast.LENGTH_SHORT).show()
                openDownloadedFile(context, downloaded)
            }.onFailure {
                error = "附件下载失败：${it.message ?: it.javaClass.simpleName}"
            }
            downloadingPartId = null
        }
    }

    BackHandler(enabled = linkUrl != null) { linkUrl = null }
    if (linkUrl != null) {
        MailLinkScreen(url = linkUrl!!, onBack = { linkUrl = null })
        return
    }

    BackHandler(enabled = detail != null) { detail = null }

    if (detail != null) {
        val message = detail!!
        GlassPageScaffold(
            title = "邮件详情",
            subtitle = message.fromList.firstOrNull().orEmpty(),
            onBack = { detail = null }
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
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                ToolboxCard {
                    Text(
                        text = message.subject.ifBlank { "(无主题)" },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 30.sp
                    )
                    Spacer(Modifier.size(8.dp))
                    MailPartyBlock("发件人", message.fromList)
                    if (message.toList.isNotEmpty()) {
                        Spacer(Modifier.size(10.dp))
                        MailPartyBlock("收件人", message.toList)
                    }
                    Spacer(Modifier.size(8.dp))
                    ToolboxInfoRow("时间", message.sentDate.ifBlank { "—" })
                }
                ToolboxCard {
                    if (renderedHtml.isNotBlank()) {
                        MailBodyWebView(
                            html = renderedHtml,
                            baseUrl = mailBaseUrl,
                            cookieHeader = mailCookieHeader,
                            onOpenLink = { linkUrl = it }
                        )
                    } else {
                        Text(
                            text = message.textContent.ifBlank { "正文为空。" },
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 24.sp
                        )
                    }
                }
                if (message.attachments.isNotEmpty()) {
                    ToolboxSectionTitle("附件", "${message.attachments.size} 个")
                    message.attachments.forEach { attachment ->
                        val downloading = downloadingPartId == attachment.partId
                        ToolboxCard(
                            modifier = Modifier.clickable(enabled = !downloading) {
                                downloadAttachment(attachment)
                            }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.AttachFile,
                                    contentDescription = null,
                                    tint = Color(0xFF0A84FF),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.size(8.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = attachment.filename.ifBlank { "附件" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = formatMailAttachmentBytes(attachment.sizeBytes),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    text = if (downloading) "下载中…" else "下载并打开",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color(0xFF0A84FF)
                                )
                            }
                        }
                    }
                }
                error?.let { ToolboxErrorCard(it) }
            }
        }
        return
    }

    GlassPageScaffold(
        title = "校内邮箱",
        subtitle = "收件箱与未读邮件",
        onBack = onBack,
        actions = {
            if (loading || loadingDetail) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "刷新邮箱", onClick = {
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
                    bottom = padding.calculateBottomPadding() + 96.dp
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            error?.let { ToolboxErrorCard(it) }
            val data = snapshot
            if (data == null) {
                if (loading) ToolboxLoadingCard("正在登录校内邮箱并同步收件箱…")
                else ToolboxEmptyCard("暂无邮箱数据。请点右上角刷新重试。")
            } else {
                ToolboxCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.MailOutline,
                            contentDescription = null,
                            tint = Color(0xFF0A84FF),
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(Modifier.size(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = data.account.displayEmail.ifBlank {
                                    data.account.email.ifBlank { "校内邮箱" }
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = data.account.orgName.ifBlank { "北京化工大学" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    ToolboxInfoRow("收件箱", "${data.inboxTotal} 封")
                    ToolboxInfoRow(
                        "未读",
                        "${data.unreadTotal} 封",
                        if (data.unreadTotal > 0) Color(0xFFFF453A) else Color(0xFF34C759)
                    )
                }

                ToolboxSectionTitle("收件箱", "${data.inboxMessages.size} 封")
                if (data.inboxMessages.isEmpty()) {
                    ToolboxEmptyCard("收件箱为空。")
                } else {
                    data.inboxMessages.forEach { message ->
                        MailRow(message, onClick = { open(message) })
                    }
                }
            }
        }
    }
}

@Composable
private fun MailRow(message: MailMessageSummary, onClick: () -> Unit) {
    ToolboxCard(modifier = Modifier.clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!message.isRead) {
                ToolboxBadge("未读", Color(0xFFFF453A))
                Spacer(Modifier.size(6.dp))
            }
            Text(
                text = message.fromName.ifBlank { message.fromAddress.ifBlank { "未知发件人" } },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = formatMailDate(message.receivedDate.ifBlank { message.sentDate }),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = message.subject.ifBlank { "(无主题)" },
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (message.isRead) FontWeight.Medium else FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (message.summary.isNotBlank()) {
            Text(
                text = message.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 18.sp
            )
        }
        if (message.hasAttachments) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.AttachFile,
                    contentDescription = null,
                    tint = Color(0xFF0A84FF),
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.size(4.dp))
                Text(
                    text = "${message.attachments.size} 个附件",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF0A84FF)
                )
            }
        }
    }
}

private data class MailParty(val name: String, val address: String)

private fun parseMailParty(raw: String): MailParty {
    val trimmed = raw.trim().trim('"')
    val match = Regex("""^(.*?)\s*<([^>]+)>""").find(trimmed)
    if (match != null) {
        val name = match.groupValues[1].trim().trim('"')
        val address = match.groupValues[2].trim()
        return MailParty(
            name = name.ifBlank { address.substringBefore('@') },
            address = address
        )
    }
    return MailParty(
        name = trimmed.substringBefore('@').ifBlank { "未知联系人" },
        address = trimmed
    )
}

@Composable
private fun MailPartyBlock(label: String, rawList: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        rawList.take(4).forEach { raw ->
            val party = parseMailParty(raw)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = party.name.take(1).ifBlank { "邮" },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(Modifier.size(9.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = party.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (party.address.isNotBlank() && party.address != party.name) {
                        Text(
                            text = party.address,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        if (rawList.size > 4) {
            Text(
                text = "等 ${rawList.size} 人",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun formatMailDate(raw: String): String {
    if (raw.isBlank()) return ""
    return runCatching {
        val parser = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        val date = parser.parse(raw) ?: return raw
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(date)
    }.getOrDefault(raw)
}

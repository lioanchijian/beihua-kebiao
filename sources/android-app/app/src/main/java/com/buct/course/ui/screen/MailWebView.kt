package com.buct.course.ui.screen

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.buct.course.toolbox.mail.MailClient
import com.buct.course.toolbox.mail.MailDownloadedFile
import com.buct.course.toolbox.mail.MailMessageDetail
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private const val MAIL_INLINE_MAX_BYTES = 12L * 1024L * 1024L

/**
 * 把邮件 HTML 处理成 WebView 可离线打开的页面：
 * - 正文里的 cid: 内嵌图片先走 MailClient 下载，再转成 data:image/...;base64；
 * - 注入窄屏 CSS，图片限宽、链接高亮；
 * - 纯文本邮件退化为 <pre>。
 */
suspend fun buildMailHtml(
    context: Context,
    client: MailClient,
    detail: MailMessageDetail
): String = withContext(Dispatchers.IO) {
    var html = detail.htmlContent.trim()
    if (html.isBlank()) {
        html = "<pre>${escapeHtml(detail.textContent.ifBlank { "正文为空。" })}</pre>"
    } else {
        val cacheRoot = File(context.cacheDir, "mail_inline")
        detail.attachments
            .filter { it.inlined && it.contentId.isNotBlank() }
            .take(16)
            .forEach { attachment ->
                val cid = attachment.contentId.trim().removePrefix("<").removeSuffix(">")
                if (cid.isBlank() || !html.contains("cid:$cid", ignoreCase = true)) return@forEach
                runCatching {
                    val downloaded = client.downloadAttachment(detail.id, attachment, cacheRoot)
                    val file = File(downloaded.filePath)
                    if (!file.exists() || file.length() <= 0L || file.length() > MAIL_INLINE_MAX_BYTES) {
                        return@runCatching
                    }
                    val mime = downloaded.mimeType.ifBlank {
                        attachment.contentType.ifBlank { "image/png" }
                    }
                    val base64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                    html = html.replace(
                        "cid:$cid",
                        "data:$mime;base64,$base64",
                        ignoreCase = true
                    )
                }
            }
    }
    val css = """
        <meta name="viewport" content="width=device-width, initial-scale=1.0">
        <style>
          html, body { margin:0; padding:0; background:#ffffff; color:#1c1c1e; }
          body { font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;
                 font-size:15px; line-height:1.65; padding:14px; word-break:break-word; }
          img { max-width:100% !important; height:auto !important; }
          table { max-width:100% !important; border-collapse:collapse; }
          td, th { word-break:break-word; }
          a { color:#0A84FF !important; text-decoration:underline !important; font-weight:600 !important; }
          pre { white-space:pre-wrap; word-break:break-word;
                font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif; margin:0; }
          blockquote { border-left:3px solid #d1d1d6; margin:8px 0; padding-left:10px; color:#636366; }
        </style>
    """.trimIndent()
    if (html.contains("</head>", ignoreCase = true)) {
        html.replaceFirst("</head>", "$css</head>", ignoreCase = true)
    } else {
        "<!doctype html><html><head>$css</head><body>$html</body></html>"
    }
}

private fun escapeHtml(text: String): String = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MailBodyWebView(
    html: String,
    baseUrl: String,
    cookieHeader: String,
    onOpenLink: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    AndroidView(
        modifier = modifier
            .fillMaxWidth()
            .height(560.dp),
        factory = { ctx ->
            WebView(ctx).apply {
                webView = this
                settings.javaScriptEnabled = false
                settings.domStorageEnabled = true
                settings.loadsImagesAutomatically = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                settings.builtInZoomControls = false
                settings.displayZoomControls = false
                settings.setSupportZoom(false)
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                isNestedScrollingEnabled = true
                overScrollMode = View.OVER_SCROLL_NEVER
                setBackgroundColor(android.graphics.Color.WHITE)
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN ->
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    false
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest
                    ): Boolean = handleMailUrl(context, request.url.toString(), onOpenLink)

                    @Deprecated("兼容旧 WebView")
                    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                        handleMailUrl(context, url, onOpenLink)
                }
                installMailCookies(baseUrl, cookieHeader)
                // AndroidView 首次组合后还会走一次 update；先记下 html，避免重复 load 造成白屏闪烁。
                tag = html
                loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
            }
        },
        update = { view ->
            if (view.tag != html) {
                view.tag = html
                installMailCookies(baseUrl, cookieHeader)
                view.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
            }
        }
    )
    DisposableEffect(Unit) {
        onDispose {
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }
}

@Composable
fun MailLinkScreen(url: String, onBack: () -> Unit) {
    val context = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    GlassPageScaffold(
        title = "网页",
        subtitle = Uri.parse(url).host.orEmpty(),
        onBack = onBack
    ) { padding ->
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = padding.calculateTopPadding(),
                    bottom = padding.calculateBottomPadding()
                ),
            factory = { ctx ->
                WebView(ctx).apply {
                    webView = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest
                        ): Boolean {
                            val target = request.url.toString()
                            if (target.startsWith("mailto:")) {
                                openMailTo(context, target)
                                return true
                            }
                            return false
                        }
                    }
                    loadUrl(url)
                }
            }
        )
    }
    DisposableEffect(Unit) {
        onDispose {
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }
}

private fun handleMailUrl(
    context: Context,
    url: String,
    onOpenLink: (String) -> Unit
): Boolean {
    return when {
        url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true) -> {
            onOpenLink(url)
            true
        }
        url.startsWith("mailto:", ignoreCase = true) -> {
            openMailTo(context, url)
            true
        }
        else -> false
    }
}

private fun openMailTo(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(url)))
    }.onFailure {
        Toast.makeText(context, "没有可用的邮件应用", Toast.LENGTH_SHORT).show()
    }
}

private fun installMailCookies(baseUrl: String, cookieHeader: String) {
    if (cookieHeader.isBlank()) return
    val manager = CookieManager.getInstance()
    manager.setAcceptCookie(true)
    val hosts = linkedSetOf(
        runCatching { Uri.parse(baseUrl).host }.getOrNull(),
        "mailh.qiye.163.com",
        "mail.buct.edu.cn"
    ).filterNotNull().filter { it.isNotBlank() }
    cookieHeader.split(';').forEach { part ->
        val pair = part.trim()
        if (pair.isBlank() || !pair.contains('=')) return@forEach
        hosts.forEach { host ->
            manager.setCookie("https://$host", pair)
        }
    }
    manager.flush()
}

fun openDownloadedFile(context: Context, downloaded: MailDownloadedFile) {
    val file = File(downloaded.filePath)
    if (!file.exists()) {
        Toast.makeText(context, "附件文件已不存在，请重新下载", Toast.LENGTH_SHORT).show()
        return
    }
    val mime = downloaded.mimeType.ifBlank {
        val extension = file.extension.lowercase(Locale.ROOT)
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrElse {
        Toast.makeText(context, "附件已下载，但无法生成打开链接：${it.message}", Toast.LENGTH_LONG).show()
        return
    }
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "打开 ${downloaded.fileName}"))
    }.onFailure {
        Toast.makeText(
            context,
            "附件已保存到 ${downloaded.filePath}，但没有可打开该类型的应用",
            Toast.LENGTH_LONG
        ).show()
    }
}

fun formatMailAttachmentBytes(bytes: Long): String {
    if (bytes <= 0) return "—"
    val kb = 1024.0
    val mb = kb * 1024
    return when {
        bytes >= mb -> String.format(Locale.CHINA, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.CHINA, "%.1f KB", bytes / kb)
        else -> "$bytes B"
    }
}

package com.buct.course.ui.screen

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.withToolboxSso
import com.buct.course.toolbox.theol.TheolClient
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 北化在线页面容器：复用工具箱 SSO Cookie，作业提交、测验和资料阅读都在 App 内完成。
 * 只接管 course.buct.edu.cn；外域链接仍交给系统浏览器，避免把第三方页面塞进登录态 WebView。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TheolWebScreen(
    title: String,
    url: String,
    courseLid: String? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var cookiesReady by remember(url) { mutableStateOf(false) }
    var loading by remember(url) { mutableStateOf(true) }
    var progress by remember(url) { mutableStateOf(0) }
    var error by remember(url) { mutableStateOf<String?>(null) }
    var fileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val callback = fileCallback
        fileCallback = null
        callback?.onReceiveValue(
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        )
    }

    LaunchedEffect(url) {
        val cookieResult = withContext(Dispatchers.IO) {
            runCatching {
                val client = TheolClient()
                withToolboxSso(
                    context = context,
                    username = manager.studentId.ifBlank { manager.username },
                    password = manager.accountPassword,
                    importCookies = { client.importCookies("course.buct.edu.cn", it) },
                    authenticateWithSso = { client.ensureSessionActive(forceSso = false) },
                    loginWithSidCredentials = { user, chars -> client.loginWithCredentials(user, chars) },
                    exportCookies = { client.exportCookieHeader("course.buct.edu.cn") },
                    fetch = {
                        // 先进入一次课程主页，让 MEOL 在当前 JSESSIONID 上记录课程上下文，
                        // 否则直接打开 write.jsp 只会显示只读的任务详情。
                        if (!courseLid.isNullOrBlank()) {
                            runCatching { client.fetchCourseUnits(courseLid) }
                        }
                        client.exportCookieHeader("course.buct.edu.cn")
                    }
                )
            }
        }
        cookieResult.onSuccess { header ->
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            header.split(';').mapNotNull { part ->
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq <= 0) null else trimmed.substring(0, eq).trim() to trimmed.substring(eq + 1).trim()
            }.filter { it.second.isNotBlank() }.forEach { (name, value) ->
                val cookie = "$name=$value"
                cookieManager.setCookie("https://course.buct.edu.cn/meol/", "$cookie; path=/meol")
                cookieManager.setCookie("https://course.buct.edu.cn/", "$cookie; path=/")
                if (name == "_zte_cid_") {
                    cookieManager.setCookie(
                        "https://course.buct.edu.cn/",
                        "$cookie; domain=.buct.edu.cn; path=/"
                    )
                }
            }
            cookieManager.flush()
            cookiesReady = true
        }.onFailure {
            error = it.message ?: "北化在线登录态失效，请在页面里重新登录"
            cookiesReady = true
        }
    }

    LaunchedEffect(cookiesReady, url, courseLid) {
        if (cookiesReady) {
            val referer = courseLid?.takeIf { it.isNotBlank() }?.let {
                "https://course.buct.edu.cn/meol/jpk/course/layout/newpage/index.jsp?courseId=$it"
            }
            webView?.loadUrl(url, if (referer == null) emptyMap() else mapOf("Referer" to referer))
        }
    }

    BackHandler(enabled = webView?.canGoBack() == true) {
        webView?.goBack()
    }

    GlassPageScaffold(
        title = title,
        subtitle = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("course.buct.edu.cn"),
        onBack = onBack
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding(), bottom = 92.dp)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.allowFileAccess = true
                        settings.allowContentAccess = true
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest
                            ): Boolean {
                                val target = request.url
                                val host = target.host.orEmpty()
                                if (target.scheme == "http" || target.scheme == "https") {
                                    if (host == "buct.edu.cn" || host.endsWith(".buct.edu.cn")) return false
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, target)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                    return true
                                }
                                return runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, target)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                    true
                                }.getOrDefault(false)
                            }

                            override fun onPageFinished(view: WebView, pageUrl: String) {
                                loading = false
                                progress = 100
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress
                                if (newProgress >= 100) loading = false
                            }

                            override fun onShowFileChooser(
                                webView: WebView,
                                callback: ValueCallback<Array<Uri>>,
                                params: WebChromeClient.FileChooserParams
                            ): Boolean {
                                fileCallback?.onReceiveValue(null)
                                fileCallback = callback
                                return runCatching {
                                    filePicker.launch(params.createIntent())
                                    true
                                }.getOrElse {
                                    fileCallback = null
                                    false
                                }
                            }
                        }
                        setDownloadListener { downloadUrl, _, _, _, _ ->
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                },
                update = { view ->
                    webView = view
                }
            )

            if (loading) {
                LinearProgressIndicator(
                    progress = { if (progress in 1..99) progress / 100f else 0f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                )
            }
            if (!cookiesReady) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
            error?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(PagePadding)
                )
            }
        }
    }
}

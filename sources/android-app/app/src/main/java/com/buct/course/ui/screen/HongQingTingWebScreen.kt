package com.buct.course.ui.screen

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding

/**
 * 学校健康云“飞翔的红蜻蜓”H5 跑步页。
 *
 * 仅作为跑步与定位的官方运行入口；工具箱本身不伪造或上传跑步数据。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HongQingTingWebScreen(
    url: String,
    cookieHeader: String,
    autoFillUser: String,
    onBack: () -> Unit
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    val context = LocalContext.current
    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            locationLauncher.launch(
                arrayOf(
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    fun goBack() {
        val view = webView
        if (view != null && view.canGoBack()) view.goBack() else onBack()
    }

    BackHandler { goBack() }

    GlassPageScaffold(
        title = "飞翔的红蜻蜓",
        subtitle = "阳光跑 · 健康云",
        onBack = { goBack() },
        actions = {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(end = 4.dp),
                    strokeWidth = 2.dp
                )
            }
        }
    ) { padding ->
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = PagePadding,
                    end = PagePadding,
                    top = padding.calculateTopPadding() + 4.dp,
                    bottom = padding.calculateBottomPadding() + 8.dp
                ),
            factory = { context ->
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.loadsImagesAutomatically = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    settings.setGeolocationEnabled(true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            android.util.Log.d("TyglH5", "web start $url")
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            loading = false
                            if (autoFillUser.isNotBlank() && url?.contains("/app/") == true &&
                                !url.contains("main.php")
                            ) {
                                val safeUser = autoFillUser.replace("'", "")
                                view?.evaluateJavascript(
                                    "(function(){var e=document.getElementById('userno');" +
                                        "if(e&&!e.value){e.value='$safeUser';" +
                                        "e.dispatchEvent(new Event('input',{bubbles:true}));}})()",
                                    null
                                )
                            }
                            android.util.Log.d(
                                "TyglH5",
                                "web finish url=$url title=${view?.title} " +
                                    "cookieNames=" + CookieManager.getInstance()
                                    .getCookie("https://tygl.buct.edu.cn").orEmpty()
                                    .split(';').mapNotNull {
                                        it.substringBefore('=').trim().ifBlank { null }
                                    }.joinToString(",")
                            )
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onGeolocationPermissionsShowPrompt(
                            origin: String?,
                            callback: android.webkit.GeolocationPermissions.Callback?
                        ) {
                            callback?.invoke(origin, true, false)
                        }
                    }
                    if (cookieHeader.isBlank()) clearTyglCookies() else installTyglCookies(cookieHeader)
                    loadUrl(url)
                    webView = this
                }
            },
            update = { view ->
                if (cookieHeader.isNotBlank()) installTyglCookies(cookieHeader)
                if (view.url != url && !view.canGoBack()) view.loadUrl(url)
            }
        )
    }
}

private fun installTyglCookies(cookieHeader: String) {
    if (cookieHeader.isBlank()) return
    val manager = CookieManager.getInstance()
    manager.setAcceptCookie(true)
    val host = runCatching { Uri.parse("https://tygl.buct.edu.cn").host }.getOrNull()
        ?: "tygl.buct.edu.cn"
    cookieHeader.split(';').forEach { part ->
        val pair = part.trim()
        if (pair.isBlank() || !pair.contains('=')) return@forEach
        manager.setCookie("https://$host", pair)
    }
    manager.flush()
}

/** 清除 tygl 域旧会话，避免残留的失效 PHPSESSID 让学校页返回 ACCESS DENIED。 */
private fun clearTyglCookies() {
    val manager = CookieManager.getInstance()
    manager.setAcceptCookie(true)
    val url = "https://tygl.buct.edu.cn"
    manager.getCookie(url).orEmpty().split(';').forEach { part ->
        val name = part.substringBefore('=').trim()
        if (name.isNotBlank()) {
            manager.setCookie(url, "$name=; Max-Age=0; Path=/")
        }
    }
    manager.flush()
}

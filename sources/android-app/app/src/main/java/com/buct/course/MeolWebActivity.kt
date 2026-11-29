package com.buct.course

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.theme.CourseSelectorTheme

/** 北化在线的课程/作业外部页面：带上已登录 Cookie，用户可直接在网页里看资料或提交作业。 */
class MeolWebActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        val cookie = intent.getStringExtra(EXTRA_COOKIE).orEmpty()
        if (cookie.isNotBlank()) {
            val manager = CookieManager.getInstance()
            manager.setAcceptCookie(true)
            cookie.split("; ").forEach { pair ->
                val name = pair.substringBefore('=')
                val value = pair.substringAfter('=', "")
                if (name.isNotBlank()) {
                    manager.setCookie("https://course.buct.edu.cn", "$name=$value; path=/")
                }
            }
            manager.flush()
        }
        setContent {
            CourseSelectorTheme {
                GlassPageScaffold(
                    title = "北化在线",
                    subtitle = "课程资料 · 作业提交",
                    onBack = { finish() }
                ) { padding ->
                    AndroidView(
                        factory = { context ->
                            WebView(context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webViewClient = WebViewClient()
                                loadUrl(url)
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                    )
                }
            }
        }
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_COOKIE = "cookie"

        fun launch(context: Context, url: String, cookie: String) {
            context.startActivity(
                Intent(context, MeolWebActivity::class.java).apply {
                    putExtra(EXTRA_URL, url)
                    putExtra(EXTRA_COOKIE, cookie)
                }
            )
        }
    }
}
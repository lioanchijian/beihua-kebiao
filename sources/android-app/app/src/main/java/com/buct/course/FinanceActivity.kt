package com.buct.course

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.buct.course.manager.AppThemeCoordinator
import com.buct.course.ui.route.FinanceRoute
import com.buct.course.ui.system.GlassWindowHost
import com.buct.course.ui.theme.CourseSelectorTheme

/** 财务查询独立页：收入、缴费与学籍，统一认证自动登录。 */
class FinanceActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppThemeCoordinator.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CourseSelectorTheme {
                GlassWindowHost {
                    FinanceRoute(onBack = { finish() })
                }
            }
        }
    }
}

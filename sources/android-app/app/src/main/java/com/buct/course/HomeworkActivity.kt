package com.buct.course

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.buct.course.manager.AppThemeCoordinator
import com.buct.course.manager.UserManager
import com.buct.course.ui.route.HomeworkRoute
import com.buct.course.ui.system.GlassWindowHost
import com.buct.course.ui.theme.CourseSelectorTheme

/** 工具箱「作业与 DDL」独立页：待交作业、在线测验与课程资料入口。 */
class HomeworkActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppThemeCoordinator.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UserManager.getInstance().init(this)
        setContent {
            CourseSelectorTheme {
                GlassWindowHost {
                    HomeworkRoute(onBack = { finish() })
                }
            }
        }
    }

    companion object {
        fun launch(context: Context) {
            context.startActivity(Intent(context, HomeworkActivity::class.java))
        }
    }
}

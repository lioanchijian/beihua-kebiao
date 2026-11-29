package com.buct.course

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.buct.course.manager.UserManager
import com.buct.course.ui.screen.EmptyClassroomContent
import com.buct.course.ui.system.GlassWindowHost
import com.buct.course.ui.theme.CourseSelectorTheme

/** 空闲教室的独立页面：从课表空格子或工作台进入，返回手势直接回到原页面。 */
class EmptyClassroomActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UserManager.getInstance().init(this)
        val semester = intent.getStringExtra(EXTRA_SEMESTER).orEmpty()
        val week = intent.getIntExtra(EXTRA_WEEK, 1)
        val day = intent.getIntExtra(EXTRA_DAY, 1)
        val period = intent.getIntExtra(EXTRA_PERIOD, 1)
        val allowTimeSwitch = intent.getBooleanExtra(EXTRA_ALLOW_TIME_SWITCH, false)
        val initialCampusId = intent.getIntExtra(EXTRA_INITIAL_CAMPUS_ID, 2)
        setContent {
            CourseSelectorTheme {
                GlassWindowHost {
                    EmptyClassroomContent(
                        semester = semester,
                        week = week,
                        day = day,
                        period = period,
                        allowTimeSwitch = allowTimeSwitch,
                        initialCampusId = initialCampusId,
                        onBack = { finish() }
                    )
                }
            }
        }
    }

    companion object {
        private const val EXTRA_SEMESTER = "semester"
        private const val EXTRA_WEEK = "week"
        private const val EXTRA_DAY = "day"
        private const val EXTRA_PERIOD = "period"
        private const val EXTRA_ALLOW_TIME_SWITCH = "allow_time_switch"
        private const val EXTRA_INITIAL_CAMPUS_ID = "initial_campus_id"

        fun launch(
            context: Context,
            semester: String,
            week: Int,
            day: Int,
            period: Int,
            allowTimeSwitch: Boolean = false,
            initialCampusId: Int = 2
        ) {
            context.startActivity(
                Intent(context, EmptyClassroomActivity::class.java).apply {
                    putExtra(EXTRA_SEMESTER, semester)
                    putExtra(EXTRA_WEEK, week)
                    putExtra(EXTRA_DAY, day)
                    putExtra(EXTRA_PERIOD, period)
                    putExtra(EXTRA_ALLOW_TIME_SWITCH, allowTimeSwitch)
                    putExtra(EXTRA_INITIAL_CAMPUS_ID, initialCampusId)
                }
            )
        }
    }
}
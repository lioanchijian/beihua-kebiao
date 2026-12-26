package com.buct.course.schedule

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

object CourseReminderNavigation {
    var requestedId by mutableStateOf<String?>(null)
        private set
    var gradesRevision by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    var openGrades by mutableStateOf(false)
        private set
    fun consumeGrades() { openGrades = false }
    fun accept(intent: Intent?) {
        if (intent?.action == com.buct.course.service.GradeAlerts.ACTION) {
            gradesRevision++
            openGrades = true
            requestedId = null
        }
        intent?.getStringExtra(ScheduleReminderScheduler.EXTRA_REMINDER_ID)?.takeIf { it.isNotBlank() }?.let { requestedId = it }
    }
    fun consume() { requestedId = null }
}

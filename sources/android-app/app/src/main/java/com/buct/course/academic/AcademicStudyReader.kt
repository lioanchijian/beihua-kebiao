package com.buct.course.academic

import java.util.Calendar

internal object AcademicStudyReader {
    fun calendarTerm(): AcademicTerm {
        val now = Calendar.getInstance()
        val year = now.get(Calendar.YEAR)
        val month = now.get(Calendar.MONTH)
        val start = if (month >= Calendar.AUGUST) year else year - 1
        val semester = if (month >= Calendar.AUGUST || month < Calendar.FEBRUARY) 1 else 2
        return AcademicTerm("$start-${start + 1}-$semester")
    }
}

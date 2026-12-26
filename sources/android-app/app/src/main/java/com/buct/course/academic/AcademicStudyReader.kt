package com.buct.course.academic

import com.buct.course.schedule.ScheduleDates

internal object AcademicStudyReader {
    /** 按北化校历判断当前学期：第一学期 → 第二学期（3 月 1 日）→ 小学期（7 月 12 日开始）。 */
    fun calendarTerm(): AcademicTerm = AcademicTerm(ScheduleDates.currentTermId())
}

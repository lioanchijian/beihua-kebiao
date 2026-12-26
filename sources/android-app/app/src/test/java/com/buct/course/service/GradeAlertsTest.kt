package com.buct.course.service

import com.buct.course.ui.screen.GradeItemUi
import org.junit.Assert.*
import org.junit.Test

class GradeAlertsTest {
    private val first = GradeItemUi("甲", "0", "1", "0", "", courseCode = "A")
    private val second = first.copy(courseName = "乙", grade = "合格", courseCode = "B")

    @Test fun existingGradesAreSilentAndOnlyNewCoursesCount() {
        val baseline = publishedKeys(listOf(first, second.copy(grade = "未公布")))
        assertEquals(1, baseline.size)
        assertEquals(0, newlyPublished(null, baseline))
        val next = publishedKeys(listOf(second, first.copy(grade = "90"), second.copy(detail = "补全")))
        assertEquals(1, newlyPublished(baseline, next))
        assertEquals(0, newlyPublished(baseline + next, next))
    }

    @Test fun temporaryMissingGradesDoNotResetTheBaseline() {
        val baseline = publishedKeys(listOf(first, second))
        val partial = publishedKeys(listOf(second))
        assertEquals(0, newlyPublished(baseline, partial))
        assertEquals(0, newlyPublished(baseline + partial, publishedKeys(listOf(second, first))))
    }
}

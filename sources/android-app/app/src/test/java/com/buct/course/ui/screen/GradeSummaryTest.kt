package com.buct.course.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Test

class GradeSummaryTest {
    private fun grade(credits: String, gpa: String) = GradeItemUi("课程", "85", credits, gpa, "")

    @Test fun missingSchoolGradePointsAreNotReportedAsZero() {
        assertEquals("3.67", semesterAverageGpa(listOf(grade("2", ""), grade("3", "--"))))
    }

    @Test fun missingGradePointsUseThePublishedScore() {
        assertEquals("3.53", semesterAverageGpa(listOf(grade("1", "4"), grade("3", "3"), grade("8", ""))))
    }

    @Test fun aReportedZeroGradePointRemainsZero() {
        assertEquals("0.00", semesterAverageGpa(listOf(grade("2", "0"))))
    }

    @Test fun scoresUsePositiveCreditsAndKeepRealZero() {
        val row = grade("1", "3")
        assertEquals("67.50", weightedAverageScore(listOf(row.copy(grade = "0"),
            row.copy(grade = "90", credits = "3"), row.copy(grade = "P"), row.copy(grade = "A"),
            row.copy(courseCode = "PHE100"), row.copy(courseType = "素质教育"), row.copy(credits = "0"),
            row.copy(grade = "101"), row.copy(credits = "NaN"), row.copy(grade = "--"))))
        assertEquals("--", weightedAverageScore(listOf(row.copy(grade = "优"))))
    }
}

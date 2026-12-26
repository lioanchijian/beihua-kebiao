package com.buct.course.schedule

import com.buct.course.manager.AppThemeMode
import com.buct.course.manager.resolveDarkTheme
import org.junit.Assert.*
import org.junit.Test

class ScheduleDomainTest {
    @Test fun chosenDateNormalizesToLocalMondayAcrossMonthAndDstBoundaries() {
        val zone = java.util.TimeZone.getTimeZone("Europe/Berlin")
        listOf(Triple(2026, 2, 31) to "2026-03-30", Triple(2026, 10, 1) to "2026-10-26")
            .forEach { (date, expected) ->
                val chosen = java.util.Calendar.getInstance(zone).apply {
                    clear()
                    set(date.first, date.second, date.third, 19, 45)
                }
                val monday = ScheduleDates.mondayOfWeek(chosen.timeInMillis, zone)
                assertEquals(ScheduleDates.firstMonday(expected, zone)?.timeInMillis, monday.timeInMillis)
                assertEquals(java.util.Calendar.MONDAY, monday.get(java.util.Calendar.DAY_OF_WEEK))
                assertEquals(0, monday.get(java.util.Calendar.HOUR_OF_DAY))
                assertEquals(0, monday.get(java.util.Calendar.MINUTE))
                assertEquals(0, monday.get(java.util.Calendar.SECOND))
            }
    }

    @Test fun themeSelectionOverridesSystemAndUnknownPreferencesFollowSystem() {
        for (system in listOf(false, true)) {
            assertEquals(system, resolveDarkTheme(AppThemeMode.System, system))
            assertFalse(resolveDarkTheme(AppThemeMode.Light, system))
            assertTrue(resolveDarkTheme(AppThemeMode.Dark, system))
        }
        assertEquals(AppThemeMode.System, AppThemeMode.decode(null))
        assertEquals(AppThemeMode.System, AppThemeMode.decode("obsolete"))
        AppThemeMode.entries.forEach { assertEquals(it, AppThemeMode.decode(it.storageValue)) }
    }

    @Test fun mixedParityAndChineseSeparatorsAreSegmentLocal() {
        assertEquals(setOf(1, 2, 3, 4, 6, 8, 10, 12, 14, 15, 16), ScheduleWeeks.parse("1-4周，6-14周（双）、15-16周").weeks)
        assertEquals(setOf(1, 3, 5, 8), ScheduleWeeks.parse("１－５周(单), 8周").weeks)
        listOf("", "待定", "0-4", "4-1", "1-26", "1周,").forEach { assertFalse(it, ScheduleWeeks.parse(it).valid) }
        assertTrue(ScheduleWeeks.parse("待定").visibleIn(6))
    }

    @Test fun identitiesIgnoreListOrderAndEquivalentWeekFormatting() {
        val first = ScheduleIdentity.network("row1", "数学", "王老师", 1, 1, 2, "1-3周")
        assertEquals(first, ScheduleIdentity.network("row1", "数学", "王老师", 1, 1, 2, "1周,2周,3周"))
        assertNotEquals(first, ScheduleIdentity.network("row2", "数学", "王老师", 1, 1, 2, "1-3周"))
        assertNotEquals(first, ScheduleIdentity.network("row1", "数学", "王老师", 3, 1, 2, "1-3周"))
    }

    @Test fun conflictRequiresIntersectingDayPeriodsAndWeeksAndExcludesSelf() {
        val course = ScheduleCourseRecord("one", "数学", "", "", 1, 1, 2, "1-8周(单)")
        val conflicts = scheduleConflicts(course, listOf(course,
            course.copy(id = "touch", startPeriod = 2, endPeriod = 3, weeks = "3-5周"),
            course.copy(id = "later", startPeriod = 3, endPeriod = 4),
            course.copy(id = "even", weeks = "2-8周(双)"),
            course.copy(id = "other-day", day = 2)))
        assertEquals(listOf("touch"), conflicts.map { it.otherId })
        assertEquals(setOf(3, 5), conflicts.single().weeks)
        assertEquals(2, conflicts.single().startPeriod)
        assertEquals(2, conflicts.single().endPeriod)
    }

    @Test fun defaultTermCalendarFollowsThe2026_2027AcademicCalendar() {
        // 校历：第一学期 2026-08-31 ~ 2027-01-17（20 周）；第二学期 2027-03-01 ~ 2027-07-11（19 周）；
        // 暑期育人活动周（小学期）2027-07-12 ~ 07-25（2 周）。
        assertEquals("2026-08-31", ScheduleDates.defaultFirstWeekDate("2026-2027-1"))
        assertEquals("2027-03-01", ScheduleDates.defaultFirstWeekDate("2026-2027-2"))
        assertEquals("2027-07-12", ScheduleDates.defaultFirstWeekDate("2026-2027-3"))
        assertEquals(ScheduleTimeBase(firstWeekDate = "2027-03-01"), ScheduleDates.defaultTimeBase("2026-2027-2"))
        assertNull(ScheduleDates.defaultFirstWeekDate("2026-2027-4"))
        assertNull(ScheduleDates.defaultFirstWeekDate("bad"))
        // 其他学年按惯例推算：距 9/1、3/1 最近的周一，7 月第二个周一
        assertEquals("2025-09-01", ScheduleDates.defaultFirstWeekDate("2025-2026-1"))
        assertEquals("2026-03-02", ScheduleDates.defaultFirstWeekDate("2025-2026-2"))
        assertEquals("2026-07-13", ScheduleDates.defaultFirstWeekDate("2025-2026-3"))
    }

    @Test fun currentTermFollowsTheSchoolCalendarIntoSecondAndSummerTerms() {
        val zone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        fun at(year: Int, month: Int, day: Int): Long = java.util.Calendar.getInstance(zone).apply {
            clear(); set(year, month - 1, day, 9, 0, 0)
        }.timeInMillis
        assertEquals("2026-2027-1", ScheduleDates.currentTermId(at(2027, 1, 10), zone))
        assertEquals("2026-2027-1", ScheduleDates.currentTermId(at(2027, 2, 28), zone))
        assertEquals("2026-2027-2", ScheduleDates.currentTermId(at(2027, 3, 1), zone))
        assertEquals("2026-2027-2", ScheduleDates.currentTermId(at(2027, 7, 11), zone))
        assertEquals("2026-2027-3", ScheduleDates.currentTermId(at(2027, 7, 12), zone))
        assertEquals("2026-2027-3", ScheduleDates.currentTermId(at(2027, 8, 10), zone))
        assertEquals("2027-2028-1", ScheduleDates.currentTermId(at(2027, 8, 30), zone))
    }

    @Test fun termWeeksAndLegacyMigrationWindowMatchTheCalendar() {
        assertEquals(20, ScheduleDates.defaultTermWeeks("2026-2027-1"))
        assertEquals(19, ScheduleDates.defaultTermWeeks("2026-2027-2"))
        assertEquals(2, ScheduleDates.defaultTermWeeks("2026-2027-3"))
        assertTrue(ScheduleDates.dateFallsInTerm("2026-2027-1", "2026-09-01"))
        assertTrue(ScheduleDates.dateFallsInTerm("2026-2027-1", "2027-01-17"))
        assertFalse(ScheduleDates.dateFallsInTerm("2026-2027-1", "2027-01-18"))
        assertFalse(ScheduleDates.dateFallsInTerm("2026-2027-2", "2026-09-01"))
        assertTrue(ScheduleDates.dateFallsInTerm("2026-2027-2", "2027-03-01"))
        assertTrue(ScheduleDates.dateFallsInTerm("2026-2027-3", "2027-07-12"))
        assertFalse(ScheduleDates.dateFallsInTerm("2026-2027-3", "2027-07-26"))
    }

    @Test fun vacationWeeksClampToTheTermsTeachingWeeks() {
        val zone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        fun at(year: Int, month: Int, day: Int): Long = java.util.Calendar.getInstance(zone).apply {
            clear(); set(year, month - 1, day, 9, 0, 0)
        }.timeInMillis
        assertEquals(20, ScheduleDates.weekAtClamped("2026-08-31", at(2027, 2, 28), 20, zone))
        assertEquals(1, ScheduleDates.weekAtClamped("2027-03-01", at(2027, 3, 1), 19, zone))
        assertEquals(2, ScheduleDates.weekAtClamped("2027-07-12", at(2027, 8, 10), 2, zone))
    }

    @Test fun calendarWeekUsesLocalCivilDatesAcrossDaylightSavingBoundaries() {
        val zone = java.util.TimeZone.getTimeZone("Europe/Berlin")
        val later = com.buct.course.schedule.ScheduleDates.date("2026-10-19", 2, zone = zone)!!
        assertEquals(2, ScheduleDates.weekAt("2026-10-19", later.timeInMillis, zone))
        assertNull(ScheduleDates.firstMonday("2026-02-30"))
        assertNull(ScheduleDates.firstMonday("2026-09-08"))
    }
}

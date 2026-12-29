package com.buct.course.ui.screen

import com.buct.course.manager.TrackedCourse
import com.buct.course.manager.isFullClass
import com.buct.course.model.Course
import org.junit.Assert.*
import org.junit.Test

class GrabTaskSelectionTest {
    private val time = "2027/01/04 12:30"

    @Test fun trackingSurvivesSchedulingWithoutCreatingAFakeQueueItem() {
        val selection = GrabTaskSelection(true, "工程软件应用", 0, null)
        assertEquals(1, selection.count)
        assertTrue(selection.canSchedule(time))
        assertFalse(selection.canSchedule(""))
        assertEquals(1, selection.copy(queueSize = 3).count)
        assertFalse(selection.copy(tracking = false).canSchedule(time))
    }

    @Test fun missingTargetCannotSilentlyRunAnotherSelection() {
        val tracking = GrabTaskSelection(true, null, 2, "教学班一")
        assertEquals(0, tracking.count)
        assertFalse(tracking.canSchedule(time))
        val queue = tracking.copy(tracking = false)
        assertEquals(2, queue.count)
        assertTrue(queue.canSchedule(time))
        assertFalse(queue.copy(queueSize = 0).canSchedule(time))
    }

    @Test fun sameTitleDoesNotMixRoundsOrCatalogs() {
        val target = TrackedCourse("KC", "示例课", "R1", "01")
        val row = Course().apply {
            courseId = "KC"
            name = target.name
            _xkkz_id = "R1"
            kklxdm = "01"
        }
        assertTrue(target.matches(row))
        row.classId = "other-teaching-class"
        assertTrue(target.matches(row))
        assertFalse(target.copy(round = "R2").matches(row))
        assertFalse(target.copy(category = "10").matches(row))
        assertFalse(target.copy(id = "other").matches(row))
    }

    @Test fun remainingSeatsMustBeKnownBeforeMarkingFull() {
        val row = Course()
        assertFalse(row.isFullClass())
        row.capacity = 40
        row.selected = 39
        assertFalse(row.isFullClass())
        row.selected = 40
        assertTrue(row.isFullClass())
        row.selected = 41
        assertTrue(row.isFullClass())
        row.completeParams["academic_capacity_known"] = "false"
        assertFalse(row.isFullClass())
        row.completeParams["academic_capacity_known"] = "true"
        row.completeParams["academic_selected_known"] = "false"
        assertFalse(row.isFullClass())
    }
}

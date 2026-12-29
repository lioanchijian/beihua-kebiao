package com.buct.course.manager

import com.buct.course.model.Course

/** 课程组与单个教学班分别由 SmartSelector 的监控目标和队列保存，不再复制成第二份任务。 */
data class TrackedCourse(
    val id: String,
    val name: String,
    val round: String? = null,
    val category: String? = null
) {
    fun matches(course: Course): Boolean {
        val scope = course.completeParams["academic_scope_id"] ?: course._xkkz_id
        val courseId = course.completeParams["academic_course_id"].orEmpty().ifBlank { course.courseId }
        return id.isNotBlank() && id == courseId &&
            (round.isNullOrBlank() || round == scope) &&
            (category.isNullOrBlank() || category == course.kklxdm)
    }

    companion object {
        fun current(selector: SmartSelector = SmartSelector.getInstance()): TrackedCourse? {
            val id = selector.fuzzyMatchCourseId?.takeIf { it.isNotBlank() } ?: return null
            val name = selector.fuzzyMatchCourseName?.takeIf { it.isNotBlank() } ?: return null
            return TrackedCourse(id, name, selector.fuzzyMatchXkkzId, selector.fuzzyMatchKklxdm)
        }
    }
}

/** 未公布容量或尚未加载人数，不应标成已满。 */
internal fun Course.isFullClass(): Boolean =
    capacity > 0 && selected >= capacity &&
        completeParams["academic_capacity_known"] != "false" && completeParams["academic_selected_known"] != "false"

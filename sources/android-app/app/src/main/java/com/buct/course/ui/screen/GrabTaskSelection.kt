package com.buct.course.ui.screen

/** 只描述本次要执行的范围，定时只改变启动时刻。整门课不会伪装成一个教学班加入队列。 */
internal data class GrabTaskSelection(
    val tracking: Boolean,
    val trackedName: String?,
    val queueSize: Int,
    val singleName: String?
) {
    val count: Int get() = when {
        tracking -> if (trackedName.isNullOrBlank()) 0 else 1
        queueSize > 0 -> queueSize
        !singleName.isNullOrBlank() -> 1
        else -> 0
    }

    fun canSchedule(time: String): Boolean =
        time.isNotBlank() && if (tracking) count > 0 else queueSize > 0
}

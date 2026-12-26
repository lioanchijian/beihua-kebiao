package com.buct.course.academic

import com.buct.course.model.SchoolConfig

internal abstract class BaseAcademicAdapter(
    protected val school: SchoolConfig,
    protected val session: AcademicSession,
    protected val transport: AcademicHttpTransport,
    private val system: AcademicSystem
) : AcademicProtocolAdapter, SessionBackedAdapter {
    override fun cookieHeader(): String = session.cookieHeader()
    internal suspend fun <T> inSession(block: suspend () -> T): T = serial(block)
    protected fun check(context: CourseContext) {
        if (context.sessionEpoch != session.epoch) throw AcademicException(AcademicStatus.SESSION_EXPIRED, "Course context belongs to an expired session")
    }

    protected suspend fun <T> serial(block: suspend () -> T): T =
        if (system.serial) session.withProtocolLock(block) else block()

}

internal suspend fun <T> AcademicProtocolAdapter.inSession(block: suspend () -> T): T =
    if (this is BaseAcademicAdapter) inSession(block) else block()

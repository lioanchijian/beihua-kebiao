package com.buct.course.academic

import com.buct.course.model.SchoolConfig
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object AcademicGatewayFactory {
    private val sessions = AcademicSessionStore()

    // 本科使用 CourseApiClient，只有北化研究生进入 GMIS 适配器。
    fun supports(school: SchoolConfig): Boolean = school.id == "buct_yjs" &&
        school.academicSystem == AcademicSystem.SOUTHSOFT.id && school.domain == "gmis.buct.edu.cn"

    fun hasSelectedAdapter(school: SchoolConfig): Boolean = supports(school)

    fun create(school: SchoolConfig, accountStorageKey: String): AcademicProtocolAdapter {
        require(supports(school))
        val session = sessions.session(school.id, accountStorageKey, school.fullBasePath)
        return SouthsoftAcademicAdapter(school, session, AcademicHttpTransport(school, session))
    }

    fun createStudy(school: SchoolConfig, accountStorageKey: String): AcademicStudyAdapter {
        require(supports(school))
        val session = sessions.session(school.id, accountStorageKey, school.fullBasePath)
        return SouthsoftStudyReader(school, session, AcademicHttpTransport(school, session))
    }

    fun invalidate(school: SchoolConfig, accountStorageKey: String) {
        sessions.invalidate(school.id, accountStorageKey)
    }

    /** Import the configured school's Cookie header from the login browser. */
    fun importCookie(school: SchoolConfig, accountStorageKey: String, header: String, replace: Boolean = true, username: String = "") {
        val session = if (replace) sessions.replace(school.id, accountStorageKey, school.fullBasePath)
            else sessions.session(school.id, accountStorageKey, school.fullBasePath)
        if (username.isNotBlank()) session.username = username
        if (!replace && session.cookieHeader().isNotBlank()) return
        val url = (school.getFullBasePath().trimEnd('/') + "/").toHttpUrlOrNull() ?: return
        val parsed = header.split(';').mapNotNull { part ->
            val separator = part.indexOf('=')
            if (separator <= 0) return@mapNotNull null
            runCatching { Cookie.Builder().name(part.substring(0, separator).trim())
                .value(part.substring(separator + 1).trim()).hostOnlyDomain(url.host).path(url.encodedPath)
                .apply { if (url.isHttps) secure() }.build() }.getOrNull()
        }
        session.cookies.saveFromResponse(url, parsed)
    }

    fun accountKey(school: SchoolConfig, username: String): String =
        (school.id + "::" + username.trim()).replace(Regex("[^A-Za-z0-9_.-]"), "_")

    fun loginUrl(school: SchoolConfig): String {
        require(supports(school))
        return school.fullBasePath.trimEnd('/') + "/home/stulogin"
    }
}

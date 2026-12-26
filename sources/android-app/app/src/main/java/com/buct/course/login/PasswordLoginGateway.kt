package com.buct.course.login

import com.buct.course.model.SchoolConfig

interface PasswordLoginGateway {
    fun login(
        school: SchoolConfig,
        username: String,
        password: String,
        callback: PasswordLoginCallback
    )

    fun submitCaptcha(captchaCode: String, callback: PasswordLoginCallback)

    fun refreshCaptcha(callback: (ByteArray?) -> Unit)

    fun clearSensitiveState()
}

object PasswordLoginGatewayFactory {
    fun create(school: SchoolConfig): PasswordLoginGateway =
        when {
            school.id == "buct" && school.domain == "jwglxt.buct.edu.cn" -> BuctSsoLoginManager()
            com.buct.course.academic.AcademicGatewayFactory.supports(school) ->
                com.buct.course.academic.AcademicPasswordLoginGateway(school)
            else -> error("仅支持北京化工大学本科生和研究生")
        }
}

package com.buct.course.login

interface PasswordLoginCallback {
    fun onSuccess(cookie: String)
    fun onPortalSession(cookies: String) {}
    fun onCaptchaRequired(imageBytes: ByteArray)
    fun onCaptchaInvalid()
    fun onInvalidCredentials()
    fun onError(message: String)
    fun onWebLoginRequired(message: String) = onError(message)
    /** 密码登录后被要求二次短信验证；默认退回错误，具体网关可覆盖。 */
    fun onSecondaryVerificationRequired(phoneMasked: String) = onError("登录需要短信二次验证，请使用密码登录页完成验证")
    /** 二次验证短信已发送（秒），UI 可开始倒计时。 */
    fun onSecondarySmsSent(expireSeconds: Int) {}
    /** 二次验证短信码错误/过期。 */
    fun onSecondarySmsInvalid(message: String) = onError(message)
    /** 二次验证发送短信前的图形验证码。 */
    fun onSecondaryCaptchaRequired(imageBytes: ByteArray) {}
    /** 二次验证图形验证码错误。 */
    fun onSecondaryCaptchaInvalid() = onError("图形验证码错误，请重新输入")
}

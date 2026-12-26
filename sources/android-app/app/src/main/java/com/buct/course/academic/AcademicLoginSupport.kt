package com.buct.course.academic

/** Image challenges continue an existing password attempt; they never start a new session. */
internal interface AcademicCaptchaLogin {
    suspend fun submitCaptcha(code: String): LoginResult
    suspend fun refreshCaptcha(): CaptchaChallenge?
    fun clearLoginState()
}

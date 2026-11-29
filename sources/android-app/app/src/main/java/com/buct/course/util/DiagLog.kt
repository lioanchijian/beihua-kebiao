package com.buct.course.util

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 轻量诊断日志：logcat 被 ROM 限制时还能在 files/diag.log 里查到登录续期链路。 */
object DiagLog {
    private var file: File? = null

    fun init(context: Context) {
        if (file != null) return
        val dir = File(context.applicationContext.filesDir, "diag").apply { mkdirs() }
        file = File(dir, "session.log")
    }

    fun i(tag: String, message: String) {
        Log.i(tag, message)
        write(tag, message)
    }

    fun w(tag: String, message: String) {
        Log.w(tag, message)
        write(tag, message)
    }

    private fun write(tag: String, message: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > 256 * 1024) f.writeText("")
            val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            f.appendText("$time [$tag] $message\n")
        }
    }
}

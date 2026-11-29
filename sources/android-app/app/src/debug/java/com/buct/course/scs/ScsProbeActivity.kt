package com.buct.course.scs

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.buct.one.data.sync.ScsSyncService
import kotlinx.coroutines.runBlocking

/**
 * 仅 debug 构建：把第二课堂接口解析后的每个学期原样打到 logcat（TAG=ScsProbe），
 * 用于确认为什么「未开始评定」的学期仍显示 600 分。
 */
class ScsProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Thread {
            val service = ScsSyncService.getInstance(this)
            val result = runCatching { runBlocking { service.refresh(userInitiated = true) } }
            result.onFailure { Log.e("ScsProbe", "refresh failed: ${it.message}", it) }
            val snapshot = service.scsState.value.data
            if (snapshot == null) {
                Log.w("ScsProbe", "snapshot is null")
                finish()
                return@Thread
            }
            Log.i("ScsProbe", "terms=${snapshot.terms.size} activities=${snapshot.activities.size} windowOpen=${snapshot.currentWindow?.isOpen}")
            snapshot.terms.forEach { t ->
                Log.i(
                    "ScsProbe",
                    "term id=${t.termId} ${t.yearName}/${t.termName} fullYear=${t.isFullYear} status=${t.status} " +
                        "total=${t.totalScore} dims=[${t.moral}, ${t.academic}, ${t.physical}, ${t.aesthetics}, ${t.labor}] " +
                        "details=${t.details.size} detailScores=${t.details.take(6).map { it.totalScore }} " +
                        "detailMax=${t.details.take(6).map { it.maxTotalScore }} openSelfEva=${t.isOpenSelfEva}"
                )
            }
            finish()
        }.start()
    }
}

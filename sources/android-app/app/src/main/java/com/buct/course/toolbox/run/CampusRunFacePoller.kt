package com.buct.course.toolbox.run

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 跑步过程中的刷脸闸机轮询。
 *
 * 与飞翔的蓝蜻蜓一致：跑步开始后按固定间隔请求 getAttrec.php，
 * 用 stt（开始时间）和 maxid（上一次最大 id）只取本次新增记录。
 */
object CampusRunFacePoller {

    private const val POLL_INTERVAL_SECONDS = 4L

    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "CampusRunFacePoller").apply { isDaemon = true }
    }
    private val client = CampusRunClient()
    private val inFlight = AtomicBoolean(false)

    @Volatile private var future: ScheduledFuture<*>? = null
    @Volatile private var account: CampusRunAccount? = null
    @Volatile private var startSeconds: Long = 0L
    @Volatile private var maxId: Long = 0L

    fun start(account: CampusRunAccount, startedAtMillis: Long) {
        stop()
        this.account = account
        this.startSeconds = (startedAtMillis / 1000L).coerceAtLeast(1L)
        this.maxId = 0L
        future = executor.scheduleWithFixedDelay(
            { pollOnce() },
            0L,
            POLL_INTERVAL_SECONDS,
            TimeUnit.SECONDS
        )
    }

    /** 点击数据面板时立即补一次，不改变固定轮询节奏。 */
    fun pollNow() {
        if (future == null) return
        executor.execute { pollOnce() }
    }

    fun stop() {
        future?.cancel(false)
        future = null
        account = null
        startSeconds = 0L
        maxId = 0L
    }

    private fun pollOnce() {
        if (!inFlight.compareAndSet(false, true)) return
        try {
            val currentAccount = account ?: return
            if (!CampusRunTracker.state.value.running) {
                stop()
                return
            }
            val result = client.fetchGatePasses(currentAccount, startSeconds, maxId)
            if (result.success) {
                CampusRunTracker.setFaceError(null)
                if (result.maxId > maxId) maxId = result.maxId
                if (result.passes.isNotEmpty()) {
                    CampusRunTracker.addGatePasses(result.passes)
                }
            } else if (!result.message.isNullOrBlank()) {
                CampusRunTracker.setFaceError(result.message)
            }
        } catch (e: Exception) {
            CampusRunTracker.setFaceError(e.message ?: "闸机记录轮询失败")
        } finally {
            inFlight.set(false)
        }
    }
}

package com.buct.course.portal

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.buct.course.util.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * 网络切换监听（Wi-Fi / 5G / WebVPN 可达性变化）。
 *
 * 校园网直连接口按出口 IP 返回数据，切换网络后必须重新查询，否则页面会一直停留在旧快照。
 * 这里只负责发出防抖后的“网络已变化”事件，具体刷新由前台页面和 SessionKeeper 决定。
 */
object NetworkMonitor {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _changes = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    @Volatile
    private var started = false

    @Volatile
    private var lastEmitAt = 0L

    /** 只有传输方式真的变了才通知；流量下 capabilities 会反复回调，不能每次都刷新。 */
    @Volatile
    private var lastTransport: String = "unknown"

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    // 传输方式由 onCapabilitiesChanged 统一判断，避免同一网络重复通知。
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities
                ) {
                    if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        return
                    }
                    val transport = when {
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                        else -> "other"
                    }
                    if (transport == lastTransport) return
                    lastTransport = transport
                    emitChange("transport=$transport")
                }
            })
        }.onFailure {
            DiagLog.w("NetworkMonitor", "注册网络监听失败: ${it.message}")
        }
    }

    fun isWifiConnected(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun emitChange(reason: String) {
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (now - lastEmitAt < 1_500L) return
            lastEmitAt = now
        }
        scope.launch {
            // 等 DHCP / 路由 / 运营商网络稳定后再通知，避免刚切网时必然超时。
            delay(900)
            DiagLog.i("NetworkMonitor", "网络变化 $reason，通知刷新")
            _changes.emit(Unit)
        }
    }
}

package com.buct.course.login

/** 写请求不允许在两个通道间重发，即使 HTTP 方法是 GET。 */
internal object NoVpnReplay

/** 只缓存短期的网络可达性，绝不在业务域之间复制登录信息。 */
internal class CampusRoutes(private val now: () -> Long) {
    data class Network(val handle: Long = 0L, val cellular: Boolean = false)
    enum class Path { PROBE, DIRECT, VPN }
    private data class Hint(val path: Path, val until: Long)
    private val hints = mutableMapOf<String, Hint>()
    private var active = Network()

    private fun select(network: Network) {
        if (active != network) {
            hints.clear()
            active = network
        }
    }

    @Synchronized fun route(host: String, network: Network): Path {
        select(network)
        val key = host.trim().lowercase()
        val hint = hints[key]
        if (hint != null && now() < hint.until) return hint.path
        // 不对公网教务、统一认证或首次 GMIS 登录预判；已知受限的服务在蜂窝网络可直接走网关。
        return if (network.cellular && key in BuctWebVpn.CAMPUS_ONLY_HOSTS && key != "gmis.buct.edu.cn")
            Path.VPN else Path.PROBE
    }

    @Synchronized fun record(host: String, network: Network, path: Path) {
        select(network)
        val key = host.trim().lowercase()
        if (!BuctWebVpn.isCampusOnlyHost(key)) return
        val hint = Hint(path, now() + if (path == Path.PROBE) 30_000L else 300_000L)
        hints[key] = hint
        // 一次登录链中的门户和查询接口必须连续，避免跳转时重复等待校外直连。
        if (path == Path.VPN) {
            val peer = when (key) {
                "cwmh.buct.edu.cn" -> "cwcx.buct.edu.cn"
                "i.buct.edu.cn" -> "mnews.buct.edu.cn"
                "eapi.buct.edu.cn" -> "scs.buct.edu.cn"
                else -> return
            }
            val known = hints[peer]
            if (known == null || known.until <= now() || known.path == Path.VPN) hints[peer] = hint
        }
    }

    @Synchronized fun clear(host: String? = null) {
        if (host == null) hints.clear() else hints.remove(host.trim().lowercase())
    }
}

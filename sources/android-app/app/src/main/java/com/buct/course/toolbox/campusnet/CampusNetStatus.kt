package com.buct.course.toolbox.campusnet

import org.json.JSONObject

/**
 * 校园网只读状态。
 *
 * 字段语义按 tree.buct.edu.cn 的 rad_user_info 实测含义：
 * - sum_bytes     累计流量（本月/本产品已用）
 * - all_bytes     本次在线流量（网关经常不下发，返回 0）
 * - remain_bytes  剩余流量（部分套餐不下发）
 *
 * 不能把 all_bytes=0 当成“累计流量 0”展示；旧版就是把这两个字段显示反了。
 */
data class CampusNetStatus(
    val online: Boolean,
    val username: String = "",
    val onlineIp: String = "",
    val productsName: String = "",
    val billingName: String = "",
    /** 本次在线流量，对应 all_bytes。 */
    val sessionBytes: Long = 0L,
    /** 累计流量，对应 sum_bytes。 */
    val monthBytes: Long = 0L,
    val remainBytes: Long = 0L,
    val durationSeconds: Long = 0L,
    val balanceYuan: Double? = null,
    val walletYuan: Double? = null,
    val onlineDeviceTotal: Int = 0,
    val capturedAtMillis: Long = 0L,
    val note: String = "",
    val selfService: Boolean = false,
    val trafficText: String = "",
    val durationText: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("online", online)
        put("username", username)
        put("onlineIp", onlineIp)
        put("productsName", productsName)
        put("billingName", billingName)
        put("sessionBytes", sessionBytes)
        put("monthBytes", monthBytes)
        put("remainBytes", remainBytes)
        put("durationSeconds", durationSeconds)
        balanceYuan?.let { put("balanceYuan", it) }
        walletYuan?.let { put("walletYuan", it) }
        put("onlineDeviceTotal", onlineDeviceTotal)
        put("capturedAtMillis", capturedAtMillis)
        put("note", note)
        put("selfService", selfService)
        put("trafficText", trafficText)
        put("durationText", durationText)
    }

    companion object {
        fun fromJson(root: JSONObject): CampusNetStatus = CampusNetStatus(
            online = root.optBoolean("online", false),
            username = root.optString("username", ""),
            onlineIp = root.optString("onlineIp", ""),
            productsName = root.optString("productsName", ""),
            billingName = root.optString("billingName", ""),
            // 旧版把 sum_bytes 存在 usedBytes / trafficBytes 里，语义就是累计流量。
            sessionBytes = root.optLong(
                "sessionBytes",
                root.optLong("allTrafficBytes", 0L)
            ),
            monthBytes = root.optLong(
                "monthBytes",
                root.optLong("usedBytes", root.optLong("trafficBytes", 0L))
            ),
            remainBytes = root.optLong("remainBytes", 0L),
            durationSeconds = root.optLong("durationSeconds", 0L),
            balanceYuan = root.optDouble("balanceYuan", Double.NaN).takeIf { it.isFinite() },
            walletYuan = root.optDouble("walletYuan", Double.NaN).takeIf { it.isFinite() },
            onlineDeviceTotal = root.optInt("onlineDeviceTotal", 0),
            capturedAtMillis = root.optLong("capturedAtMillis", 0L),
            note = root.optString("note", ""),
            selfService = root.optBoolean("selfService", false),
            trafficText = root.optString("trafficText", ""),
            durationText = root.optString("durationText", "")
        )
    }
}

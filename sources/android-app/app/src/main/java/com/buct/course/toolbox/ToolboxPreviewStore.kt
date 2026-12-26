package com.buct.course.toolbox

import android.content.Context
import org.json.JSONObject

/**
 * 工具箱首页速览缓存。
 *
 * 只保存各模块最近一次成功加载后提炼出的一行摘要，不复制原始业务数据。
 * Key 按账号隔离；页面加载成功后写入，工具箱返回前台时读取。
 */
data class ToolboxPreview(
    val primary: String,
    val secondary: String = "",
    val updatedAt: Long = 0L
)

object ToolboxPreviewStore {

    private const val PREFS = "toolbox_previews_v1"
    private const val PREFIX = "preview_"

    fun readAll(context: Context, accountKey: String): Map<String, ToolboxPreview> {
        val raw = prefs(context).getString(key(accountKey), null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            buildMap {
                root.keys().forEach { moduleId ->
                    // 校园网速览只从已核验的账号缓存生成，旧速览没有归属信息。
                    if (moduleId == ToolboxModules.CAMPUS_NET) return@forEach
                    val item = root.optJSONObject(moduleId) ?: return@forEach
                    val primary = item.optString("primary").trim()
                    if (primary.isBlank()) return@forEach
                    put(
                        moduleId,
                        ToolboxPreview(
                            primary = primary,
                            secondary = item.optString("secondary").trim(),
                            updatedAt = item.optLong("updatedAt", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun put(
        context: Context,
        accountKey: String,
        moduleId: String,
        primary: String,
        secondary: String = ""
    ) {
        if (moduleId == ToolboxModules.CAMPUS_NET) return
        val cleanPrimary = primary.trim().take(28)
        if (cleanPrimary.isBlank() || moduleId.isBlank()) return
        val all = readAll(context, accountKey).toMutableMap()
        val next = ToolboxPreview(
            primary = cleanPrimary,
            secondary = secondary.trim().take(48),
            updatedAt = System.currentTimeMillis()
        )
        if (all[moduleId] == next.copy(updatedAt = all[moduleId]?.updatedAt ?: 0L)) return
        all[moduleId] = next
        val root = JSONObject()
        all.forEach { (id, preview) ->
            root.put(id, JSONObject().apply {
                put("primary", preview.primary)
                put("secondary", preview.secondary)
                put("updatedAt", preview.updatedAt)
            })
        }
        prefs(context).edit().putString(key(accountKey), root.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(accountKey: String): String =
        PREFIX + accountKey.ifBlank { "default" }.replace(Regex("[^A-Za-z0-9_.:-]"), "_")
}

/** 金额固定两位小数，避免首页出现 ¥0 或 ¥0.0。 */
fun toolboxMoney(value: Double?): String {
    if (value == null || !value.isFinite()) return "—"
    return String.format(java.util.Locale.CHINA, "%.2f", value)
}

/** 统一把金额/分数压成短字符串，避免卡片上出现 0.0000001 这类噪声。 */
fun toolboxNumber(value: Double?, digits: Int = 2): String {
    if (value == null || !value.isFinite()) return "—"
    return if (kotlin.math.abs(value - value.toLong()) < 0.0001) {
        value.toLong().toString()
    } else {
        String.format(java.util.Locale.CHINA, "%.${digits}f", value)
    }
}

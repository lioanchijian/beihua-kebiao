package com.buct.course.toolbox.finance

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 财务查询结果的本地快照。
 *
 * 查询过程中先展示上次成功同步的数据。直连或 WebVPN 查询完整成功后更新。
 */
object FinanceCache {

    data class Snapshot(
        val student: FinanceStudent?,
        val income: List<FinanceIncome>,
        val cost: List<FinanceCost>,
        val savedAt: Long,
        // 仅用于本次在线查询，读取旧快照不证明网关可用。
        val viaWebVpn: Boolean = false
    )

    private const val PREFS = "buct_finance_cache"

    fun load(context: Context, userId: String): Snapshot? {
        if (userId.isBlank()) return null
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key(userId), null) ?: return null
        return runCatching {
            val root = JSONObject(raw)
            Snapshot(
                student = root.optJSONObject("student")?.let(::readStudent),
                income = readIncome(root.optJSONArray("income")),
                cost = readCost(root.optJSONArray("cost")),
                savedAt = root.optLong("savedAt", 0L)
            )
        }.getOrNull()
    }

    fun save(
        context: Context,
        userId: String,
        student: FinanceStudent?,
        income: List<FinanceIncome>,
        cost: List<FinanceCost>
    ) {
        if (userId.isBlank()) return
        val root = JSONObject().apply {
            student?.let { put("student", writeStudent(it)) }
            put("income", JSONArray().apply { income.forEach { put(writeIncome(it)) } })
            put("cost", JSONArray().apply { cost.forEach { put(writeCost(it)) } })
            put("savedAt", System.currentTimeMillis())
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(key(userId), root.toString()).apply()
    }

    private fun key(userId: String) = "snapshot_$userId"

    private fun writeStudent(s: FinanceStudent) = JSONObject().apply {
        put("name", s.name)
        put("studentId", s.studentId)
        put("gender", s.gender)
        put("college", s.college)
        put("major", s.major)
        put("clazz", s.clazz)
        put("status", s.status)
        put("bankAccount", s.bankAccount)
    }

    private fun readStudent(o: JSONObject) = FinanceStudent(
        name = o.optString("name"),
        studentId = o.optString("studentId"),
        gender = o.optString("gender"),
        college = o.optString("college"),
        major = o.optString("major"),
        clazz = o.optString("clazz"),
        status = o.optString("status"),
        bankAccount = o.optString("bankAccount")
    )

    private fun writeIncome(i: FinanceIncome) = JSONObject().apply {
        put("year", i.year)
        put("month", i.month)
        put("serialNo", i.serialNo)
        put("item", i.item)
        put("amountYuan", i.amountYuan)
        put("taxYuan", i.taxYuan)
        put("actualYuan", i.actualYuan)
        put("inputDate", i.inputDate)
        put("bankAccount", i.bankAccount)
        put("summary", i.summary)
        put("project", i.project)
        put("department", i.department)
        put("note", i.note)
        put("voucherDate", i.voucherDate)
    }

    private fun readIncome(arr: JSONArray?): List<FinanceIncome> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { idx ->
            arr.optJSONObject(idx)?.let { o ->
                FinanceIncome(
                    year = o.optString("year"),
                    month = o.optString("month"),
                    serialNo = o.optString("serialNo"),
                    item = o.optString("item"),
                    amountYuan = o.optDouble("amountYuan"),
                    taxYuan = o.optDouble("taxYuan"),
                    actualYuan = o.optDouble("actualYuan"),
                    inputDate = o.optString("inputDate"),
                    bankAccount = o.optString("bankAccount"),
                    summary = o.optString("summary", ""),
                    project = o.optString("project", ""),
                    department = o.optString("department", ""),
                    note = o.optString("note", ""),
                    voucherDate = o.optString("voucherDate", "")
                )
            }
        }
    }

    private fun writeCost(c: FinanceCost) = JSONObject().apply {
        put("period", c.period)
        put("itemCode", c.itemCode)
        put("itemName", c.itemName)
        put("shouldYuan", c.shouldYuan)
        put("actualYuan", c.actualYuan)
        put("reduceYuan", c.reduceYuan)
        put("oweYuan", c.oweYuan)
    }

    private fun readCost(arr: JSONArray?): List<FinanceCost> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { idx ->
            arr.optJSONObject(idx)?.let { o ->
                FinanceCost(
                    period = o.optString("period"),
                    itemCode = o.optString("itemCode"),
                    itemName = o.optString("itemName"),
                    shouldYuan = o.optDouble("shouldYuan"),
                    actualYuan = o.optDouble("actualYuan"),
                    reduceYuan = o.optDouble("reduceYuan"),
                    oweYuan = o.optDouble("oweYuan")
                )
            }
        }
    }
}

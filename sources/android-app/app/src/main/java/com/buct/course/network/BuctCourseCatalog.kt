package com.buct.course.network

import com.buct.course.model.Course
import com.buct.course.utils.CourseNameKit
import com.buct.course.utils.TeachingClassMatcher
import okhttp3.FormBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

/** 北化本科自主选课。每个分类有独立的轮次、年级、专业和校验字段，只在当前会话使用。 */
internal data class CourseTabParam(
    val kklxdm: String,
    val xkkzId: String,
    val njdmId: String,
    val zyhId: String,
    val xkkzXh: String = "",
    val title: String = ""
) {
    fun matches(course: Course): Boolean =
        course.kklxdm == kklxdm && course._xkkz_id == xkkzId &&
            (course.njdm_id.isNullOrBlank() || course.njdm_id == njdmId) &&
            (course.zyh_id.isNullOrBlank() || course.zyh_id == zyhId)
}

internal object BuctCourseCatalog {
    // queryCourse(this, 课程类型, 轮次, 年级, 专业[, 该分类的校验值])
    private val tabCall = Regex("""queryCourse\s*\(\s*this\s*,\s*['"]([^'"]*)['"]\s*,\s*['"]([^'"]*)['"]\s*,\s*['"]([^'"]*)['"]\s*,\s*['"]([^'"]*)['"](?:\s*,\s*['"]([^'"]*)['"])?\s*\)""")

    fun tabs(html: String, index: Map<String, String>): List<CourseTabParam> {
        val firstId = CourseNameKit.resolveIndexXkkz(index)
        val firstXh = index["firstXkkzXh"].orEmpty()
        val tabs = Jsoup.parse(html).select("[onclick*=queryCourse]").mapNotNull { el ->
            val args = tabCall.find(el.attr("onclick"))?.groupValues ?: return@mapNotNull null
            val xh = args[5].ifBlank { if (args[2] == firstId) firstXh else "" }
            // 同一代码在不同轮次可能对应不同入口。使用页面标题，排除徽标和动态计数。
            val text = el.clone().apply { select(".badge, .label, [aria-hidden=true]").remove() }
                .text().ifBlank { el.attr("title") }
            val title = text.replace(Regex("""[\s\u00a0]+"""), "")
                .replace(Regex("""[（(]\d+(?:门|个)?[）)]$"""), "")
            CourseTabParam(args[1], args[2], args[3], args[4], xh, title)
        }.distinctBy { listOf(it.kklxdm, it.xkkzId, it.njdmId, it.zyhId) }
        if (tabs.size > 1) return tabs.mapIndexed { position, tab ->
            if (tab.title.isNotBlank()) tab else tab.copy(title = "分类 ${position + 1}")
        }
        if (tabs.isNotEmpty() || firstId.isBlank()) return tabs
        return listOf(CourseTabParam(
            index["firstKklxdm"].orEmpty().ifBlank { index["kklxdm"].orEmpty() }, firstId,
            index["njdm_id"].orEmpty(), index["zyh_id"].orEmpty(), firstXh
        ))
    }

    /** 选课分类来自 Index 的入口，与高级筛选中的课程性质、课程类别相互独立。 */
    fun visibleCourses(rows: List<Course>, title: String?, search: String): List<Course> {
        val query = CourseNameKit.normalizeBrackets(search.trim())
        return rows.filter { course ->
            (title == null || course.catalogTabName == title) &&
                (query.isEmpty() || CourseNameKit.normalizeBrackets(course.name).contains(query, true) ||
                    course.courseId.orEmpty().contains(query, true) ||
                    CourseNameKit.normalizeBrackets(course.teacher).contains(query, true))
        }
    }

    private fun Map<String, String>.field(key: String): String =
        this[key]?.takeIf { it.isNotBlank() }
            ?: (1..5).firstNotNullOfOrNull { this["${key}_$it"]?.takeIf(String::isNotBlank) }.orEmpty()

    fun parameters(index: Map<String, String>, display: Map<String, String>, tab: CourseTabParam): Map<String, String> {
        val params = index.toMutableMap()
        display.forEach { (key, value) -> if (value.isNotBlank() || key !in params) params[key] = value }
        val primary = CourseNameKit.detectXkkzKey(index)
        params[primary] = tab.xkkzId
        if (primary != "xkkz_xh") {
            // 次级分类不能回退到主修课程的 firstXkkzXh。
            params["xkkz_xh"] = tab.xkkzXh.ifBlank { display["xkkz_xh"].orEmpty() }
        }
        params["kklxdm"] = tab.kklxdm
        params["njdm_id"] = tab.njdmId
        params["zyh_id"] = tab.zyhId
        params["jg_id"] = params["jg_id_1"].orEmpty().ifBlank { params.field("jg_id") }
        return params
    }

    private fun MutableMap<String, String>.putRound(params: Map<String, String>) {
        val primary = CourseNameKit.detectXkkzKey(params)
        put(primary, params[primary].orEmpty())
        params["xkkz_xh"]?.takeIf(String::isNotBlank)?.let { put("xkkz_xh", it) }
    }

    fun encode(fields: Map<String, String>): String {
        val body = FormBody.Builder().apply { fields.forEach { (key, value) -> add(key, value) } }.build()
        return Buffer().also { body.writeTo(it) }.readUtf8()
    }

    // 分页和筛选使用相同的表单。请求体只发送教务页面所需字段。
    private val listFields = listOf(
        "xqh_id", "jg_id", "njdm_id_1", "zyh_id_1", "gnjkxdnj", "zyh_id", "zyfx_id",
        "njdm_id", "bh_id", "bjgkczxbbjwcx", "xbm", "xslbdm", "mzm", "xz", "ccdm",
        "xsbj", "sfkknj", "sfkkzy", "kzybkxy", "sfznkx", "zdkxms", "sfkxq", "sfkcfx",
        "kkbk", "kkbkdj", "bklbkcj", "sfkgbcx", "sfrxtgkcxd", "tykczgxdcs",
        "xkxnm", "xkxqm", "xkxskcgskg"
    )

    fun listForm(params: Map<String, String>, start: Int, end: Int): Map<String, String> {
        val type = params["kklxdm"].orEmpty()
        val fields = linkedMapOf(
            "rwlx" to (params["rwlx"] ?: "1"), "xklc" to (params["xklc"] ?: "2"),
            "xkly" to (params["xkly"] ?: "0"), "bklx_id" to (params["bklx_id"] ?: "0"),
            "sfkkjyxdxnxq" to (params["sfkkjyxdxnxq"] ?: "0"), "kzkcgs" to (params["kzkcgs"] ?: "0")
        )
        for (key in listFields) fields[key] = params.field(key).ifBlank {
            when (key) {
                "bjgkczxbbjwcx", "sfkcfx", "sfkgbcx", "sfrxtgkcxd" -> if (type == "05") "1" else "0"
                "tykczgxdcs" -> if (type == "05") "8" else "0"
                "gnjkxdnj", "sfkknj", "sfkkzy", "kzybkxy", "sfznkx", "zdkxms", "sfkxq",
                "kkbk", "kkbkdj", "bklbkcj" -> "0"
                else -> ""
            }
        }
        fields["kklxdm"] = type
        fields.putRound(params)
        fields["kspage"] = start.toString()
        fields["jspage"] = end.toString()
        fields["bbhzxjxb"] = "0"
        fields["rlkz"] = "0"
        fields["xkzgbj"] = "0"
        fields["jxbzb"] = ""
        return fields
    }

    private val detailFields = listOf(
        "rwlx", "xkly", "bklx_id", "sfkkjyxdxnxq", "kzkcgs", "txbsfrl", "xqh_id", "jg_id",
        "zyh_id", "zyfx_id", "njdm_id", "bh_id", "xbm", "xslbdm", "mzm", "xz", "ccdm",
        "xsbj", "sfkknj", "gnjkxdnj", "sfkkzy", "kzybkxy", "sfznkx", "zdkxms", "sfkxq",
        "bhbcyxkjxb", "sfkcfx", "bbhzxjxb", "kkbk", "kkbkdj", "bklbkcj", "xkxnm", "xkxqm",
        "xkxskcgskg", "rlkz", "cdrlkz", "cxcykclxxskg", "rlzlkz", "kklxdm", "jxbzcxskg",
        "zxgbxkkg", "xklc", "adzxk", "kxqxsbj", "glxxzgk", "sfkhk"
    )

    fun detailForm(course: Course, params: Map<String, String>): Map<String, String> {
        val fields = detailFields.associateWithTo(linkedMapOf()) { params.field(it) }
        fields.putRound(params)
        fields["kch_id"] = course.courseId
        fields["cxbj"] = course.completeParams["cxbj"] ?: course.cxbj.orEmpty().ifBlank { "0" }
        fields["fxbj"] = course.completeParams["fxbj"] ?: "0"
        fields["dzm"] = course.completeParams["dzm"].orEmpty()
        return fields
    }

    private val lineBreak = Regex("(?i)<br\\s*/?>|\\r?\\n")
    private val moreFields = listOf("kkxymc", "kclbmc", "kcxzmc", "jxms", "xqumc", "skfsmc")

    private fun JSONObject.label(key: String): String =
        if (isNull(key)) "" else optString(key).trim().takeUnless { it == "--" }.orEmpty()

    private fun String.linesForDisplay(): String =
        split(lineBreak).map(String::trim).filter(String::isNotBlank).joinToString("\n")

    /** 同一课程可能有多个教学班，返回顺序和筛选后的列表顺序不一定相同。 */
    fun details(classes: List<Course>, response: String): List<Course> {
        val rows = when (val body = response.trim()) {
            "0", "\"0\"" -> throw DetailError("教务未接受本轮选课参数，请刷新课程列表")
            else -> try {
                if (body.startsWith("[")) JSONArray(body)
                else JSONObject(body).getJSONArray("tmpList")
            } catch (_: org.json.JSONException) {
                throw DetailError("教务未返回有效的教学班详情，请刷新重试")
            }
        }
        if (rows.length() == 0) throw DetailError("这门课暂未公布教学班详情")
        val byId = classes.filter { !it.classId.isNullOrBlank() }.associateBy { it.classId }
        val byActionId = classes.filter { !it.doJxbId.isNullOrBlank() }.associateBy { it.doJxbId }
        val matched = mutableMapOf<String, Course>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val id = item.label("jxb_id")
            val actionId = item.label("do_jxb_id")
            val original = byId[id] ?: byActionId[actionId] ?: byId[actionId]
                ?: classes.singleOrNull()?.takeIf { rows.length() == 1 && (id.isBlank() || it.classId.isNullOrBlank()) }
                ?: continue
            val updated = original.copy()
            updated.apply {
                classId = id.ifBlank { original.classId }
                doJxbId = actionId.ifBlank { original.doJxbId }
                jxbmc = item.label("jxbmc").ifBlank { original.jxbmc }
                teacher = TeachingClassMatcher.teacher(item).ifBlank { original.teacher }
                time = item.label("sksj").linesForDisplay().ifBlank { original.time }
                location = item.label("jxdd").ifBlank { item.label("skdd") }.linesForDisplay().ifBlank { original.location }
                capacity = item.optInt("jxbrl", original.capacity)
                selected = item.optInt("yxzrs", original.selected)
                for (key in moreFields) item.label(key).takeIf(String::isNotBlank)?.let { completeParams[key] = it }
            }
            matched[original.uuid] = updated
        }
        if (matched.isEmpty()) throw DetailError("教学班信息已变化，请刷新课程列表")
        return classes.mapNotNull { matched[it.uuid] }
    }

    class DetailError(message: String) : Exception(message)
}

/** 可以浏览禁选课程。是否可操作以本次教务页面的标记为准。 */
internal fun Course.viewOnlyReason(): String? = when {
    completeParams["jzxkf"] == "1" -> "教务暂不允许选课"
    completeParams["isinxksj"] == "0" -> "当前不在选课时间内"
    else -> null
}

internal fun Course.selectionWindow(): String? {
    val start = completeParams["xkkssj"]?.takeIf(String::isNotBlank) ?: return null
    val end = completeParams["xkjssj"]?.takeIf(String::isNotBlank) ?: return null
    return start.removeSuffix(":00").take(16) + " 至 " + end.removeSuffix(":00").take(16)
}

package com.buct.course.meol

/** 教务课程与 MEOL 课程空间的匹配结果。 */
data class MeolCourseMatch(
    /** 教务课表里的课程名 */
    val jwName: String,
    /** 匹配到的 MEOL 课程空间，可能为空 */
    val meolCourse: MeolCourse?,
    val matched: Boolean
)

data class MeolMatchResult(
    /** 教务课表逐门对应（含未匹配） */
    val matched: List<MeolCourseMatch>,
    /** MEOL 里多出来的课程（往期/公选），默认折叠展示 */
    val extra: List<MeolCourse>
) {
    val matchedCount: Int get() = matched.count { it.matched }
    val extraCount: Int get() = extra.size
}

/**
 * 把 MEOL 的课程空间挂到教务课表上。
 *
 * MEOL 的 `course_list.jsp` 是「未结课」而不是「当前学期」，会混入上学期课程和网络公选课。
 * 所以「当前在修」必须以教务课表为准，MEOL 只提供作业/测试/资料入口。
 */
object MeolCourseMatcher {

    fun match(jwCourseNames: List<String>, meolCourses: List<MeolCourse>): MeolMatchResult {
        val used = mutableSetOf<String>()
        val matched = ArrayList<MeolCourseMatch>(jwCourseNames.size)
        for (jw in jwCourseNames) {
            val key = normalize(jw)
            val hit = meolCourses.firstOrNull { c ->
                c.lid !in used && isSameCourse(normalize(c.name), key)
            }
            if (hit != null) used += hit.lid
            matched += MeolCourseMatch(jwName = jw, meolCourse = hit, matched = hit != null)
        }
        val extra = meolCourses.filter { it.lid !in used }
        return MeolMatchResult(matched = matched, extra = extra)
    }

    private fun isSameCourse(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        if (a == b) return true
        // 学期后缀（I/II/III/IV）必须一致，否则「形势与政策（III）」会误配到上学期的「（II）」
        if (romanSuffix(a) != romanSuffix(b)) return false
        val na = stripParen(a)
        val nb = stripParen(b)
        if (na.isBlank() || nb.isBlank()) return false
        if (na == nb) return true
        // 允许「高等数学」与「高等数学（上）」这类差异，但要求较短一方至少 3 个字，避免误匹配
        val shorter = if (na.length <= nb.length) na else nb
        val longer = if (na.length <= nb.length) nb else na
        return shorter.length >= 3 && longer.contains(shorter)
    }

    /** 去掉括号注释、空白，统一罗马数字，便于比较。 */
    private fun normalize(raw: String): String = raw
        .replace(Regex("\\s+"), "")
        .replace("Ⅲ", "III")
        .replace("Ⅱ", "II")
        .replace("Ⅰ", "I")
        .trim()

    /** 去掉括号里的说明（如「双语」「实验」），保留后缀由 [romanSuffix] 单独判断。 */
    private fun stripParen(s: String): String =
        s.replace(Regex("[（(][^（）()]*[)）]"), "")

    /** 提取末尾的学期后缀（IV/III/II/I）。 */
    private fun romanSuffix(s: String): String =
        Regex("""[（(]?(IV|III|II|I)[)）]?$""").find(s)?.groupValues?.get(1).orEmpty()
}

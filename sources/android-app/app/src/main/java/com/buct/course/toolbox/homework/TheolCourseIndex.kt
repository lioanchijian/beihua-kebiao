package com.buct.course.toolbox.homework

import com.buct.course.toolbox.theol.TheolCourseInfo
import java.text.Normalizer
import java.util.Locale

/** 目录混有历年课程，顺序也不代表学期。课程资料和作业同步共用同一个匹配规则。 */
internal class TheolCourseIndex(courses: List<TheolCourseInfo>) {
    private val entries = courses.distinctBy { it.lid }.map { it to normalize(it.courseName) }

    fun matches(scheduleName: String): List<TheolCourseInfo> {
        val target = normalize(scheduleName)
        if (target.isEmpty()) return emptyList()
        val exact = entries.filter { it.second == target }
        if (exact.isNotEmpty()) return exact.map { it.first }
        // 例如“大学物理（II）”与“大学物理 Ⅱ”，保留分册，不把 I 错配到 II。
        return entries.filter { (_, name) ->
            name.length >= 3 && target.length >= 3 &&
                (name.startsWith(target) || target.startsWith(name)) &&
                !differentVolumes(name, target)
        }.sortedBy { kotlin.math.abs(it.second.length - target.length) }.map { it.first }
    }

    private fun normalize(name: String): String {
        val compact = Normalizer.normalize(name, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        return volume.replace(compact) { romanVolumes[it.value]?.toString() ?: it.value }
    }

    private companion object {
        val volume = Regex("""(?<=[\u4e00-\u9fff])[ivx]+$""")
        val romanVolumes = listOf("i","ii","iii","iv","v","vi","vii","viii","ix","x")
            .mapIndexed { i, number -> number to i + 1 }.toMap()
    }

    private fun differentVolumes(a: String, b: String): Boolean {
        val suffix = Regex("""[ivx]+$|\d+$""")
        val lhs = suffix.find(a)?.value ?: return false
        val rhs = suffix.find(b)?.value ?: return false
        return a.dropLast(lhs.length) == b.dropLast(rhs.length) && lhs != rhs
    }

    /** 先查课表命中和本学期已有记录，再查门户目录，其余只在手动补查时访问。 */
    fun ordered(
        schedule: List<String>,
        recent: Set<String>,
        portal: List<TheolCourseInfo>,
        includeHistory: Boolean
    ): List<TheolCourseInfo> = buildList {
        schedule.forEach { addAll(matches(it)) }
        addAll(entries.map { it.first }.filter { it.lid in recent })
        addAll(portal)
        if (includeHistory || schedule.isEmpty() || isEmpty()) addAll(entries.map { it.first })
    }.distinctBy { it.lid }
}

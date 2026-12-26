package com.buct.course.academic

import com.buct.course.model.SchoolConfig

data class AcademicSystemSupport(val system: AcademicSystem, val name: String, val login: String, val limits: String)

object AcademicCapabilities {
    val SUPPORTED_SYSTEMS: String get() = "支持" + systems.joinToString("、") { it.name }
    const val ACCOUNT_LIMIT = "支持北化本科生和研究生账号，不限制学生账号数量；同一时间只运行当前账号的抢课任务。"
    const val SCHOOL_LIMIT = "选课时间、名额、学分、年级专业及课程冲突由学校决定。学校未开放的操作不能提交，未公布的数据不会补造。"
    val systems = listOf(
        AcademicSystemSupport(AcademicSystem.LEGACY_ZF, "北化本科教务", "支持统一身份认证、短信和通行密钥登录。",
            "支持串行或最多 2 门课程并行尝试。筛选项、成绩分项与可选教学班取自学校响应。"),
        AcademicSystemSupport(AcademicSystem.SOUTHSOFT, "南软研究生", "仅支持学号 + 密码 + 图片验证码；系统仅限校园网/VPN 访问。",
            "支持公共课、专业课、全校课程的查询与选退课；选课验证码、轮次和学分限制以学校返回为准。")
    )
    fun system(id: String?) = AcademicSystem.fromId(id)
    fun support(id: String?): AcademicSystemSupport? = systems.firstOrNull { it.system == system(id) }
    fun name(id: String?): String = support(id)?.name ?: "北化教务"
    fun supportsParallel(school: SchoolConfig): Boolean = system(school.academicSystem) == AcademicSystem.LEGACY_ZF
    fun queueLimit(school: SchoolConfig): String = if (supportsParallel(school))
        "当前账号可串行或最多 2 门并行尝试；学校选课规则始终生效。" else
        "当前教务系统按账号串行提交，避免学校会话或表单参数互相覆盖。"
}

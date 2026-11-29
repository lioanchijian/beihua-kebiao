package com.buct.course.academic

/**
 * 从教务学籍信息页的 HTML 里提取身份证号。
 *
 * 页面：`xsxxxggl/xsgrxxwh_cxXsgrxx.html?gnmkdm=N100801`
 * 该页面带有「身份证国徽面 / 人像面」上传控件，并在页面上直接输出明文身份证号。
 *
 * 用途：校园卡默认密码是身份证后六位，登录一次教务即可自动完成校园卡登录；
 * 用户改过密码时再让他手动输入。
 *
 * 取数请走 [AcademicGatewayFactory.fetchStudentIdCard]（与成绩 / 课表共用会话和传输层），
 * 这里只负责解析，不要另起 HttpClient 去拿页面。
 */
object StudentIdCardFetcher {

    private const val ID_NUMBER = """(?<![\dXx])\d{17}[\dXx](?![\dXx])"""

    /** 优先取「身份证」标签后面最近的一个 18 位号码，避免误抓页面里其它长数字。 */
    private val LABELLED = Regex("""身份证[\s\S]{0,200}?($ID_NUMBER)""")

    /** 提取 18 位身份证号（末位可能是 X）。 */
    fun extract(html: String): String? =
        (LABELLED.find(html)?.groupValues?.get(1) ?: Regex(ID_NUMBER).find(html)?.value)?.uppercase()
}

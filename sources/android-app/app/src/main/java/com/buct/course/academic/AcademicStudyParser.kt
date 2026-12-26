package com.buct.course.academic

internal object AcademicStudyParser {
    fun term(value: String): AcademicTerm? = Regex("""(\d{4})\D+(\d{4})\D+([123])(?:\D|$)""")
        .find(value)?.let { AcademicTerm("${it.groupValues[1]}-${it.groupValues[2]}-${it.groupValues[3]}") }
}

package com.buct.course.login

import com.buct.course.model.SchoolConfig
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordLoginGatewayFactoryTest {
    @Test fun routesOnlyTheTwoBuctSystems() {
        val ug = SchoolConfig("buct", "本科", "jwglxt.buct.edu.cn", "https")
        val grad = SchoolConfig("buct_yjs", "研究生", "gmis.buct.edu.cn", "https").apply {
            academicSystem = "southsoft"
        }
        assertTrue(PasswordLoginGatewayFactory.create(ug) is BuctSsoLoginManager)
        assertTrue(PasswordLoginGatewayFactory.create(grad) is com.buct.course.academic.AcademicPasswordLoginGateway)
        assertTrue(runCatching { PasswordLoginGatewayFactory.create(
            SchoolConfig("other", "Other", "jw.example.edu.cn", "https")) }.isFailure)
    }
}

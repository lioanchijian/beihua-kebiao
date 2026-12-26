package com.buct.course.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManifestTest {
    @Test fun updateCheckPrefersVersionLatestAndKeepsVersionJsonAsFallback() {
        val urls = UpdateManager.VERSION_URLS
        assertEquals("https://buctkb.cn/version-latest.json", urls[0])
        assertEquals("https://www.buctkb.cn/version-latest.json", urls[1])
        assertEquals("https://buctkb.cn/version.json", urls[2])
        assertEquals("https://www.buctkb.cn/version.json", urls[3])
        assertTrue(urls.all { it.startsWith("https://") })
    }
}

package com.buct.course.toolbox.finance

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class FinanceIncomeTest {
    private fun row(serial: Int) = JSONObject().put("nian", "2026").put("yue", "09")
        .put("ffxmmc", "补贴").put("lsh", serial).put("je", "1,020.50")
        .put("sfje", "1000.50").put("se", 20).put("lrrq", "20260914")

    private fun page(count: Int, vararg records: JSONObject) = JSONObject()
        .put("count", count.toString()).put("data", JSONArray(records.toList()))

    @Test fun detailAndDatesSurviveParsingWithoutFullBankOrId() {
        val item = FinanceClient.readIncomePages {
            page(1, row(1).put("zy", "助教补助").put("xmmc", "秋季项目")
                .put("bmmc", "教学部").put("bz", "补发 123456789012345678")
                .put("yhzh", "1234567890123456").put("sfzh", "12345678901234567X")
                .put("pzrq", "2026-09-13 00:00:00"))
        }.single()
        assertEquals("助教补助", item.title)
        assertEquals("****3456", item.bankAccount)
        assertFalse(item.toString().contains("12345678"))
        assertEquals("2026年9月", item.period)
        assertEquals("2026-09-13", item.voucherDate)
        assertEquals("2026-09-14", item.inputDate)
        assertEquals(1020.50, item.amountYuan, 0.0)
        assertEquals(1000.50, item.actualYuan, 0.0)
        for (text in listOf("补贴", "秋季项目", "教学部", "补发", "2026-09", "9月"))
            assertTrue(item.matchesSearch(text))
        assertFalse(item.matchesSearch("不存在"))
    }

    @Test fun olderRowsAndPartialRowsHaveUsefulTitles() {
        val items = FinanceClient.readIncomePages {
            page(3, row(1).put("zy", "null").put("xmmc", JSONObject.NULL),
                row(2).put("zy", "--").put("xmmc", "项目乙"),
                row(3).put("bz", "跨月补发").put("sfje", -10))
        }
        assertEquals(listOf("补贴", "项目乙", "跨月补发"), items.map { it.title })
        assertEquals(-10.0, items.last().actualYuan, 0.0)
    }

    @Test fun allPagesIncludingSameNameSameDayAreKept() {
        val visits = mutableListOf<Int>()
        val items = FinanceClient.readIncomePages { number ->
            visits += number
            if (number == 1) page(82, *(1..80).map(::row).toTypedArray()) else page(82, row(81), row(82))
        }
        assertEquals(listOf(1, 2), visits)
        assertEquals(82, items.size)
        assertEquals("82", items.last().serialNo)
    }

    @Test fun rejectPartialOrRepeatedResultBeforeReplacingCache() {
        for (bad in listOf(page(2), page(2, row(1)), page(3, row(2)), JSONObject())) {
            assertThrows(IOException::class.java) {
                FinanceClient.readIncomePages { if (it == 1) page(2, row(1)) else bad }
            }
        }
        assertTrue(FinanceClient.readIncomePages { page(0) }.isEmpty())
    }
}

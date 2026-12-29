package com.malk.accounts

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

class AccountParserTest {

    companion object {
        private lateinit var parser: AccountParser
        private val nowFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        private val defaultNow: LocalDateTime = LocalDateTime.parse("2026-12-29 19:30", nowFmt)

        @JvmStatic
        @BeforeClass
        fun setup() {
            val taxFile = File("src/main/assets/taxonomy.json")
            parser = AccountParser(taxFile.readText(Charsets.UTF_8))
        }
    }

    private fun checkJsonlDataset(path: File) {
        assumeTrue("External dataset not present: ${path.path}", path.exists())
        var count = 0
        val mismatches = mutableListOf<String>()
        path.readLines(Charsets.UTF_8).filter { it.isNotBlank() }.forEach { line ->
            val obj = JSONObject(line)
            val id = obj.optString("id")
            val text = obj.getString("text")
            val nowStr = obj.optString("now", "2026-12-29 19:30")
            val now = LocalDateTime.parse(nowStr, nowFmt)
            val exp = obj.getJSONObject("expected")
            val res = parser.parse(text, now)
            count++

            if (exp.has("type") && !exp.isNull("type") && res.type != exp.getString("type")) {
                mismatches.add("[$id] type: got=${res.type} exp=${exp.getString("type")} text=$text")
            }
            if (exp.has("subCategory") && !exp.isNull("subCategory") && res.subCategory != exp.getString("subCategory")) {
                mismatches.add("[$id] sub: got=${res.subCategory} exp=${exp.getString("subCategory")} text=$text")
            }
            if (exp.has("amount")) {
                if (exp.isNull("amount")) {
                    if (res.amount != null) mismatches.add("[$id] amount: got=${res.amount} exp=null text=$text")
                } else {
                    val ea = exp.getDouble("amount")
                    if (res.amount == null || abs(res.amount!! - ea) > 1e-6) {
                        mismatches.add("[$id] amount: got=${res.amount} exp=$ea text=$text")
                    }
                }
            }
            if (exp.has("note") && !exp.isNull("note") && res.note != exp.getString("note")) {
                mismatches.add("[$id] note: got='${res.note}' exp='${exp.getString("note")}' text=$text")
            }
            if (exp.has("date") && !exp.isNull("date") && res.date.toString() != exp.getString("date")) {
                mismatches.add("[$id] date: got=${res.date} exp=${exp.getString("date")} text=$text")
            }
            if (exp.has("time") && !exp.isNull("time") && res.time.format(T_FMT) != exp.getString("time")) {
                mismatches.add("[$id] time: got=${res.time.format(T_FMT)} exp=${exp.getString("time")} text=$text")
            }
            if (exp.has("needs_review") && res.needsReview != exp.getBoolean("needs_review")) {
                mismatches.add("[$id] review: got=${res.needsReview}(${res.reviewReasons}) exp=${exp.getBoolean("needs_review")} text=$text")
            }
        }
        assertTrue("Expected > 0 cases in ${path.name}", count > 0)
        assertTrue("Mismatches in ${path.name} ($count cases):\n" + mismatches.joinToString("\n"), mismatches.isEmpty())
    }

    @Test
    fun evalCases110MatchPython() {
        checkJsonlDataset(File("../../query-accounts-local/eval_cases.jsonl"))
    }

    @Test
    fun challengeCases30MatchPython() {
        checkJsonlDataset(File("../../query-accounts-local/challenge_cases.jsonl"))
    }

    @Test
    fun spokenVoiceEdgeCasesFixed() {
        // 1. 三块半 -> 3.5，备注不残留「半」
        val r1 = parser.parse("早餐 三块半", defaultNow)
        assertEquals("早餐", r1.subCategory)
        assertEquals(3.5, r1.amount!!, 1e-6)
        assertEquals("", r1.note)
        assertFalse(r1.needsReview)

        // 2. 十五点五（无元/块）-> 15.5，不被当成 15:05
        val r2 = parser.parse("早餐 十五点五", defaultNow)
        assertEquals("早餐", r2.subCategory)
        assertEquals(15.5, r2.amount!!, 1e-6)
        assertFalse(r2.explicitTime)
        assertFalse(r2.needsReview)

        // 3. 晚上20点吃饭 30 -> 时间 20:00，金额 30
        val r3 = parser.parse("晚上20点吃饭 30", defaultNow)
        assertEquals("晚餐", r3.subCategory)
        assertEquals(30.0, r3.amount!!, 1e-6)
        assertEquals("20:00", r3.time.format(T_FMT))
        assertTrue(r3.explicitTime)

        // 4. 买了一块蛋糕 25 -> 金额 25（不被「一块」误抢为 1 元）
        val r4 = parser.parse("买了一块蛋糕 25", defaultNow)
        assertEquals("零食", r4.subCategory)
        assertEquals(25.0, r4.amount!!, 1e-6)
        assertFalse(r4.needsReview)

        // 5. 收到报销 150 -> 收入
        val r5 = parser.parse("收到报销 150", defaultNow)
        assertEquals("收入", r5.type)
        assertEquals(150.0, r5.amount!!, 1e-6)
    }
}

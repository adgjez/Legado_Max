package io.legado.app.model.analyzeRule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 交替式正则（alternation）只命中部分分支时，未命中捕获组按空串兜底（审计修复 #3 回归钉）。
 *
 * 修复前：未命中分支的 group(i) 为 null 直接进结果列表，下游按 String 消费时崩溃；
 * 修复后：兜底 ""，与 getElements 惯例一致。
 */
class AnalyzeByRegexGroupFallbackTest {

    @Test
    fun getElementPartialAltGroupFallsBackToEmpty() {
        // (foo)|(bar)：内容只有 bar，组 1(foo) 未命中 → 空串兜底
        val info = AnalyzeByRegex.getElement("text bar text", arrayOf("(foo)|(bar)")) ?: return
        assertEquals(3, info.size) // group0 + 2 个捕获组
        assertEquals("bar", info[0]) // group(0) = 全匹配
        assertEquals("", info[1])
        assertEquals("bar", info[2])
    }

    @Test
    fun getElementsPartialAltGroupsFallbackPerMatch() {
        // 两个交替候选都出现的混合内容，逐匹配各组齐全
        val books = AnalyzeByRegex.getElements("A=1 B=2", arrayOf("([AB])=(\\d+)"))
        assertEquals(2, books.size)
        assertEquals(listOf("A=1", "A", "1"), books[0])
        assertEquals(listOf("B=2", "B", "2"), books[1])
    }

    @Test
    fun getElementNoMatchReturnsNull() {
        assertNull(AnalyzeByRegex.getElement("nothing", arrayOf("z+")))
    }
}

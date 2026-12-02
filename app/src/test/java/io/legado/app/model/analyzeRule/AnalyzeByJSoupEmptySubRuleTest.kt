package io.legado.app.model.analyzeRule

import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookSource
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 尾随空子规则（如 `div&&`）不再触发 jsoup 空选择器异常（审计修复 #3 回归钉）。
 *
 * 修复前：子规则拆分出空段后直接进选择器循环 → jsoup 抛空选择器异常 / 解析越界，整条规则失败；
 * 修复后：空子规则跳过，等价于省略该段。
 */
class AnalyzeByJSoupEmptySubRuleTest {

    private val html = """<html><body><div class="t">hello</div><p>x</p></body></html>"""

    private fun newRule() = AnalyzeRule(Book(), BookSource()).apply { setContent(html, "http://t/") }

    @Test
    fun plainRuleBaseline() {
        val r = newRule()
        val got = r.getString("div")
        assertNotNull(got)
        assertTrue(got!!.contains("hello"))
    }

    @Test
    fun trailingEmptySubRulesSkipped() {
        // 非 CSS 循环守卫：尾随空段（div&& → 拆出 ["div","",""]）跳过而非炸空选择器
        val r = newRule()
        val got = r.getString("div&&")
        assertNotNull(got)
        assertTrue(got!!.contains("hello"))
    }

    @Test
    fun trailingEmptyCssSubRulesSkipped() {
        // CSS 循环守卫：@css 前缀路径同一语义
        val r = newRule()
        val got = r.getString("@css:div&&")
        assertNotNull(got)
        assertTrue(got!!.contains("hello"))
    }
}

package io.legado.app.model.analyzeRule

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 尾随空子规则（如 `div&&`）不再触发 jsoup 空选择器异常（审计修复 #3 回归钉）。
 *
 * 修复前：子规则拆分出空段后直接进选择器循环 → jsoup 空选择器异常 / RuleAnalyzer.trim() 越界；
 * 修复后：空子规则跳过（AnalyzeByJSoup.getElements 的 CSS/非 CSS 双循环守卫），等价于省略该段。
 *
 * 直接构造 [AnalyzeByJSoup]（纯 jsoup，零 Android 依赖）；经 AnalyzeRule 构造会拖入 appCtx 静态面，JVM 单测不可用。
 * 守卫位于 getElements 双循环，故直接调 getElements 打点（internal，同模块测试可访问）。
 */
class AnalyzeByJSoupEmptySubRuleTest {

    private val html = "<html><body><div class=\"t\">hello</div><p>x</p></body></html>"

    @Test
    fun baselineTagRule() {
        val els = AnalyzeByJSoup(html).getElements("div")
        assertFalse(els.isEmpty())
    }

    @Test
    fun trailingEmptySubRulesSkipped() {
        // 非 CSS 循环守卫：div&& 拆出含空段，跳过而非炸 RuleAnalyzer（修复前此调用直接异常）
        val els = AnalyzeByJSoup(html).getElements("div&&")
        assertFalse(els.isEmpty())
    }

    @Test
    fun trailingEmptyCssSubRulesSkipped() {
        // CSS 循环守卫：@css 前缀强制 CSS 模式（原生 jsoup select，结果确定），空段跳过而非炸选择器
        val els = AnalyzeByJSoup(html).getElements("@css:div.t&&")
        assertFalse(els.isEmpty())
        assertTrue(els.any { it.text().contains("hello") })
    }

    @Test
    fun trailingBlankSubRulesSkipped() {
        // 尾段是纯空白（"div&& "）：只判 isEmpty 时该段会进 RuleAnalyzer.trim()，queue[pos] 越界崩溃
        val els = AnalyzeByJSoup(html).getElements("div&& ")
        assertFalse(els.isEmpty())
        assertTrue(els.any { it.text().contains("hello") })
    }

    @Test
    fun trailingBlankCssSubRulesSkipped() {
        // CSS 分支同样要按 isBlank 跳过，否则 jsoup 会抛空选择器异常
        val els = AnalyzeByJSoup(html).getElements("@css:div.t&& ")
        assertFalse(els.isEmpty())
        assertTrue(els.any { it.text().contains("hello") })
    }
}

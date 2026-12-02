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
 */
class AnalyzeByJSoupEmptySubRuleTest {

    private val html = "<html><body><div class=\"t\">hello</div><p>x</p></body></html>"

    @Test
    fun plainRuleBaseline() {
        val got = AnalyzeByJSoup(html).getStringList("div")
        assertFalse(got.isEmpty())
        assertTrue(got.joinToString().contains("hello"))
    }

    @Test
    fun trailingEmptySubRulesSkipped() {
        // 非 CSS 循环守卫：div&& 拆出 ["div","",""]，空段跳过而非炸 RuleAnalyzer
        val got = AnalyzeByJSoup(html).getStringList("div&&")
        assertFalse(got.isEmpty())
        assertTrue(got.joinToString().contains("hello"))
    }

    @Test
    fun trailingEmptyCssSubRulesSkipped() {
        // CSS 循环守卫：属性选择器触发 CSS 模式，空段跳过而非炸 jsoup 选择器
        val got = AnalyzeByJSoup(html).getStringList("div.t&&")
        assertFalse(got.isEmpty())
        assertTrue(got.joinToString().contains("hello"))
    }
}

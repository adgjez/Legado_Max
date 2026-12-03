package io.legado.app.model.analyzeRule

import org.junit.Test

/**
 * RuleAnalyzer.trim() 的越界回归钉。
 *
 * 背景：规则尾段是纯空白（如 "div&& " 的尾段 " "）时，trim() 里 queue[pos] 会越界；
 * AnalyzeByJSoup 已按 isBlank 跳过空白子规则，这里再钉住 trim() 自身的边界，双保险。
 */
class RuleAnalyzerBlankSegmentTest {

    @Test
    fun blankRuleTrimDoesNotCrash() {
        RuleAnalyzer(" ").trim() // 修复前抛 StringIndexOutOfBoundsException
    }

    @Test
    fun emptyRuleTrimDoesNotCrash() {
        RuleAnalyzer("").trim()
    }
}

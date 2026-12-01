package io.legado.app.web.mcp

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import io.legado.app.data.entities.BookSource

object McpFormat {

    const val TRUNCATE_LIMIT = 100_000

    private val prettyGson = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create()

    fun detectFormat(source: String): String {
        val first = source.firstOrNull { !it.isWhitespace() && it != '\uFEFF' }
        return if (first == '{' || first == '[') "json" else "js"
    }

    fun summarizeSources(sources: List<BookSource>, search: String?): List<Map<String, Any>> {
        val summaries = sources.map { source ->
            mapOf(
                "bookSourceName" to source.bookSourceName,
                "bookSourceUrl" to source.bookSourceUrl,
                "bookSourceGroup" to source.bookSourceGroup.orEmpty(),
                "enabled" to source.enabled,
            )
        }
        if (search.isNullOrEmpty()) return summaries
        return summaries.filter { summary ->
            (summary["bookSourceName"] as String).contains(search, ignoreCase = true) ||
                (summary["bookSourceUrl"] as String).contains(search, ignoreCase = true)
        }
    }

    fun toPrettyJson(value: Any): String = prettyGson.toJson(value)

    fun prettyJson(json: String): String = prettyGson.toJson(JsonParser.parseString(json))

    fun truncate(text: String, limit: Int = TRUNCATE_LIMIT): String {
        if (text.length <= limit) return text
        return text.take(limit) + "\n…[已截断,原文 ${text.length} 字符]"
    }

    /**
     * 按应用内校验流程写回的最终消息分类单个书源：
     * 无消息=未完成，含「校验成功」=通过，含「校验失败」=失败，其余=无法判定。
     */
    fun classifyCheckMessage(message: String?): CheckState = when {
        message == null -> CheckState.NOT_COMPLETED
        message.contains("校验成功") -> CheckState.PASSED
        message.contains("校验失败") -> CheckState.FAILED
        else -> CheckState.UNCHECKABLE
    }

    /**
     * 渲染批量校验结果摘要。
     * @param requested 书源 (名称, URL) 对
     * @param messages 各 URL 的最终校验消息；无消息表示未完成
     */
    fun renderCheckSummary(
        requested: List<Pair<String, String>>,
        messages: Map<String, String?>,
    ): String {
        val failed = mutableListOf<String>()
        val passed = mutableListOf<String>()
        val uncheckable = mutableListOf<String>()
        val pending = mutableListOf<String>()
        requested.forEach { (name, url) ->
            val label = "$name($url)"
            when (classifyCheckMessage(messages[url])) {
                CheckState.PASSED -> passed += "通过 $label"
                CheckState.FAILED -> {
                    val detail = messages[url]?.substringAfter("校验失败:", "")
                    failed += "失败 $label" +
                        detail.takeIf { it.isNotEmpty() }?.let { "：$it" }.orEmpty()
                }
                CheckState.UNCHECKABLE -> uncheckable += "无法校验 $label"
                CheckState.NOT_COMPLETED -> pending += "未完成 $label"
            }
        }
        return buildString {
            appendLine("失败 ${failed.size}/${requested.size}:")
            appendLinesOrEmpty(failed)
            appendLine()
            appendLine("通过 ${passed.size}/${requested.size}:")
            appendLinesOrEmpty(passed)
            appendLine()
            appendLine("无法校验 ${uncheckable.size}/${requested.size}:")
            appendLinesOrEmpty(uncheckable)
            appendLine()
            appendLine("未完成 ${pending.size}/${requested.size}:")
            appendLinesOrEmpty(pending)
        }.trimEnd()
    }

    private fun StringBuilder.appendLinesOrEmpty(lines: List<String>) {
        if (lines.isEmpty()) appendLine("(无)") else lines.forEach { appendLine(it) }
    }

    enum class CheckState {
        PASSED,
        FAILED,
        UNCHECKABLE,
        NOT_COMPLETED
    }
}

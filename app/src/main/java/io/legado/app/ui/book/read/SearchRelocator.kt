package io.legado.app.ui.book.read

/**
 * 全文搜索「章内命中位置」再定位。
 *
 * 搜索结果（SearchResult.resultCountWithinChapter）产生后，章节内容可能因刷新/替换规则
 * 而更新，目标序号可能已不存在。本函数给出收敛位置：
 * - 目标序号存在 → 该次出现的 index（非重叠、左到右，与 Room/引擎历史行为一致）
 * - 现存出现次数少于目标 → 最后一个现存出现位置（用户仍落在有意义的结果上）
 * - 完全无出现（或空内容）→ 章首 0，杜绝负 index 导致选区漂移到整行
 */
object SearchRelocator {

    fun advanceSearchIndex(content: String, query: String, queryLength: Int, target: Int): Int {
        if (query.isEmpty() || target < 0) return 0
        var count = 0
        var index = content.indexOf(query)
        while (count != target) {
            val next = content.indexOf(query, index + queryLength)
            if (next < 0) break
            index = next
            count += 1
        }
        return if (index < 0) 0 else index
    }
}

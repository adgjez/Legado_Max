package io.legado.app.ui.book.read

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 全文搜索再定位纯函数测试（SearchRelocatorTest）。
 *
 * 背景：章节内容刷新/替换后，陈旧搜索结果的 resultCountWithinChapter 可能已不存在，
 * 原实现 indexOf 循环得到 -1 负索引，选区漂移到整行。本测试固化「陈旧/部分陈旧」的收敛行为。
 */
class SearchRelocatorTest {

    private val content = "xx AB xx AB xx AB yy"
    private val query = "AB"

    @Test
    fun freshContentLandsOnTargetOccurrence() {
        // 新鲜态：AB 出现在 3 / 9 / 15
        assertEquals(9, SearchRelocator.advanceSearchIndex(content, query, query.length, 1))
        assertEquals(15, SearchRelocator.advanceSearchIndex(content, query, query.length, 2))
    }

    @Test
    fun zeroBasedFirstOccurrence() {
        assertEquals(3, SearchRelocator.advanceSearchIndex(content, query, query.length, 0))
    }

    @Test
    fun staleResultWithFewerOccurrencesLandsOnLastExisting() {
        // 陈旧态：目标第 5 个，但只剩 3 个（0/3/6）→ 落在最后一个现存（6），不再产生 -1
        val staleContent = "AB AB AB"
        assertEquals(6, SearchRelocator.advanceSearchIndex(staleContent, query, query.length, 4))
    }

    @Test
    fun staleResultWithNoOccurrencesFallsBackToStart() {
        // 内容刷新后 query 完全消失 → 回退章首 0，而不是 -1
        assertEquals(0, SearchRelocator.advanceSearchIndex("新内容", "AB", 2, 1))
    }

    @Test
    fun emptyContentFallsBackToStart() {
        assertEquals(0, SearchRelocator.advanceSearchIndex("", "AB", 2, 0))
    }

    @Test
    fun overlappingQueryAdvancesWithoutOverlap() {
        // indexOf 语义为非重叠左到右：aaaa 中 aa 只算 2 次
        assertEquals(2, SearchRelocator.advanceSearchIndex("aaaa", "aa", 2, 1))
        // 目标超出 → 最后现存
        assertEquals(2, SearchRelocator.advanceSearchIndex("aaaa", "aa", 2, 3))
    }
}

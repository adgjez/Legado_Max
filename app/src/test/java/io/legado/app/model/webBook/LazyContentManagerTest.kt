package io.legado.app.model.webBook

import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LazyContentManager.loadPage] 的 CAS 占位并发语义测试（fetchOverride 测试缝注入 fake 取页器）。
 *
 * 钉住的语义：
 * 1. 并发 loadPage 同一 index 时只有一个调用方执行拉取（消除 TOCTOU 双拉）；
 * 2. 首个拉取者失败（返回 null）时，等待方接管重试而不是空等。
 *
 * runTest 单线程调度器在 delay 挂起点交替两个协程，窗口确定、无竞态抖动。
 * 注：fake 取页器完全绕开 AnalyzeUrl/规则引擎，实体用默认实例即可，不依赖字段值。
 */
class LazyContentManagerTest {

    private fun newManager(
        scope: kotlinx.coroutines.CoroutineScope,
        fetcher: suspend (index: Int, prevPage: PageContent) -> PageContent?
    ): LazyContentManager = LazyContentManager(
        scope = scope,
        bookSource = BookSource(),
        book = Book(),
        bookChapter = BookChapter(),
        baseUrl = "http://t/",
        redirectUrl = "http://t/",
        initialBody = "",
        nextChapterUrl = null,
        nextContentUrlRule = "",
        contentRule = "",
        webJs = null,
        callback = null,
        fetchOverride = fetcher,
    )

    @Test
    fun concurrentLoadPageSingleFetch() = runTest {
        val counter = AtomicInteger()
        val manager = newManager(this) { index, _ ->
            counter.incrementAndGet()
            delay(100) // 放大并发窗口
            PageContent("content-$index", "u${index + 1}")
        }
        manager.pages[0] = PageContent("seed", "u1")

        val j1 = async { manager.loadPage(1) }
        val j2 = async { manager.loadPage(1) }
        val r1 = j1.await()
        val r2 = j2.await()

        assertNotNull(r1)
        assertSame(r1, r2) // 同一页对象，来自同一份拉取
        assertEquals(1, counter.get()) // 只有一个调用方执行拉取
        assertSame(r1, manager.pages[1])
    }

    @Test
    fun failedFetcherTakesOverRetry() = runTest {
        val counter = AtomicInteger()
        val manager = newManager(this) { index, _ ->
            val n = counter.incrementAndGet()
            delay(100)
            if (n == 1) null else PageContent("retry-$index", null) // 首次调用必失败
        }
        manager.pages[0] = PageContent("seed", "u1")

        val j1 = async { manager.loadPage(1) } // 首个拉取者：失败
        val j2 = async { manager.loadPage(1) } // 等待者：接管重试
        val r1 = j1.await()
        val r2 = j2.await()

        assertNull("失败方应返回 null", r1)
        assertNotNull("接管方应拿到重试产物", r2)
        assertEquals(2, counter.get()) // 首次失败 + 接管成功
    }

    @Test
    fun prefetchGoesThroughSharedLoadPage() = runBlocking {
        // 回归钉：预取链必须复用 loadPage 的 CAS 路径。fetchOverride 只被 loadPage 识别，
        // 能拿到 fake 产物即证明生产预取不再走旧的内联拉取实现（CAS 不再是不可达代码）
        val counter = AtomicInteger()
        val delivered = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val manager = LazyContentManager(
            scope = this,
            bookSource = BookSource(),
            book = Book(),
            bookChapter = BookChapter(),
            baseUrl = "http://t/",
            redirectUrl = "http://t/",
            initialBody = "",
            nextChapterUrl = null,
            nextContentUrlRule = "",
            contentRule = "",
            webJs = null,
            callback = object : LazyContentCallback {
                override fun onPageLoaded(pageIndex: Int, content: String) {
                    delivered.add(pageIndex)
                }
            },
            fetchOverride = { index, _ ->
                counter.incrementAndGet()
                PageContent("content-$index", null)
            },
        )
        manager.pages[0] = PageContent("seed", "u1")

        assertTrue(manager.prefetchNextPage())
        withTimeout(5_000) {
            while (delivered.isEmpty()) delay(10)
        }
        assertEquals(1, counter.get())
        assertEquals(listOf(1), delivered.toList())
    }
}

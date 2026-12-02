package io.legado.app.model.webBook

import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [LazyContentManager.loadPage] 的 CAS 占位并发语义测试（fetchOverride 测试缝注入 fake 取页器）。
 *
 * 钉住的语义：
 * 1. 并发 loadPage 同一 index 时只有一个调用方执行拉取（消除 TOCTOU 双拉）；
 * 2. 首个拉取者失败（返回 null）时，等待方接管重试而不是空等。
 *
 * runTest 单线程调度器在 delay 挂起点交替两个协程，窗口确定、无竞态抖动。
 */
class LazyContentManagerTest {

    private fun newManager(
        scope: kotlinx.coroutines.CoroutineScope,
        fetcher: suspend (index: Int, prevPage: PageContent) -> PageContent?
    ): LazyContentManager = LazyContentManager(
        scope = scope,
        bookSource = BookSource().apply { name = "t" },
        book = Book().apply { bookUrl = "http://t/book" },
        bookChapter = BookChapter().apply { bookUrl = "http://t/book"; name = "c" },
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
            kotlinx.coroutines.delay(100) // 放大并发窗口
            PageContent("content-$index", "u${index + 1}")
        }
        manager.pages[0] = PageContent("seed", "u1")

        val j1 = kotlinx.coroutines.async { manager.loadPage(1) }
        val j2 = kotlinx.coroutines.async { manager.loadPage(1) }
        val r1 = j1.await()
        val r2 = j2.await()

        assertNotNull(r1)
        assertSame(r1, r2) // 同一页对象，来自同一份拉取
        assertEquals("只有一个调用方执行拉取", 1, counter.get())
        assertEquals(r1, manager.pages[1])
    }

    @Test
    fun failedFetcherTakesOverRetry() = runTest {
        val counter = AtomicInteger()
        val manager = newManager(this) { index, _ ->
            val n = counter.incrementAndGet()
            kotlinx.coroutines.delay(100)
            if (n == 1) null else PageContent("retry-$index", null) // 首次调用必失败
        }
        manager.pages[0] = PageContent("seed", "u1")

        val j1 = kotlinx.coroutines.async { manager.loadPage(1) } // 首个拉取者：失败
        val j2 = kotlinx.coroutines.async { manager.loadPage(1) } // 等待者：接管重试
        val r1 = j1.await()
        val r2 = j2.await()

        assertNull(r1, "失败方应返回 null")
        assertNotNull(r2, "接管方应拿到重试产物")
        assertEquals("拉取恰好两次（首次失败 + 接管成功）", 2, counter.get())
    }
}

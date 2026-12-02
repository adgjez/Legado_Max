package io.legado.app.model.webBook

import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.isVideo
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.HtmlFormatter
import io.legado.app.model.analyzeRule.AnalyzeRule
import io.legado.app.model.analyzeRule.AnalyzeRule.Companion.setToastRuleType
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.utils.NetworkUtils
import kotlin.jvm.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.apache.commons.text.StringEscapeUtils
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class PageContent(
    val content: String,
    val nextUrl: String?,
)

interface LazyContentCallback {
    fun onPageLoading(pageIndex: Int) {}
    fun onPageLoaded(pageIndex: Int, content: String)
}

class LazyContentManager(
    private val scope: CoroutineScope,
    private val bookSource: BookSource,
    private val book: Book,
    private val bookChapter: BookChapter,
    private val baseUrl: String,
    private val redirectUrl: String,
    private val initialBody: String,
    private val nextChapterUrl: String?,
    private val nextContentUrlRule: String,
    private val contentRule: String,
    private val webJs: String?,
    private val callback: LazyContentCallback? = null,
    // 测试缝：注入非空 fake 取页器时 loadPage 跳过真实网络拉取/解析（用于验证 CAS 并发语义）；生产调用默认 null，零影响
    val fetchOverride: (suspend (index: Int, prevPage: PageContent) -> PageContent?)? = null,
) {
    val pages = ConcurrentHashMap<Int, PageContent>()
    private val loadingPages = ConcurrentHashMap<Int, AtomicBoolean>()

    val totalPages: AtomicInteger = AtomicInteger(-1)

    private var prefetchJob: Job? = null

    /** 已回调给排版的页号：同一 index 只 append 一次（CAS 等待方拿到同一份 PageContent 时不再重复追加） */
    private val deliveredPages = ConcurrentHashMap.newKeySet<Int>()

    val isCompleted: AtomicBoolean = AtomicBoolean(false)

    private val lock = Any()

    /**
     * saveToCache 的"已保存"位：IO 线程的预取完成回调与 UI 线程的 isFullyLoaded() 可能同时触发，
     * 用 CAS 抢占，避免两个线程同时写同一章节缓存文件；失败/空内容时复位，允许下次重试。
     */
    private val cacheSaved = AtomicBoolean(false)

    fun getPage(index: Int): PageContent? = pages[index]

    fun isPageLoaded(index: Int): Boolean = pages.containsKey(index)

    fun isPageLoading(index: Int): Boolean = loadingPages[index]?.get() == true

    fun isAnyPageLoading(): Boolean = loadingPages.values.any { it.get() }

    fun getAllLoadedContent(): String {
        val sortedPages = pages.keys.sorted()
        return sortedPages.mapNotNull { pages[it]?.content }.joinToString("\n")
    }

    fun getNextPageToLoad(): Int {
        synchronized(lock) {
            if (isCompleted.get()) return -1
            val maxLoadedIndex = if (pages.isEmpty()) -1 else pages.keys.max()
            val nextIdx = maxLoadedIndex + 1
            if (isPageLoaded(nextIdx) || isPageLoading(nextIdx)) return -1
            return nextIdx
        }
    }

    suspend fun loadInitialPage(): PageContent {
        val analyzeRule = AnalyzeRule(book, bookSource)
        analyzeRule.setContent(initialBody, baseUrl)
        analyzeRule.setRedirectUrl(redirectUrl)
        analyzeRule.setToastRuleType("CONTENT")

        val content = analyzeRule.getString(contentRule, unescape = false)
        val nextUrl = if (nextContentUrlRule.isNotBlank()) {
            analyzeRule.getStringList(nextContentUrlRule, isUrl = true)?.firstOrNull()
        } else {
            null
        }

        val pageContent = PageContent(content, nextUrl)
        pages[0] = pageContent

        return pageContent
    }

    fun prefetchNextPage(): Boolean {
        // 同一时刻只跑一个预取任务：高频触发时不再「取消在途→重拉」（旧实现靠 loadingPages 预占位达到同样效果）
        if (prefetchJob?.isActive == true) return false
        val nextIdx: Int
        synchronized(lock) {
            nextIdx = getNextPageToLoad()
            if (nextIdx < 0) return false
        }

        AppLog.put("懒加载: 开始预加载第${nextIdx + 1}页")
        callback?.onPageLoading(nextIdx)

        prefetchJob = kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
            try {
                // 拉取/占位/解析统一走 loadPage：CAS 保证同一 index 至多一个拉取者
                // （用户翻页按需取页与预取链并发时同样成立），这里只负责把新页追加进排版
                val pageContent = loadPage(nextIdx) ?: return@launch
                if (!deliveredPages.add(nextIdx)) return@launch
                AppLog.put("懒加载: 第${nextIdx + 1}页加载成功，内容长度=${pageContent.content.length}")
                callback?.onPageLoaded(nextIdx, pageContent.content)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.put("懒加载: 预加载失败: ${e.localizedMessage}", e)
            }
        }
        return true
    }

    suspend fun loadPage(index: Int): PageContent? {
        if (index < 0) return null

        pages[index]?.let { return it }

        if (index == 0) {
            return loadInitialPage()
        }

        // CAS 占位：并发 loadPage（用户翻页 + 预取链）同时命中同一 index 时，
        // 原「轮询后无条件置位」会让两个调用方都拉一遍同一 URL（双份流量/双写）。
        // 占位成功才拉取；已在拉取则等；前占位者失败（标志复位且无产出）时 CAS 接管。
        var owner: AtomicBoolean? = null
        while (true) {
            val flag = AtomicBoolean(true)
            val prev = loadingPages.putIfAbsent(index, flag)
            if (prev == null) {
                owner = flag
                break
            }
            // 顺序关键：先查结果——成功的前占位者在复位标志前一定已写入 pages[index]；
            // 若先判 !prev.get() 会在成功完成瞬间误判「失败」而接管重拉（双拉回归）
            pages[index]?.let { return it }
            if (!prev.get()) {
                // 前占位者已结束且未产出（失败）：CAS 接管——只有仍看到同一个旧标志对象的一方
                // 能 replace 成功，保证至多一个接管者；输给 CAS 则回环等新接管者的标志
                if (loadingPages.replace(index, prev, flag)) {
                    owner = flag
                    break
                }
                continue
            }
            kotlinx.coroutines.delay(50)
        }

        return try {
            var prevPage = pages[index - 1]
            if (prevPage == null) {
                prevPage = loadPage(index - 1) ?: return null
            }

            // 测试缝：fake 取页器接管「拉取+解析」整段（含 nextUrl 守卫——fake 数据由测试控制）；
            // 返回 null = 本次拉取失败，finally 复位标志后由接管方重试
            val override = fetchOverride
            if (override != null) {
                val fetched = override(index, prevPage)
                if (fetched != null) {
                    pages[index] = fetched
                }
                return fetched
            }

            val nextUrl = prevPage.nextUrl
            if (nextUrl.isNullOrBlank()) {
                isCompleted.set(true)
                saveToCache()
                totalPages.set(index)
                return null
            }

            if (!nextChapterUrl.isNullOrEmpty() &&
                NetworkUtils.getAbsoluteURL(redirectUrl, nextUrl) ==
                NetworkUtils.getAbsoluteURL(redirectUrl, nextChapterUrl)
            ) {
                isCompleted.set(true)
                saveToCache()
                totalPages.set(index)
                return null
            }

            AppLog.put("懒加载: 请求第${index + 1}页 URL: $nextUrl")
            val analyzeUrl = AnalyzeUrl(
                mUrl = nextUrl,
                source = bookSource,
                ruleData = book,
                coroutineContext = kotlin.coroutines.coroutineContext,
            )
            val res = analyzeUrl.getStrResponseAwait(jsStr = webJs)

            res.body?.let { body ->
                val analyzeRule = AnalyzeRule(book, bookSource)
                analyzeRule.setContent(body, nextUrl)
                val rUrl = analyzeRule.setRedirectUrl(res.url)
                analyzeRule.setToastRuleType("CONTENT")

                var content = analyzeRule.getString(contentRule, unescape = false)
                if (!book.isAudio && !book.isVideo) {
                    // 与原 prefetch 路径保持一致的网页正文处理（特殊样式占位、保留空行、HTML 实体）
                    val useHtmlMap = mutableMapOf<String, String>()
                    if (AppConfig.adaptSpecialStyle) {
                        content = AppPattern.useHtmlRegex.replace(content) { matchResult ->
                            val placeholder = "{usehtml_${useHtmlMap.size}}"
                            useHtmlMap[placeholder] = matchResult.value
                            placeholder
                        }
                    }
                    content = HtmlFormatter.formatKeepImg(content, rUrl, AppConfig.keepBlankLine)
                    if (content.indexOf('&') > -1) {
                        content = StringEscapeUtils.unescapeHtml4(content)
                    }
                    useHtmlMap.forEach { (placeholder, originalContent) ->
                        content = content.replace(placeholder, originalContent)
                    }
                }
                val nextNextUrl = if (nextContentUrlRule.isNotBlank()) {
                    analyzeRule.getStringList(nextContentUrlRule, isUrl = true)?.firstOrNull()
                } else {
                    null
                }

                val pageContent = PageContent(content, nextNextUrl)
                pages[index] = pageContent
                pageContent
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 切章/退出时的主动取消：不是失败，静默结束（finally 仍会复位占位标志）
            throw e
        } catch (e: Exception) {
            AppLog.put("加载第${index}页失败: ${e.localizedMessage}", e)
            null
        } finally {
            // 只复位自己拿到的标志：若已被接管方 CAS 换掉，旧标志对象成孤儿，置 false 无副作用
            owner?.set(false)
        }
    }

    fun cancel() {
        prefetchJob?.cancel()
    }

    fun hasMorePages(): Boolean {
        if (isCompleted.get()) return false
        val maxLoadedIndex = if (pages.isEmpty()) -1 else pages.keys.max()
        val currentPage = pages[maxLoadedIndex] ?: return false
        return !currentPage.nextUrl.isNullOrBlank()
    }

    /**
     * 保存完整内容到缓存文件
     * 成功后置 saved-once 标志：完成态后每次翻页经 isFullyLoaded() 触发时不再重复重写
     */
    fun saveToCache() {
        if (!cacheSaved.compareAndSet(false, true)) return
        try {
            val fullContent = getAllLoadedContent()
            if (fullContent.isNotBlank()) {
                io.legado.app.help.book.BookHelp.saveText(book, bookChapter, fullContent)
                io.legado.app.constant.AppLog.put("懒加载: 已保存完整内容到缓存，章节${bookChapter.index}，长度=${fullContent.length}")
            } else {
                cacheSaved.set(false)
            }
        } catch (e: Exception) {
            cacheSaved.set(false)
            io.legado.app.constant.AppLog.put("懒加载保存缓存失败: ${e.localizedMessage}", e)
        }
    }
}

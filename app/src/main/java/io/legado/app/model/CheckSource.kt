package io.legado.app.model

import android.content.Context
import io.legado.app.R
import io.legado.app.constant.IntentAction
import io.legado.app.data.entities.BookSourcePart
import io.legado.app.help.CacheManager
import io.legado.app.help.IntentData
import io.legado.app.service.CheckSourceService
import io.legado.app.utils.startService
import splitties.init.appCtx

object CheckSource {
    const val EXTRA_SESSION_ID = "checkSourceSessionId"
    const val EXTRA_SELECTED_SOURCES_KEY = "checkSourceSelectedSourcesKey"

    var keyword = "我的"

    //校验设置
    var timeout = CacheManager.getLong("checkSourceTimeout") ?: 180000L
    var wSourceComment = CacheManager.get("wSourceComment")?.toBoolean() ?: true
    var checkDomain = CacheManager.get("checkDomain")?.toBoolean() ?: false
    var checkSearch = CacheManager.get("checkSearch")?.toBoolean() ?: true
    var checkDiscovery = CacheManager.get("checkDiscovery")?.toBoolean() ?: true
    var checkInfo = CacheManager.get("checkInfo")?.toBoolean() ?: true
    var checkCategory = CacheManager.get("checkCategory")?.toBoolean() ?: true
    var checkContent = CacheManager.get("checkContent")?.toBoolean() ?: true
    val summary get() = upSummary()

    /**
     * 启动书源校验
     * @param context 上下文
     * @param sources 书源列表
     */
    fun start(context: Context, sources: List<BookSourcePart>) {
        val selectedIds = sources.map {
            it.bookSourceUrl
        }
        start(context, selectedIds)
    }

    fun start(context: Context, sourceUrls: Collection<String>) {
        val selectedIds = sourceUrls.toList()
        IntentData.put("checkSourceSelectedIds", selectedIds)
        context.startService<CheckSourceService> {
            action = IntentAction.start
        }
    }

    /**
     * 启动一次带会话 ID 的校验（MCP 工具用）。
     * 会话内结果经 [Debug.recordCheckResult] 归档，可与全局校验隔离。
     * @return 承载待校验源 URL 的 IntentData key
     */
    fun start(context: Context, sources: List<BookSourcePart>, sessionId: Long): String {
        Debug.prepareCheckSession(sessionId, sources.map { it.bookSourceUrl })
        val urls = sources.map { it.bookSourceUrl }
        val selectedSourcesKey = IntentData.put(urls)
        try {
            context.startService<CheckSourceService> {
                action = IntentAction.start
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_SELECTED_SOURCES_KEY, selectedSourcesKey)
            }
        } catch (error: Exception) {
            IntentData.get<Any>(selectedSourcesKey)
            Debug.finishChecking(sessionId)
            throw error
        }
        return selectedSourcesKey
    }

    /**
     * 停止书源校验
     * @param context 上下文
     */
    fun stop(context: Context) {
        context.startService<CheckSourceService> {
            action = IntentAction.stop
        }
    }

    /** 停止指定会话的校验（MCP 工具用） */
    fun stop(context: Context, sessionId: Long) {
        context.startService<CheckSourceService> {
            action = IntentAction.stop
            putExtra(EXTRA_SESSION_ID, sessionId)
        }
    }

    /**
     * 恢复书源校验
     * @param context 上下文
     */
    fun resume(context: Context) {
        context.startService<CheckSourceService> {
            action = IntentAction.resume
        }
    }

    /**
     * 保存配置
     */
    fun putConfig() {
        CacheManager.put("checkSourceTimeout", timeout)
        CacheManager.put("wSourceComment", wSourceComment)
        CacheManager.put("checkDomain", checkDomain)
        CacheManager.put("checkSearch", checkSearch)
        CacheManager.put("checkDiscovery", checkDiscovery)
        CacheManager.put("checkInfo", checkInfo)
        CacheManager.put("checkCategory", checkCategory)
        CacheManager.put("checkContent", checkContent)
    }

    /**
     * 更新摘要信息
     * @return 摘要字符串
     */
    private fun upSummary(): String {
        var checkItem = ""
        if (checkDomain) checkItem = "$checkItem ${appCtx.getString(R.string.domain)}"
        if (checkSearch) checkItem = "$checkItem ${appCtx.getString(R.string.search)}"
        if (checkDiscovery) checkItem = "$checkItem ${appCtx.getString(R.string.discovery)}"
        if (checkInfo) checkItem = "$checkItem ${appCtx.getString(R.string.source_tab_info)}"
        if (checkCategory) checkItem = "$checkItem ${appCtx.getString(R.string.chapter_list)}"
        if (checkContent) checkItem = "$checkItem ${appCtx.getString(R.string.main_body)}"
        return appCtx.getString(
            R.string.check_source_config_summary,
            (timeout / 1000).toString(),
            checkItem
        )
    }
}

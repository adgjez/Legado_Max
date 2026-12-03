package io.legado.app.web.mcp

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingContext
import io.legado.app.api.controller.BookSourceController
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp

fun Application.configureMcp(
    tokenRequiredProvider: () -> Boolean,
    tokenProvider: () -> String?,
    unauthorizedMessage: () -> String,
    allowedHosts: List<String>,
    allowedOrigins: List<String>,
    serverFactory: RoutingContext.() -> Server,
) {
    intercept(ApplicationCallPipeline.Plugins) {
        context.response.header(HttpHeaders.CacheControl, "no-store")
        if (tokenRequiredProvider()) {
            // 连续鉴权失败后按指数退避封禁入口：短令牌可枚举，无限 401 试错等于给爆破开绿灯
            val waitMillis = McpAuthThrottle.remainingBlockMillis()
            if (waitMillis > 0) {
                context.response.header(HttpHeaders.RetryAfter, retryAfterSeconds(waitMillis))
                context.respondText(text = unauthorizedMessage(), status = HttpStatusCode.TooManyRequests)
                finish()
                return@intercept
            }
            val tokenValid = BookSourceController.matchesJsSourceApiToken(
                tokenProvider(),
                context.request.header(McpAccess.TOKEN_HEADER),
            )
            if (!tokenValid) {
                val blockedMillis = McpAuthThrottle.onFailure()
                if (blockedMillis > 0) {
                    context.response.header(HttpHeaders.RetryAfter, retryAfterSeconds(blockedMillis))
                }
                context.respondText(text = unauthorizedMessage(), status = HttpStatusCode.Unauthorized)
                finish()
                return@intercept
            }
            McpAuthThrottle.onSuccess()
        }
    }
    mcpStreamableHttp(
        path = McpAccess.PATH,
        allowedHosts = allowedHosts,
        allowedOrigins = allowedOrigins,
        block = serverFactory,
    )
}

/** Retry-After 秒数（向上取整）：客户端至少等这么久再试 */
private fun retryAfterSeconds(millis: Long): String = ((millis + 999) / 1000).toString()

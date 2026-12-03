package io.legado.app.web.mcp

/**
 * MCP 鉴权失败退避（纯内存、进程内共享）。
 *
 * 局域网内令牌是可枚举的短字符串时，无限制的 401 试错等于给爆破开绿灯；
 * 连续失败达到阈值后按指数退避封禁鉴权入口，成功一次即清零。
 * 不持久化：服务重启会清零，但重启本身也让攻击者丢失了连续失败的增量信息。
 *
 * 纯 Kotlin，无 Android/Ktor 依赖，可 JVM 单测。
 */
internal object McpAuthThrottle {

    private const val MAX_FAILURES_BEFORE_BLOCK = 5
    private const val BASE_BLOCK_MS = 2_000L
    private const val MAX_BLOCK_MS = 60_000L

    private var failures = 0
    private var blockedUntil = 0L

    /** 剩余封禁时间（毫秒）；0 表示未封禁 */
    @Synchronized
    fun remainingBlockMillis(now: Long = System.currentTimeMillis()): Long =
        (blockedUntil - now).coerceAtLeast(0L)

    /**
     * 记录一次鉴权失败。
     * @return 本次触发的封禁时长（毫秒），未触发封禁返回 0
     */
    @Synchronized
    fun onFailure(now: Long = System.currentTimeMillis()): Long {
        failures++
        if (failures < MAX_FAILURES_BEFORE_BLOCK) return 0
        val exponent = (failures - MAX_FAILURES_BEFORE_BLOCK).coerceIn(0, 5)
        val block = (BASE_BLOCK_MS shl exponent).coerceAtMost(MAX_BLOCK_MS)
        blockedUntil = now + block
        return block
    }

    /** 鉴权成功：清零失败计数与封禁 */
    @Synchronized
    fun onSuccess() {
        failures = 0
        blockedUntil = 0L
    }

    /** 测试用：重置状态 */
    @Synchronized
    fun resetForTest() {
        failures = 0
        blockedUntil = 0L
    }
}

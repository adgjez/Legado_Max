package io.legado.app.web.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * MCP 鉴权退避回归钉：连续失败后封禁、指数增长且封顶、成功清零、到期自动解除。
 * 纯函数对象，无 Android 依赖。
 */
class McpAuthThrottleTest {

    @Before
    fun setUp() {
        McpAuthThrottle.resetForTest()
    }

    @Test
    fun noBlockBeforeThreshold() {
        repeat(4) { assertEquals(0L, McpAuthThrottle.onFailure(1_000L)) }
        assertEquals(0L, McpAuthThrottle.remainingBlockMillis(1_000L))
    }

    @Test
    fun blocksAtThresholdAndGrowsExponentially() {
        repeat(4) { McpAuthThrottle.onFailure(1_000L) }
        assertTrue("第 5 次失败应触发封禁", McpAuthThrottle.onFailure(1_000L) > 0)
        assertTrue(McpAuthThrottle.remainingBlockMillis(1_000L) > 0)

        val first = McpAuthThrottle.onFailure(1_000L)
        val second = McpAuthThrottle.onFailure(1_000L)
        assertTrue("退避应随失败次数增长", second > first)
    }

    @Test
    fun successClearsThrottle() {
        repeat(5) { McpAuthThrottle.onFailure(1_000L) }
        McpAuthThrottle.onSuccess()
        assertEquals(0L, McpAuthThrottle.remainingBlockMillis(1_000L))
    }

    @Test
    fun blockExpires() {
        repeat(5) { McpAuthThrottle.onFailure(1_000L) }
        assertTrue(McpAuthThrottle.remainingBlockMillis(1_000L) > 0)
        assertEquals(0L, McpAuthThrottle.remainingBlockMillis(1_000_000L))
    }
}

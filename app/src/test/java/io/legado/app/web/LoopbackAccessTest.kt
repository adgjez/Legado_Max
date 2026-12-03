package io.legado.app.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回环判定回归钉：IPv4/IPv6 本机均识别，局域网地址不误放行。 */
class LoopbackAccessTest {

    @Test
    fun recognizesIpv4Loopback() {
        assertTrue(LoopbackAccess.isLoopback("127.0.0.1"))
        assertTrue(LoopbackAccess.isLoopback("127.0.0.2"))
    }

    @Test
    fun recognizesIpv6Loopback() {
        assertTrue(LoopbackAccess.isLoopback("::1"))
        assertTrue(LoopbackAccess.isLoopback("0:0:0:0:0:0:0:1"))
    }

    @Test
    fun rejectsLanAndUnknown() {
        assertFalse(LoopbackAccess.isLoopback("192.168.1.2"))
        assertFalse(LoopbackAccess.isLoopback("10.0.0.8"))
        assertFalse(LoopbackAccess.isLoopback(null))
        assertFalse(LoopbackAccess.isLoopback(""))
        assertFalse(LoopbackAccess.isLoopback("not-an-ip"))
    }
}

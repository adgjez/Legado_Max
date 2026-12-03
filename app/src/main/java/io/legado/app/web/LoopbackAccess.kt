package io.legado.app.web

import java.net.InetAddress

/**
 * 判断调用方是否本机回环。
 *
 * 用途：令牌保护关闭时，把"保存即执行"的高风险接口（如 /saveJsSource）限制为本机访问，
 * 避免局域网内任意设备无需凭证就能写入 JS 书源。
 */
internal object LoopbackAccess {

    fun isLoopback(remoteIp: String?): Boolean {
        if (remoteIp.isNullOrBlank()) return false
        return runCatching { InetAddress.getByName(remoteIp).isLoopbackAddress }.getOrDefault(false)
    }
}

package io.legado.app.help.http

import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HTTP 日志脱敏回归钉（MCP 会把日志发给远端 AI 客户端，脱敏不能漏）。
 *
 * 覆盖上一轮审查指出的四类漏网：未列名 query（code/sig）、header 值内嵌 token（Referer）、
 * 数字型 JSON 秘密、XML 标签包裹的秘密。
 */
class HttpLogSanitizerTest {

    @Test
    fun redactsOauthCodeAndSignatureInUrl() {
        val url = "https://api.example.com/login?code=abc123&sig=deadbeef&page=2".toHttpUrl()
        val text = HttpLogSanitizer.redactUrl(url)
        assertFalse(text.contains("abc123"))
        assertFalse(text.contains("deadbeef"))
        assertTrue(text.contains("page=2"))
    }

    @Test
    fun redactsTokenInRefererHeader() {
        val headers = Headers.Builder()
            .add("Referer", "https://example.com/a?token=secret-token")
            .add("Accept", "text/html")
            .build()
        val text = HttpLogSanitizer.formatHeaders(headers)
        assertFalse(text.contains("secret-token"))
        assertTrue(text.contains("Accept: text/html"))
    }

    @Test
    fun redactsNumericSecretsInJson() {
        val text = HttpLogSanitizer.redactFreeText("""{"password": 123456, "name":"bob"}""")
        assertFalse(text.contains("123456"))
        assertTrue(text.contains("bob"))
    }

    @Test
    fun redactsXmlWrappedSecrets() {
        val text = HttpLogSanitizer.redactFreeText("<login><password>p@ss</password><user>bob</user></login>")
        assertFalse(text.contains("p@ss"))
        assertTrue(text.contains("bob"))
    }

    @Test
    fun keepsHarmlessQueryParams() {
        val text = HttpLogSanitizer.redactFreeText("https://a.com/list?page=3&sort=desc")
        assertTrue(text.contains("page=3"))
        assertTrue(text.contains("sort=desc"))
    }
}

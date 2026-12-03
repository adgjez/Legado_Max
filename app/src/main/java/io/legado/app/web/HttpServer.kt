package io.legado.app.web

import android.graphics.Bitmap
import fi.iki.elonen.NanoHTTPD
import io.legado.app.api.ReturnData
import io.legado.app.api.controller.BackupController
import io.legado.app.api.controller.BookController
import io.legado.app.api.controller.BookSourceController
import io.legado.app.api.controller.ReplaceRuleController
import io.legado.app.api.controller.RssSourceController
import io.legado.app.constant.ReadConstants
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.service.WebService
import io.legado.app.utils.GSON
import io.legado.app.utils.LogUtils
import io.legado.app.utils.stackTraceStr
import io.legado.app.web.utils.AssetsWeb
import kotlinx.coroutines.runBlocking
import okio.Pipe
import okio.buffer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class HttpServer(port: Int) : NanoHTTPD(port) {
    private val assetsWeb = AssetsWeb("web")

    private val apiPaths = setOf(
        "/getBookSource", "/getBookSources",
        "/getBookshelf", "/getChapterList", "/refreshToc", "/getBookContent",
        "/cover", "/image", "/getReadConfig",
        "/getRssSource", "/getRssSources",
        "/getReplaceRules", "/backupPreview", "/backup", "/backup/",
        "/saveBookSource", "/saveBookSources", "/deleteBookSources",
        "/saveBook", "/deleteBook", "/saveBookProgress", "/addLocalBook", "/saveReadConfig",
        "/saveRssSource", "/saveRssSources", "/deleteRssSources",
        "/saveReplaceRule", "/deleteReplaceRule", "/testReplaceRule"
    )

    private fun isApiRequest(uri: String): Boolean = uri in apiPaths

    private fun checkAuth(session: IHTTPSession): Response? {
        if (!AppConfig.webServiceAuthEnabled) return null
        val token = session.parameters["token"]?.firstOrNull()
            ?: session.headers["authorization"]?.removePrefix("Bearer ")
            ?: session.headers["token"]
        if (token.isNullOrBlank() || token != AppConfig.webServiceToken) {
            return newFixedLengthResponse(
                Response.Status.UNAUTHORIZED,
                "application/json",
                """{"isSuccess":false,"errorMsg":"Unauthorized: invalid or missing token"}"""
            ).apply {
                addHeader("Access-Control-Allow-Origin", session.headers["origin"] ?: "*")
                addHeader("WWW-Authenticate", "Bearer realm=\"legado\"")
            }
        }
        return null
    }

    override fun serve(session: IHTTPSession): Response {
        WebService.serve()
        var returnData: ReturnData? = null
        //必须保留完整头（含boundary）：用contentType重写会剥掉boundary，multipart解析必然失败
        val ct = ContentType(session.headers["content-type"]).tryUTF8()
        session.headers["content-type"] = ct.contentTypeHeader
        var uri = session.uri

        val startAt = System.currentTimeMillis()
        LogUtils.d(TAG) {
            "${session.method.name} - $uri - ${session.queryParameterString} - Start($startAt)"
        }

        try {
            when (session.method) {
                Method.OPTIONS -> {
                    val response = newFixedLengthResponse("")
                    response.addHeader("Access-Control-Allow-Methods", "POST")
                    response.addHeader("Access-Control-Allow-Headers", "content-type,authorization,token,x-legado-token")
                    response.addHeader("Access-Control-Allow-Origin", session.headers["origin"])
                    return response
                }

                Method.POST -> {
                    if (isApiRequest(uri)) {
                        val authResponse = checkAuth(session)
                        if (authResponse != null) return authResponse
                    }

                    // 令牌保护关闭时，/saveJsSource 只允许本机：保存的 JS 源会在下一次抓取时执行，
                    // 把它暴露给整个局域网等于无凭证远程执行（与 MCP 的收口策略一致）
                    if (uri == "/saveJsSource" &&
                        !AppConfig.jsSourceApiTokenRequired &&
                        !LoopbackAccess.isLoopback(session.remoteIpAddress)
                    ) {
                        return newFixedLengthResponse(
                            Response.Status.FORBIDDEN,
                            "application/json",
                            """{"isSuccess":false,"errorMsg":"令牌保护已关闭：JS 源保存接口仅允许本机访问"}"""
                        )
                    }

                    // JS 源保存走独立的 jsSourceApiToken 令牌层（与 MCP 共用同一令牌）
                    if (uri == "/saveJsSource") {
                        val validation = BookSourceController.validateJsSourceRequest(session.headers)
                        if (validation != null) {
                            val status = if (validation.errorMsg.contains("令牌")) {
                                Response.Status.UNAUTHORIZED
                            } else {
                                Response.Status.BAD_REQUEST
                            }
                            return newFixedLengthResponse(
                                status,
                                "application/json",
                                GSON.toJson(validation)
                            ).apply {
                                addHeader("Access-Control-Allow-Origin", session.headers["origin"])
                            }
                        }
                    }

                    var postData: String? = null
                    val files = HashMap<String, String>()
                    if (uri == "/addLocalBook") {
                        session.parseBody(files)
                        postData = files["postData"]
                    } else {
                        val contentLength = session.headers["content-length"]?.toIntOrNull() ?: 0
                        if (contentLength > 0) {
                            val inputStream = session.inputStream
                            val buffer = ByteArray(contentLength)
                            var offset = 0
                            while (offset < contentLength) {
                                val read = inputStream.read(buffer, offset, contentLength - offset)
                                if (read == -1) break
                                offset += read
                            }
                            postData = String(buffer, 0, offset, Charsets.UTF_8)
                        }
                    }

                    returnData = runBlocking {
                        when (uri) {
                            "/saveBookSource" -> BookSourceController.saveSource(postData)
                            "/saveJsSource" -> BookSourceController.saveJsSource(
                                postData,
                                session.parameters["openedSourceUrl"]?.firstOrNull(),
                            )
                            "/saveBookSources" -> BookSourceController.saveSources(postData)
                            "/deleteBookSources" -> BookSourceController.deleteSources(postData)
                            "/saveRssSource" -> RssSourceController.saveSource(postData)
                            "/saveRssSources" -> RssSourceController.saveSources(postData)
                            "/deleteRssSources" -> RssSourceController.deleteSources(postData)
                            "/saveBook" -> BookController.saveBook(postData)
                            "/deleteBook" -> BookController.deleteBook(postData)
                            "/saveBookProgress" -> BookController.saveBookProgress(postData)
                            "/addLocalBook" -> BookController.addLocalBook(session.parameters, files)
                            "/saveReadConfig" -> BookController.saveWebReadConfig(postData)
                            "/saveReplaceRule" -> ReplaceRuleController.saveRule(postData)
                            "/deleteReplaceRule" -> ReplaceRuleController.delete(postData)
                            "/testReplaceRule" -> ReplaceRuleController.testRule(postData)
                            else -> null
                        }
                    }
                }

                Method.GET -> {
                    if (isApiRequest(uri)) {
                        val authResponse = checkAuth(session)
                        if (authResponse != null) return authResponse
                    }

                    val parameters = session.parameters

                    when (uri) {
                        //书架页按钮会以 /backup/ 带尾斜杠访问，两种写法都要命中备份接口
                        "/backup", "/backup/" -> {
                            val response = BackupController.backup()
                            response.addHeader("Access-Control-Allow-Origin", session.headers["origin"])
                            LogUtils.d(TAG) {
                                "${session.method.name} - $uri - End($startAt)"
                            }
                            return response
                        }
                    }

                    returnData = when (uri) {
                        "/getBookSource" -> BookSourceController.getSource(parameters)
                        "/getBookSources" -> BookSourceController.sources
                        "/getBookshelf" -> BookController.bookshelf
                        "/getChapterList" -> BookController.getChapterList(parameters)
                        "/refreshToc" -> BookController.refreshToc(parameters)
                        "/getBookContent" -> BookController.getBookContent(parameters)
                        "/cover" -> BookController.getCover(parameters)
                        "/image" -> BookController.getImg(parameters)
                        "/getReadConfig" -> BookController.getWebReadConfig()
                        "/getRssSource" -> RssSourceController.getSource(parameters)
                        "/getRssSources" -> RssSourceController.sources
                        "/getReplaceRules" -> ReplaceRuleController.allRules
                        "/backupPreview" -> BackupController.getBackupPreview()
                        else -> null
                    }
                }

                else -> Unit
            }

            if (returnData == null) {
                if (uri.endsWith("/"))
                    uri += "index.html"
                return assetsWeb.getResponse(uri)
            }

            val response = if (returnData.data is Bitmap) {
                val outputStream = ByteArrayOutputStream()
                (returnData.data as Bitmap).compress(Bitmap.CompressFormat.PNG, 100, outputStream)
                val byteArray = outputStream.toByteArray()
                outputStream.close()
                val inputStream = ByteArrayInputStream(byteArray)
                newFixedLengthResponse(
                    Response.Status.OK,
                    "image/png",
                    inputStream,
                    byteArray.size.toLong()
                )
            } else {
                val data = returnData.data
                if (data is List<*> && data.size > ReadConstants.CHUNKED_RESPONSE_LIST_THRESHOLD) {
                    val pipe = Pipe(ReadConstants.PIPE_BUFFER_SIZE.toLong())
                    Coroutine.async {
                        pipe.sink.buffer().outputStream().bufferedWriter(Charsets.UTF_8).use {
                            GSON.toJson(returnData, it)
                        }
                    }
                    newChunkedResponse(
                        Response.Status.OK,
                        "application/json",
                        pipe.source.buffer().inputStream()
                    )
                } else {
                    newFixedLengthResponse(GSON.toJson(returnData))
                }
            }
            response.addHeader("Access-Control-Allow-Methods", "GET, POST")
            response.addHeader("Access-Control-Allow-Origin", session.headers["origin"])
            LogUtils.d(TAG) {
                "${session.method.name} - $uri - ${session.queryParameterString} - End($startAt)"
            }
            return response
        } catch (e: Exception) {
            LogUtils.d(TAG) {
                "${session.method.name} - $uri - ${session.queryParameterString} - Error End($startAt)\n$e\n${e.stackTraceStr}"
            }
            return newFixedLengthResponse(e.message)
        }

    }

    companion object {
        private const val TAG = "HttpServer"
    }

}

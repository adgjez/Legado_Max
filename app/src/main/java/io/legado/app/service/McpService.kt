package io.legado.app.service

import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.legado.app.R
import io.legado.app.base.BaseService
import io.legado.app.constant.AppConst
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.constant.NotificationId
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.receiver.NetworkChangedListener
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.postEvent
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.sendToClip
import io.legado.app.utils.servicePendingIntent
import io.legado.app.utils.startService
import io.legado.app.utils.stopService
import io.legado.app.utils.toastOnUi
import io.legado.app.web.mcp.McpAccess
import io.legado.app.web.mcp.McpToolServer
import io.legado.app.web.mcp.configureMcp
import java.net.InetAddress
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import splitties.init.appCtx
import splitties.systemservices.notificationManager

class McpService : BaseService() {

    companion object {
        private const val TERMINAL_NOTIFICATION_DURATION = 4_500L

        @Volatile
        var isRun = false

        @Volatile
        var hostAddress = ""

        private const val ACTION_RESTART = "restartMcpService"

        /** 关闭令牌保护时的监听地址：只回环，不给局域网无凭证执行 JS 的机会 */
        private const val LOOPBACK_HOST = "127.0.0.1"

        /** 令牌最短长度：低于此值拒绝启用 MCP（对局域网可枚举） */
        private const val TOKEN_MIN_LENGTH = 12

        fun start(context: Context) {
            context.startService<McpService>()
        }

        fun restart(context: Context) {
            context.startService<McpService> { action = ACTION_RESTART }
        }

        fun stop(context: Context) {
            if (isRun) {
                context.startService<McpService> {
                    action = IntentAction.stop
                }
            } else {
                context.stopService<McpService>()
            }
        }
    }

    private var engine: EmbeddedServer<*, *>? = null
    private var activeAddressKeys: List<String> = emptyList()
    @Volatile
    private var destroyed = false
    @Volatile
    private var stopping = false
    private var terminalStopJob: Job? = null
    private var notificationList = mutableListOf(appCtx.getString(R.string.service_starting))
    private val networkChangedListener by lazy {
        NetworkChangedListener(this)
    }

    override fun onCreate() {
        super.onCreate()
        destroyed = false
        stopping = false
        networkChangedListener.onNetworkChanged = {
            synchronized(this) {
                if (!destroyed && !stopping) {
                    val addresses = mcpAddresses(!AppConfig.jsSourceApiTokenRequired)
                    if (isRun) {
                        val addressKeys = addresses.mapNotNull { it.hostAddress }.sorted()
                        if (addressKeys != activeAddressKeys) {
                            upMcpServer()
                        }
                    } else {
                        updateAddresses(addresses)
                    }
                }
            }
        }
        networkChangedListener.register()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            IntentAction.stop -> stopServiceWithNotification()
            "copyHostAddress" -> sendToClip(hostAddress)
            ACTION_RESTART -> {
                terminalStopJob?.cancel()
                terminalStopJob = null
                stopping = false
                upMcpServer()
            }
            else -> {
                terminalStopJob?.cancel()
                terminalStopJob = null
                stopping = false
                upMcpServer()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    @Synchronized
    override fun onDestroy() {
        terminalStopJob?.cancel()
        terminalStopJob = null
        destroyed = true
        stopping = true
        isRun = false
        networkChangedListener.unRegister()
        stopEngine()
        hostAddress = ""
        activeAddressKeys = emptyList()
        postEvent(EventBus.MCP_SERVICE, "")
        super.onDestroy()
    }

    @Synchronized
    private fun stopServiceWithNotification() {
        if (stopping) return
        stopping = true
        // 通知栏/外部停止要回写开关，否则设置页显示「已开启」但服务已停
        appCtx.putPrefBoolean(PreferKey.mcpService, false)
        isRun = false
        stopEngine()
        hostAddress = ""
        activeAddressKeys = emptyList()
        postEvent(EventBus.MCP_SERVICE, "")
        startForeground(
            NotificationId.McpService,
            createNotification(terminal = true).build()
        )
        terminalStopJob?.cancel()
        terminalStopJob = lifecycleScope.launch {
            delay(TERMINAL_NOTIFICATION_DURATION)
            notificationManager.cancel(NotificationId.McpService)
            stopSelf()
        }
    }

    @Synchronized
    private fun upMcpServer() {
        if (destroyed) return
        if (stopping) return
        val tokenRequired = AppConfig.jsSourceApiTokenRequired
        val token = AppConfig.jsSourceApiToken
        if (tokenRequired) {
            if (token.isNullOrBlank()) {
                stopWithError(getString(R.string.mcp_service_token_required))
                return
            }
            // 强制下限：短令牌对局域网可枚举，服务不再带着弱令牌启动（设置页会拦，这里是兜底）
            if (token.length < TOKEN_MIN_LENGTH) {
                stopWithError(getString(R.string.js_source_api_token_too_short))
                return
            }
        }

        stopEngine()
        // 关闭令牌保护时不能把 MCP 暴露到局域网：这些工具能执行 JS、读写书源与 Cookie，
        // 只绑回环，等同「本机调试」；需要局域网访问就必须打开令牌保护
        val localOnly = !tokenRequired
        val addresses = mcpAddresses(localOnly)
        val port = getPort()
        val allowedHosts = McpAccess.allowedHosts(addresses)
        val allowedOrigins = McpAccess.allowedOrigins(allowedHosts)
        try {
            val nextEngine = embeddedServer(
                CIO,
                port = port,
                host = if (localOnly) LOOPBACK_HOST else "0.0.0.0"
            ) {
                configureMcp(
                    tokenRequiredProvider = { AppConfig.jsSourceApiTokenRequired },
                    tokenProvider = { AppConfig.jsSourceApiToken },
                    unauthorizedMessage = {
                        this@McpService.getString(R.string.mcp_service_token_invalid)
                    },
                    allowedHosts = allowedHosts,
                    allowedOrigins = allowedOrigins,
                ) {
                    McpToolServer.create()
                }
            }
            nextEngine.start(wait = false)
            engine = nextEngine
            isRun = true
            activeAddressKeys = addresses.mapNotNull { it.hostAddress }.sorted()
            updateAddresses(addresses, port)
        } catch (error: Exception) {
            error.printOnDebug()
            stopWithError(error.localizedMessage ?: getString(R.string.mcp_service_start_failed))
        }
    }

    private fun stopEngine() {
        engine?.stop(500, 1_000)
        engine = null
    }

    private fun stopWithError(message: String) {
        isRun = false
        appCtx.putPrefBoolean(PreferKey.mcpService, false)
        toastOnUi(message)
        stopSelf()
    }

    private fun updateAddresses(
        addresses: List<java.net.InetAddress> = NetworkUtils.getLocalIPAddress(),
        port: Int = getPort(),
    ) {
        if (stopping) return
        notificationList = McpAccess.endpointUrls(addresses, port).toMutableList()
        hostAddress = notificationList.first()
        startForegroundNotification()
        postEvent(EventBus.MCP_SERVICE, hostAddress)
    }

    /** 令牌保护开启时才监听局域网；关闭时只暴露回环，避免无鉴权的 MCP 被同网设备调用 */
    private fun mcpAddresses(localOnly: Boolean): List<InetAddress> =
        if (localOnly) listOf(InetAddress.getLoopbackAddress()) else NetworkUtils.getLocalIPAddress()

    private fun getPort(): Int {
        return AppConfig.mcpPort.takeIf { it in 1024..65530 } ?: 1236
    }

    override fun startForegroundNotification() {
        startForeground(
            NotificationId.McpService,
            createNotification(terminal = stopping).build()
        )
    }

    private fun createNotification(terminal: Boolean = false): NotificationCompat.Builder {
        val builder = NotificationCompat.Builder(this, AppConst.channelIdWeb)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSmallIcon(R.drawable.ic_web_service_noti)
            .setOngoing(!terminal)
            .setContentTitle(
                getString(
                    if (terminal) R.string.mcp_service_live_stopped
                    else R.string.mcp_service_live_started
                )
            )
            .setContentText(notificationList.joinToString("\n"))
            .setContentIntent(servicePendingIntent<McpService>("copyHostAddress"))
        if (!terminal) {
            builder.addAction(
                R.drawable.ic_stop_black_24dp,
                getString(R.string.cancel),
                servicePendingIntent<McpService>(IntentAction.stop),
            )
        } else {
            builder.setTimeoutAfter(TERMINAL_NOTIFICATION_DURATION)
        }
        return builder
    }
}

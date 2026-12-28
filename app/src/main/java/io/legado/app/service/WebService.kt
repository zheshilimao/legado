package io.legado.app.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseService
import io.legado.app.constant.AppConst
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.constant.NotificationId
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.receiver.NetworkChangedListener
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.postEvent
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.sendToClip
import io.legado.app.utils.servicePendingIntent
import io.legado.app.utils.startForegroundServiceCompat
import io.legado.app.utils.startService
import io.legado.app.utils.stopService
import io.legado.app.utils.toastOnUi
import io.legado.app.web.HttpServer
import io.legado.app.web.WebAccess
import io.legado.app.web.WebSocketServer
import kotlinx.coroutines.launch
import splitties.init.appCtx
import splitties.systemservices.connectivityManager
import splitties.systemservices.powerManager
import splitties.systemservices.wifiManager
import java.io.IOException
import java.net.Inet4Address

class WebService : BaseService() {

    companion object {
        private const val LOOPBACK = "127.0.0.1"
        const val DEFAULT_PORT = 1122

        var isRun = false
        var hostAddress = ""

        fun start(context: Context) {
            context.startService<WebService>()
        }

        fun startForeground(context: Context) {
            val intent = Intent(context, WebService::class.java)
            context.startForegroundServiceCompat(intent)
        }

        fun stop(context: Context) {
            if (isRun) {
                context.startService<WebService> {
                    action = IntentAction.stop
                }
            } else {
                context.stopService<WebService>()
            }
        }

        fun serve() {
            appCtx.startService<WebService> {
                action = "serve"
            }
        }
    }

    private val useWakeLock = appCtx.getPrefBoolean(PreferKey.webServiceWakeLock, false)
    private val wakeLock: PowerManager.WakeLock by lazy {
        powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "legado:WebService")
            .apply {
                setReferenceCounted(false)
            }
    }
    private val wifiLock by lazy {
        @Suppress("DEPRECATION")
        wifiManager?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "legado:WebService")
            ?.apply {
                setReferenceCounted(false)
            }
    }
    private var httpServer: HttpServer? = null
    private var webSocketServer: WebSocketServer? = null
    private var access: WebAccess? = null
    private var notificationList = mutableListOf(appCtx.getString(R.string.service_starting))
    @Volatile
    private var stopping = false
    private val networkChangedListener by lazy {
        NetworkChangedListener(this, includeDetailedChanges = true)
    }

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        stopping = false
        if (useWakeLock) {
            wakeLock.acquire()
            wifiLock?.acquire()
        }
        isRun = true
        upTile(true)
        networkChangedListener.onNetworkChanged = {
            lifecycleScope.launch {
                val current = access ?: return@launch
                if (!stopping && current.address != listenAddress()) upWebServer()
            }
        }
        networkChangedListener.register()
    }

    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            IntentAction.stop -> stopServiceWithNotification()
            "copyHostAddress" -> sendToClip(hostAddress)
            "serve" -> if (useWakeLock) {
                wakeLock.acquire()
                wifiLock?.acquire()
            }

            else -> {
                stopping = false
                upWebServer()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        stopping = true
        super.onDestroy()
        if (useWakeLock) {
            wakeLock.release()
            wifiLock?.release()
        }
        networkChangedListener.unRegister()
        isRun = false
        stopServers()
        hostAddress = ""
        postEvent(EventBus.WEB_SERVICE, "")
        upTile(false)
    }

    private fun stopServiceWithNotification() {
        if (stopping) return
        stopping = true
        stopServers()
        isRun = false
        hostAddress = ""
        postEvent(EventBus.WEB_SERVICE, "")
        upTile(false)
        stopSelf()
    }

    private fun stopServers() {
        access?.close()
        access = null
        if (httpServer?.isAlive == true) {
            httpServer?.stop()
        }
        if (webSocketServer?.isAlive == true) {
            webSocketServer?.stop()
        }
        httpServer = null
        webSocketServer = null
    }

    private fun listenAddress(): String {
        if (!AppConfig.webLanAccess) return LOOPBACK
        val network = connectivityManager.activeNetwork ?: return LOOPBACK
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return LOOPBACK
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        ) return LOOPBACK
        return connectivityManager.getLinkProperties(network)?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress ?: LOOPBACK
    }

    private fun upWebServer() {
        if (stopping) return
        stopServers()
        val guard = WebAccess(listenAddress(), DEFAULT_PORT)
        access = guard
        httpServer = HttpServer(guard)
        webSocketServer = WebSocketServer(guard)
        try {
            httpServer?.start()
            webSocketServer?.start(1000 * 30)
            hostAddress = getString(R.string.http_ip, guard.address, guard.port)
            notificationList = mutableListOf(hostAddress)
            isRun = true
            postEvent(EventBus.WEB_SERVICE, hostAddress)
            refreshForegroundNotification()
        } catch (error: IOException) {
            stopServers()
            toastOnUi(error.localizedMessage ?: "")
            error.printOnDebug()
            stopSelf()
        }
    }

    /**
     * 更新通知
     */
    override fun startForegroundNotification() {
        startForeground(NotificationId.WebService, createNotification().build())
    }

    private fun createNotification(): NotificationCompat.Builder {
        return NotificationCompat.Builder(this, AppConst.channelIdWeb)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSmallIcon(R.drawable.ic_web_service_noti)
            .setOngoing(true)
            .setContentTitle(getString(R.string.web_service))
            .setContentText(notificationList.joinToString("\n"))
            .setContentIntent(
                servicePendingIntent<WebService>("copyHostAddress")
            )
            .addAction(
                R.drawable.ic_stop_black_24dp,
                getString(R.string.cancel),
                servicePendingIntent<WebService>(IntentAction.stop)
            )
    }

    @SuppressLint("ObsoleteSdkInt")
    private fun upTile(active: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            kotlin.runCatching {
                startService<WebTileService> {
                    action = if (active) {
                        IntentAction.start
                    } else {
                        IntentAction.stop
                    }
                }
            }

        }
    }
}

package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.model.BridgeMode
import com.example.model.BridgeStatus
import com.example.model.LogCategory
import com.example.model.ProxyConfig
import com.example.network.HttpProxyServer
import com.example.network.ShizukuVpnTetherManager
import com.example.network.Socks5ProxyServer
import com.example.network.TrafficStatsTracker
import com.example.network.VpnMonitor
import com.example.network.WifiBroadcastManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class VpnBridgeService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var vpnMonitor: VpnMonitor
    private val stats = TrafficStatsTracker()
    private var wifiBroadcaster: WifiBroadcastManager? = null
    private var shizukuTether: ShizukuVpnTetherManager? = null
    private var httpServer: HttpProxyServer? = null
    private var socksServer: Socks5ProxyServer? = null
    private var telemetryJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var isBroadcasting = false
    private var shizukuBaseNote: String? = null
    private var isShizukuSession = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        vpnMonitor = VpnMonitor(this)
        vpnMonitor.start()

        BridgeStateHolder.onClearLogsRequested = {
            stats.clearLogs()
            BridgeStateHolder.update {
                it.copy(telemetry = stats.sampleAndSnapshot())
            }
        }

        shizukuTether = ShizukuVpnTetherManager(
            context = this,
            stats = stats,
        )

        wifiBroadcaster = WifiBroadcastManager(
            context = this,
            vpnMonitor = vpnMonitor,
            stats = stats,
            onCredentialsChanged = { creds ->
                BridgeStateHolder.update { it.copy(credentials = creds) }
                updateNotification()
            },
            onError = { errorMsg ->
                BridgeStateHolder.update { it.copy(errorMessage = errorMsg) }
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBroadcast()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val modeName = intent.getStringExtra(EXTRA_MODE)
                val config = ProxyConfig(
                    mode = BridgeMode.entries.firstOrNull { it.name == modeName } ?: BridgeMode.WIFI_DIRECT,
                    httpPort = intent.getIntExtra(EXTRA_HTTP_PORT, 8080),
                    socksEnabled = intent.getBooleanExtra(EXTRA_SOCKS_ENABLED, true),
                    socksPort = intent.getIntExtra(EXTRA_SOCKS_PORT, 1080),
                    killSwitchEnabled = intent.getBooleanExtra(EXTRA_KILL_SWITCH, false),
                    authEnabled = intent.getBooleanExtra(EXTRA_AUTH_ENABLED, false),
                    authUsername = intent.getStringExtra(EXTRA_AUTH_USERNAME) ?: "",
                    authPassword = intent.getStringExtra(EXTRA_AUTH_PASSWORD) ?: "",
                    customWifiEnabled = intent.getBooleanExtra(EXTRA_CUSTOM_WIFI_ENABLED, false),
                    customWifiName = intent.getStringExtra(EXTRA_CUSTOM_WIFI_NAME) ?: "",
                    customWifiPassword = intent.getStringExtra(EXTRA_CUSTOM_WIFI_PASSWORD) ?: "",
                )
                startForegroundSafe(buildNotification("جارٍ تشغيل جسر VPN…"))
                startBroadcast(config)
            }
        }
        return START_STICKY
    }

    private fun startBroadcast(config: ProxyConfig) {
        if (isBroadcasting) stopBroadcastInternal()

        BridgeStateHolder.update {
            it.copy(
                status = BridgeStatus.STARTING,
                activeMode = config.mode,
                activeHttpPort = config.httpPort,
                activeSocksPort = config.socksPort,
                errorMessage = null,
                killSwitchTriggered = false,
            )
        }

        stats.markStarted()
        acquireLocks()
        val vpnInfo = vpnMonitor.refresh()
        BridgeStateHolder.updateVpnInfo(vpnInfo)

        if (vpnInfo.isVpnActive) {
            stats.log(
                LogCategory.SYSTEM,
                "تم اكتشاف نفق VPN نشط (${vpnInfo.vpnInterfaceName ?: "tun"}) — جميع الاتصالات ستمر عبره"
            )
        } else {
            stats.log(
                LogCategory.ERROR,
                "تنبيه: لا يوجد اتصال VPN نشط حالياً على الهاتف"
            )
        }

        val isShizukuMode = config.mode == BridgeMode.SHIZUKU_HOTSPOT

        val http = HttpProxyServer(
            port = config.httpPort,
            stats = stats,
            isVpnActive = { vpnMonitor.vpnInfo.value.isVpnActive },
            getVpnNetwork = { vpnMonitor.activeUpstreamNetwork },
            getShareIp = {
                BridgeStateHolder.state.value.credentials.hostIp
                    ?: vpnMonitor.vpnInfo.value.localShareIp
            },
            killSwitchEnabled = config.killSwitchEnabled,
            authEnabled = config.authEnabled,
            authUsername = config.authUsername,
            authPassword = config.authPassword,
            onKillSwitchTriggered = { triggered ->
                BridgeStateHolder.update { it.copy(killSwitchTriggered = triggered) }
            },
        )

        val httpResult = http.start()
        if (httpResult.isFailure && !isShizukuMode) {
            val err = "تعذّر تشغيل خادم HTTP على المنفذ ${config.httpPort}: ${httpResult.exceptionOrNull()?.message}"
            BridgeStateHolder.update {
                it.copy(
                    status = BridgeStatus.ERROR,
                    httpServerRunning = false,
                    socksServerRunning = false,
                    shizukuTunnelRunning = false,
                    errorMessage = err,
                )
            }
            stopBroadcastInternal()
            stopSelf()
            return
        }
        if (httpResult.isSuccess) httpServer = http

        var socksStarted = false
        val needSocks = isShizukuMode || (config.socksEnabled && config.socksPort != config.httpPort)
        if (needSocks) {
            val socksPort = if (config.socksPort == config.httpPort) config.httpPort + 1 else config.socksPort
            val socks = Socks5ProxyServer(
                port = socksPort,
                stats = stats,
                isVpnActive = { vpnMonitor.vpnInfo.value.isVpnActive },
                getVpnNetwork = { vpnMonitor.activeUpstreamNetwork },
                killSwitchEnabled = config.killSwitchEnabled,
                authEnabled = config.authEnabled,
                authUsername = config.authUsername,
                authPassword = config.authPassword,
                onKillSwitchTriggered = { triggered ->
                    BridgeStateHolder.update { it.copy(killSwitchTriggered = triggered) }
                },
            )
            if (socks.start().isSuccess) {
                socksServer = socks
                socksStarted = true
            } else if (isShizukuMode) {
                val err = "تعذّر تشغيل خادم SOCKS5 الداخلي على المنفذ $socksPort."
                BridgeStateHolder.update {
                    it.copy(
                        status = BridgeStatus.ERROR,
                        errorMessage = err,
                    )
                }
                stopBroadcastInternal()
                stopSelf()
                return
            }
        }

        var shizukuOk = false
        var shizukuIface: String? = null
        var shizukuWarning: String? = null
        var shizukuNote: String? = null
        if (isShizukuMode) {
            val socksPort = if (config.socksPort == config.httpPort) config.httpPort + 1 else config.socksPort
            val shizukuResult = shizukuTether?.start(
                socksPort = socksPort,
                authEnabled = config.authEnabled,
                authUsername = config.authUsername,
                authPassword = config.authPassword,
                dnsServers = vpnInfo.dnsServers,
            ) ?: Result.failure(IllegalStateException("محرك Shizuku غير مهيّأ."))

            if (shizukuResult.isFailure) {
                BridgeStateHolder.update {
                    it.copy(
                        status = BridgeStatus.ERROR,
                        httpServerRunning = httpServer?.isRunning == true,
                        socksServerRunning = socksStarted,
                        shizukuTunnelRunning = false,
                        errorMessage = shizukuResult.exceptionOrNull()?.message,
                    )
                }
                stopBroadcastInternal()
                stopSelf()
                return
            }
            val res = shizukuResult.getOrThrow()
            shizukuOk = true
            shizukuIface = res.ifaceName
            shizukuWarning = res.warning
            shizukuNote = res.statusNote
            shizukuBaseNote = res.statusNote
            isShizukuSession = true
        } else {
            isShizukuSession = false
            shizukuBaseNote = null
            wifiBroadcaster?.start(
                mode = config.mode,
                customWifiEnabled = config.customWifiEnabled,
                customWifiName = config.customWifiName,
                customWifiPassword = config.customWifiPassword,
            )
        }

        isBroadcasting = true
        BridgeStateHolder.update {
            it.copy(
                status = BridgeStatus.ACTIVE,
                httpServerRunning = httpServer?.isRunning == true,
                socksServerRunning = socksStarted,
                shizukuTunnelRunning = shizukuOk,
                shizukuInterfaceName = shizukuIface,
                errorMessage = shizukuWarning,
                credentials = if (isShizukuMode) {
                    it.credentials.copy(
                        ssid = null,
                        password = null,
                        hostIp = vpnInfo.localShareIp ?: "192.168.43.1",
                        note = shizukuNote
                            ?: "شغّل نقطة اتصال الهاتف العادية بأي اسم وكلمة سر، وسيتصل الهاتف الثاني بـ VPN مباشرة بدون أي بروكسي!"
                    )
                } else {
                    it.credentials
                },
                telemetry = stats.sampleAndSnapshot(),
            )
        }

        startTelemetryLoop()
        updateNotification()
    }

    private fun stopBroadcast() {
        BridgeStateHolder.update { it.copy(status = BridgeStatus.STOPPING) }
        stopBroadcastInternal()
        BridgeStateHolder.update {
            it.copy(
                status = BridgeStatus.IDLE,
                httpServerRunning = false,
                socksServerRunning = false,
                shizukuTunnelRunning = false,
                shizukuInterfaceName = null,
                killSwitchTriggered = false,
                telemetry = stats.sampleAndSnapshot(),
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun stopBroadcastInternal() {
        isBroadcasting = false
        telemetryJob?.cancel()
        telemetryJob = null
        shizukuTether?.stop()
        httpServer?.stop()
        httpServer = null
        socksServer?.stop()
        socksServer = null
        wifiBroadcaster?.stop()
        stats.markStopped()
        releaseLocks()
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = serviceScope.launch {
            var tick = 0
            var cachedDiag = shizukuBaseNote.orEmpty()
            while (isActive && isBroadcasting) {
                val info = vpnMonitor.refresh()
                val snapshot = stats.sampleAndSnapshot()
                val tunStats = if (isShizukuSession) shizukuTether?.getTunnelStats() else null
                val txRxLine = tunStats?.let {
                    "حركة النفق: ↑ ${com.example.network.ByteFormat.formatBytes(it.first)} / ↓ ${com.example.network.ByteFormat.formatBytes(it.second)}"
                }
                var updatedWarning: String? = null
                var shouldUpdateWarning = false
                if (isShizukuSession && tick % 5 == 0) {
                    val liveDiag = shizukuTether?.queryLiveDiagnosticSnapshot(txRxLine).orEmpty()
                    if (liveDiag.isNotBlank()) {
                        cachedDiag = liveDiag
                    }
                    val iface = shizukuTether?.interfaceName
                    if (!iface.isNullOrBlank()) {
                        val upstreamLine = liveDiag.lineSequence()
                            .map { it.trim() }
                            .firstOrNull {
                                it.contains("Current upstream", ignoreCase = true) ||
                                    it.contains("upstream interface", ignoreCase = true)
                            }
                            .orEmpty()
                        if (upstreamLine.isNotBlank()) {
                            shouldUpdateWarning = true
                            updatedWarning = when {
                                upstreamLine.contains(iface, ignoreCase = true) -> null
                                upstreamLine.contains(": []") ->
                                    "نقطة الاتصال ما زالت بدون منبع ($upstreamLine). راجع بطاقة التشخيص بالأسفل."
                                else ->
                                    "المنبع الفعلي لنقطة الاتصال هو ($upstreamLine) وليس ($iface) — الجهاز الثاني يخرج عبر الشبكة الأساسية."
                            }
                        }
                    }
                }
                tick++
                BridgeStateHolder.update { current ->
                    val resolvedHost = current.credentials.hostIp
                        ?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
                        ?: info.localShareIp
                        ?: current.credentials.hostIp
                    val updatedNote = if (isShizukuSession && cachedDiag.isNotBlank()) {
                        if (txRxLine != null && !cachedDiag.contains("حركة النفق:")) {
                            "$cachedDiag\n$txRxLine"
                        } else if (txRxLine != null) {
                            cachedDiag.replace(Regex("حركة النفق:.*$"), txRxLine)
                        } else {
                            cachedDiag
                        }
                    } else {
                        current.credentials.note
                    }
                    current.copy(
                        vpnInfo = info,
                        errorMessage = if (shouldUpdateWarning) updatedWarning else current.errorMessage,
                        credentials = current.credentials.copy(hostIp = resolvedHost, note = updatedNote),
                        telemetry = snapshot,
                    )
                }
                updateNotification()
                delay(1_000L)
            }
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VPNBridge::ProxyWakeLock").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(lockMode, "VPNBridge::WifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    private fun startForegroundSafe(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }
            if (type != 0) {
                startForeground(NOTIFICATION_ID, notification, type)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        val state = BridgeStateHolder.state.value
        val host = state.credentials.hostIp ?: state.vpnInfo.localShareIp ?: "0.0.0.0"
        val endpoint = "$host:${state.activeHttpPort}"
        val title = if (state.vpnInfo.isVpnActive) {
            getString(R.string.notification_title_active)
        } else {
            getString(R.string.notification_title_no_vpn)
        }
        val content = getString(
            R.string.notification_content_format,
            endpoint,
            state.telemetry.clients.count { it.activeConnections > 0 }.coerceAtLeast(state.telemetry.clients.size)
        )
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(content, title))
    }

    private fun buildNotification(
        contentText: String,
        titleText: String = getString(R.string.notification_title_active),
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, VpnBridgeService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_bridge_notif)
            .setContentTitle(titleText)
            .setContentText(contentText)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notification_action_stop), stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopBroadcastInternal()
        vpnMonitor.stop()
        BridgeStateHolder.onClearLogsRequested = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "vpn_bridge_channel"
        private const val NOTIFICATION_ID = 4201

        const val ACTION_START = "com.example.action.START_BRIDGE"
        const val ACTION_STOP = "com.example.action.STOP_BRIDGE"

        private const val EXTRA_MODE = "extra_mode"
        private const val EXTRA_HTTP_PORT = "extra_http_port"
        private const val EXTRA_SOCKS_ENABLED = "extra_socks_enabled"
        private const val EXTRA_SOCKS_PORT = "extra_socks_port"
        private const val EXTRA_KILL_SWITCH = "extra_kill_switch"
        private const val EXTRA_AUTH_ENABLED = "extra_auth_enabled"
        private const val EXTRA_AUTH_USERNAME = "extra_auth_username"
        private const val EXTRA_AUTH_PASSWORD = "extra_auth_password"
        private const val EXTRA_CUSTOM_WIFI_ENABLED = "extra_custom_wifi_enabled"
        private const val EXTRA_CUSTOM_WIFI_NAME = "extra_custom_wifi_name"
        private const val EXTRA_CUSTOM_WIFI_PASSWORD = "extra_custom_wifi_password"

        fun startService(context: Context, config: ProxyConfig) {
            val intent = Intent(context, VpnBridgeService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODE, config.mode.name)
                putExtra(EXTRA_HTTP_PORT, config.httpPort)
                putExtra(EXTRA_SOCKS_ENABLED, config.socksEnabled)
                putExtra(EXTRA_SOCKS_PORT, config.socksPort)
                putExtra(EXTRA_KILL_SWITCH, config.killSwitchEnabled)
                putExtra(EXTRA_AUTH_ENABLED, config.authEnabled)
                putExtra(EXTRA_AUTH_USERNAME, config.authUsername)
                putExtra(EXTRA_AUTH_PASSWORD, config.authPassword)
                putExtra(EXTRA_CUSTOM_WIFI_ENABLED, config.customWifiEnabled)
                putExtra(EXTRA_CUSTOM_WIFI_NAME, config.customWifiName)
                putExtra(EXTRA_CUSTOM_WIFI_PASSWORD, config.customWifiPassword)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, VpnBridgeService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}

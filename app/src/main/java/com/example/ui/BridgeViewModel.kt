package com.example.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SettingsRepository
import com.example.model.BridgeMode
import com.example.model.BridgeRuntimeState
import com.example.model.BridgeStatus
import com.example.model.ProxyConfig
import com.example.model.SelfTestResult
import com.example.model.ShizukuStatus
import com.example.network.ShizukuHelper
import com.example.network.VpnMonitor
import com.example.service.BridgeStateHolder
import com.example.service.VpnBridgeService
import rikka.shizuku.Shizuku
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

class BridgeViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsRepo = SettingsRepository(appContext)
    private val vpnMonitor = VpnMonitor(appContext)

    val config: StateFlow<ProxyConfig> = settingsRepo.configFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ProxyConfig(),
    )

    val runtimeState: StateFlow<BridgeRuntimeState> = BridgeStateHolder.state

    private val _selfTestResult = MutableStateFlow(SelfTestResult())
    val selfTestResult: StateFlow<SelfTestResult> = _selfTestResult.asStateFlow()

    private val _shizukuStatus = MutableStateFlow(ShizukuHelper.queryStatus(appContext))
    val shizukuStatus: StateFlow<ShizukuStatus> = _shizukuStatus.asStateFlow()

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshShizukuStatus()
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        refreshShizukuStatus()
    }
    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == ShizukuHelper.PERMISSION_REQUEST_CODE) {
            refreshShizukuStatus()
        }
    }

    init {
        vpnMonitor.start()
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }
        // Keep VPN & local IP status fresh even when the foreground service is idle
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                refreshShizukuStatus()
                if (runtimeState.value.status == BridgeStatus.IDLE || runtimeState.value.status == BridgeStatus.ERROR) {
                    val info = vpnMonitor.refresh()
                    BridgeStateHolder.updateVpnInfo(info)
                }
                delay(2_000L)
            }
        }
    }

    fun refreshShizukuStatus() {
        _shizukuStatus.value = ShizukuHelper.queryStatus(appContext)
    }

    fun requestShizukuPermission() {
        if (!ShizukuHelper.requestPermission()) {
            ShizukuHelper.openShizukuApp(appContext)
        }
        refreshShizukuStatus()
    }

    fun openShizukuApp() {
        ShizukuHelper.openShizukuApp(appContext)
    }

    fun openHotspotSettings() {
        try {
            val intent = Intent("android.settings.TETHER_SETTINGS").apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            appContext.startActivity(intent)
        } catch (_: Exception) {
            try {
                val intent = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                appContext.startActivity(intent)
            } catch (_: Exception) {
                openWifiSettings()
            }
        }
    }

    fun selectMode(mode: BridgeMode) {
        viewModelScope.launch {
            settingsRepo.setMode(mode)
        }
    }

    fun saveConfig(updated: ProxyConfig) {
        viewModelScope.launch {
            settingsRepo.saveConfig(updated)
        }
    }

    fun toggleDarkTheme(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setDarkTheme(enabled)
        }
    }

    fun toggleBroadcast() {
        val currentStatus = runtimeState.value.status
        if (currentStatus == BridgeStatus.ACTIVE || currentStatus == BridgeStatus.STARTING) {
            VpnBridgeService.stopService(appContext)
        } else {
            VpnBridgeService.startService(appContext, config.value)
        }
    }

    fun refreshNetworkInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            val info = vpnMonitor.refresh()
            BridgeStateHolder.updateVpnInfo(info)
        }
    }

    fun clearLogs() {
        BridgeStateHolder.onClearLogsRequested?.invoke()
    }

    fun dismissError() {
        BridgeStateHolder.clearError()
    }

    fun copyToClipboard(label: String, text: String) {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun openVpnSettings() {
        try {
            val intent = Intent(Settings.ACTION_VPN_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            appContext.startActivity(intent)
        } catch (_: Exception) {
            openWifiSettings()
        }
    }

    fun openWifiSettings() {
        try {
            val intent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            appContext.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun runSelfTest() {
        if (_selfTestResult.value.isRunning) return
        _selfTestResult.value = SelfTestResult(isRunning = true)

        viewModelScope.launch(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            val vpnActive = vpnMonitor.refresh().isVpnActive
            val runtime = runtimeState.value
            val httpPort = if (runtime.httpServerRunning) runtime.activeHttpPort else config.value.httpPort
            val socksPort = if (runtime.socksServerRunning) runtime.activeSocksPort else config.value.socksPort

            val httpOk = testLocalHttpEndpoint(httpPort, "/status")
            val pacOk = testLocalHttpEndpoint(httpPort, "/proxy.pac", expectContent = "FindProxyForURL")
            val socksOk = testLocalSocks5(socksPort)
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)

            val summary = when {
                !httpOk && runtime.status != BridgeStatus.ACTIVE ->
                    "شغّل البث أولاً لبدء خادم البروكسي المحلي واختباره."
                httpOk && vpnActive ->
                    "ممتاز! الخادم يعمل ويستجيب عبر نفق VPN النشط ($latency ms)."
                httpOk && !vpnActive ->
                    "الخادم يستجيب محلياً، لكن لا يوجد VPN نشط حالياً على الهاتف."
                else ->
                    "تعذّر الوصول إلى خادم HTTP على المنفذ $httpPort."
            }

            withContext(Dispatchers.Main) {
                _selfTestResult.value = SelfTestResult(
                    isRunning = false,
                    completed = true,
                    vpnDetected = vpnActive,
                    httpProxyReachable = httpOk,
                    socksProxyReachable = socksOk,
                    pacEndpointValid = pacOk,
                    latencyMs = latency,
                    summaryMessage = summary,
                )
            }
        }
    }

    private fun testLocalHttpEndpoint(port: Int, path: String, expectContent: String = "status"): Boolean {
        return try {
            Socket().use { socket ->
                socket.soTimeout = 2_000
                socket.connect(InetSocketAddress("127.0.0.1", port), 1_500)
                val req = "GET $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().write(req.toByteArray())
                socket.getOutputStream().flush()
                val body = BufferedReader(InputStreamReader(socket.getInputStream())).readText()
                body.contains("200 OK") && body.contains(expectContent)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun testLocalSocks5(port: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.soTimeout = 2_000
                socket.connect(InetSocketAddress("127.0.0.1", port), 1_500)
                // SOCKS5 greeting offering NO_AUTH (0x00) and USER/PASS (0x02)
                socket.getOutputStream().write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
                socket.getOutputStream().flush()
                val resp = ByteArray(2)
                val read = socket.getInputStream().read(resp)
                read == 2 && resp[0] == 0x05.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    override fun onCleared() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }
        vpnMonitor.stop()
        super.onCleared()
    }
}

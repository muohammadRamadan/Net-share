package com.example.model

enum class BridgeMode {
    WIFI_DIRECT,
    LOCAL_HOTSPOT,
    EXISTING_WIFI,
}

enum class BridgeStatus {
    IDLE,
    STARTING,
    ACTIVE,
    STOPPING,
    ERROR,
}

enum class LogCategory {
    SYSTEM,
    HTTPS,
    HTTP,
    SOCKS5,
    ERROR,
}

data class ProxyConfig(
    val mode: BridgeMode = BridgeMode.WIFI_DIRECT,
    val httpPort: Int = 8080,
    val socksEnabled: Boolean = true,
    val socksPort: Int = 1080,
    val killSwitchEnabled: Boolean = false,
    val authEnabled: Boolean = false,
    val authUsername: String = "",
    val authPassword: String = "",
    val darkTheme: Boolean = true,
)

data class VpnInfo(
    val isVpnActive: Boolean = false,
    val vpnInterfaceName: String? = null,
    val vpnAddress: String? = null,
    val dnsServers: List<String> = emptyList(),
    val upstreamTransport: String = "غير متصل",
    val localShareIp: String? = null,
    val localShareInterface: String? = null,
)

data class HotspotCredentials(
    val ssid: String? = null,
    val password: String? = null,
    val hostIp: String? = null,
    val note: String? = null,
)

data class ConnectedClient(
    val ipAddress: String,
    val bytesUploaded: Long,
    val bytesDownloaded: Long,
    val activeConnections: Int,
    val requestCount: Long,
    val lastSeenMs: Long,
    val lastHost: String? = null,
)

data class ProxyLogEntry(
    val id: Long,
    val timestampMs: Long,
    val category: LogCategory,
    val clientIp: String?,
    val message: String,
)

data class TrafficSample(
    val downloadBps: Long,
    val uploadBps: Long,
)

data class TelemetrySnapshot(
    val totalDownloadBytes: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val downloadSpeedBps: Long = 0L,
    val uploadSpeedBps: Long = 0L,
    val activeConnections: Int = 0,
    val totalRequests: Long = 0L,
    val clients: List<ConnectedClient> = emptyList(),
    val logs: List<ProxyLogEntry> = emptyList(),
    val speedHistory: List<TrafficSample> = List(30) { TrafficSample(0L, 0L) },
    val startedAtMs: Long? = null,
)

data class BridgeRuntimeState(
    val status: BridgeStatus = BridgeStatus.IDLE,
    val activeMode: BridgeMode = BridgeMode.WIFI_DIRECT,
    val httpServerRunning: Boolean = false,
    val socksServerRunning: Boolean = false,
    val activeHttpPort: Int = 8080,
    val activeSocksPort: Int = 1080,
    val credentials: HotspotCredentials = HotspotCredentials(),
    val errorMessage: String? = null,
    val killSwitchTriggered: Boolean = false,
    val vpnInfo: VpnInfo = VpnInfo(),
    val telemetry: TelemetrySnapshot = TelemetrySnapshot(),
)

data class SelfTestResult(
    val isRunning: Boolean = false,
    val completed: Boolean = false,
    val vpnDetected: Boolean = false,
    val httpProxyReachable: Boolean = false,
    val socksProxyReachable: Boolean = false,
    val pacEndpointValid: Boolean = false,
    val latencyMs: Long? = null,
    val summaryMessage: String? = null,
)

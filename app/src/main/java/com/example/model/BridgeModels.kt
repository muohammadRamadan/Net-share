package com.example.model

enum class BridgeMode {
    SHIZUKU_HOTSPOT,
    WIFI_DIRECT,
    LOCAL_HOTSPOT,
    EXISTING_WIFI,
}

data class ShizukuStatus(
    val isSupportedAndroid: Boolean = true,
    val isInstalled: Boolean = false,
    val isRunning: Boolean = false,
    val hasPermission: Boolean = false,
) {
    val isReady: Boolean
        get() = isSupportedAndroid && isRunning && hasPermission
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
    val customWifiEnabled: Boolean = false,
    val customWifiName: String = "",
    val customWifiPassword: String = "",
    val darkTheme: Boolean = true,
)

object WifiCredentialHelper {
    private val DIRECT_PREFIX_REGEX = Regex("^DIRECT-[A-Za-z0-9]{2}-.+$")
    const val DEFAULT_DIRECT_PREFIX = "DIRECT-VB-"
    const val MAX_SSID_LENGTH = 32
    const val MIN_PASSWORD_LENGTH = 8
    const val MAX_PASSWORD_LENGTH = 63

    /**
     * Normalizes a user-supplied network name to satisfy Android Wi-Fi Direct's
     * strict "DIRECT-xx-Name" format (max 32 UTF-8 bytes).
     */
    fun normalizeDirectSsid(raw: String): String {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return ""
        val withPrefix = if (DIRECT_PREFIX_REGEX.matches(cleaned)) {
            cleaned
        } else {
            val stripped = cleaned
                .removePrefix("DIRECT-")
                .removePrefix("direct-")
                .trim()
                .ifEmpty { "VPNBridge" }
            "$DEFAULT_DIRECT_PREFIX$stripped"
        }
        return trimToMaxUtf8Bytes(withPrefix, MAX_SSID_LENGTH)
    }

    fun isValidPassphrase(passphrase: String): Boolean {
        if (passphrase.length !in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH) return false
        return passphrase.all { it.code in 32..126 }
    }

    fun validate(name: String, password: String): String? {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return "أدخل اسم الشبكة أولاً."
        val normalized = normalizeDirectSsid(trimmedName)
        if (normalized.length <= DEFAULT_DIRECT_PREFIX.length && !DIRECT_PREFIX_REGEX.matches(trimmedName)) {
            return "اسم الشبكة غير صالح."
        }
        if (password.length < MIN_PASSWORD_LENGTH) {
            return "كلمة المرور يجب أن تكون 8 أحرف أو أرقام على الأقل."
        }
        if (password.length > MAX_PASSWORD_LENGTH) {
            return "كلمة المرور يجب ألا تتجاوز 63 حرفاً."
        }
        if (!password.all { it.code in 32..126 }) {
            return "استخدم أحرفاً إنجليزية أو أرقاماً أو رموزاً قياسية في كلمة المرور."
        }
        return null
    }

    private fun trimToMaxUtf8Bytes(text: String, maxBytes: Int): String {
        val sb = StringBuilder()
        var byteCount = 0
        for (ch in text) {
            val chBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (byteCount + chBytes > maxBytes) break
            sb.append(ch)
            byteCount += chBytes
        }
        return sb.toString()
    }
}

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
    val shizukuTunnelRunning: Boolean = false,
    val shizukuInterfaceName: String? = null,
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

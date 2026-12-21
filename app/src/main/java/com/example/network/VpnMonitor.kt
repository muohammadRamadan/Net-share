package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.example.model.VpnInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

class VpnMonitor(context: Context) {

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _vpnInfo = MutableStateFlow(VpnInfo())
    val vpnInfo: StateFlow<VpnInfo> = _vpnInfo.asStateFlow()

    @Volatile
    var activeVpnNetwork: Network? = null
        private set

    @Volatile
    var activePhysicalNetwork: Network? = null
        private set

    val activeUpstreamNetwork: Network?
        get() = activeVpnNetwork ?: activePhysicalNetwork

    private var registered = false

    private val vpnCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            activeVpnNetwork = network
            refresh()
        }

        override fun onLost(network: Network) {
            if (activeVpnNetwork == network) {
                activeVpnNetwork = null
            }
            refresh()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                activeVpnNetwork = network
            }
            refresh()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            refresh()
        }
    }

    fun start() {
        if (!registered) {
            try {
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                connectivityManager.registerNetworkCallback(request, vpnCallback)
                registered = true
            } catch (_: Exception) {
                // Fall back to manual inspection on restricted devices
            }
        }
        refresh()
    }

    fun stop() {
        if (registered) {
            try {
                connectivityManager.unregisterNetworkCallback(vpnCallback)
            } catch (_: Exception) {
            }
            registered = false
        }
    }

    fun refresh(): VpnInfo {
        val detectedVpn = findActiveVpnNetwork()
        activeVpnNetwork = detectedVpn
        activePhysicalNetwork = findActiveNonTestUpstreamNetwork()

        val vpnLinkProps = detectedVpn?.let {
            try {
                connectivityManager.getLinkProperties(it)
            } catch (_: Exception) {
                null
            }
        }

        val tunInterfaceFromSys = findTunInterface()
        val isVpnActive = detectedVpn != null || tunInterfaceFromSys != null
        val vpnIface = vpnLinkProps?.interfaceName ?: tunInterfaceFromSys?.first
        val vpnIp = vpnLinkProps?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address }
            ?.address
            ?.hostAddress
            ?: tunInterfaceFromSys?.second

        val dnsServers = vpnLinkProps?.dnsServers
            ?.mapNotNull { it.hostAddress }
            ?: emptyList()

        val upstreamTransport = detectUpstreamTransport()
        val shareInterface = findLocalShareInterface()

        val info = VpnInfo(
            isVpnActive = isVpnActive,
            vpnInterfaceName = vpnIface,
            vpnAddress = vpnIp,
            dnsServers = dnsServers,
            upstreamTransport = upstreamTransport,
            localShareIp = shareInterface?.second,
            localShareInterface = shareInterface?.first,
        )
        _vpnInfo.value = info
        return info
    }

    private fun findActiveVpnNetwork(): Network? {
        return try {
            @Suppress("DEPRECATION")
            val allNetworks = connectivityManager.allNetworks
            allNetworks.firstOrNull { network ->
                val caps = connectivityManager.getNetworkCapabilities(network)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findActiveNonTestUpstreamNetwork(): Network? {
        return try {
            @Suppress("DEPRECATION")
            val allNetworks = connectivityManager.allNetworks
            allNetworks.firstOrNull { network ->
                val caps = connectivityManager.getNetworkCapabilities(network) ?: return@firstOrNull false
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    !caps.hasTransport(7) && // NetworkCapabilities.TRANSPORT_TEST (@TestApi)
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun detectUpstreamTransport(): String {
        return try {
            @Suppress("DEPRECATION")
            val allNetworks = connectivityManager.allNetworks
            var hasWifi = false
            var hasCell = false
            var hasEth = false
            for (net in allNetworks) {
                val caps = connectivityManager.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) hasWifi = true
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) hasCell = true
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) hasEth = true
            }
            when {
                hasCell && hasWifi -> "بيانات الهاتف + Wi-Fi"
                hasCell -> "بيانات الهاتف"
                hasWifi -> "Wi-Fi"
                hasEth -> "Ethernet"
                else -> "غير متصل"
            }
        } catch (_: Exception) {
            "غير معروف"
        }
    }

    private fun findTunInterface(): Pair<String, String>? {
        return try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("wg")) {
                    val ipv4 = Collections.list(iface.inetAddresses)
                        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                        ?.hostAddress
                    return iface.name to (ipv4 ?: "")
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun findLocalShareInterface(preferP2p: Boolean = false, preferAp: Boolean = false): Pair<String, String>? {
        return try {
            val candidates = mutableListOf<Triple<Int, String, String>>()
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("wg")) continue
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy")) continue

                for (addr in Collections.list(iface.inetAddresses)) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val ip = addr.hostAddress ?: continue
                    val priority = when {
                        preferP2p && (name.contains("p2p") || ip.startsWith("192.168.49.")) -> 100
                        preferAp && (name.contains("ap") || name.contains("swlan") || ip.startsWith("192.168.43.") || ip.startsWith("192.168.137.")) -> 95
                        name.contains("p2p") || ip.startsWith("192.168.49.") -> 90
                        name.contains("swlan") || name.contains("ap") || name.contains("softap") -> 85
                        ip.startsWith("192.168.43.") -> 80
                        name.startsWith("wlan") -> 70
                        ip.startsWith("192.168.") -> 60
                        ip.startsWith("10.") -> 50
                        ip.startsWith("172.") -> 40
                        else -> 10
                    }
                    candidates.add(Triple(priority, iface.name, ip))
                }
            }
            candidates.maxByOrNull { it.first }?.let { it.second to it.third }
        } catch (_: Exception) {
            null
        }
    }
}

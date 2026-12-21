package com.example.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.RouteInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.example.model.LogCategory
import org.amnezia.awg.hevtunnel.TProxyService
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rootless transparent VPN hotspot bridge powered by Shizuku (Android 11+).
 *
 * Flow:
 * 1. Wraps Android's `test_network` and `tethering` binders via ShizukuBinderWrapper (shell uid=2000).
 * 2. Calls ITestNetworkManager.createTunInterface() + setupTestNetwork() to create a virtual upstream TUN.
 * 3. Calls ITetheringManager.setPreferTestNetworks(true) so Android's native Mobile Hotspot routes
 *    ALL client devices (phones, iPhones, PCs, TVs) straight into this TUN — zero proxy config!
 * 4. Starts hev-socks5-tunnel (TProxyService) reading raw IP packets from the TUN fd and forwarding
 *    TCP + UDP/DNS through our local SOCKS5 proxy, which sends traffic out the phone's active VPN (tun0).
 */
class ShizukuVpnTetherManager(
    context: Context,
    private val stats: TrafficStatsTracker,
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)

    private var testNetworkManagerProxy: Any? = null
    private var tetheringManagerProxy: Any? = null
    private var serviceBinder: IBinder? = null
    private var tunPfd: ParcelFileDescriptor? = null
    private var activeInterfaceName: String? = null
    private var tunnelThread: Thread? = null
    private var preferTestNetworksSet = false

    val isRunning: Boolean
        get() = running.get()

    val interfaceName: String?
        get() = activeInterfaceName

    @SuppressLint("PrivateApi")
    fun start(
        socksPort: Int,
        authEnabled: Boolean,
        authUsername: String,
        authPassword: String,
        dnsServers: List<String>,
    ): Result<String> {
        if (running.get()) return Result.success(activeInterfaceName ?: "testtun0")

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(IllegalStateException("يتطلب وضع Shizuku نظام Android 11 أو أحدث."))
        }

        val shizukuStatus = ShizukuHelper.queryStatus(appContext)
        if (!shizukuStatus.isRunning) {
            return Result.failure(IllegalStateException("تطبيق Shizuku غير مشغّل. افتحه وشغّل الخدمة عبر تصحيح الأخطاء اللاسلكي."))
        }
        if (!shizukuStatus.hasPermission) {
            return Result.failure(IllegalStateException("يرجى منح إذن Shizuku للتطبيق أولاً."))
        }

        return try {
            // 1. Obtain wrapped system service binders via Shizuku
            val testNetBinderRaw = findTestNetworkBinder()
                ?: return Result.failure(
                    IllegalStateException("تعذّر الوصول لخدمة الشبكة الاختبارية (test_network) على هذا الهاتف.")
                )
            val testNetBinder = ShizukuBinderWrapper(testNetBinderRaw)
            val testNetStub = Class.forName("android.net.ITestNetworkManager\$Stub")
            val testNetMgr = testNetStub.getMethod("asInterface", IBinder::class.java)
                .invoke(null, testNetBinder)
                ?: return Result.failure(IllegalStateException("فشل تهيئة ITestNetworkManager عبر Shizuku."))
            testNetworkManagerProxy = testNetMgr

            // 2. Create virtual TUN interface (10.111.222.1/24)
            val ipv4Addr = InetAddress.getByName(TUN_IPV4)
            val linkAddress = createLinkAddress(ipv4Addr, TUN_PREFIX_LEN)
            val testNetInterface = invokeCreateTunInterface(testNetMgr, linkAddress)
                ?: return Result.failure(IllegalStateException("تعذّر إنشاء واجهة TUN عبر Shizuku."))

            val ifaceName = testNetInterface.javaClass.getMethod("getInterfaceName")
                .invoke(testNetInterface) as? String ?: "testtun0"
            val pfd = testNetInterface.javaClass.getMethod("getFileDescriptor")
                .invoke(testNetInterface) as? ParcelFileDescriptor
                ?: return Result.failure(IllegalStateException("لم يُرجِع النظام مقبض ملف TUN."))

            activeInterfaceName = ifaceName
            tunPfd = pfd
            stats.log(LogCategory.SYSTEM, "تم إنشاء واجهة شبكة Shizuku: $ifaceName")

            // 3. Build LinkProperties (IP, default route 0.0.0.0/0, DNS) and register test network
            val dnsList = dnsServers
                .mapNotNull { ip ->
                    try {
                        InetAddress.getByName(ip).takeIf { it is Inet4Address }
                    } catch (_: Exception) {
                        null
                    }
                }
                .ifEmpty { listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("8.8.8.8")) }

            val linkProps = LinkProperties().apply {
                interfaceName = ifaceName
                addLinkAddressCompat(this, linkAddress)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setDnsServers(dnsList)
                } else {
                    addDnsServersCompat(this, dnsList)
                }
                addRouteCompat(this, createDefaultRoute(ipv4Addr))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    mtu = TUN_MTU
                }
            }

            val binder = Binder()
            serviceBinder = binder
            invokeSetupTestNetwork(testNetMgr, ifaceName, linkProps, binder)
            stats.log(LogCategory.SYSTEM, "تم تسجيل شبكة الاختبار كمنبع إنترنت لنقطة الاتصال")

            // 4. Prefer test networks for Android's native Mobile Hotspot (SoftAP)
            val tetheringEnabled = enablePreferTestNetworks()
            if (!tetheringEnabled) {
                stats.log(
                    LogCategory.ERROR,
                    "تنبيه: تعذّر استدعاء setPreferTestNetworks على هذا الجهاز — قد تحتاج بعض الأنظمة لتفعيل نقطة الاتصال يدوياً."
                )
            } else {
                stats.log(LogCategory.SYSTEM, "تم تحويل مسار نقطة الاتصال تلقائياً عبر نفق VPN (بدون بروكسي!)")
            }

            // 5. Write hev-socks5-tunnel YAML config and start native tun2socks engine
            val configFile = writeHevConfig(
                ifaceName = ifaceName,
                socksPort = socksPort,
                authEnabled = authEnabled,
                authUsername = authUsername,
                authPassword = authPassword,
            )

            running.set(true)
            val fdInt = pfd.fd
            tunnelThread = Thread({
                try {
                    stats.log(LogCategory.SYSTEM, "بدء محرك التوجيه الشفاف (hev-socks5-tunnel -> SOCKS5:$socksPort)")
                    TProxyService.TProxyStartService(configFile.absolutePath, fdInt)
                } catch (t: Throwable) {
                    if (running.get()) {
                        stats.log(LogCategory.ERROR, "توقف محرك التوجيه الشفاف: ${t.message}")
                    }
                } finally {
                    running.set(false)
                }
            }, "vpn-bridge-shizuku-tun").apply {
                isDaemon = true
                start()
            }

            Result.success(ifaceName)
        } catch (t: Throwable) {
            val unwrapped = t.cause ?: t
            stats.log(LogCategory.ERROR, "فشل تشغيل وضع Shizuku: ${unwrapped.message}")
            stop()
            Result.failure(
                IllegalStateException(
                    "فشل تفعيل البث الشفاف عبر Shizuku: ${unwrapped.message ?: unwrapped.javaClass.simpleName}"
                )
            )
        }
    }

    fun stop() {
        running.set(false)

        // 1. Restore normal tethering upstream first so the device's hotspot never stays stuck
        if (preferTestNetworksSet) {
            try {
                tetheringManagerProxy?.let { mgr ->
                    val method = mgr.javaClass.methods.firstOrNull {
                        it.name == "setPreferTestNetworks" && it.parameterTypes.size == 1
                    }
                    method?.invoke(mgr, false)
                }
                stats.log(LogCategory.SYSTEM, "تمت إعادة توجيه نقطة الاتصال إلى الوضع الطبيعي")
            } catch (_: Throwable) {
            }
            preferTestNetworksSet = false
        }

        // 2. Stop hev-socks5-tunnel native engine
        try {
            TProxyService.TProxyStopService()
        } catch (_: Throwable) {
        }

        try {
            tunnelThread?.join(1_000L)
        } catch (_: InterruptedException) {
        }
        tunnelThread = null

        // 3. Teardown virtual test network
        val mgr = testNetworkManagerProxy
        val binder = serviceBinder
        if (mgr != null && binder != null) {
            try {
                val teardown = mgr.javaClass.methods.firstOrNull {
                    it.name == "teardownTestNetwork" && it.parameterTypes.size == 1
                }
                teardown?.invoke(mgr, activeInterfaceName ?: binder)
            } catch (_: Throwable) {
                try {
                    val teardown = mgr.javaClass.methods.firstOrNull {
                        it.name == "teardownTestNetwork" && it.parameterTypes.size == 1
                    }
                    teardown?.invoke(mgr, binder)
                } catch (_: Throwable) {
                }
            }
        }

        // 4. Close TUN fd
        try {
            tunPfd?.close()
        } catch (_: Exception) {
        }
        tunPfd = null
        serviceBinder = null
        testNetworkManagerProxy = null
        tetheringManagerProxy = null
        activeInterfaceName = null
    }

    @SuppressLint("PrivateApi")
    private fun findTestNetworkBinder(): IBinder? {
        // Direct service name varies slightly between Android versions / OEMs
        val direct = SystemServiceHelper.getSystemService("test_network")
        if (direct != null) return direct

        // Fallback: ask ConnectivityManager's service binder for getTestNetworkManager()
        val connRaw = SystemServiceHelper.getSystemService(Context.CONNECTIVITY_SERVICE) ?: return null
        return try {
            val connWrapped = ShizukuBinderWrapper(connRaw)
            val iConnStub = Class.forName("android.net.IConnectivityManager\$Stub")
            val iConn = iConnStub.getMethod("asInterface", IBinder::class.java).invoke(null, connWrapped)
                ?: return null
            val getter = iConn.javaClass.methods.firstOrNull {
                it.name == "startOrGetTestNetworkService" && it.parameterTypes.isEmpty()
            } ?: return null
            getter.invoke(iConn) as? IBinder
        } catch (_: Throwable) {
            null
        }
    }

    @SuppressLint("PrivateApi")
    private fun enablePreferTestNetworks(): Boolean {
        return try {
            val rawTether = SystemServiceHelper.getSystemService("tethering") ?: return false
            val wrapped = ShizukuBinderWrapper(rawTether)
            val stub = Class.forName("android.net.ITetheringManager\$Stub")
            val tetherMgr = stub.getMethod("asInterface", IBinder::class.java).invoke(null, wrapped)
                ?: return false
            tetheringManagerProxy = tetherMgr

            val method = tetherMgr.javaClass.methods.firstOrNull {
                it.name == "setPreferTestNetworks" && it.parameterTypes.size == 1
            } ?: return false
            method.invoke(tetherMgr, true)
            preferTestNetworksSet = true
            true
        } catch (t: Throwable) {
            stats.log(LogCategory.ERROR, "تعذّر تفعيل setPreferTestNetworks: ${(t.cause ?: t).message}")
            false
        }
    }

    private fun invokeCreateTunInterface(mgr: Any, linkAddress: LinkAddress): Any? {
        val methods = mgr.javaClass.methods.filter { it.name == "createTunInterface" }
        for (m in methods) {
            val params = m.parameterTypes
            if (params.size == 1) {
                return try {
                    when {
                        params[0].isArray -> m.invoke(mgr, arrayOf(linkAddress))
                        List::class.java.isAssignableFrom(params[0]) -> m.invoke(mgr, listOf(linkAddress))
                        else -> continue
                    }
                } catch (_: Throwable) {
                    null
                }
            }
        }
        return null
    }

    private fun invokeSetupTestNetwork(
        mgr: Any,
        ifaceName: String,
        linkProps: LinkProperties,
        binder: IBinder,
    ) {
        val methods = mgr.javaClass.methods.filter { it.name == "setupTestNetwork" }
        // Prefer (LinkProperties, boolean isMetered, IBinder) on Android 12+
        for (m in methods) {
            val p = m.parameterTypes
            if (p.size == 3 && p[0] == LinkProperties::class.java && p[1] == Boolean::class.javaPrimitiveType) {
                m.invoke(mgr, linkProps, false, binder)
                return
            }
        }
        // Fallback: (String iface, IBinder) or (String iface, boolean, int[], IBinder)
        for (m in methods) {
            val p = m.parameterTypes
            when {
                p.size == 2 && p[0] == String::class.java -> {
                    m.invoke(mgr, ifaceName, binder)
                    return
                }
                p.size == 3 && p[0] == String::class.java && p[1] == Boolean::class.javaPrimitiveType -> {
                    m.invoke(mgr, ifaceName, false, binder)
                    return
                }
            }
        }
        // Last resort: LinkProperties + IBinder
        for (m in methods) {
            val p = m.parameterTypes
            if (p.size == 2 && p[0] == LinkProperties::class.java) {
                m.invoke(mgr, linkProps, binder)
                return
            }
        }
    }

    private fun createLinkAddress(address: InetAddress, prefixLen: Int): LinkAddress {
        val ctor = LinkAddress::class.java.getConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
        return ctor.newInstance(address, prefixLen)
    }

    private fun addLinkAddressCompat(linkProps: LinkProperties, linkAddress: LinkAddress) {
        try {
            val method = LinkProperties::class.java.getMethod("addLinkAddress", LinkAddress::class.java)
            method.invoke(linkProps, linkAddress)
        } catch (_: Throwable) {
        }
    }

    private fun addDnsServersCompat(linkProps: LinkProperties, dnsList: List<InetAddress>) {
        try {
            val method = LinkProperties::class.java.getMethod("addDnsServer", InetAddress::class.java)
            dnsList.forEach { method.invoke(linkProps, it) }
        } catch (_: Throwable) {
        }
    }

    private fun addRouteCompat(linkProps: LinkProperties, route: RouteInfo) {
        try {
            val method = LinkProperties::class.java.getMethod("addRoute", RouteInfo::class.java)
            method.invoke(linkProps, route)
        } catch (_: Throwable) {
        }
    }

    @SuppressLint("PrivateApi")
    private fun createDefaultRoute(gateway: InetAddress): RouteInfo {
        val ipPrefixClass = Class.forName("android.net.IpPrefix")
        val prefixCtor = ipPrefixClass.getConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
        val anyV4Prefix = prefixCtor.newInstance(InetAddress.getByName("0.0.0.0"), 0)
        val routeCtor = RouteInfo::class.java.getConstructor(
            ipPrefixClass,
            InetAddress::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        return routeCtor.newInstance(anyV4Prefix, gateway, activeInterfaceName, 1)
    }

    private fun writeHevConfig(
        ifaceName: String,
        socksPort: Int,
        authEnabled: Boolean,
        authUsername: String,
        authPassword: String,
    ): File {
        val authBlock = if (authEnabled && authUsername.isNotEmpty()) {
            """
              username: '$authUsername'
              password: '$authPassword'
            """.trimIndent()
        } else {
            ""
        }

        val yaml = buildString {
            appendLine("tunnel:")
            appendLine("  name: $ifaceName")
            appendLine("  mtu: $TUN_MTU")
            appendLine("  multi-queue: false")
            appendLine("  ipv4: $TUN_IPV4")
            appendLine("socks5:")
            appendLine("  address: '127.0.0.1'")
            appendLine("  port: $socksPort")
            appendLine("  udp: 'udp'")
            if (authBlock.isNotEmpty()) {
                authBlock.lines().forEach { appendLine("  $it") }
            }
            appendLine("misc:")
            appendLine("  task-stack-size: 81920")
            appendLine("  connect-timeout: 10000")
            appendLine("  read-write-timeout: 60000")
            appendLine("  log-level: 'warn'")
        }

        val file = File(appContext.cacheDir, "hevtunnel.yml")
        file.writeText(yaml)
        return file
    }

    companion object {
        private const val TUN_IPV4 = "10.111.222.1"
        private const val TUN_PREFIX_LEN = 24
        private const val TUN_MTU = 1400
    }
}

package com.example.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.RouteInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import com.example.model.LogCategory
import dalvik.system.PathClassLoader
import org.amnezia.awg.hevtunnel.TProxyService
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.File
import java.lang.reflect.Proxy
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class ShizukuStartResult(
    val ifaceName: String,
    val preferTestNetworksOk: Boolean,
    val statusNote: String,
    val warning: String? = null,
)

/**
 * Rootless transparent VPN hotspot bridge powered by Shizuku (Android 11–16+).
 *
 * Uses HiddenApiBypass + Android's Connectivity APEX framework classloader (or raw
 * binder descriptors) so ITestNetworkManager / IConnectivityManager / ITetheringConnector
 * resolve cleanly on Android 12–16 (including Samsung One UI, Pixel, Xiaomi, etc.).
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
    private var apexClassLoader: ClassLoader? = null
    private var testNetworkKeepAliveCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var shizukuConnProxy: Any? = null
    private var shizukuKeepAliveRequest: Any? = null
    private var keepAliveThread: android.os.HandlerThread? = null
    private var keepAliveBinder: IBinder? = null
    private var activeTestNetwork: android.net.Network? = null
    private var keepAliveStatus: String = "pending"
    private var lastPreferDetail: String = ""
    private var lastRestartDetail: String = ""
    private var lastTestNetState: String = ""
    private var baseIfaceNote: String? = null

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
    ): Result<ShizukuStartResult> {
        if (running.get()) {
            val iface = activeInterfaceName ?: "testtun0"
            return Result.success(
                ShizukuStartResult(
                    ifaceName = iface,
                    preferTestNetworksOk = preferTestNetworksSet,
                    statusNote = "النفق $iface يعمل حالياً.",
                )
            )
        }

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
            ensureHiddenApisExempted()

            // 1. Obtain wrapped ITestNetworkManager binder via Shizuku
            val testNetBinderRaw = findTestNetworkBinder()
                ?: return Result.failure(
                    IllegalStateException("تعذّر الوصول لخدمة الشبكة الاختبارية (test_network) عبر Shizuku على هذا الجهاز.")
                )
            val testNetBinder = ShizukuBinderWrapper(testNetBinderRaw)
            val testNetDesc = safeInterfaceDescriptor(testNetBinderRaw) ?: "android.net.ITestNetworkManager"
            val testNetStub = loadFrameworkClass("${testNetDesc}\$Stub")
                ?: loadFrameworkClass("android.net.ITestNetworkManager\$Stub")
                ?: return Result.failure(
                    IllegalStateException("تعذّر تحميل واجهة $testNetDesc من ملفات النظام.")
                )

            val testNetMgr = testNetStub.getMethod("asInterface", IBinder::class.java)
                .invoke(null, testNetBinder)
                ?: return Result.failure(IllegalStateException("فشل تهيئة ITestNetworkManager عبر Shizuku."))
            testNetworkManagerProxy = testNetMgr

            // 2. Create virtual TUN interface (10.111.222.1/24)
            val ipv4Addr = InetAddress.getByName(TUN_IPV4)
            val linkAddress = createLinkAddress(ipv4Addr, TUN_PREFIX_LEN)
            val (ifaceName, pfd) = createTunInterfaceCompat(
                mgr = testNetMgr,
                stubClass = testNetStub,
                wrappedBinder = testNetBinder,
                descriptor = testNetDesc,
                linkAddress = linkAddress,
            )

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
                // Connected subnet route + point-to-point default route (gateway MUST be null on TUN)
                addRouteCompat(this, createRoute(TUN_SUBNET_IPV4, TUN_PREFIX_LEN, null))
                addRouteCompat(this, createRoute("0.0.0.0", 0, null))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    mtu = TUN_MTU
                }
            }

            val binder = Binder()
            serviceBinder = binder
            invokeSetupTestNetwork(testNetMgr, ifaceName, linkProps, binder)
            stats.log(LogCategory.SYSTEM, "تم تسجيل شبكة الاختبار ($ifaceName) كمنبع إنترنت لنقطة الاتصال")

            // 4. Write hev-socks5-tunnel YAML config and start native tun2socks engine first
            //    so the tunnel is ready before Tethering elects this network as upstream.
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
                    if (running.get()) {
                        stats.log(LogCategory.ERROR, "انتهى محرك التوجيه الشفاف بشكل مبكر")
                    }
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

            // 5. Register keep-alive NetworkRequest for TRANSPORT_TEST via Shizuku (UID 2000)
            //    so Android ConnectivityService keeps the test network active & selectable.
            keepAliveStatus = "registering"
            registerTestNetworkKeepAlive()
            // Brief wait for callback / capability propagation before checking state
            try {
                Thread.sleep(250L)
            } catch (_: InterruptedException) {
            }

            // 6. Verify Android actually registered ifaceName as a TRANSPORT_TEST network
            val testNetState = verifyTestNetworkRegistered(ifaceName)
            lastTestNetState = testNetState
            stats.log(LogCategory.SYSTEM, "حالة شبكة الاختبار: $testNetState | keepAlive=$keepAliveStatus")

            // 7. Prefer test networks for Android's native Mobile Hotspot (SoftAP) and verify result code
            val (tetheringEnabled, tetherDetail) = setPreferTestNetworks(true)
            lastPreferDetail = tetherDetail
            val warningMsg: String?
            val statusNote: String
            if (!tetheringEnabled) {
                warningMsg = "تم إنشاء نفق $ifaceName، لكن رفض النظام تحويل نقطة الاتصال ($tetherDetail) — لذلك سيخرج الهاتف الثاني بالـ IP الأساسي بدون VPN."
                statusNote = buildDiagnosticReport(
                    ifaceName = ifaceName,
                    testNetState = testNetState,
                    tetherDetail = tetherDetail,
                    restartDetail = "لم يُنفّذ",
                    upstreamInfo = queryTetherUpstream(),
                )
                stats.log(LogCategory.ERROR, warningMsg)
            } else {
                // 8. Automatically restart Wi-Fi Hotspot so UpstreamNetworkMonitor re-elects testtun!
                val (restarted, restartDetail) = restartWifiHotspotViaShizuku()
                lastRestartDetail = restartDetail

                // Poll up to ~5s for Android SoftAP to finish electing an upstream
                var upstreamInfo = ""
                var reasserted = false
                if (restarted) {
                    repeat(6) { attempt ->
                        try {
                            Thread.sleep(if (attempt == 0) 1_000L else 700L)
                        } catch (_: InterruptedException) {
                        }
                        upstreamInfo = queryTetherUpstream()
                        if (upstreamInfo.contains(ifaceName, ignoreCase = true)) {
                            return@repeat
                        }
                        val hasConcreteUpstream = upstreamInfo.isNotBlank() &&
                            !upstreamInfo.contains(": []") &&
                            !upstreamInfo.contains("=null") &&
                            (upstreamInfo.contains("Current upstream", ignoreCase = true) ||
                                upstreamInfo.contains("upstream", ignoreCase = true))
                        if (hasConcreteUpstream && !reasserted) {
                            // Some Android 13–17 builds reset preferTestNetworks during stopTethering; re-assert once
                            val (_, reDetail) = setPreferTestNetworks(true)
                            lastPreferDetail = "$tetherDetail -> re:$reDetail"
                            reasserted = true
                        } else if (hasConcreteUpstream) {
                            return@repeat
                        }
                    }
                } else {
                    upstreamInfo = queryTetherUpstream()
                }

                val upstreamMatchesTun = upstreamInfo.contains(ifaceName, ignoreCase = true)
                warningMsg = when {
                    !restarted ->
                        "تم تفعيل تحويل المسار ($tetherDetail)، لكن لم نتمكن من إعادة تشغيل نقطة الاتصال تلقائياً ($restartDetail) — أطفئ نقطة الاتصال ثم أعد تشغيلها يدوياً."
                    upstreamInfo.isBlank() || upstreamInfo.contains(": []") ->
                        "نقطة الاتصال قيد اختيار المنبع حالياً — انتظر ثوانٍ ثم راجع بطاقة التشخيص بالأسفل (إذا بقي المنبع فارغاً أو wlan0 فإن نظام الجهاز يمنع تمرير نقطة الاتصال عبر النفق)."
                    !upstreamMatchesTun ->
                        "المنبع الفعلي لنقطة الاتصال هو ($upstreamInfo) وليس ($ifaceName) — لذلك ما زال الجهاز الثاني يخرج عبر الشبكة الأساسية."
                    else -> null
                }
                statusNote = buildDiagnosticReport(
                    ifaceName = ifaceName,
                    testNetState = testNetState,
                    tetherDetail = tetherDetail,
                    restartDetail = if (restarted) "أُعيدت ($restartDetail)" else "يدوي ($restartDetail)",
                    upstreamInfo = upstreamInfo,
                )
                stats.log(
                    if (upstreamMatchesTun) LogCategory.SYSTEM else LogCategory.ERROR,
                    "تشخيص نقطة الاتصال — $tetherDetail | $restartDetail | keepAlive=$keepAliveStatus | $upstreamInfo",
                )
            }
            baseIfaceNote = statusNote

            Result.success(
                ShizukuStartResult(
                    ifaceName = ifaceName,
                    preferTestNetworksOk = tetheringEnabled,
                    statusNote = statusNote,
                    warning = warningMsg,
                )
            )
        } catch (t: Throwable) {
            val unwrapped = t.cause ?: t
            val rawMsg = unwrapped.message ?: unwrapped.javaClass.simpleName
            stats.log(LogCategory.ERROR, "فشل تشغيل وضع Shizuku: $rawMsg")
            stop()
            val conciseMsg = if (rawMsg.length > 220) rawMsg.take(220) + "…" else rawMsg
            Result.failure(IllegalStateException("فشل تفعيل البث الشفاف عبر Shizuku: $conciseMsg"))
        }
    }

    /**
     * Returns (txBytes, rxBytes) reported by hev-socks5-tunnel, or null if unavailable.
     */
    fun getTunnelStats(): Pair<Long, Long>? {
        if (!running.get()) return null
        return try {
            val arr = TProxyService.TProxyGetStats()
            if (arr != null && arr.size >= 4) {
                arr[1] to arr[3] // [txPackets, txBytes, rxPackets, rxBytes]
            } else if (arr != null && arr.size >= 2) {
                arr[0] to arr[1]
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Reads active tethering upstream & preferTestNetworks status via Shizuku shell `dumpsys tethering`.
     */
    fun queryTetherUpstream(): String {
        val output = runShizukuShell("dumpsys tethering") ?: return ""
        val lines = mutableListOf<String>()
        for (raw in output.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val lower = line.lowercase()
            if (lower.contains("current upstream") ||
                lower.contains("upstream interface") ||
                lower.contains("mcurrentupstreamifaceset") ||
                lower.contains("prefertest") ||
                lower.contains("mprefertest") ||
                lower.contains("testnetwork") ||
                lower.contains("upstreamwanted") ||
                lower.contains("tetheredstate") ||
                lower.contains("swlan") ||
                lower.contains("ap0")
            ) {
                lines.add(line.take(110))
                if (lines.size >= 6) break
            }
        }
        return lines.joinToString("\n")
    }

    /**
     * Builds a compact, copyable diagnostic report combining Shizuku API results,
     * ConnectivityService state for testtun, and tethering upstream election lines.
     */
    fun queryLiveDiagnosticSnapshot(txRxLine: String? = null): String {
        val iface = activeInterfaceName ?: return baseIfaceNote.orEmpty()
        val upstream = queryTetherUpstream()
        val netId = activeTestNetwork?.toString()?.trim().orEmpty()
        val grepPattern = if (netId.isNotBlank()) "$iface|\\[$netId |TRANSPORT_TEST|PreferTest" else "$iface|TRANSPORT_TEST|PreferTest"
        val connTest = runShizukuShell(
            "dumpsys connectivity | grep -i -E '$grepPattern' | head -n 5"
        ).orEmpty().trim()
        val ipInfo = runShizukuShell(
            "ip addr show $iface 2>/dev/null | head -n 4; ip route show table all 2>/dev/null | grep -E '$iface|swlan|ap0' | head -n 5"
        ).orEmpty().trim()

        return buildDiagnosticReport(
            ifaceName = iface,
            testNetState = lastTestNetState.ifBlank { verifyTestNetworkRegistered(iface) },
            tetherDetail = lastPreferDetail.ifBlank { "?" },
            restartDetail = lastRestartDetail.ifBlank { "?" },
            upstreamInfo = upstream,
            connExtra = connTest,
            ipExtra = ipInfo,
            txRxLine = txRxLine,
        )
    }

    private fun buildDiagnosticReport(
        ifaceName: String,
        testNetState: String,
        tetherDetail: String,
        restartDetail: String,
        upstreamInfo: String,
        connExtra: String = "",
        ipExtra: String = "",
        txRxLine: String? = null,
    ): String = buildString {
        appendLine("SDK=${Build.VERSION.SDK_INT} (${Build.MANUFACTURER} ${Build.MODEL})")
        appendLine("النفق: $ifaceName | $testNetState | keepAlive=$keepAliveStatus")
        appendLine("تحويل المسار (setPreferTestNetworks): $tetherDetail")
        appendLine("نقطة الاتصال: $restartDetail")
        if (upstreamInfo.isNotBlank()) {
            appendLine("dumpsys tethering:")
            upstreamInfo.lines().forEach { appendLine("  $it") }
        } else {
            appendLine("dumpsys tethering: فارغ")
        }
        if (connExtra.isNotBlank()) {
            appendLine("connectivity:")
            connExtra.lines().take(5).forEach { appendLine("  ${it.trim().take(120)}") }
        }
        if (ipExtra.isNotBlank()) {
            appendLine("ip/route:")
            ipExtra.lines().take(6).forEach { appendLine("  ${it.trim().take(120)}") }
        }
        if (!txRxLine.isNullOrBlank()) {
            append(txRxLine)
        }
    }.trimEnd()

    private fun runShizukuShell(command: String): String? {
        return try {
            val m = rikka.shizuku.Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            )
            m.isAccessible = true
            val proc = m.invoke(null, arrayOf("sh", "-c", command), null, null) as? Process ?: return null
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor()
            out
        } catch (_: Throwable) {
            null
        }
    }

    @SuppressLint("PrivateApi")
    private fun registerTestNetworkKeepAlive() {
        unregisterTestNetworkKeepAlive()
        try {
            val connRaw = SystemServiceHelper.getSystemService(Context.CONNECTIVITY_SERVICE)
                ?: run {
                    keepAliveStatus = "noConnBinder"
                    return
                }
            val connWrapped = ShizukuBinderWrapper(connRaw)
            val connDesc = safeInterfaceDescriptor(connRaw) ?: "android.net.IConnectivityManager"
            val iConnStub = loadFrameworkClass("${connDesc}\$Stub")
                ?: loadFrameworkClass("android.net.IConnectivityManager\$Stub")
                ?: run {
                    keepAliveStatus = "noIConnStub"
                    return
                }
            val iConn = iConnStub.getMethod("asInterface", IBinder::class.java).invoke(null, connWrapped)
                ?: run {
                    keepAliveStatus = "noIConn"
                    return
                }
            shizukuConnProxy = iConn

            val nc = buildTestNetworkCapabilities() ?: run {
                keepAliveStatus = "noNC"
                return
            }

            val ht = android.os.HandlerThread("vpn-bridge-test-keepalive").apply { start() }
            keepAliveThread = ht
            val messenger = android.os.Messenger(
                android.os.Handler(ht.looper) { msg ->
                    keepAliveStatus = "shizuku:cb=${msg.what}"
                    true
                }
            )
            val token = Binder()
            keepAliveBinder = token

            val allReqMethods = collectAllMethods(iConn.javaClass).filter { it.name == "requestNetwork" }
            val reqTypeOrdinal = resolveNetworkRequestTypeOrdinal("REQUEST") ?: 3
            val listenTypeOrdinal = resolveNetworkRequestTypeOrdinal("LISTEN") ?: 1
            var lastErr: Throwable? = null
            var result: Any? = null
            var usedLabel = ""

            outer@ for (m in allReqMethods.sortedByDescending { it.parameterTypes.size }) {
                m.isAccessible = true
                val p = m.parameterTypes
                val candidates = buildRequestNetworkArgCandidates(
                    p = p,
                    nc = nc,
                    messenger = messenger,
                    token = token,
                    reqTypeOrdinal = reqTypeOrdinal,
                    listenTypeOrdinal = listenTypeOrdinal,
                )
                for ((label, args) in candidates) {
                    try {
                        result = m.invoke(iConn, *args)
                        usedLabel = "${p.size}p:$label"
                        break@outer
                    } catch (t: Throwable) {
                        lastErr = t.cause ?: t
                    }
                }
            }

            if (result != null) {
                shizukuKeepAliveRequest = result
                keepAliveStatus = "shizuku:ok($usedLabel)"
                stats.log(LogCategory.SYSTEM, "تم تثبيت شبكة الاختبار عبر Shizuku ($usedLabel)")
            } else if (lastErr != null) {
                keepAliveStatus = "shizukuErr:${lastErr.javaClass.simpleName}:${lastErr.message?.take(90)}"
                stats.log(LogCategory.ERROR, "فشل keep-alive عبر Shizuku: ${lastErr.message}")
            } else {
                val sigs = allReqMethods.joinToString("; ") { m ->
                    "${m.parameterTypes.joinToString(",") { it.simpleName }}"
                }.ifBlank { "none" }
                keepAliveStatus = "noMatch[$sigs]".take(120)
            }
        } catch (t: Throwable) {
            val e = t.cause ?: t
            keepAliveStatus = "err:${e.javaClass.simpleName}:${e.message?.take(60)}"
            stats.log(LogCategory.ERROR, "تنبيه keep-alive: ${e.message}")
        }
    }

    private fun buildTestNetworkCapabilities(): android.net.NetworkCapabilities? {
        return try {
            val req = android.net.NetworkRequest.Builder().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    clearCapabilities()
                } else {
                    removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                }
                addTransportType(7) // TRANSPORT_TEST
            }.build()
            val getter = req.javaClass.methods.firstOrNull {
                it.name == "getNetworkCapabilities" && it.parameterTypes.isEmpty()
            }
            val nc = (getter?.invoke(req) as? android.net.NetworkCapabilities)
                ?: req.javaClass.fields.firstOrNull { it.name == "networkCapabilities" }
                    ?.get(req) as? android.net.NetworkCapabilities
            if (nc != null) {
                return nc
            }
            // Fallback: instantiate NetworkCapabilities directly
            val direct = android.net.NetworkCapabilities::class.java.getDeclaredConstructor().newInstance()
            direct.javaClass.getMethod("clearAll").invoke(direct)
            direct.javaClass.getMethod("addTransportType", Int::class.javaPrimitiveType).invoke(direct, 7)
            direct
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveNetworkRequestTypeOrdinal(name: String): Int? {
        return try {
            val typeClass = loadFrameworkClass("android.net.NetworkRequest\$Type")
                ?: Class.forName("android.net.NetworkRequest\$Type")
            val constants = typeClass.enumConstants ?: return null
            constants.firstOrNull { (it as? Enum<*>)?.name == name }
                ?.let { (it as Enum<*>).ordinal }
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildRequestNetworkArgCandidates(
        p: Array<Class<*>>,
        nc: android.net.NetworkCapabilities,
        messenger: android.os.Messenger,
        token: IBinder,
        reqTypeOrdinal: Int,
        listenTypeOrdinal: Int,
    ): List<Pair<String, Array<Any?>>> {
        val intT = Int::class.javaPrimitiveType
        val ncT = android.net.NetworkCapabilities::class.java
        val msgT = android.os.Messenger::class.java
        val ibT = IBinder::class.java
        val strT = String::class.java
        val list = mutableListOf<Pair<String, Array<Any?>>>()
        when {
            // Android 17 (SDK 37): [int uid, NetworkCapabilities, int reqType, Messenger, int timeoutMs, IBinder, int legacyType, int callbackFlags, String callingPkg, String attributionTag, int flags]
            p.size == 11 && p[0] == intT && p[1] == ncT && p[2] == intT && p[3] == msgT &&
                p[4] == intT && p[5] == ibT && p[6] == intT && p[7] == intT && p[8] == strT && p[9] == strT && p[10] == intT -> {
                list += "uid2000-req" to arrayOf(2000, nc, reqTypeOrdinal, messenger, 0, token, -1, 0, "com.android.shell", null, 0)
                list += "uidAuto-req" to arrayOf(-1, nc, reqTypeOrdinal, messenger, 0, token, -1, 0, "com.android.shell", null, 0)
                list += "req-uid2000" to arrayOf(reqTypeOrdinal, nc, 0, messenger, 0, token, -1, 0, "com.android.shell", null, 2000)
                list += "uid2000-lis" to arrayOf(2000, nc, listenTypeOrdinal, messenger, 0, token, -1, 0, "com.android.shell", null, 0)
            }
            // Android 12–16: (int uid, NetworkCapabilities, int reqType, Messenger, int timeoutMs, IBinder, int legacy, int callbackFlags, String callingPkg, String attributionTag)
            p.size == 10 && p[0] == intT && p[1] == ncT && p[2] == intT && p[3] == msgT &&
                p[4] == intT && p[5] == ibT && p[6] == intT && p[7] == intT && p[8] == strT && p[9] == strT -> {
                list += "uid2000-req" to arrayOf(2000, nc, reqTypeOrdinal, messenger, 0, token, -1, 0, "com.android.shell", null)
                list += "uidAuto-req" to arrayOf(-1, nc, reqTypeOrdinal, messenger, 0, token, -1, 0, "com.android.shell", null)
            }
            // 9-arg
            p.size == 9 && p[0] == intT && p[1] == ncT && p[2] == intT && p[3] == msgT &&
                p[4] == intT && p[5] == ibT && p[6] == intT && p[7] == intT && p[8] == strT -> {
                list += "uid2000-req" to arrayOf(2000, nc, reqTypeOrdinal, messenger, 0, token, -1, 0, "com.android.shell")
            }
            // 8-arg
            p.size == 8 && p[0] == intT && p[1] == ncT && p[2] == intT && p[3] == msgT &&
                p[4] == intT && p[5] == ibT && p[6] == intT && p[7] == strT -> {
                list += "uid2000-req" to arrayOf(2000, nc, reqTypeOrdinal, messenger, 0, token, -1, "com.android.shell")
            }
            // 7-arg with uid
            p.size == 7 && p[0] == intT && p[1] == ncT && p[2] == intT && p[3] == msgT &&
                p[4] == intT && p[5] == ibT && p[6] == intT -> {
                list += "uid2000-req" to arrayOf(2000, nc, reqTypeOrdinal, messenger, 0, token, -1)
            }
            // 7-arg without uid
            p.size == 7 && p[0] == ncT && p[1] == msgT && p[2] == intT && p[3] == ibT && p[4] == intT && p[5] == strT && p[6] == strT -> {
                list += "shell" to arrayOf(nc, messenger, 0, token, -1, "com.android.shell", null)
            }
            // 6-arg without uid
            p.size == 6 && p[0] == ncT && p[1] == msgT && p[2] == intT && p[3] == ibT && p[4] == intT && p[5] == strT -> {
                list += "shell" to arrayOf(nc, messenger, 0, token, -1, "com.android.shell")
            }
            // Android 11: 5-arg
            p.size == 5 && p[0] == ncT && p[1] == msgT && p[2] == intT && p[3] == ibT && p[4] == intT -> {
                list += "a11" to arrayOf(nc, messenger, 0, token, -1)
            }
        }
        return list
    }

    private fun unregisterTestNetworkKeepAlive() {
        val req = shizukuKeepAliveRequest
        val iConn = shizukuConnProxy
        shizukuKeepAliveRequest = null
        shizukuConnProxy = null
        keepAliveBinder = null
        if (req != null && iConn != null) {
            try {
                val rel = collectAllMethods(iConn.javaClass).firstOrNull {
                    it.name == "releaseNetworkRequest" && it.parameterTypes.size == 1
                }
                rel?.isAccessible = true
                rel?.invoke(iConn, req)
            } catch (_: Throwable) {
            }
        }
        try {
            keepAliveThread?.quitSafely()
        } catch (_: Throwable) {
        }
        keepAliveThread = null

        val cb = testNetworkKeepAliveCallback ?: return
        testNetworkKeepAliveCallback = null
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {
        }
    }

    fun stop() {
        running.set(false)
        unregisterTestNetworkKeepAlive()
        baseIfaceNote = null

        if (preferTestNetworksSet) {
            try {
                setPreferTestNetworks(false)
                stats.log(LogCategory.SYSTEM, "تمت إعادة توجيه نقطة الاتصال إلى الوضع الطبيعي")
            } catch (_: Throwable) {
            }
            preferTestNetworksSet = false
        }

        try {
            TProxyService.TProxyStopService()
        } catch (_: Throwable) {
        }

        try {
            tunnelThread?.join(1_000L)
        } catch (_: InterruptedException) {
        }
        tunnelThread = null

        val mgr = testNetworkManagerProxy
        val binder = serviceBinder
        val net = activeTestNetwork
        if (mgr != null) {
            try {
                val teardown = collectAllMethods(mgr.javaClass).firstOrNull {
                    it.name == "teardownTestNetwork" && it.parameterTypes.size == 1
                }
                if (teardown != null) {
                    teardown.isAccessible = true
                    val param = teardown.parameterTypes[0]
                    when {
                        param == Int::class.javaPrimitiveType || param == Int::class.java -> {
                            val netId = try {
                                net?.javaClass?.getMethod("getNetId")?.invoke(net) as? Int
                            } catch (_: Throwable) {
                                null
                            } ?: net?.toString()?.toIntOrNull()
                            if (netId != null) teardown.invoke(mgr, netId)
                        }
                        param.name == "android.net.Network" && net != null -> teardown.invoke(mgr, net)
                        param == String::class.java && activeInterfaceName != null -> teardown.invoke(mgr, activeInterfaceName)
                        binder != null -> teardown.invoke(mgr, binder)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        activeTestNetwork = null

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

    private fun ensureHiddenApisExempted() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                HiddenApiBypass.addHiddenApiExemptions("")
            } catch (_: Throwable) {
            }
        }
    }

    private fun getApexClassLoader(): ClassLoader? {
        apexClassLoader?.let { return it }
        val candidates = listOf(
            "/apex/com.android.tethering/javalib/framework-connectivity-t.jar",
            "/apex/com.android.tethering/javalib/framework-connectivity.jar",
            "/apex/com.android.tethering/javalib/framework-tethering.jar",
            "/apex/com.android.tethering/javalib/service-connectivity.jar",
            "/system/framework/framework.jar",
        ).filter { File(it).exists() }

        if (candidates.isEmpty()) return null
        return try {
            val dexPath = candidates.joinToString(File.pathSeparator)
            PathClassLoader(dexPath, ClassLoader.getSystemClassLoader()).also {
                apexClassLoader = it
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun loadFrameworkClass(className: String): Class<*>? {
        val loaders = listOfNotNull(
            this::class.java.classLoader,
            ClassLoader.getSystemClassLoader(),
            getApexClassLoader(),
        )
        for (loader in loaders) {
            try {
                return Class.forName(className, false, loader)
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun safeInterfaceDescriptor(binder: IBinder): String? {
        return try {
            binder.interfaceDescriptor?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    @SuppressLint("PrivateApi")
    private fun findTestNetworkBinder(): IBinder? {
        // 1. Direct system service name (Android 11–13 & some ROMs)
        try {
            val direct = SystemServiceHelper.getSystemService("test_network")
            if (direct != null) return direct
        } catch (_: Throwable) {
        }

        // 2. Through ConnectivityManager (standard on Android 12–16 Mainline Connectivity APEX)
        val connRaw = try {
            SystemServiceHelper.getSystemService(Context.CONNECTIVITY_SERVICE)
        } catch (_: Throwable) {
            null
        } ?: return null

        val connWrapped = ShizukuBinderWrapper(connRaw)

        // Try reflection via loaded IConnectivityManager$Stub
        try {
            val connDesc = safeInterfaceDescriptor(connRaw) ?: "android.net.IConnectivityManager"
            val iConnStub = loadFrameworkClass("${connDesc}\$Stub")
                ?: loadFrameworkClass("android.net.IConnectivityManager\$Stub")
            if (iConnStub != null) {
                val iConn = iConnStub.getMethod("asInterface", IBinder::class.java).invoke(null, connWrapped)
                if (iConn != null) {
                    val getter = iConn.javaClass.methods.firstOrNull {
                        (it.name == "startOrGetTestNetworkService" || it.name == "getTestNetworkService") &&
                            it.parameterTypes.isEmpty()
                    }
                    if (getter != null) {
                        val result = getter.invoke(iConn) as? IBinder
                        if (result != null) return result
                    }
                }
            }
        } catch (t: Throwable) {
            stats.log(LogCategory.ERROR, "تنبيه IConnectivityManager: ${(t.cause ?: t).message}")
        }

        // 3. Fallback: resolve transaction code from Stub static field if present
        return try {
            val connDesc = safeInterfaceDescriptor(connRaw) ?: "android.net.IConnectivityManager"
            val iConnStub = loadFrameworkClass("${connDesc}\$Stub") ?: return null
            val field = iConnStub.declaredFields.firstOrNull {
                it.name == "TRANSACTION_startOrGetTestNetworkService"
            } ?: return null
            field.isAccessible = true
            val code = field.getInt(null)
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(connDesc)
                connWrapped.transact(code, data, reply, 0)
                reply.readException()
                reply.readStrongBinder()
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyTestNetworkRegistered(ifaceName: String): String {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            ?: return "CM غير متاح"
        repeat(4) { attempt ->
            try {
                for (net in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(net) ?: continue
                    if (!caps.hasTransport(7)) continue // TRANSPORT_TEST
                    val lp = cm.getLinkProperties(net)
                    if (lp?.interfaceName == ifaceName) {
                        activeTestNetwork = net
                        val hasNet = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        val hasVal = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        val hasTrust = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_TRUSTED)
                        return "net=$net IN=$hasNet VAL=$hasVal TR=$hasTrust"
                    }
                }
            } catch (_: Throwable) {
            }
            if (attempt < 3) {
                try {
                    Thread.sleep(150L)
                } catch (_: InterruptedException) {
                }
            }
        }
        return "غير ظاهرة"
    }

    @SuppressLint("PrivateApi")
    private fun restartWifiHotspotViaShizuku(): Pair<Boolean, String> {
        val mgr = tetheringManagerProxy ?: return false to "ITetheringConnector غير مهيّأ"
        val allMethods = collectAllMethods(mgr.javaClass)

        // 1. Stop Wi-Fi tethering (TETHERING_WIFI = 0)
        val stopMethod = allMethods.firstOrNull { it.name == "stopTethering" }
        var stopDetail = "skip"
        if (stopMethod != null) {
            stopMethod.isAccessible = true
            val p = stopMethod.parameterTypes
            val codeRef = AtomicInteger(Int.MIN_VALUE)
            val latch = CountDownLatch(1)
            try {
                when (p.size) {
                    2 -> {
                        val listener = createIntResultListenerProxy(p[1], codeRef, latch)
                        stopMethod.invoke(mgr, 0, listener)
                    }
                    3 -> {
                        val listener = createIntResultListenerProxy(p[2], codeRef, latch)
                        stopMethod.invoke(mgr, 0, "com.android.shell", listener)
                    }
                    4 -> {
                        val listener = createIntResultListenerProxy(p[3], codeRef, latch)
                        stopMethod.invoke(mgr, 0, "com.android.shell", null, listener)
                    }
                }
                val got = latch.await(1_200L, TimeUnit.MILLISECONDS)
                stopDetail = if (got) "stop=${codeRef.get()}" else "stop=sent"
            } catch (t: Throwable) {
                stopDetail = "stopErr=${(t.cause ?: t).javaClass.simpleName}"
            }
        }

        try {
            Thread.sleep(900L)
        } catch (_: InterruptedException) {
        }

        // 2. Start Wi-Fi tethering (TETHERING_WIFI = 0) with exempt entitlement check
        val startMethod = allMethods.firstOrNull { it.name == "startTethering" }
            ?: return false to "startTethering غير متاحة ($stopDetail)"
        startMethod.isAccessible = true
        val sp = startMethod.parameterTypes
        val requestObj = buildTetheringRequest(sp.firstOrNull())
            ?: return false to "فشل بناء طلب التثبيت ($stopDetail)"

        return try {
            val codeRef = AtomicInteger(Int.MIN_VALUE)
            val latch = CountDownLatch(1)
            when (sp.size) {
                2 -> {
                    val listener = createIntResultListenerProxy(sp[1], codeRef, latch)
                    startMethod.invoke(mgr, requestObj, listener)
                }
                3 -> {
                    val listener = createIntResultListenerProxy(sp[2], codeRef, latch)
                    startMethod.invoke(mgr, requestObj, "com.android.shell", listener)
                }
                4 -> {
                    val listener = createIntResultListenerProxy(sp[3], codeRef, latch)
                    startMethod.invoke(mgr, requestObj, "com.android.shell", null, listener)
                }
                else -> return false to "startTethering(${sp.size}p) غير مدعومة"
            }
            val got = latch.await(2_000L, TimeUnit.MILLISECONDS)
            val code = codeRef.get()
            if (got && code != 0) {
                false to "$stopDetail, start=$code(${tetherErrorLabel(code)})"
            } else {
                true to if (got) "$stopDetail, start=0" else "$stopDetail, start=sent"
            }
        } catch (t: Throwable) {
            val e = t.cause ?: t
            false to "$stopDetail, startErr=${e.javaClass.simpleName}: ${e.message}"
        }
    }

    @SuppressLint("PrivateApi")
    private fun buildTetheringRequest(paramClass: Class<*>?): Any? {
        if (paramClass == null) return null
        if (paramClass == Int::class.javaPrimitiveType || paramClass == Int::class.java) return 0

        // Try TetheringManager$TetheringRequest$Builder(TETHERING_WIFI = 0)
        val builderCandidates = listOf(
            "${paramClass.name}\$Builder",
            "android.net.TetheringManager\$TetheringRequest\$Builder",
            "android.net.connectivity.android.net.TetheringManager\$TetheringRequest\$Builder",
        )
        for (builderName in builderCandidates) {
            val builderClass = loadFrameworkClass(builderName) ?: continue
            try {
                val ctor = builderClass.getConstructor(Int::class.javaPrimitiveType)
                val builder = ctor.newInstance(0)
                try {
                    builderClass.getMethod("setExemptFromEntitlementCheck", Boolean::class.javaPrimitiveType)
                        .invoke(builder, true)
                } catch (_: Throwable) {
                }
                try {
                    builderClass.getMethod("setShouldShowEntitlementUi", Boolean::class.javaPrimitiveType)
                        .invoke(builder, false)
                } catch (_: Throwable) {
                }
                val built = builderClass.getMethod("build").invoke(builder)
                if (built != null && paramClass.isInstance(built)) return built
                // Unwrap TetheringRequestParcel if connector expects the parcel
                if (built != null) {
                    val parcelField = built.javaClass.declaredFields.firstOrNull {
                        it.name == "mRequestParcel" || paramClass.isAssignableFrom(it.type)
                    }
                    if (parcelField != null) {
                        parcelField.isAccessible = true
                        val unwrapped = parcelField.get(built)
                        if (unwrapped != null && paramClass.isInstance(unwrapped)) return unwrapped
                    }
                }
            } catch (_: Throwable) {
            }
        }

        // Direct TetheringRequestParcel fallback
        return try {
            val obj = paramClass.getDeclaredConstructor().newInstance()
            paramClass.fields.firstOrNull { it.name == "tetheringType" }?.setInt(obj, 0)
            paramClass.fields.firstOrNull { it.name == "exemptFromEntitlementCheck" }?.setBoolean(obj, true)
            paramClass.fields.firstOrNull { it.name == "showProvisioningUi" }?.setBoolean(obj, false)
            obj
        } catch (_: Throwable) {
            null
        }
    }

    @SuppressLint("PrivateApi")
    private fun setPreferTestNetworks(prefer: Boolean): Pair<Boolean, String> {
        val mgr = tetheringManagerProxy ?: run {
            val rawTether = try {
                SystemServiceHelper.getSystemService("tethering")
            } catch (_: Throwable) {
                null
            } ?: return false to "خدمة tethering غير متاحة"
            val wrapped = ShizukuBinderWrapper(rawTether)
            val desc = safeInterfaceDescriptor(rawTether) ?: "android.net.ITetheringConnector"
            val stub = loadFrameworkClass("${desc}\$Stub")
                ?: loadFrameworkClass("android.net.ITetheringConnector\$Stub")
                ?: loadFrameworkClass("android.net.ITetheringManager\$Stub")
                ?: return false to "تعذّر تحميل $desc"
            val created = stub.getMethod("asInterface", IBinder::class.java).invoke(null, wrapped)
                ?: return false to "فشل asInterface لـ $desc"
            tetheringManagerProxy = created
            created
        }

        return try {
            val allMethods = collectAllMethods(mgr.javaClass)
            val method = allMethods.firstOrNull { it.name == "setPreferTestNetworks" }
                ?: run {
                    val alt = allMethods
                        .filter { it.name.contains("prefer", ignoreCase = true) || it.name.contains("test", ignoreCase = true) }
                        .joinToString(",") { it.name }
                        .ifBlank { "none" }
                    return false to "الدالة غير موجودة [$alt]"
                }
            method.isAccessible = true
            val params = method.parameterTypes
            val callbackCode = AtomicInteger(Int.MIN_VALUE)
            val latch = CountDownLatch(1)

            val invoked: Boolean = when (params.size) {
                1 -> {
                    method.invoke(mgr, prefer)
                    true
                }
                2 -> {
                    val listener = createIntResultListenerProxy(params[1], callbackCode, latch)
                    method.invoke(mgr, prefer, listener)
                    true
                }
                3 -> {
                    val listener = createIntResultListenerProxy(params[2], callbackCode, latch)
                    method.invoke(mgr, prefer, "com.android.shell", listener)
                    true
                }
                4 -> {
                    val listener = createIntResultListenerProxy(params[3], callbackCode, latch)
                    method.invoke(mgr, prefer, "com.android.shell", null, listener)
                    true
                }
                else -> return false to "عدد معاملات غير مدعوم (${params.size})"
            }

            if (!invoked) return false to "لم يتم الاستدعاء"
            if (params.size >= 2) {
                val gotCallback = latch.await(1_500L, TimeUnit.MILLISECONDS)
                val code = callbackCode.get()
                if (gotCallback && code != 0) {
                    val msg = "code=$code (${tetherErrorLabel(code)})"
                    stats.log(LogCategory.ERROR, "رفض النظام setPreferTestNetworks: $msg")
                    return false to msg
                }
                if (prefer) preferTestNetworksSet = true
                return true to if (gotCallback) "code=0" else "sent(${params.size}p)"
            }
            if (prefer) preferTestNetworksSet = true
            true to "ok"
        } catch (t: Throwable) {
            val msg = (t.cause ?: t).let { "${it.javaClass.simpleName}: ${it.message}" }
            stats.log(LogCategory.ERROR, "تعذّر تفعيل setPreferTestNetworks: $msg")
            false to msg
        }
    }

    private fun tetherErrorLabel(code: Int): String = when (code) {
        0 -> "NO_ERROR"
        1 -> "UNKNOWN_IFACE"
        2 -> "SERVICE_UNAVAIL"
        3 -> "UNSUPPORTED"
        4 -> "UNAVAIL_IFACE"
        5 -> "INTERNAL_ERROR"
        6 -> "TETHER_IFACE_ERROR"
        7 -> "UNTETHER_IFACE_ERROR"
        8 -> "ENABLE_FORWARDING_ERROR"
        9 -> "DISABLE_FORWARDING_ERROR"
        10 -> "IFACE_CFG_ERROR"
        11 -> "PROVISIONING_FAILED"
        12 -> "DHCPSERVER_ERROR"
        13 -> "ENTITLEMENT_UNKNOWN"
        14 -> "NO_CHANGE_TETHERING_PERMISSION"
        else -> "ERROR"
    }

    private fun createIntResultListenerProxy(
        listenerClass: Class<*>,
        callbackCode: AtomicInteger,
        latch: CountDownLatch,
    ): Any? {
        return try {
            if (listenerClass.isInterface) {
                val listenerDesc = listenerClass.name
                val callbackBinder = object : Binder() {
                    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                        if (code == IBinder.FIRST_CALL_TRANSACTION) {
                            try {
                                data.enforceInterface(listenerDesc)
                            } catch (_: Throwable) {
                                data.setDataPosition(0)
                                try {
                                    data.readString()
                                } catch (_: Throwable) {
                                }
                            }
                            val resultCode = try {
                                data.readInt()
                            } catch (_: Throwable) {
                                -999
                            }
                            callbackCode.set(resultCode)
                            latch.countDown()
                            return true
                        }
                        return super.onTransact(code, data, reply, flags)
                    }
                }
                Proxy.newProxyInstance(
                    listenerClass.classLoader,
                    arrayOf(listenerClass),
                ) { proxy, method, args ->
                    when (method.name) {
                        "asBinder" -> callbackBinder
                        "onResult" -> {
                            val code = (args?.firstOrNull() as? Int) ?: -999
                            callbackCode.set(code)
                            latch.countDown()
                            null
                        }
                        "toString" -> "IIntResultListenerProxy"
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> args != null && args.isNotEmpty() && proxy === args[0]
                        else -> null
                    }
                }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun collectAllMethods(clazz: Class<*>): List<java.lang.reflect.Method> {
        val result = LinkedHashMap<String, java.lang.reflect.Method>()
        fun addMethod(m: java.lang.reflect.Method) {
            val sig = "${m.name}(${m.parameterTypes.joinToString(",") { it.name }})"
            result.putIfAbsent(sig, m)
        }
        try {
            clazz.methods.forEach(::addMethod)
        } catch (_: Throwable) {
        }
        try {
            clazz.declaredMethods.forEach(::addMethod)
        } catch (_: Throwable) {
        }
        try {
            clazz.interfaces.forEach { iface ->
                try {
                    iface.methods.forEach(::addMethod)
                } catch (_: Throwable) {
                }
                try {
                    iface.declaredMethods.forEach(::addMethod)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                HiddenApiBypass.getDeclaredMethods(clazz).forEach { member ->
                    if (member is java.lang.reflect.Method) addMethod(member)
                }
            } catch (_: Throwable) {
            }
            try {
                clazz.interfaces.forEach { iface ->
                    HiddenApiBypass.getDeclaredMethods(iface).forEach { member ->
                        if (member is java.lang.reflect.Method) addMethod(member)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return result.values.toList()
    }

    private fun createTunInterfaceCompat(
        mgr: Any,
        stubClass: Class<*>,
        wrappedBinder: IBinder,
        descriptor: String,
        linkAddress: LinkAddress,
    ): Pair<String, ParcelFileDescriptor> {
        val allMethods = collectAllMethods(mgr.javaClass)
        val tunMethods = allMethods.filter { it.name == "createTunInterface" }
        val ifaceMethods = allMethods.filter { it.name == "createInterface" }
        var lastError: Throwable? = null
        var invokedReturnedNull = false

        // 1. Android 11–13+ createTunInterface(...)
        for (m in tunMethods) {
            m.isAccessible = true
            val p = m.parameterTypes
            val args: Array<Any?> = when {
                p.size == 1 && p[0].isArray -> arrayOf(arrayOf(linkAddress))
                p.size == 1 && (List::class.java.isAssignableFrom(p[0]) || Collection::class.java.isAssignableFrom(p[0])) ->
                    arrayOf(listOf(linkAddress))
                p.size == 2 && p[0].isArray && p[1] == String::class.java ->
                    arrayOf(arrayOf(linkAddress), null)
                p.size == 2 && p[0].isArray && p[1] == Boolean::class.javaPrimitiveType ->
                    arrayOf(arrayOf(linkAddress), true)
                p.size == 2 && (List::class.java.isAssignableFrom(p[0]) || Collection::class.java.isAssignableFrom(p[0])) &&
                    p[1] == String::class.java -> arrayOf(listOf(linkAddress), null)
                p.size == 2 && (List::class.java.isAssignableFrom(p[0]) || Collection::class.java.isAssignableFrom(p[0])) &&
                    p[1] == Boolean::class.javaPrimitiveType -> arrayOf(listOf(linkAddress), true)
                else -> continue
            }
            try {
                val res = m.invoke(mgr, *args)
                if (res != null) return extractTunResult(res)
                invokedReturnedNull = true
            } catch (t: Throwable) {
                lastError = t.cause ?: t
            }
        }

        // 2. Android 12–17 Connectivity APEX createInterface(isTun, hasCarrier, bringUp, disableIpv6Delay, LinkAddress[], String)
        val boolType = Boolean::class.javaPrimitiveType
        for (m in ifaceMethods) {
            m.isAccessible = true
            val p = m.parameterTypes
            val args: Array<Any?> = when {
                p.size == 6 &&
                    p[0] == boolType && p[1] == boolType && p[2] == boolType && p[3] == boolType &&
                    p[4].isArray && p[5] == String::class.java ->
                    arrayOf(true, true, true, true, arrayOf(linkAddress), null)
                p.size == 5 &&
                    p[0] == boolType && p[1] == boolType && p[2] == boolType &&
                    p[3].isArray && p[4] == String::class.java ->
                    arrayOf(true, true, true, arrayOf(linkAddress), null)
                p.size == 4 &&
                    p[0] == boolType && p[1] == boolType &&
                    p[2].isArray && p[3] == String::class.java ->
                    arrayOf(true, true, arrayOf(linkAddress), null)
                p.size == 3 &&
                    p[0] == boolType && p[1] == boolType && p[2].isArray ->
                    arrayOf(true, true, arrayOf(linkAddress))
                p.size == 2 && p[0] == boolType && p[1].isArray ->
                    arrayOf(true, arrayOf(linkAddress))
                else -> continue
            }
            try {
                val res = m.invoke(mgr, *args)
                if (res != null) return extractTunResult(res)
                invokedReturnedNull = true
            } catch (t: Throwable) {
                lastError = t.cause ?: t
            }
        }

        // 3. Raw Parcel transact fallback (bypasses Proxy classloader/visibility quirks)
        val rawResult = tryRawCreateTunInterface(stubClass, wrappedBinder, descriptor, linkAddress)
        if (rawResult.first != null) return rawResult.first!!

        if (lastError != null) throw lastError

        val foundSigs = allMethods
            .filter { it.name.contains("Tun", ignoreCase = true) || it.name.contains("create", ignoreCase = true) }
            .joinToString("; ") { m -> "${m.name}(${m.parameterTypes.joinToString(",") { it.simpleName }})" }
            .ifBlank { "none" }
        val diag = "SDK=${Build.VERSION.SDK_INT}, cls=${mgr.javaClass.simpleName}, desc=$descriptor, " +
            "nullRet=$invokedReturnedNull, raw=${rawResult.second}, methods=[$foundSigs]"
        throw IllegalStateException(diag)
    }

    private fun tryRawCreateTunInterface(
        stubClass: Class<*>,
        wrappedBinder: IBinder,
        descriptor: String,
        linkAddress: LinkAddress,
    ): Pair<Pair<String, ParcelFileDescriptor>?, String> {
        val txField = try {
            stubClass.declaredFields.firstOrNull { it.name == "TRANSACTION_createTunInterface" }
                ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    HiddenApiBypass.getStaticFields(stubClass)
                        .filterIsInstance<java.lang.reflect.Field>()
                        .firstOrNull { it.name == "TRANSACTION_createTunInterface" }
                } else {
                    null
                }
        } catch (_: Throwable) {
            null
        } ?: return null to "noTxField"

        return try {
            txField.isAccessible = true
            val code = txField.getInt(null)
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(descriptor)
                data.writeTypedArray(arrayOf(linkAddress), 0)
                val status = wrappedBinder.transact(code, data, reply, 0)
                reply.readException()
                if (!status) return null to "txFalse(code=$code)"
                val replySize = reply.dataSize()
                val startPos = reply.dataPosition()
                val nonNullFlag = reply.readInt()
                if (nonNullFlag == 0) {
                    return null to "replyNull(code=$code,size=$replySize)"
                }
                // Try TestNetworkInterface.CREATOR first
                val tniClass = loadFrameworkClass("android.net.TestNetworkInterface")
                    ?: loadFrameworkClass("android.net.connectivity.android.net.TestNetworkInterface")
                if (tniClass != null) {
                    try {
                        reply.setDataPosition(startPos)
                        val creatorField = tniClass.getField("CREATOR")
                        val creator = creatorField.get(null) as? android.os.Parcelable.Creator<*>
                        if (creator != null) {
                            val obj = reply.readTypedObject(creator)
                            if (obj != null) return extractTunResult(obj) to "ok"
                        }
                    } catch (_: Throwable) {
                        reply.setDataPosition(startPos + 4)
                    }
                }
                val pfd = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    reply.readParcelable(ParcelFileDescriptor::class.java.classLoader, ParcelFileDescriptor::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    reply.readParcelable(ParcelFileDescriptor::class.java.classLoader) as? ParcelFileDescriptor
                }
                val iface = reply.readString() ?: "testtun0"
                if (pfd != null) (iface to pfd) to "ok"
                else null to "noPfd(code=$code,size=$replySize)"
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (t: Throwable) {
            val e = t.cause ?: t
            null to "txErr:${e.javaClass.simpleName}:${e.message}"
        }
    }

    private fun extractTunResult(testNetInterface: Any): Pair<String, ParcelFileDescriptor> {
        val methods = collectAllMethods(testNetInterface.javaClass)
        val ifaceName = try {
            val m = methods.firstOrNull { it.name == "getInterfaceName" && it.parameterTypes.isEmpty() }
            m?.isAccessible = true
            m?.invoke(testNetInterface) as? String
        } catch (_: Throwable) {
            null
        } ?: try {
            val f = testNetInterface.javaClass.getDeclaredField("mInterfaceName")
            f.isAccessible = true
            f.get(testNetInterface) as? String
        } catch (_: Throwable) {
            null
        } ?: "testtun0"

        val pfd = try {
            val m = methods.firstOrNull { it.name == "getFileDescriptor" && it.parameterTypes.isEmpty() }
            m?.isAccessible = true
            m?.invoke(testNetInterface) as? ParcelFileDescriptor
        } catch (_: Throwable) {
            null
        } ?: try {
            val f = testNetInterface.javaClass.getDeclaredField("mFileDescriptor")
            f.isAccessible = true
            f.get(testNetInterface) as? ParcelFileDescriptor
        } catch (_: Throwable) {
            null
        } ?: throw IllegalStateException("لم يُرجِع النظام مقبض ملف TUN.")

        return ifaceName to pfd
    }

    private fun invokeSetupTestNetwork(
        mgr: Any,
        ifaceName: String,
        linkProps: LinkProperties,
        binder: IBinder,
    ) {
        val allMethods = collectAllMethods(mgr.javaClass)
        val methods = allMethods.filter { it.name == "setupTestNetwork" }
        val boolType = Boolean::class.javaPrimitiveType
        val intArrayType = IntArray::class.java

        // 5-arg: (String iface, LinkProperties lp, boolean isMetered, int[] administratorUids, IBinder binder)
        for (m in methods) {
            m.isAccessible = true
            val p = m.parameterTypes
            if (p.size == 5 && p[0] == String::class.java && p[1] == LinkProperties::class.java &&
                p[2] == boolType && p[3] == intArrayType
            ) {
                try {
                    m.invoke(mgr, ifaceName, linkProps, false, intArrayOf(), binder)
                    return
                } catch (t: Throwable) {
                    val cause = t.cause ?: t
                    if (cause is IllegalArgumentException || cause is NullPointerException) {
                        try {
                            m.invoke(mgr, ifaceName, null, false, intArrayOf(), binder)
                            return
                        } catch (t2: Throwable) {
                            val cause2 = t2.cause ?: t2
                            if (cause2 is IllegalArgumentException || cause2 is NullPointerException) {
                                m.invoke(mgr, null, linkProps, false, intArrayOf(), binder)
                                return
                            }
                            throw cause2
                        }
                    }
                    throw cause
                }
            }
        }
        // 4-arg overloads
        for (m in methods) {
            m.isAccessible = true
            val p = m.parameterTypes
            when {
                p.size == 4 && p[0] == String::class.java && p[1] == LinkProperties::class.java && p[2] == boolType -> {
                    try {
                        m.invoke(mgr, ifaceName, linkProps, false, binder)
                    } catch (t: Throwable) {
                        val cause = t.cause ?: t
                        if (cause is IllegalArgumentException || cause is NullPointerException) {
                            m.invoke(mgr, ifaceName, null, false, binder)
                        } else {
                            throw cause
                        }
                    }
                    return
                }
                p.size == 4 && p[0] == LinkProperties::class.java && p[1] == boolType && p[2] == intArrayType -> {
                    m.invoke(mgr, linkProps, false, intArrayOf(), binder)
                    return
                }
                p.size == 4 && p[0] == String::class.java && p[1] == boolType && p[2] == intArrayType -> {
                    m.invoke(mgr, ifaceName, false, intArrayOf(), binder)
                    return
                }
            }
        }
        // 3-arg overloads
        for (m in methods) {
            m.isAccessible = true
            val p = m.parameterTypes
            when {
                p.size == 3 && p[0] == LinkProperties::class.java && p[1] == boolType -> {
                    m.invoke(mgr, linkProps, false, binder)
                    return
                }
                p.size == 3 && p[0] == String::class.java && p[1] == boolType -> {
                    m.invoke(mgr, ifaceName, false, binder)
                    return
                }
                p.size == 3 && p[0] == String::class.java && p[1] == LinkProperties::class.java -> {
                    m.invoke(mgr, ifaceName, linkProps, binder)
                    return
                }
            }
        }
        // 2-arg overloads
        for (m in methods) {
            m.isAccessible = true
            val p = m.parameterTypes
            when {
                p.size == 2 && p[0] == String::class.java -> {
                    m.invoke(mgr, ifaceName, binder)
                    return
                }
                p.size == 2 && p[0] == LinkProperties::class.java -> {
                    m.invoke(mgr, linkProps, binder)
                    return
                }
            }
        }
        val sigs = methods.joinToString("; ") { m ->
            "${m.name}(${m.parameterTypes.joinToString(",") { it.simpleName }})"
        }.ifBlank { "none" }
        throw IllegalStateException("setupTestNetwork غير متوافقة: [$sigs]")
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
    private fun createRoute(prefixIp: String, prefixLen: Int, gateway: InetAddress?): RouteInfo {
        val ipPrefixClass = loadFrameworkClass("android.net.IpPrefix")
            ?: Class.forName("android.net.IpPrefix")
        val prefixCtor = ipPrefixClass.getConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
        val prefix = prefixCtor.newInstance(InetAddress.getByName(prefixIp), prefixLen)
        val routeCtor = RouteInfo::class.java.getConstructor(
            ipPrefixClass,
            InetAddress::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        return routeCtor.newInstance(prefix, gateway, activeInterfaceName, 1)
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
        private const val TUN_SUBNET_IPV4 = "10.111.222.0"
        private const val TUN_PREFIX_LEN = 24
        private const val TUN_MTU = 1400
    }
}

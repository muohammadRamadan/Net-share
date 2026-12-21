package com.example.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.example.model.BridgeMode
import com.example.model.HotspotCredentials
import com.example.model.LogCategory
import com.example.model.WifiCredentialHelper

class WifiBroadcastManager(
    context: Context,
    private val vpnMonitor: VpnMonitor,
    private val stats: TrafficStatsTracker,
    private val onCredentialsChanged: (HotspotCredentials) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val wifiP2pManager = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var p2pChannel: WifiP2pManager.Channel? = null
    private var localOnlyHotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var activeMode: BridgeMode? = null

    fun start(
        mode: BridgeMode,
        customWifiEnabled: Boolean = false,
        customWifiName: String = "",
        customWifiPassword: String = "",
    ) {
        stop()
        activeMode = mode
        when (mode) {
            BridgeMode.SHIZUKU_HOTSPOT -> startExistingWifiMode()
            BridgeMode.WIFI_DIRECT -> startWifiDirect(customWifiEnabled, customWifiName, customWifiPassword)
            BridgeMode.LOCAL_HOTSPOT -> startLocalOnlyHotspot()
            BridgeMode.EXISTING_WIFI -> startExistingWifiMode()
        }
    }

    fun stop() {
        val currentMode = activeMode
        activeMode = null
        if (currentMode == BridgeMode.WIFI_DIRECT) {
            stopWifiDirect()
        }
        stopLocalOnlyHotspot()
    }

    @SuppressLint("MissingPermission")
    private fun startWifiDirect(
        customWifiEnabled: Boolean,
        customWifiName: String,
        customWifiPassword: String,
    ) {
        val manager = wifiP2pManager
        if (manager == null) {
            onError("الجهاز لا يدعم ميزة الواي فاي المباشر (Wi-Fi Direct)")
            stats.log(LogCategory.ERROR, "الجهاز لا يدعم Wi-Fi Direct")
            startExistingWifiMode()
            return
        }

        try {
            val channel = manager.initialize(appContext, Looper.getMainLooper(), null)
            p2pChannel = channel
            if (channel == null) {
                onError("تعذّر تهيئة قناة Wi-Fi Direct")
                return
            }

            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    createP2pGroup(manager, channel, customWifiEnabled, customWifiName, customWifiPassword)
                }

                override fun onFailure(reason: Int) {
                    // Proceeding directly is normal if no group existed
                    createP2pGroup(manager, channel, customWifiEnabled, customWifiName, customWifiPassword)
                }
            })
        } catch (se: SecurityException) {
            val msg = "يرجى منح إذن الأجهزة القريبة (Wi-Fi) لتشغيل البث المباشر"
            onError(msg)
            stats.log(LogCategory.ERROR, msg)
        } catch (e: Exception) {
            val msg = "خطأ في Wi-Fi Direct: ${e.message}"
            onError(msg)
            stats.log(LogCategory.ERROR, msg)
        }
    }

    @SuppressLint("MissingPermission")
    private fun createP2pGroup(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        customWifiEnabled: Boolean,
        customWifiName: String,
        customWifiPassword: String,
    ) {
        val listener = object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                stats.log(LogCategory.SYSTEM, "تم إنشاء شبكة Wi-Fi Direct بنجاح")
                pollP2pGroupInfo(manager, channel, attemptsLeft = 6)
            }

            override fun onFailure(reason: Int) {
                val reasonText = when (reason) {
                    WifiP2pManager.P2P_UNSUPPORTED -> "غير مدعوم على هذا الجهاز"
                    WifiP2pManager.BUSY -> "الشبكة مشغولة، حاول مجدداً أو استخدم نقطة اتصال الهاتف"
                    else -> "رمز الخطأ $reason — تأكد من تفعيل الواي فاي"
                }
                stats.log(LogCategory.ERROR, "فشل إنشاء Wi-Fi Direct ($reasonText)")
                val fallbackIp = vpnMonitor.findLocalShareInterface(preferP2p = true)?.second
                onCredentialsChanged(
                    HotspotCredentials(
                        ssid = null,
                        password = null,
                        hostIp = fallbackIp ?: "192.168.49.1",
                        note = "تعذّر إنشاء Wi-Fi Direct ($reasonText). يمكنك استخدام نقطة الاتصال العادية أو الشبكة الحالية."
                    )
                )
                onError("تعذّر إنشاء Wi-Fi Direct: $reasonText")
            }
        }

        try {
            val useCustom = customWifiEnabled &&
                customWifiName.isNotBlank() &&
                WifiCredentialHelper.isValidPassphrase(customWifiPassword)

            if (useCustom && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val normalizedSsid = WifiCredentialHelper.normalizeDirectSsid(customWifiName)
                try {
                    val p2pConfig = WifiP2pConfig.Builder()
                        .setNetworkName(normalizedSsid)
                        .setPassphrase(customWifiPassword)
                        .enablePersistentMode(false)
                        .build()
                    stats.log(LogCategory.SYSTEM, "جارٍ إنشاء Wi-Fi Direct باسم مخصص: $normalizedSsid")
                    manager.createGroup(channel, p2pConfig, listener)
                    return
                } catch (iae: IllegalArgumentException) {
                    val err = "تنسيق الاسم أو كلمة المرور غير مقبول من النظام، سيتم استخدام بيانات تلقائية."
                    stats.log(LogCategory.ERROR, "$err (${iae.message})")
                    onError(err)
                }
            } else if (useCustom && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                stats.log(LogCategory.SYSTEM, "تخصيص اسم Wi-Fi Direct يتطلب Android 10 فأحدث — سيتم استخدام اسم تلقائي")
            }

            manager.createGroup(channel, listener)
        } catch (se: SecurityException) {
            onError("يرجى منح إذن الأجهزة القريبة (Wi-Fi)")
        }
    }

    @SuppressLint("MissingPermission")
    private fun pollP2pGroupInfo(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        attemptsLeft: Int,
    ) {
        if (activeMode != BridgeMode.WIFI_DIRECT) return
        try {
            manager.requestGroupInfo(channel) { group: WifiP2pGroup? ->
                if (group != null && !group.networkName.isNullOrBlank()) {
                    val detectedIp = vpnMonitor.findLocalShareInterface(preferP2p = true)?.second
                        ?: "192.168.49.1"
                    onCredentialsChanged(
                        HotspotCredentials(
                            ssid = group.networkName,
                            password = group.passphrase,
                            hostIp = detectedIp,
                            note = "اربط الهاتف الثاني بهذه الشبكة ثم أدخل عنوان البروكسي والمنفذ.",
                        )
                    )
                    stats.log(LogCategory.SYSTEM, "بيانات Wi-Fi Direct جاهزة: ${group.networkName}")
                } else if (attemptsLeft > 0) {
                    mainHandler.postDelayed({
                        pollP2pGroupInfo(manager, channel, attemptsLeft - 1)
                    }, 700L)
                } else {
                    val ip = vpnMonitor.findLocalShareInterface(preferP2p = true)?.second ?: "192.168.49.1"
                    onCredentialsChanged(
                        HotspotCredentials(
                            hostIp = ip,
                            note = "خادم البروكسي يعمل، جارٍ انتظار بيانات شبكة Wi-Fi Direct من النظام."
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopWifiDirect() {
        val manager = wifiP2pManager ?: return
        val channel = p2pChannel ?: return
        try {
            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    stats.log(LogCategory.SYSTEM, "تم إغلاق شبكة Wi-Fi Direct")
                }

                override fun onFailure(reason: Int) {}
            })
        } catch (_: Exception) {
        }
        p2pChannel = null
    }

    @SuppressLint("MissingPermission")
    private fun startLocalOnlyHotspot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            onError("نقطة الاتصال المحلية تتطلب Android 8 أو أحدث — استخدم واي فاي مباشر")
            startExistingWifiMode()
            return
        }

        try {
            wifiManager.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                        super.onStarted(reservation)
                        localOnlyHotspotReservation = reservation
                        val (ssid, pass) = extractHotspotCreds(reservation)
                        mainHandler.postDelayed({
                            val ip = vpnMonitor.findLocalShareInterface(preferAp = true)?.second
                                ?: "192.168.43.1"
                            onCredentialsChanged(
                                HotspotCredentials(
                                    ssid = ssid,
                                    password = pass,
                                    hostIp = ip,
                                    note = "تم تشغيل نقطة الاتصال المحلية بنجاح. اربط الهاتف الثاني بها وأدخل البروكسي.",
                                )
                            )
                            stats.log(LogCategory.SYSTEM, "نقطة الاتصال المحلية جاهزة: ${ssid ?: "Hotspot"}")
                        }, 600L)
                    }

                    override fun onStopped() {
                        super.onStopped()
                        localOnlyHotspotReservation = null
                        stats.log(LogCategory.SYSTEM, "توقفت نقطة الاتصال المحلية")
                    }

                    override fun onFailed(reason: Int) {
                        super.onFailed(reason)
                        val reasonText = when (reason) {
                            WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> "لا توجد قناة واي فاي متاحة"
                            WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> "تعارض مع وضع نقطة الاتصال الحالي — أطفئ نقطة الاتصال العادية أولاً"
                            WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> "البث غير مسموح من إعدادات النظام"
                            else -> "رمز الخطأ $reason"
                        }
                        stats.log(LogCategory.ERROR, "فشل تشغيل النقطة المحلية: $reasonText")
                        onError("فشل تشغيل النقطة المحلية: $reasonText")
                        startExistingWifiMode()
                    }
                },
                mainHandler,
            )
        } catch (se: SecurityException) {
            onError("يرجى منح إذن الأجهزة القريبة (Wi-Fi) لتشغيل النقطة المحلية")
        } catch (e: Exception) {
            onError("تعذّر تشغيل النقطة المحلية: ${e.message}")
        }
    }

    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    private fun extractHotspotCreds(reservation: WifiManager.LocalOnlyHotspotReservation): Pair<String?, String?> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val softAp = reservation.softApConfiguration
            val rawSsid = softAp.wifiSsid?.toString()?.trim('"') ?: softAp.ssid?.trim('"')
            rawSsid to softAp.passphrase
        } else {
            val config = reservation.wifiConfiguration
            config?.SSID?.trim('"') to config?.preSharedKey?.trim('"')
        }
    }

    private fun stopLocalOnlyHotspot() {
        try {
            localOnlyHotspotReservation?.close()
        } catch (_: Exception) {
        }
        localOnlyHotspotReservation = null
    }

    private fun startExistingWifiMode() {
        val iface = vpnMonitor.findLocalShareInterface(preferAp = true)
        val ip = iface?.second ?: "0.0.0.0"
        val note = if (iface != null) {
            "استخدم عنوان IP أدناه مع الهاتف الثاني المتصل بنفس الواي فاي أو بنقطة اتصال هذا الهاتف."
        } else {
            "لم يُعثر على عنوان IP محلي. شغّل نقطة اتصال الهاتف أو اتصل بشبكة واي فاي."
        }
        onCredentialsChanged(
            HotspotCredentials(
                ssid = null,
                password = null,
                hostIp = ip,
                note = note,
            )
        )
        stats.log(LogCategory.SYSTEM, "وضع الشبكة الحالية نشط (IP: $ip)")
    }
}

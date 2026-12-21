package com.example.network

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.example.model.ShizukuStatus
import rikka.shizuku.Shizuku

object ShizukuHelper {

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val PERMISSION_REQUEST_CODE = 9042

    fun queryStatus(context: Context): ShizukuStatus {
        val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val installed = isShizukuInstalled(context)
        val running = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        val hasPermission = if (running) {
            try {
                if (Shizuku.isPreV11()) {
                    false
                } else {
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                }
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }
        return ShizukuStatus(
            isSupportedAndroid = supported,
            isInstalled = installed,
            isRunning = running,
            hasPermission = hasPermission,
        )
    }

    fun isShizukuInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun requestPermission(): Boolean {
        return try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) return false
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return true
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun openShizukuApp(context: Context) {
        try {
            val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                return
            }
        } catch (_: Exception) {
        }
        try {
            val storeIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://github.com/RikkaApps/Shizuku/releases/latest"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(storeIntent)
        } catch (_: Exception) {
        }
    }
}

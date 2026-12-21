package com.example.network

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ByteFormat {

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        val safe = bytesPerSec.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B/s"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB/s", safe / 1024.0)
            else -> String.format(Locale.US, "%.2f MB/s", safe / (1024.0 * 1024.0))
        }
    }

    fun formatTime(epochMs: Long): String {
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.US)
        return formatter.format(Date(epochMs))
    }

    fun formatUptime(startedAtMs: Long?, nowMs: Long = System.currentTimeMillis()): String {
        if (startedAtMs == null || startedAtMs <= 0L) return "00:00:00"
        val elapsedSec = ((nowMs - startedAtMs) / 1000L).coerceAtLeast(0L)
        val hours = elapsedSec / 3600L
        val minutes = (elapsedSec % 3600L) / 60L
        val seconds = elapsedSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }
}

package com.example.network

import com.example.model.ConnectedClient
import com.example.model.LogCategory
import com.example.model.ProxyLogEntry
import com.example.model.TelemetrySnapshot
import com.example.model.TrafficSample
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TrafficStatsTracker {

    private class MutableClientStats(
        val ip: String,
        val uploaded: AtomicLong = AtomicLong(0L),
        val downloaded: AtomicLong = AtomicLong(0L),
        val activeConnections: AtomicInteger = AtomicInteger(0),
        val requestCount: AtomicLong = AtomicLong(0L),
        @Volatile var lastSeenMs: Long = System.currentTimeMillis(),
        @Volatile var lastHost: String? = null,
    )

    private val totalUploadBytes = AtomicLong(0L)
    private val totalDownloadBytes = AtomicLong(0L)
    private val totalRequests = AtomicLong(0L)
    private val activeConnections = AtomicInteger(0)
    private val logIdGen = AtomicLong(1L)

    private val clients = ConcurrentHashMap<String, MutableClientStats>()
    private val logsLock = Any()
    private val logs = ArrayDeque<ProxyLogEntry>(MAX_LOGS)

    private val historyLock = Any()
    private val speedHistory = ArrayDeque<TrafficSample>(HISTORY_SIZE).apply {
        repeat(HISTORY_SIZE) { addLast(TrafficSample(0L, 0L)) }
    }

    @Volatile
    private var prevDownloadBytes = 0L

    @Volatile
    private var prevUploadBytes = 0L

    @Volatile
    private var lastSampleTimeMs = System.currentTimeMillis()

    @Volatile
    private var startedAtMs: Long? = null

    fun markStarted() {
        resetCounters()
        startedAtMs = System.currentTimeMillis()
    }

    fun markStopped() {
        startedAtMs = null
        activeConnections.set(0)
        clients.values.forEach { it.activeConnections.set(0) }
    }

    fun resetCounters() {
        totalUploadBytes.set(0L)
        totalDownloadBytes.set(0L)
        totalRequests.set(0L)
        activeConnections.set(0)
        clients.clear()
        prevDownloadBytes = 0L
        prevUploadBytes = 0L
        lastSampleTimeMs = System.currentTimeMillis()
        synchronized(historyLock) {
            speedHistory.clear()
            repeat(HISTORY_SIZE) { speedHistory.addLast(TrafficSample(0L, 0L)) }
        }
    }

    fun clearLogs() {
        synchronized(logsLock) {
            logs.clear()
        }
    }

    fun onConnectionOpened(clientIp: String, targetHost: String?) {
        activeConnections.incrementAndGet()
        totalRequests.incrementAndGet()
        val stats = clients.computeIfAbsent(clientIp) { MutableClientStats(clientIp) }
        stats.activeConnections.incrementAndGet()
        stats.requestCount.incrementAndGet()
        stats.lastSeenMs = System.currentTimeMillis()
        if (!targetHost.isNullOrBlank()) {
            stats.lastHost = targetHost
        }
    }

    fun onConnectionClosed(clientIp: String) {
        val current = activeConnections.decrementAndGet()
        if (current < 0) activeConnections.set(0)
        clients[clientIp]?.let { stats ->
            val c = stats.activeConnections.decrementAndGet()
            if (c < 0) stats.activeConnections.set(0)
            stats.lastSeenMs = System.currentTimeMillis()
        }
    }

    fun addUpload(clientIp: String, bytes: Long) {
        if (bytes <= 0L) return
        totalUploadBytes.addAndGet(bytes)
        clients[clientIp]?.let {
            it.uploaded.addAndGet(bytes)
            it.lastSeenMs = System.currentTimeMillis()
        }
    }

    fun addDownload(clientIp: String, bytes: Long) {
        if (bytes <= 0L) return
        totalDownloadBytes.addAndGet(bytes)
        clients[clientIp]?.let {
            it.downloaded.addAndGet(bytes)
            it.lastSeenMs = System.currentTimeMillis()
        }
    }

    fun log(category: LogCategory, message: String, clientIp: String? = null) {
        val entry = ProxyLogEntry(
            id = logIdGen.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            category = category,
            clientIp = clientIp,
            message = message,
        )
        synchronized(logsLock) {
            logs.addFirst(entry)
            while (logs.size > MAX_LOGS) {
                logs.removeLast()
            }
        }
    }

    fun sampleAndSnapshot(): TelemetrySnapshot {
        val now = System.currentTimeMillis()
        val dlTotal = totalDownloadBytes.get()
        val ulTotal = totalUploadBytes.get()
        val dtMs = (now - lastSampleTimeMs).coerceAtLeast(1L)

        val dlSpeed = if (dtMs >= 250L) {
            (((dlTotal - prevDownloadBytes).coerceAtLeast(0L) * 1000L) / dtMs).also {
                prevDownloadBytes = dlTotal
            }
        } else {
            synchronized(historyLock) { speedHistory.lastOrNull()?.downloadBps ?: 0L }
        }

        val ulSpeed = if (dtMs >= 250L) {
            (((ulTotal - prevUploadBytes).coerceAtLeast(0L) * 1000L) / dtMs).also {
                prevUploadBytes = ulTotal
            }
        } else {
            synchronized(historyLock) { speedHistory.lastOrNull()?.uploadBps ?: 0L }
        }

        if (dtMs >= 250L) {
            lastSampleTimeMs = now
            synchronized(historyLock) {
                speedHistory.addLast(TrafficSample(downloadBps = dlSpeed, uploadBps = ulSpeed))
                while (speedHistory.size > HISTORY_SIZE) {
                    speedHistory.removeFirst()
                }
            }
        }

        val historyCopy = synchronized(historyLock) { speedHistory.toList() }
        val logsCopy = synchronized(logsLock) { logs.toList() }
        val clientsCopy = clients.values
            .map { stats ->
                ConnectedClient(
                    ipAddress = stats.ip,
                    bytesUploaded = stats.uploaded.get(),
                    bytesDownloaded = stats.downloaded.get(),
                    activeConnections = stats.activeConnections.get(),
                    requestCount = stats.requestCount.get(),
                    lastSeenMs = stats.lastSeenMs,
                    lastHost = stats.lastHost,
                )
            }
            .sortedWith(
                compareByDescending<ConnectedClient> { it.activeConnections > 0 }
                    .thenByDescending { it.lastSeenMs }
            )

        return TelemetrySnapshot(
            totalDownloadBytes = dlTotal,
            totalUploadBytes = ulTotal,
            downloadSpeedBps = dlSpeed,
            uploadSpeedBps = ulSpeed,
            activeConnections = activeConnections.get(),
            totalRequests = totalRequests.get(),
            clients = clientsCopy,
            logs = logsCopy,
            speedHistory = historyCopy,
            startedAtMs = startedAtMs,
        )
    }

    companion object {
        private const val MAX_LOGS = 150
        private const val HISTORY_SIZE = 30
    }
}

package com.example.network

import android.net.Network
import android.util.Base64
import com.example.model.LogCategory
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class HttpProxyServer(
    private val port: Int,
    private val stats: TrafficStatsTracker,
    private val isVpnActive: () -> Boolean,
    private val getVpnNetwork: () -> Network?,
    private val getShareIp: () -> String?,
    private val killSwitchEnabled: Boolean,
    private val authEnabled: Boolean,
    private val authUsername: String,
    private val authPassword: String,
    private val onKillSwitchTriggered: (Boolean) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var executor: ExecutorService? = null

    val isRunning: Boolean
        get() = running.get()

    fun start(): Result<Unit> {
        if (running.get()) return Result.success(Unit)
        return try {
            val server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", port), 64)
            }
            serverSocket = server
            running.set(true)
            val pool = Executors.newCachedThreadPool()
            executor = pool

            acceptThread = Thread({
                stats.log(LogCategory.SYSTEM, "بدء خادم HTTP/HTTPS على المنفذ $port")
                while (running.get()) {
                    try {
                        val client = server.accept()
                        client.tcpNoDelay = true
                        client.soTimeout = CLIENT_SO_TIMEOUT_MS
                        pool.execute { handleClient(client) }
                    } catch (e: Exception) {
                        if (running.get()) {
                            stats.log(LogCategory.ERROR, "خطأ في استقبال اتصال HTTP: ${e.message}")
                        }
                    }
                }
            }, "vpn-bridge-http-$port").apply {
                isDaemon = true
                start()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            running.set(false)
            stats.log(LogCategory.ERROR, "تعذّر تشغيل خادم HTTP على المنفذ $port: ${e.message}")
            Result.failure(e)
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        executor?.shutdownNow()
        executor = null
        acceptThread?.interrupt()
        acceptThread = null
        stats.log(LogCategory.SYSTEM, "توقف خادم HTTP/HTTPS (منفذ $port)")
    }

    private fun handleClient(clientSocket: Socket) {
        val clientIp = clientSocket.inetAddress?.hostAddress ?: "unknown"
        var upstream: Socket? = null
        var countedConnection = false

        try {
            val clientIn = BufferedInputStream(clientSocket.getInputStream(), BUFFER_SIZE)
            val clientOut = clientSocket.getOutputStream()

            val requestHeaderBytes = readHeaderBlock(clientIn) ?: return
            val headerText = String(requestHeaderBytes, StandardCharsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty() || lines[0].isBlank()) return

            val requestLineParts = lines[0].split(" ")
            if (requestLineParts.size < 3) {
                sendSimpleResponse(clientOut, "400 Bad Request", "Malformed request line")
                return
            }

            val method = requestLineParts[0].uppercase(Locale.US)
            val rawTarget = requestLineParts[1]
            val httpVersion = requestLineParts[2]

            val headers = LinkedHashMap<String, String>()
            for (i in 1 until lines.size) {
                val line = lines[i]
                if (line.isBlank()) continue
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    val key = line.substring(0, colonIdx).trim()
                    val value = line.substring(colonIdx + 1).trim()
                    headers[key.lowercase(Locale.US)] = "$key: $value"
                }
            }

            // Local helper endpoints (no auth or VPN needed)
            if (method == "GET" && (rawTarget == "/proxy.pac" || rawTarget.endsWith("/proxy.pac"))) {
                servePacFile(clientOut)
                return
            }
            if (method == "GET" && (rawTarget == "/status" || rawTarget.endsWith("/status"))) {
                serveStatusJson(clientOut)
                return
            }

            // Optional Basic Auth check
            if (authEnabled && authUsername.isNotEmpty()) {
                val authHeaderValue = headers["proxy-authorization"]?.substringAfter(':')?.trim()
                if (!isAuthorized(authHeaderValue)) {
                    val body = "Proxy authentication required".toByteArray(StandardCharsets.UTF_8)
                    val response = buildString {
                        append("HTTP/1.1 407 Proxy Authentication Required\r\n")
                        append("Proxy-Authenticate: Basic realm=\"VPNBridge\"\r\n")
                        append("Content-Type: text/plain; charset=utf-8\r\n")
                        append("Content-Length: ${body.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    clientOut.write(response.toByteArray(StandardCharsets.ISO_8859_1))
                    clientOut.write(body)
                    clientOut.flush()
                    stats.log(LogCategory.ERROR, "رفض اتصال (بيانات دخول غير صحيحة)", clientIp)
                    return
                }
            }

            // Kill Switch check
            if (killSwitchEnabled && !isVpnActive()) {
                onKillSwitchTriggered(true)
                sendSimpleResponse(
                    clientOut,
                    "503 Service Unavailable",
                    "VPN Kill Switch active: VPN connection lost."
                )
                stats.log(LogCategory.ERROR, "تم حجب الطلب بواسطة مفتاح الإيقاف (VPN غير متصل)", clientIp)
                return
            } else {
                onKillSwitchTriggered(false)
            }

            if (method == "CONNECT") {
                val (host, targetPort) = parseHostPort(rawTarget, defaultPort = 443)
                    ?: run {
                        sendSimpleResponse(clientOut, "400 Bad Request", "Invalid CONNECT host")
                        return
                    }

                stats.onConnectionOpened(clientIp, "$host:$targetPort")
                countedConnection = true
                stats.log(LogCategory.HTTPS, "CONNECT $host:$targetPort", clientIp)

                upstream = openUpstreamSocket(host, targetPort)
                upstream.tcpNoDelay = true
                upstream.soTimeout = RELAY_SO_TIMEOUT_MS
                clientSocket.soTimeout = RELAY_SO_TIMEOUT_MS

                clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                clientOut.flush()

                relayBidirectional(
                    clientIp = clientIp,
                    clientIn = clientIn,
                    clientOut = clientOut,
                    upstreamIn = upstream.getInputStream(),
                    upstreamOut = upstream.getOutputStream(),
                )
            } else {
                val parsed = parseHttpTarget(rawTarget, headers["host"]?.substringAfter(':')?.trim())
                    ?: run {
                        sendSimpleResponse(clientOut, "400 Bad Request", "Invalid target URL")
                        return
                    }

                val (host, targetPort, pathWithQuery) = parsed
                stats.onConnectionOpened(clientIp, "$host:$targetPort")
                countedConnection = true
                stats.log(LogCategory.HTTP, "$method $host:$targetPort$pathWithQuery", clientIp)

                upstream = openUpstreamSocket(host, targetPort)
                upstream.tcpNoDelay = true
                upstream.soTimeout = RELAY_SO_TIMEOUT_MS
                clientSocket.soTimeout = RELAY_SO_TIMEOUT_MS

                val upstreamOut = upstream.getOutputStream()
                val reqBuilder = StringBuilder()
                reqBuilder.append("$method $pathWithQuery $httpVersion\r\n")
                var hasHostHeader = false
                for ((lowerKey, rawLine) in headers) {
                    if (lowerKey == "proxy-connection" || lowerKey == "proxy-authorization") continue
                    if (lowerKey == "connection") continue
                    if (lowerKey == "host") hasHostHeader = true
                    reqBuilder.append(rawLine).append("\r\n")
                }
                if (!hasHostHeader) {
                    val hostValue = if (targetPort == 80) host else "$host:$targetPort"
                    reqBuilder.append("Host: $hostValue\r\n")
                }
                reqBuilder.append("Connection: close\r\n\r\n")

                val headerOutBytes = reqBuilder.toString().toByteArray(StandardCharsets.ISO_8859_1)
                upstreamOut.write(headerOutBytes)
                upstreamOut.flush()
                stats.addUpload(clientIp, headerOutBytes.size.toLong())

                relayBidirectional(
                    clientIp = clientIp,
                    clientIn = clientIn,
                    clientOut = clientOut,
                    upstreamIn = upstream.getInputStream(),
                    upstreamOut = upstreamOut,
                )
            }
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            if (running.get() && !msg.contains("Socket closed", ignoreCase = true) && !msg.contains("Broken pipe", ignoreCase = true)) {
                stats.log(LogCategory.ERROR, "خطأ اتصال HTTP: $msg", clientIp)
            }
            try {
                if (!clientSocket.isClosed && upstream == null) {
                    sendSimpleResponse(clientSocket.getOutputStream(), "502 Bad Gateway", "Upstream error")
                }
            } catch (_: Exception) {
            }
        } finally {
            if (countedConnection) stats.onConnectionClosed(clientIp)
            try {
                upstream?.close()
            } catch (_: Exception) {
            }
            try {
                clientSocket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun openUpstreamSocket(host: String, port: Int): Socket {
        val vpnNetwork = getVpnNetwork()
        val address = if (vpnNetwork != null) {
            try {
                vpnNetwork.getByName(host)
            } catch (_: Exception) {
                InetAddress.getByName(host)
            }
        } else {
            InetAddress.getByName(host)
        }

        val socket = if (vpnNetwork != null) {
            try {
                vpnNetwork.socketFactory.createSocket()
            } catch (_: Exception) {
                Socket()
            }
        } else {
            Socket()
        }

        try {
            socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
            return socket
        } catch (e: Exception) {
            try {
                socket.close()
            } catch (_: Exception) {
            }
            // Retry with default routing only when kill switch is off (Android routes through VPN automatically)
            if (vpnNetwork != null && !killSwitchEnabled) {
                return Socket().apply {
                    connect(InetSocketAddress(InetAddress.getByName(host), port), CONNECT_TIMEOUT_MS)
                }
            }
            throw e
        }
    }

    private fun relayBidirectional(
        clientIp: String,
        clientIn: InputStream,
        clientOut: OutputStream,
        upstreamIn: InputStream,
        upstreamOut: OutputStream,
    ) {
        val pool = executor ?: return
        val uploadFuture = pool.submit {
            pipeStream(clientIn, upstreamOut) { count -> stats.addUpload(clientIp, count) }
        }
        try {
            pipeStream(upstreamIn, clientOut) { count -> stats.addDownload(clientIp, count) }
        } finally {
            try {
                uploadFuture.get()
            } catch (_: Exception) {
            }
        }
    }

    private fun pipeStream(input: InputStream, output: OutputStream, onBytes: (Long) -> Unit) {
        val buffer = ByteArray(BUFFER_SIZE)
        try {
            while (running.get()) {
                val read = input.read(buffer)
                if (read == -1) break
                output.write(buffer, 0, read)
                output.flush()
                onBytes(read.toLong())
            }
        } catch (_: Exception) {
        }
    }

    private fun servePacFile(output: OutputStream) {
        val host = getShareIp()?.takeIf { it.isNotBlank() } ?: "192.168.49.1"
        val fallback = if (killSwitchEnabled) "" else "; DIRECT"
        val pac = """
            function FindProxyForURL(url, host) {
                if (isPlainHostName(host) || shExpMatch(host, "127.*") || shExpMatch(host, "192.168.49.*")) {
                    return "DIRECT";
                }
                return "PROXY $host:$port$fallback";
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/x-ns-proxy-autoconfig\r\n")
            append("Content-Length: ${pac.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.ISO_8859_1))
        output.write(pac)
        output.flush()
    }

    private fun serveStatusJson(output: OutputStream) {
        val body = """{"status":"ok","vpn":${isVpnActive()},"port":$port}"""
            .toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/json\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    private fun isAuthorized(authHeaderValue: String?): Boolean {
        if (authHeaderValue.isNullOrBlank()) return false
        if (!authHeaderValue.startsWith("Basic ", ignoreCase = true)) return false
        return try {
            val encoded = authHeaderValue.substring(6).trim()
            val decoded = String(Base64.decode(encoded, Base64.DEFAULT), StandardCharsets.UTF_8)
            decoded == "$authUsername:$authPassword"
        } catch (_: Exception) {
            false
        }
    }

    private fun sendSimpleResponse(output: OutputStream, status: String, bodyText: String) {
        val body = bodyText.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    private fun readHeaderBlock(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(1024)
        var state = 0
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toByteArray()
            out.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) return out.toByteArray() else if (b == '\r'.code) 1 else 0
                else -> 0
            }
        }
        return out.toByteArray()
    }

    private fun parseHostPort(target: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = target.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("[")) {
            val endBracket = trimmed.indexOf(']')
            if (endBracket <= 1) return null
            val host = trimmed.substring(1, endBracket)
            val portPart = if (endBracket + 1 < trimmed.length && trimmed[endBracket + 1] == ':') {
                trimmed.substring(endBracket + 2).toIntOrNull() ?: defaultPort
            } else {
                defaultPort
            }
            host to portPart
        } else {
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx > 0) {
                val host = trimmed.substring(0, colonIdx)
                val p = trimmed.substring(colonIdx + 1).toIntOrNull() ?: return null
                host to p
            } else {
                trimmed to defaultPort
            }
        }
    }

    private fun parseHttpTarget(rawTarget: String, hostHeader: String?): Triple<String, Int, String>? {
        return try {
            if (rawTarget.startsWith("http://", ignoreCase = true)) {
                val uri = URI(rawTarget)
                val host = uri.host ?: return null
                val port = if (uri.port > 0) uri.port else 80
                val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") +
                    (if (!uri.rawQuery.isNullOrEmpty()) "?${uri.rawQuery}" else "")
                Triple(host, port, path)
            } else if (!hostHeader.isNullOrBlank()) {
                val (host, port) = parseHostPort(hostHeader, 80) ?: return null
                val path = if (rawTarget.startsWith("/")) rawTarget else "/$rawTarget"
                Triple(host, port, path)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val BUFFER_SIZE = 16 * 1024
        private const val MAX_HEADER_BYTES = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 12_000
        private const val CLIENT_SO_TIMEOUT_MS = 30_000
        private const val RELAY_SO_TIMEOUT_MS = 90_000
    }
}

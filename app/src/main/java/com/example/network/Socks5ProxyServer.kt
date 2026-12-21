package com.example.network

import android.net.Network
import com.example.model.LogCategory
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class Socks5ProxyServer(
    private val port: Int,
    private val stats: TrafficStatsTracker,
    private val isVpnActive: () -> Boolean,
    private val getVpnNetwork: () -> Network?,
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
                stats.log(LogCategory.SYSTEM, "بدء خادم SOCKS5 على المنفذ $port")
                while (running.get()) {
                    try {
                        val client = server.accept()
                        client.tcpNoDelay = true
                        client.soTimeout = CLIENT_SO_TIMEOUT_MS
                        pool.execute { handleClient(client) }
                    } catch (e: Exception) {
                        if (running.get()) {
                            stats.log(LogCategory.ERROR, "خطأ في استقبال اتصال SOCKS5: ${e.message}")
                        }
                    }
                }
            }, "vpn-bridge-socks5-$port").apply {
                isDaemon = true
                start()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            running.set(false)
            stats.log(LogCategory.ERROR, "تعذّر تشغيل خادم SOCKS5 على المنفذ $port: ${e.message}")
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
        stats.log(LogCategory.SYSTEM, "توقف خادم SOCKS5 (منفذ $port)")
    }

    private fun handleClient(clientSocket: Socket) {
        val clientIp = clientSocket.inetAddress?.hostAddress ?: "unknown"
        var upstream: Socket? = null
        var countedConnection = false

        try {
            val input = DataInputStream(clientSocket.getInputStream())
            val output = clientSocket.getOutputStream()

            // RFC 1928 Greeting
            val version = input.readUnsignedByte()
            if (version != 0x05) return
            val nMethods = input.readUnsignedByte()
            val methods = ByteArray(nMethods)
            input.readFully(methods)

            val requireAuth = authEnabled && authUsername.isNotEmpty()
            if (requireAuth) {
                if (!methods.contains(0x02.toByte())) {
                    output.write(byteArrayOf(0x05, 0xFF.toByte()))
                    output.flush()
                    return
                }
                output.write(byteArrayOf(0x05, 0x02))
                output.flush()

                // RFC 1929 Username/Password Authentication
                val authVer = input.readUnsignedByte()
                val uLen = input.readUnsignedByte()
                val uBytes = ByteArray(uLen)
                input.readFully(uBytes)
                val pLen = input.readUnsignedByte()
                val pBytes = ByteArray(pLen)
                input.readFully(pBytes)

                val user = String(uBytes, StandardCharsets.UTF_8)
                val pass = String(pBytes, StandardCharsets.UTF_8)
                if (authVer != 0x01 || user != authUsername || pass != authPassword) {
                    output.write(byteArrayOf(0x01, 0x01))
                    output.flush()
                    stats.log(LogCategory.ERROR, "رفض اتصال SOCKS5 (بيانات دخول غير صحيحة)", clientIp)
                    return
                }
                output.write(byteArrayOf(0x01, 0x00))
                output.flush()
            } else {
                if (!methods.contains(0x00.toByte())) {
                    output.write(byteArrayOf(0x05, 0xFF.toByte()))
                    output.flush()
                    return
                }
                output.write(byteArrayOf(0x05, 0x00))
                output.flush()
            }

            // Request header: VER, CMD, RSV, ATYP
            val reqVer = input.readUnsignedByte()
            val cmd = input.readUnsignedByte()
            input.readUnsignedByte() // RSV
            val atyp = input.readUnsignedByte()

            if (reqVer != 0x05 || (cmd != 0x01 && cmd != 0x03)) {
                sendReply(output, 0x07) // Command not supported
                return
            }

            val targetHost: String = when (atyp) {
                0x01 -> {
                    val addr = ByteArray(4)
                    input.readFully(addr)
                    InetAddress.getByAddress(addr).hostAddress ?: return
                }
                0x03 -> {
                    val len = input.readUnsignedByte()
                    val domain = ByteArray(len)
                    input.readFully(domain)
                    String(domain, StandardCharsets.UTF_8)
                }
                0x04 -> {
                    val addr = ByteArray(16)
                    input.readFully(addr)
                    InetAddress.getByAddress(addr).hostAddress ?: return
                }
                else -> {
                    sendReply(output, 0x08) // Address type not supported
                    return
                }
            }

            val targetPort = input.readUnsignedShort()

            if (killSwitchEnabled && !isVpnActive()) {
                onKillSwitchTriggered(true)
                sendReply(output, 0x02) // Connection not allowed by ruleset
                stats.log(LogCategory.ERROR, "تم حجب SOCKS5 بواسطة مفتاح الإيقاف (VPN غير متصل)", clientIp)
                return
            } else {
                onKillSwitchTriggered(false)
            }

            if (cmd == 0x03) {
                handleUdpAssociate(clientSocket, input, output, clientIp)
                return
            }

            stats.onConnectionOpened(clientIp, "$targetHost:$targetPort")
            countedConnection = true
            stats.log(LogCategory.SOCKS5, "SOCKS5 $targetHost:$targetPort", clientIp)

            upstream = openUpstreamSocket(targetHost, targetPort)
            upstream.tcpNoDelay = true
            upstream.soTimeout = RELAY_SO_TIMEOUT_MS
            clientSocket.soTimeout = RELAY_SO_TIMEOUT_MS

            sendReply(output, 0x00)

            val pool = executor ?: return
            val upFuture = pool.submit {
                pipeStream(input, upstream.getOutputStream()) { count -> stats.addUpload(clientIp, count) }
            }
            try {
                pipeStream(upstream.getInputStream(), output) { count -> stats.addDownload(clientIp, count) }
            } finally {
                try {
                    upFuture.get()
                } catch (_: Exception) {
                }
            }
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            if (running.get() && !msg.contains("Socket closed", ignoreCase = true) && !msg.contains("Broken pipe", ignoreCase = true)) {
                stats.log(LogCategory.ERROR, "خطأ اتصال SOCKS5: $msg", clientIp)
            }
            try {
                if (!clientSocket.isClosed && upstream == null) {
                    sendReply(clientSocket.getOutputStream(), 0x04)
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
            if (vpnNetwork != null && !killSwitchEnabled) {
                stats.log(LogCategory.ERROR, "تنبيه SOCKS5: تعذّر الربط عبر VPN لـ $host:$port (${e.message}) — استخدام المسار الافتراضي")
                return Socket().apply {
                    connect(InetSocketAddress(InetAddress.getByName(host), port), CONNECT_TIMEOUT_MS)
                }
            }
            throw e
        }
    }

    private fun handleUdpAssociate(
        controlSocket: Socket,
        controlIn: DataInputStream,
        controlOut: OutputStream,
        clientIp: String,
    ) {
        val bindAddr = controlSocket.localAddress ?: InetAddress.getByName("127.0.0.1")
        val clientRelay = DatagramSocket(0, bindAddr)
        val remoteSocket = DatagramSocket(0)
        val active = AtomicBoolean(true)

        val vpnNet = getVpnNetwork()
        if (vpnNet != null) {
            try {
                vpnNet.bindSocket(remoteSocket)
            } catch (_: Exception) {
            }
        }

        try {
            val port = clientRelay.localPort
            val addrBytes = if (bindAddr is Inet6Address) bindAddr.address else (bindAddr as? Inet4Address)?.address ?: byteArrayOf(127, 0, 0, 1)
            val atypByte: Byte = if (bindAddr is Inet6Address) 0x04 else 0x01
            val reply = ByteArray(4 + addrBytes.size + 2)
            reply[0] = 0x05
            reply[1] = 0x00
            reply[2] = 0x00
            reply[3] = atypByte
            System.arraycopy(addrBytes, 0, reply, 4, addrBytes.size)
            reply[4 + addrBytes.size] = ((port ushr 8) and 0xFF).toByte()
            reply[5 + addrBytes.size] = (port and 0xFF).toByte()
            controlOut.write(reply)
            controlOut.flush()

            stats.onConnectionOpened(clientIp, "UDP")
            stats.log(LogCategory.SOCKS5, "SOCKS5 UDP relay active (:$port)", clientIp)

            var lastClientAddr: InetAddress? = null
            var lastClientPort = -1
            val pool = executor ?: return

            val upstreamToClient = pool.submit {
                val buf = ByteArray(65535)
                while (running.get() && active.get()) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        remoteSocket.receive(packet)
                        val cAddr = lastClientAddr ?: continue
                        val cPort = lastClientPort
                        if (cPort <= 0) continue

                        val srcAddr = packet.address ?: continue
                        val srcBytes = srcAddr.address
                        val srcAtyp: Byte = if (srcAddr is Inet6Address) 0x04 else 0x01
                        val headerLen = 4 + srcBytes.size + 2
                        val wrapped = ByteArray(headerLen + packet.length)
                        wrapped[0] = 0x00
                        wrapped[1] = 0x00
                        wrapped[2] = 0x00
                        wrapped[3] = srcAtyp
                        System.arraycopy(srcBytes, 0, wrapped, 4, srcBytes.size)
                        wrapped[4 + srcBytes.size] = ((packet.port ushr 8) and 0xFF).toByte()
                        wrapped[5 + srcBytes.size] = (packet.port and 0xFF).toByte()
                        System.arraycopy(packet.data, packet.offset, wrapped, headerLen, packet.length)

                        clientRelay.send(DatagramPacket(wrapped, wrapped.size, cAddr, cPort))
                        stats.addDownload(clientIp, packet.length.toLong())
                    } catch (_: Exception) {
                        if (!active.get()) break
                    }
                }
            }

            val clientToUpstream = pool.submit {
                val buf = ByteArray(65535)
                while (running.get() && active.get()) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        clientRelay.receive(packet)
                        if (packet.length < 7) continue
                        val data = packet.data
                        val off = packet.offset
                        val frag = data[off + 2].toInt() and 0xFF
                        if (frag != 0) continue

                        if (killSwitchEnabled && !isVpnActive()) {
                            onKillSwitchTriggered(true)
                            continue
                        }

                        var idx = off + 4
                        val dstAddr: InetAddress = when (data[off + 3].toInt() and 0xFF) {
                            0x01 -> {
                                if (packet.length < 10) continue
                                val ip = data.copyOfRange(idx, idx + 4)
                                idx += 4
                                InetAddress.getByAddress(ip)
                            }
                            0x03 -> {
                                val len = data[idx].toInt() and 0xFF
                                idx += 1
                                if (idx + len + 2 > off + packet.length) continue
                                val domain = String(data, idx, len, StandardCharsets.UTF_8)
                                idx += len
                                if (vpnNet != null) {
                                    try { vpnNet.getByName(domain) } catch (_: Exception) { InetAddress.getByName(domain) }
                                } else {
                                    InetAddress.getByName(domain)
                                }
                            }
                            0x04 -> {
                                if (packet.length < 22) continue
                                val ip = data.copyOfRange(idx, idx + 16)
                                idx += 16
                                InetAddress.getByAddress(ip)
                            }
                            else -> continue
                        }
                        val dstPort = ((data[idx].toInt() and 0xFF) shl 8) or (data[idx + 1].toInt() and 0xFF)
                        idx += 2
                        val payloadLen = (off + packet.length) - idx
                        if (payloadLen <= 0) continue

                        lastClientAddr = packet.address
                        lastClientPort = packet.port
                        remoteSocket.send(DatagramPacket(data, idx, payloadLen, dstAddr, dstPort))
                        stats.addUpload(clientIp, payloadLen.toLong())
                    } catch (_: Exception) {
                        if (!active.get()) break
                    }
                }
            }

            // Wait until TCP control channel closes
            controlSocket.soTimeout = 0
            try {
                while (running.get() && controlIn.read() != -1) {
                    // keep alive
                }
            } catch (_: Exception) {
            } finally {
                active.set(false)
                upstreamToClient.cancel(true)
                clientToUpstream.cancel(true)
                stats.onConnectionClosed(clientIp)
            }
        } catch (_: Exception) {
        } finally {
            active.set(false)
            try { clientRelay.close() } catch (_: Exception) {}
            try { remoteSocket.close() } catch (_: Exception) {}
        }
    }

    private fun sendReply(output: OutputStream, status: Int) {
        output.write(byteArrayOf(0x05, status.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        output.flush()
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

    companion object {
        private const val BUFFER_SIZE = 16 * 1024
        private const val CONNECT_TIMEOUT_MS = 12_000
        private const val CLIENT_SO_TIMEOUT_MS = 30_000
        private const val RELAY_SO_TIMEOUT_MS = 90_000
    }
}

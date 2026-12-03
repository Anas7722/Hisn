package org.hisn.core.engine.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import org.hisn.core.engine.R
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Local-only DNS/SNI Shield VpnService (FR-01, ADR-003, ADR-004).
 * - Strictly NO HTTPS decryption / NO MITM.
 * - Full-route IPv4 (`0.0.0.0/0`) + IPv6 (`::/0`) capture so `Always-On VPN + Lockdown`
 *   operates cleanly without cutting off allowed traffic or leaking IPv6/DoT/DoH.
 * - Concurrent DNS forwarding with upstream fallback (no Head-of-Line Blocking).
 * - Passive TLS SNI inspection on TCP connections via [Ipv4TcpSniInspector] / [TlsSniExtractor].
 * - Zero domain or IP logging to Logcat.
 */
class HisnVpnService : VpnService() {

    private var tunInterface: ParcelFileDescriptor? = null
    private var workerThread: Thread? = null
    private var ioExecutor: ExecutorService? = null
    private val running = AtomicBoolean(false)
    private val activeSessionId = AtomicLong(0L)
    private val tunWriteLock = Any()

    private val filterEngine = DomainFilterEngine(
        safeSearchIpResolver = CachingSafeSearchIpResolver(),
    )

    private val upstreamDnsAddresses: List<InetAddress> by lazy {
        UPSTREAM_DNS_IPS.mapNotNull { ip ->
            runCatching { InetAddress.getByName(ip) }.getOrNull()
        }
    }

    private data class TcpFlowKey(
        val srcIp: String,
        val srcPort: Int,
        val dstIp: String,
        val dstPort: Int,
    )

    private class TcpRelaySession(
        val key: TcpFlowKey,
        val srcIpBytes: ByteArray,
        val dstIpBytes: ByteArray,
        val channel: SocketChannel,
        @Volatile var serverSeq: Long,
        @Volatile var clientNextSeq: Long,
        val closed: AtomicBoolean = AtomicBoolean(false),
    )

    private val tcpSessions = ConcurrentHashMap<TcpFlowKey, TcpRelaySession>()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeInstance.set(this)
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startVpnForeground()
                startTunnelIfNeeded()
                return START_STICKY
            }
        }
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        activeInstance.compareAndSet(this, null)
        super.onDestroy()
    }

    private fun startVpnForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.vpn_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
        }
        manager?.createNotificationChannel(channel)

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(getString(R.string.vpn_notification_text))
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setSilent(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startTunnelIfNeeded() {
        if (!running.compareAndSet(false, true)) return

        val established = try {
            val builder = Builder()
                .setSession(getString(R.string.vpn_session_name))
                .setMtu(TUN_MTU)
                .addAddress(LOCAL_TUN_ADDRESS, 32)
                .addDnsServer(LOCAL_DNS_ADDRESS)
                .addRoute("0.0.0.0", 0)
                // Capture IPv6 traffic so IPv6 DNS/DoT/prohibited traffic cannot bypass the shield.
                .addAddress(LOCAL_TUN_IPV6_ADDRESS, 128)
                .addRoute("::", 0)
                .setBlocking(true)
            runCatching { builder.addDisallowedApplication(packageName) }
            builder.establish()
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalStateException) {
            null
        }

        if (established == null) {
            running.set(false)
            VpnShieldController.setRunning(false)
            stopSelf()
            return
        }

        val sessionId = activeSessionId.incrementAndGet()
        tunInterface = established
        val executor = Executors.newFixedThreadPool(IO_WORKER_THREADS)
        ioExecutor = executor
        VpnShieldController.setRunning(true)

        workerThread = Thread({ runPacketLoop(established, sessionId, executor) }, "HisnVpnLoop").apply {
            isDaemon = true
            start()
        }
    }

    private fun runPacketLoop(
        pfd: ParcelFileDescriptor,
        sessionId: Long,
        executor: ExecutorService,
    ) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val buffer = ByteArray(MAX_PACKET_SIZE)

        try {
            while (running.get() && activeSessionId.get() == sessionId) {
                val length = input.read(buffer)
                if (length <= 0) continue

                val version = (buffer[0].toInt() ushr 4) and 0x0F
                if (version != 4) {
                    // Drop IPv6 bypass leaks silently (clients fall back to filtered IPv4).
                    continue
                }
                if (length < 20) continue
                val protocol = buffer[9].toInt() and 0xFF

                when (protocol) {
                    PROTOCOL_UDP -> handleIpv4Udp(buffer, length, output, executor, sessionId)
                    Ipv4TcpSniInspector.PROTOCOL_TCP -> handleIpv4Tcp(buffer, length, output, executor, sessionId)
                    else -> Unit
                }
            }
        } catch (_: Exception) {
            // Normal termination when TUN descriptor is closed on stopVpn().
        } finally {
            if (activeSessionId.get() == sessionId) {
                VpnShieldController.setRunning(false)
            }
        }
    }

    private fun handleIpv4Udp(
        buffer: ByteArray,
        length: Int,
        output: FileOutputStream,
        executor: ExecutorService,
        sessionId: Long,
    ) {
        val result = Ipv4UdpPacketProcessor.processPacket(buffer, length, filterEngine)
        VpnShieldController.recordDecision(result.decision)

        if (result.dropPacket) return

        if (result.responsePacket != null) {
            writeTun(output, result.responsePacket)
            return
        }

        if (result.shouldForwardToUpstream && result.dnsQueryPayload != null) {
            val requestCopy = buffer.copyOf(length)
            val requestIhl = (requestCopy[0].toInt() and 0x0F) * 4
            val dnsQuery = result.dnsQueryPayload
            // Concurrent DNS forwarding prevents a single slow/lost query from blocking all DNS.
            runCatching {
                executor.execute {
                    if (!running.get() || activeSessionId.get() != sessionId) return@execute
                    val upstreamResponse = forwardDnsQueryWithFallback(dnsQuery) ?: return@execute
                    val ipResponse = Ipv4UdpPacketProcessor.buildUdpResponsePacket(
                        requestPacket = requestCopy,
                        requestIhl = requestIhl,
                        udpPayload = upstreamResponse,
                    )
                    if (running.get() && activeSessionId.get() == sessionId) {
                        writeTun(output, ipResponse)
                    }
                }
            }
        }
    }

    private fun handleIpv4Tcp(
        buffer: ByteArray,
        length: Int,
        output: FileOutputStream,
        executor: ExecutorService,
        sessionId: Long,
    ) {
        // Passive SNI + DoT (853) + direct-IP DoH (443) inspection — zero HTTPS decryption.
        val inspection = Ipv4TcpSniInspector.inspectPacket(buffer, length, filterEngine)
        if (inspection.shouldBlock) {
            VpnShieldController.recordDecision(inspection.decision)
            inspection.rstPacket?.let { writeTun(output, it) }
            closeTcpSessionForPacket(buffer, length)
            return
        }

        val ihl = (buffer[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 20) return
        val ipTotalLen = ((buffer[2].toInt() and 0xFF) shl 8) or (buffer[3].toInt() and 0xFF)
        if (ipTotalLen < ihl + 20 || ipTotalLen > length) return
        val tcpHeaderLen = ((buffer[ihl + 12].toInt() ushr 4) and 0x0F) * 4
        if (tcpHeaderLen < 20 || ihl + tcpHeaderLen > ipTotalLen) return

        val srcIp = Ipv4UdpPacketProcessor.formatIpv4(buffer, 12)
        val dstIp = Ipv4UdpPacketProcessor.formatIpv4(buffer, 16)
        val srcPort = ((buffer[ihl].toInt() and 0xFF) shl 8) or (buffer[ihl + 1].toInt() and 0xFF)
        val dstPort = ((buffer[ihl + 2].toInt() and 0xFF) shl 8) or (buffer[ihl + 3].toInt() and 0xFF)
        val flags = buffer[ihl + 13].toInt() and 0xFF
        val seqNum = Ipv4TcpSniInspector.readUint32(buffer, ihl + 4)
        val key = TcpFlowKey(srcIp, srcPort, dstIp, dstPort)

        val isSyn = (flags and Ipv4TcpSniInspector.TCP_FLAG_SYN) != 0 &&
            (flags and Ipv4TcpSniInspector.TCP_FLAG_ACK) == 0
        val isRst = (flags and Ipv4TcpSniInspector.TCP_FLAG_RST) != 0
        val isFin = (flags and Ipv4TcpSniInspector.TCP_FLAG_FIN) != 0

        if (isRst) {
            closeTcpSession(key)
            return
        }

        if (isSyn) {
            if (tcpSessions.size >= MAX_CONCURRENT_TCP_SESSIONS) return
            val srcIpBytes = buffer.copyOfRange(12, 16)
            val dstIpBytes = buffer.copyOfRange(16, 20)
            runCatching {
                executor.execute {
                    if (!running.get() || activeSessionId.get() != sessionId) return@execute
                    openTcpRelaySession(key, srcIpBytes, dstIpBytes, seqNum, output, executor, sessionId)
                }
            }
            return
        }

        val session = tcpSessions[key] ?: return
        val payloadOffset = ihl + tcpHeaderLen
        val payloadLen = ipTotalLen - payloadOffset

        if (payloadLen > 0) {
            val payload = buffer.copyOfRange(payloadOffset, payloadOffset + payloadLen)
            session.clientNextSeq = (seqNum + payloadLen.toLong()) and 0xFFFF_FFFFL
            runCatching {
                val bb = ByteBuffer.wrap(payload)
                while (bb.hasRemaining() && !session.closed.get()) {
                    session.channel.write(bb)
                }
                val ackPkt = Ipv4TcpSniInspector.buildTcpSegment(
                    srcIp = session.dstIpBytes,
                    dstIp = session.srcIpBytes,
                    srcPort = key.dstPort,
                    dstPort = key.srcPort,
                    seqNum = session.serverSeq,
                    ackNum = session.clientNextSeq,
                    flags = Ipv4TcpSniInspector.TCP_FLAG_ACK,
                    payload = ByteArray(0),
                )
                writeTun(output, ackPkt)
            }.onFailure {
                closeTcpSession(key)
            }
        }

        if (isFin) {
            session.clientNextSeq = (session.clientNextSeq + 1L) and 0xFFFF_FFFFL
            val finAck = Ipv4TcpSniInspector.buildTcpSegment(
                srcIp = session.dstIpBytes,
                dstIp = session.srcIpBytes,
                srcPort = key.dstPort,
                dstPort = key.srcPort,
                seqNum = session.serverSeq,
                ackNum = session.clientNextSeq,
                flags = Ipv4TcpSniInspector.TCP_FLAG_FIN or Ipv4TcpSniInspector.TCP_FLAG_ACK,
                payload = ByteArray(0),
            )
            writeTun(output, finAck)
            closeTcpSession(key)
        }
    }

    private fun openTcpRelaySession(
        key: TcpFlowKey,
        srcIpBytes: ByteArray,
        dstIpBytes: ByteArray,
        clientSynSeq: Long,
        output: FileOutputStream,
        executor: ExecutorService,
        sessionId: Long,
    ) {
        val channel = try {
            SocketChannel.open().apply {
                configureBlocking(true)
                if (!protect(socket())) {
                    close()
                    return
                }
                socket().connect(InetSocketAddress(InetAddress.getByAddress(dstIpBytes), key.dstPort), TCP_CONNECT_TIMEOUT_MS)
            }
        } catch (_: Exception) {
            return
        }

        val initialServerSeq = 1_000_000L + (System.nanoTime() and 0x0FFF_FFFFL)
        val session = TcpRelaySession(
            key = key,
            srcIpBytes = srcIpBytes,
            dstIpBytes = dstIpBytes,
            channel = channel,
            serverSeq = (initialServerSeq + 1L) and 0xFFFF_FFFFL,
            clientNextSeq = (clientSynSeq + 1L) and 0xFFFF_FFFFL,
        )
        tcpSessions.put(key, session)?.let { previous ->
            if (previous.closed.compareAndSet(false, true)) {
                runCatching { previous.channel.close() }
            }
        }

        val synAck = Ipv4TcpSniInspector.buildTcpSegment(
            srcIp = dstIpBytes,
            dstIp = srcIpBytes,
            srcPort = key.dstPort,
            dstPort = key.srcPort,
            seqNum = initialServerSeq,
            ackNum = session.clientNextSeq,
            flags = Ipv4TcpSniInspector.TCP_FLAG_SYN or Ipv4TcpSniInspector.TCP_FLAG_ACK,
            payload = ByteArray(0),
        )
        writeTun(output, synAck)

        runCatching {
            executor.execute {
                val readBuf = ByteBuffer.allocate(TCP_READ_CHUNK_SIZE)
                try {
                    while (running.get() && activeSessionId.get() == sessionId && !session.closed.get()) {
                        readBuf.clear()
                        val read = channel.read(readBuf)
                        if (read <= 0) break
                        val data = ByteArray(read)
                        readBuf.flip()
                        readBuf.get(data)
                        val dataPkt = Ipv4TcpSniInspector.buildTcpSegment(
                            srcIp = dstIpBytes,
                            dstIp = srcIpBytes,
                            srcPort = key.dstPort,
                            dstPort = key.srcPort,
                            seqNum = session.serverSeq,
                            ackNum = session.clientNextSeq,
                            flags = Ipv4TcpSniInspector.TCP_FLAG_PSH or Ipv4TcpSniInspector.TCP_FLAG_ACK,
                            payload = data,
                        )
                        session.serverSeq = (session.serverSeq + read.toLong()) and 0xFFFF_FFFFL
                        writeTun(output, dataPkt)
                    }
                } catch (_: Exception) {
                    // Remote peer closed or socket terminated.
                } finally {
                    if (running.get() && activeSessionId.get() == sessionId && !session.closed.get()) {
                        val finPkt = Ipv4TcpSniInspector.buildTcpSegment(
                            srcIp = dstIpBytes,
                            dstIp = srcIpBytes,
                            srcPort = key.dstPort,
                            dstPort = key.srcPort,
                            seqNum = session.serverSeq,
                            ackNum = session.clientNextSeq,
                            flags = Ipv4TcpSniInspector.TCP_FLAG_FIN or Ipv4TcpSniInspector.TCP_FLAG_ACK,
                            payload = ByteArray(0),
                        )
                        writeTun(output, finPkt)
                    }
                    closeTcpSession(key)
                }
            }
        }
    }

    private fun closeTcpSessionForPacket(buffer: ByteArray, length: Int) {
        if (length < 40) return
        val ihl = (buffer[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 4) return
        val key = TcpFlowKey(
            srcIp = Ipv4UdpPacketProcessor.formatIpv4(buffer, 12),
            srcPort = ((buffer[ihl].toInt() and 0xFF) shl 8) or (buffer[ihl + 1].toInt() and 0xFF),
            dstIp = Ipv4UdpPacketProcessor.formatIpv4(buffer, 16),
            dstPort = ((buffer[ihl + 2].toInt() and 0xFF) shl 8) or (buffer[ihl + 3].toInt() and 0xFF),
        )
        closeTcpSession(key)
    }

    private fun closeTcpSession(key: TcpFlowKey) {
        tcpSessions.remove(key)?.let { session ->
            if (session.closed.compareAndSet(false, true)) {
                runCatching { session.channel.close() }
            }
        }
    }

    private fun writeTun(output: FileOutputStream, packet: ByteArray) {
        synchronized(tunWriteLock) {
            runCatching { output.write(packet) }
        }
    }

    private fun forwardDnsQueryWithFallback(dnsQuery: ByteArray): ByteArray? {
        for (upstreamAddr in upstreamDnsAddresses) {
            val response = forwardDnsToSingleServer(dnsQuery, upstreamAddr)
            if (response != null) return response
        }
        return null
    }

    private fun forwardDnsToSingleServer(dnsQuery: ByteArray, upstreamAddr: InetAddress): ByteArray? {
        return try {
            DatagramSocket().use { socket ->
                if (!protect(socket)) return null
                socket.soTimeout = UPSTREAM_TIMEOUT_MS
                socket.send(DatagramPacket(dnsQuery, dnsQuery.size, upstreamAddr, DNS_PORT))
                val respBuf = ByteArray(DNS_RESPONSE_BUFFER_SIZE)
                val respPacket = DatagramPacket(respBuf, respBuf.size)
                socket.receive(respPacket)
                respBuf.copyOf(respPacket.length)
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun stopVpn() {
        running.set(false)
        activeSessionId.incrementAndGet()
        tcpSessions.values.forEach { session ->
            if (session.closed.compareAndSet(false, true)) {
                runCatching { session.channel.close() }
            }
        }
        tcpSessions.clear()
        runCatching { tunInterface?.close() }
        tunInterface = null
        ioExecutor?.shutdownNow()
        ioExecutor = null
        workerThread?.interrupt()
        workerThread = null
        VpnShieldController.setRunning(false)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    companion object {
        const val ACTION_START = "org.hisn.core.engine.vpn.START"
        const val ACTION_STOP = "org.hisn.core.engine.vpn.STOP"

        private val activeInstance = AtomicReference<HisnVpnService?>(null)

        internal fun requestStopIfRunning() {
            activeInstance.get()?.stopVpn()
        }

        private const val CHANNEL_ID = "hisn_vpn_shield_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TUN_MTU = 1500
        private const val LOCAL_TUN_ADDRESS = "10.120.0.1"
        private const val LOCAL_DNS_ADDRESS = "10.120.0.2"
        private const val LOCAL_TUN_IPV6_ADDRESS = "fd00:120::1"
        private val UPSTREAM_DNS_IPS = listOf("1.1.1.3", "1.0.0.3", "9.9.9.9")
        private const val PROTOCOL_UDP = 17
        private const val DNS_PORT = 53
        private const val UPSTREAM_TIMEOUT_MS = 1000
        private const val TCP_CONNECT_TIMEOUT_MS = 3000
        private const val TCP_READ_CHUNK_SIZE = 1360
        private const val MAX_PACKET_SIZE = 4096
        private const val DNS_RESPONSE_BUFFER_SIZE = 1500
        private const val IO_WORKER_THREADS = 8
        private const val MAX_CONCURRENT_TCP_SESSIONS = 128
    }
}

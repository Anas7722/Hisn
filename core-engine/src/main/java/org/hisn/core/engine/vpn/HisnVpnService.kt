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
 * - Dedicated concurrent DNS executor strictly isolated from TCP/UDP relays (no thread starvation).
 * - Non-blocking NIO [Selector] relay ([NioIpv4RelayEngine]) with multi-segment TLS ClientHello
 *   SNI reassembly, sequence-checked TCP forwarding, and allowed non-DNS UDP NAT.
 * - Zero domain or IP logging to Logcat.
 */
class HisnVpnService : VpnService() {

    private var tunInterface: ParcelFileDescriptor? = null
    private var workerThread: Thread? = null
    private var dnsExecutor: ExecutorService? = null
    private var nioRelay: NioIpv4RelayEngine? = null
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
        val output = FileOutputStream(established.fileDescriptor)
        val executor = Executors.newFixedThreadPool(DNS_WORKER_THREADS) { runnable ->
            Thread(runnable, "HisnVpnDns").apply { isDaemon = true }
        }
        dnsExecutor = executor

        val relay = NioIpv4RelayEngine(
            filterEngine = filterEngine,
            protectSocket = { sock -> protect(sock) },
            protectDatagram = { dgram -> protect(dgram) },
            writeTunPacket = { pkt ->
                if (running.get() && activeSessionId.get() == sessionId) {
                    writeTun(output, pkt)
                }
            },
            onDecision = { decision -> VpnShieldController.recordDecision(decision) },
        ).apply { start() }
        nioRelay = relay

        VpnShieldController.setRunning(true)

        workerThread = Thread({ runPacketLoop(established, output, sessionId, executor, relay) }, "HisnVpnLoop").apply {
            isDaemon = true
            start()
        }
    }

    private fun runPacketLoop(
        pfd: ParcelFileDescriptor,
        output: FileOutputStream,
        sessionId: Long,
        executor: ExecutorService,
        relay: NioIpv4RelayEngine,
    ) {
        val input = FileInputStream(pfd.fileDescriptor)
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
                    PROTOCOL_UDP -> handleIpv4Udp(buffer, length, output, executor, relay, sessionId)
                    Ipv4TcpSniInspector.PROTOCOL_TCP -> relay.submitTcpPacket(buffer, length)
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
        relay: NioIpv4RelayEngine,
        sessionId: Long,
    ) {
        val result = Ipv4UdpPacketProcessor.processPacket(buffer, length, filterEngine)
        VpnShieldController.recordDecision(result.decision)

        if (result.dropPacket) return

        if (result.shouldRelayNonDnsUdp) {
            relay.submitUdpPacket(buffer, length)
            return
        }

        if (result.responsePacket != null) {
            writeTun(output, result.responsePacket)
            return
        }

        if (result.shouldForwardToUpstream && result.dnsQueryPayload != null) {
            val requestCopy = buffer.copyOf(length)
            val requestIhl = (requestCopy[0].toInt() and 0x0F) * 4
            val dnsQuery = result.dnsQueryPayload
            // Dedicated DNS executor ensures slow upstream queries never stall TCP/UDP relays or vice versa.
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
        nioRelay?.close()
        nioRelay = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        dnsExecutor?.shutdownNow()
        dnsExecutor = null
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
        private const val MAX_PACKET_SIZE = 4096
        private const val DNS_RESPONSE_BUFFER_SIZE = 1500
        private const val DNS_WORKER_THREADS = 4
    }
}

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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local-only DNS/SNI Shield VpnService (FR-01, ADR-003, ADR-004).
 * - Strictly NO HTTPS decryption / NO MITM.
 * - Routes only local DNS traffic (10.120.0.2/32) for minimal battery overhead (< 3%/day).
 * - Zero domain logging to Logcat.
 */
class HisnVpnService : VpnService() {

    private var tunInterface: ParcelFileDescriptor? = null
    private var workerThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val filterEngine = DomainFilterEngine()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
            Builder()
                .setSession(getString(R.string.vpn_session_name))
                .addAddress(LOCAL_TUN_ADDRESS, 32)
                .addDnsServer(LOCAL_DNS_ADDRESS)
                .addRoute(LOCAL_DNS_ADDRESS, 32)
                .setBlocking(true)
                .establish()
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

        tunInterface = established
        VpnShieldController.setRunning(true)

        workerThread = Thread({ runPacketLoop(established) }, "HisnVpnLoop").apply {
            isDaemon = true
            start()
        }
    }

    private fun runPacketLoop(pfd: ParcelFileDescriptor) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val buffer = ByteArray(MAX_PACKET_SIZE)

        try {
            while (running.get()) {
                val length = input.read(buffer)
                if (length <= 0) continue

                val result = Ipv4UdpPacketProcessor.processPacket(buffer, length, filterEngine)
                VpnShieldController.recordDecision(result.decision)

                if (result.responsePacket != null) {
                    output.write(result.responsePacket)
                } else if (result.shouldForwardToUpstream && result.dnsQueryPayload != null) {
                    val upstreamResponse = forwardDnsQuery(result.dnsQueryPayload)
                    if (upstreamResponse != null) {
                        val ihl = (buffer[0].toInt() and 0x0F) * 4
                        val ipResponse = Ipv4UdpPacketProcessor.buildUdpResponsePacket(
                            requestPacket = buffer,
                            requestIhl = ihl,
                            udpPayload = upstreamResponse,
                        )
                        output.write(ipResponse)
                    }
                }
            }
        } catch (_: Exception) {
            // Normal termination when TUN descriptor is closed on stopVpn().
        } finally {
            VpnShieldController.setRunning(false)
        }
    }

    private fun forwardDnsQuery(dnsQuery: ByteArray): ByteArray? {
        return try {
            DatagramSocket().use { socket ->
                if (!protect(socket)) return null
                socket.soTimeout = UPSTREAM_TIMEOUT_MS
                val upstreamAddr = InetAddress.getByName(UPSTREAM_DNS_IP)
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

    private fun stopVpn() {
        running.set(false)
        runCatching { tunInterface?.close() }
        tunInterface = null
        workerThread?.interrupt()
        workerThread = null
        VpnShieldController.setRunning(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    companion object {
        const val ACTION_START = "org.hisn.core.engine.vpn.START"
        const val ACTION_STOP = "org.hisn.core.engine.vpn.STOP"

        private const val CHANNEL_ID = "hisn_vpn_shield_channel"
        private const val NOTIFICATION_ID = 1001
        private const val LOCAL_TUN_ADDRESS = "10.120.0.1"
        private const val LOCAL_DNS_ADDRESS = "10.120.0.2"
        private const val UPSTREAM_DNS_IP = "1.1.1.3"
        private const val DNS_PORT = 53
        private const val UPSTREAM_TIMEOUT_MS = 2500
        private const val MAX_PACKET_SIZE = 4096
        private const val DNS_RESPONSE_BUFFER_SIZE = 1500
    }
}

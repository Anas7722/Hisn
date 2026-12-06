package org.hisn.core.engine.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class NioIpv4RelayEngineTest {

    private fun awaitPacket(
        queue: LinkedBlockingQueue<ByteArray>,
        predicate: (ByteArray) -> Boolean,
    ): ByteArray {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (System.nanoTime() < deadline) {
            val pkt = queue.poll(300, TimeUnit.MILLISECONDS) ?: continue
            if (predicate(pkt)) return pkt
        }
        throw AssertionError("Timed out waiting for matching TUN packet")
    }

    @Test
    fun `reassembles fragmented multi-segment TLS ClientHello and blocks prohibited SNI before sending upstream`() {
        val clientIp = byteArrayOf(10, 120, 0, 1)
        val loopbackIp = byteArrayOf(127, 0, 0, 1)
        val tunOut = LinkedBlockingQueue<ByteArray>()
        val decisions = LinkedBlockingQueue<FilterDecision>()
        val serverReceivedBytes = AtomicInteger(0)

        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            val acceptThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { sock ->
                        sock.soTimeout = 1_000
                        val buf = ByteArray(4096)
                        val read = runCatching { sock.getInputStream().read(buf) }.getOrDefault(-1)
                        if (read > 0) serverReceivedBytes.addAndGet(read)
                    }
                }
            }

            val relay = NioIpv4RelayEngine(
                filterEngine = DomainFilterEngine(),
                protectSocket = { true },
                protectDatagram = { true },
                writeTunPacket = { tunOut.add(it) },
                onDecision = { decisions.add(it) },
                elapsedMsProvider = { System.nanoTime() / 1_000_000L },
            )
            relay.start()
            try {
                val srcPort = 45001
                val dstPort = server.localPort
                val syn = Ipv4TcpSniInspector.buildTcpSegment(
                    srcIp = clientIp,
                    dstIp = loopbackIp,
                    srcPort = srcPort,
                    dstPort = dstPort,
                    seqNum = 1000L,
                    ackNum = 0L,
                    flags = Ipv4TcpSniInspector.TCP_FLAG_SYN,
                    payload = ByteArray(0),
                )
                relay.submitTcpPacket(syn, syn.size)

                val synAck = awaitPacket(tunOut) { pkt ->
                    pkt.size >= 40 && (pkt[33].toInt() and Ipv4TcpSniInspector.TCP_FLAG_SYN) != 0
                }
                val serverSeq = Ipv4TcpSniInspector.readUint32(synAck, 24)
                val ackFromClient = (serverSeq + 1L) and 0xFFFF_FFFFL

                // Build a ~1700-byte TLS ClientHello (similar to post-quantum Chrome ClientHello)
                // and split it into two TCP segments so SNI is strictly in segment 2!
                val fragmentedHello = buildLargeTlsClientHello("hisn-blocked-test.invalid", paddingBytes = 1500)
                assertTrue(fragmentedHello.size > 1500)
                val splitAt = 1000
                val part1 = fragmentedHello.copyOfRange(0, splitAt)
                val part2 = fragmentedHello.copyOfRange(splitAt, fragmentedHello.size)

                val seg1 = Ipv4TcpSniInspector.buildTcpSegment(
                    srcIp = clientIp,
                    dstIp = loopbackIp,
                    srcPort = srcPort,
                    dstPort = dstPort,
                    seqNum = 1001L,
                    ackNum = ackFromClient,
                    flags = Ipv4TcpSniInspector.TCP_FLAG_PSH or Ipv4TcpSniInspector.TCP_FLAG_ACK,
                    payload = part1,
                )
                relay.submitTcpPacket(seg1, seg1.size)
                awaitPacket(tunOut) { pkt ->
                    pkt.size >= 40 && (pkt[33].toInt() and Ipv4TcpSniInspector.TCP_FLAG_ACK) != 0
                }

                // Now send segment 2 containing the SNI extension
                val seg2 = Ipv4TcpSniInspector.buildTcpSegment(
                    srcIp = clientIp,
                    dstIp = loopbackIp,
                    srcPort = srcPort,
                    dstPort = dstPort,
                    seqNum = 1001L + part1.size,
                    ackNum = ackFromClient,
                    flags = Ipv4TcpSniInspector.TCP_FLAG_PSH or Ipv4TcpSniInspector.TCP_FLAG_ACK,
                    payload = part2,
                )
                relay.submitTcpPacket(seg2, seg2.size)

                val rst = awaitPacket(tunOut) { pkt ->
                    pkt.size >= 40 && (pkt[33].toInt() and Ipv4TcpSniInspector.TCP_FLAG_RST) != 0
                }
                assertTrue((rst[33].toInt() and Ipv4TcpSniInspector.TCP_FLAG_RST) != 0)
                assertEquals(FilterDecision.BlockProhibited, decisions.poll(2, TimeUnit.SECONDS))
                acceptThread.join(1_500)
                assertEquals(0, serverReceivedBytes.get())
            } finally {
                relay.close()
            }
        }
    }

    @Test
    fun `deduplicates TCP retransmissions and supports 24+ concurrent flows without starvation`() {
        val clientIp = byteArrayOf(10, 120, 0, 1)
        val loopbackIp = byteArrayOf(127, 0, 0, 1)
        val tunOut = LinkedBlockingQueue<ByteArray>()
        val stopServer = AtomicBoolean(false)
        val receivedFromFlow0 = ByteArrayOutputStream()

        ServerSocket(0, 64, InetAddress.getLoopbackAddress()).use { server ->
            val acceptedSockets = mutableListOf<java.net.Socket>()
            val acceptThread = thread(isDaemon = true) {
                while (!stopServer.get()) {
                    val sock = runCatching { server.accept() }.getOrNull() ?: break
                    synchronized(acceptedSockets) { acceptedSockets.add(sock) }
                    val index = acceptedSockets.size
                    thread(isDaemon = true) {
                        runCatching {
                            val input = sock.getInputStream()
                            val out = sock.getOutputStream()
                            val buf = ByteArray(1024)
                            while (!stopServer.get()) {
                                val r = input.read(buf)
                                if (r <= 0) break
                                if (index == 1) {
                                    synchronized(receivedFromFlow0) { receivedFromFlow0.write(buf, 0, r) }
                                }
                                out.write(buf, 0, r)
                                out.flush()
                            }
                        }
                    }
                }
            }

            val relay = NioIpv4RelayEngine(
                filterEngine = DomainFilterEngine(),
                protectSocket = { true },
                protectDatagram = { true },
                writeTunPacket = { tunOut.add(it) },
                onDecision = {},
                elapsedMsProvider = { System.nanoTime() / 1_000_000L },
            )
            relay.start()
            try {
                // 1. Open 24 concurrent idle/active TCP connections (3x old 8-thread pool limit!)
                for (i in 0 until 24) {
                    val syn = Ipv4TcpSniInspector.buildTcpSegment(
                        srcIp = clientIp,
                        dstIp = loopbackIp,
                        srcPort = 46000 + i,
                        dstPort = server.localPort,
                        seqNum = 100L,
                        ackNum = 0L,
                        flags = Ipv4TcpSniInspector.TCP_FLAG_SYN,
                        payload = ByteArray(0),
                    )
                    relay.submitTcpPacket(syn, syn.size)
                }

                // Wait for flow 0 SYN+ACK
                val synAck0 = awaitPacket(tunOut) { pkt ->
                    if (pkt.size < 40) return@awaitPacket false
                    val dstPort = ((pkt[22].toInt() and 0xFF) shl 8) or (pkt[23].toInt() and 0xFF)
                    val flags = pkt[33].toInt() and 0xFF
                    dstPort == 46000 && (flags and Ipv4TcpSniInspector.TCP_FLAG_SYN) != 0
                }
                val ack0 = (Ipv4TcpSniInspector.readUint32(synAck0, 24) + 1L) and 0xFFFF_FFFFL

                // Send "PING" TWICE with same seqNum = 101L (retransmission)
                val payload = "PING".toByteArray(Charsets.US_ASCII)
                val dataPkt = Ipv4TcpSniInspector.buildTcpSegment(
                    srcIp = clientIp,
                    dstIp = loopbackIp,
                    srcPort = 46000,
                    dstPort = server.localPort,
                    seqNum = 101L,
                    ackNum = ack0,
                    flags = Ipv4TcpSniInspector.TCP_FLAG_PSH or Ipv4TcpSniInspector.TCP_FLAG_ACK,
                    payload = payload,
                )
                relay.submitTcpPacket(dataPkt, dataPkt.size)
                relay.submitTcpPacket(dataPkt, dataPkt.size)

                // Verify server echoes back only once ("PING")
                val echoPkt = awaitPacket(tunOut) { pkt ->
                    if (pkt.size <= 40) return@awaitPacket false
                    val dstPort = ((pkt[22].toInt() and 0xFF) shl 8) or (pkt[23].toInt() and 0xFF)
                    dstPort == 46000
                }
                val echoed = String(echoPkt, 40, echoPkt.size - 40, Charsets.US_ASCII)
                assertEquals("PING", echoed)
                Thread.sleep(100)
                val totalOnServer = synchronized(receivedFromFlow0) {
                    receivedFromFlow0.toString(Charsets.US_ASCII.name())
                }
                assertEquals("PING", totalOnServer)
            } finally {
                stopServer.set(true)
                relay.close()
                runCatching { server.close() }
                acceptThread.join(1_000)
            }
        }
    }

    @Test
    fun `relays allowed non-DNS IPv4 UDP traffic via non-blocking DatagramChannel`() {
        val clientIp = byteArrayOf(10, 120, 0, 1)
        val loopbackIp = byteArrayOf(127, 0, 0, 1)
        val tunOut = LinkedBlockingQueue<ByteArray>()

        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { udpServer ->
            udpServer.soTimeout = 2_000
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    val buf = ByteArray(256)
                    val pkt = DatagramPacket(buf, buf.size)
                    udpServer.receive(pkt)
                    udpServer.send(DatagramPacket(pkt.data, pkt.length, pkt.address, pkt.port))
                }
            }

            val relay = NioIpv4RelayEngine(
                filterEngine = DomainFilterEngine(),
                protectSocket = { true },
                protectDatagram = { true },
                writeTunPacket = { tunOut.add(it) },
                onDecision = {},
                elapsedMsProvider = { System.nanoTime() / 1_000_000L },
            )
            relay.start()
            try {
                val payload = "VOIP_PING".toByteArray(Charsets.US_ASCII)
                val totalLen = 20 + 8 + payload.size
                val udpIpPkt = ByteArray(totalLen).apply {
                    this[0] = 0x45
                    this[2] = ((totalLen ushr 8) and 0xFF).toByte()
                    this[3] = (totalLen and 0xFF).toByte()
                    this[8] = 64
                    this[9] = 17
                    System.arraycopy(clientIp, 0, this, 12, 4)
                    System.arraycopy(loopbackIp, 0, this, 16, 4)
                    this[20] = 0xC3.toByte(); this[21] = 0x50 // src port 50000
                    this[22] = ((udpServer.localPort ushr 8) and 0xFF).toByte()
                    this[23] = (udpServer.localPort and 0xFF).toByte()
                    val uLen = 8 + payload.size
                    this[24] = ((uLen ushr 8) and 0xFF).toByte()
                    this[25] = (uLen and 0xFF).toByte()
                    System.arraycopy(payload, 0, this, 28, payload.size)
                }
                relay.submitUdpPacket(udpIpPkt, udpIpPkt.size)

                val resp = awaitPacket(tunOut) { it.size == totalLen }
                assertEquals("VOIP_PING", String(resp, 28, payload.size, Charsets.US_ASCII))
                serverThread.join(1_500)
            } finally {
                relay.close()
            }
        }
    }

    private fun buildLargeTlsClientHello(sniHost: String, paddingBytes: Int): ByteArray {
        val hostBytes = sniHost.toByteArray(Charsets.US_ASCII)
        val sniEntryLen = 1 + 2 + hostBytes.size
        val sniExtData = ByteArrayOutputStream().apply {
            write((sniEntryLen ushr 8) and 0xFF); write(sniEntryLen and 0xFF)
            write(0x00)
            write((hostBytes.size ushr 8) and 0xFF); write(hostBytes.size and 0xFF)
            write(hostBytes)
        }.toByteArray()

        // Put a large padding extension BEFORE SNI so SNI is guaranteed to sit in the 2nd TCP segment!
        val extensions = ByteArrayOutputStream().apply {
            write(0x00); write(0x15) // padding extension (21)
            write((paddingBytes ushr 8) and 0xFF); write(paddingBytes and 0xFF)
            write(ByteArray(paddingBytes))
            write(0x00); write(0x00) // SNI extension
            write((sniExtData.size ushr 8) and 0xFF); write(sniExtData.size and 0xFF)
            write(sniExtData)
        }.toByteArray()

        val helloBody = ByteArrayOutputStream().apply {
            write(0x03); write(0x03)
            write(ByteArray(32))
            write(0x00)
            write(0x00); write(0x02); write(0x13); write(0x01)
            write(0x01); write(0x00)
            write((extensions.size ushr 8) and 0xFF); write(extensions.size and 0xFF)
            write(extensions)
        }.toByteArray()

        val handshake = ByteArrayOutputStream().apply {
            write(0x01)
            write((helloBody.size ushr 16) and 0xFF)
            write((helloBody.size ushr 8) and 0xFF)
            write(helloBody.size and 0xFF)
            write(helloBody)
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write(0x16)
            write(0x03); write(0x01)
            write((handshake.size ushr 8) and 0xFF); write(handshake.size and 0xFF)
            write(handshake)
        }.toByteArray()
    }
}

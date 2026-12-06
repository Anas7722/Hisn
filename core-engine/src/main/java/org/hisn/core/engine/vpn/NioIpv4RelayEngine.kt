package org.hisn.core.engine.vpn

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Non-blocking Java NIO [Selector]-based IPv4 TCP & non-DNS UDP relay engine.
 *
 * Key design guarantees:
 * - Single-thread event loop owns all TCP/UDP channel states (`serverSeq`, `clientNextSeq`,
 *   `outboundQueue`), eliminating thread-pool starvation and sequence data races.
 * - Buffers up to [MAX_SNI_REASSEMBLY_BYTES] of initial TLS ClientHello records across
 *   multiple TCP segments (supporting post-quantum ClientHellos on Android 14/15) before
 *   forwarding a single byte upstream; blocks prohibited SNIs with TCP `RST+ACK` (zero MITM).
 * - Deduplicates client retransmissions (`seqNum != clientNextSeq`) without corrupting TLS streams.
 * - Relays allowed non-DNS IPv4 UDP traffic (e.g. NTP/VoIP/WebRTC) with automatic idle cleanup.
 * - Strictly offline-ready and zero domain/IP Logcat logging (ADR-003, ADR-004).
 */
internal class NioIpv4RelayEngine(
    private val filterEngine: DomainFilterEngine,
    private val protectSocket: (Socket) -> Boolean,
    private val protectDatagram: (DatagramSocket) -> Boolean,
    private val writeTunPacket: (ByteArray) -> Unit,
    private val onDecision: (FilterDecision) -> Unit,
    private val elapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() },
    private val maxTcpSessions: Int = DEFAULT_MAX_TCP_SESSIONS,
    private val maxUdpSessions: Int = DEFAULT_MAX_UDP_SESSIONS,
) {
    private data class FlowKey(
        val srcIpInt: Int,
        val srcPort: Int,
        val dstIpInt: Int,
        val dstPort: Int,
    )

    private sealed interface PendingCommand {
        data class TcpPacket(val packet: ByteArray) : PendingCommand
        data class UdpPacket(val packet: ByteArray) : PendingCommand
    }

    private class TcpFlow(
        val key: FlowKey,
        val srcIpBytes: ByteArray,
        val dstIpBytes: ByteArray,
        val channel: SocketChannel,
        val selectionKey: SelectionKey,
        val initialServerSeq: Long,
        var serverSeq: Long,
        var clientNextSeq: Long,
        var connected: Boolean,
        var sniEvaluated: Boolean = false,
        var clientFinReceived: Boolean = false,
        var outputShutDown: Boolean = false,
        val helloBuffer: ByteArrayOutputStream = ByteArrayOutputStream(),
        val outboundQueue: ArrayDeque<ByteBuffer> = ArrayDeque(),
        var lastActivityMs: Long,
    )

    private class UdpFlow(
        val key: FlowKey,
        val srcIpBytes: ByteArray,
        val dstIpBytes: ByteArray,
        val channel: DatagramChannel,
        val selectionKey: SelectionKey,
        var lastActivityMs: Long,
    )

    private val running = AtomicBoolean(false)
    private val pendingQueue = ConcurrentLinkedQueue<PendingCommand>()
    private val tcpFlows = LinkedHashMap<FlowKey, TcpFlow>()
    private val udpFlows = LinkedHashMap<FlowKey, UdpFlow>()

    @Volatile
    private var selector: Selector? = null
    private var relayThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val openedSelector = Selector.open()
        selector = openedSelector
        relayThread = Thread({ runSelectorLoop(openedSelector) }, "HisnVpnNioRelay").apply {
            isDaemon = true
            start()
        }
    }

    fun submitTcpPacket(buffer: ByteArray, length: Int) {
        if (!running.get() || length <= 0 || length > buffer.size) return
        pendingQueue.add(PendingCommand.TcpPacket(buffer.copyOf(length)))
        selector?.wakeup()
    }

    fun submitUdpPacket(buffer: ByteArray, length: Int) {
        if (!running.get() || length <= 0 || length > buffer.size) return
        pendingQueue.add(PendingCommand.UdpPacket(buffer.copyOf(length)))
        selector?.wakeup()
    }

    fun close() {
        if (!running.compareAndSet(true, false)) return
        selector?.wakeup()
        relayThread?.interrupt()
        relayThread?.join(1_500L)
        relayThread = null
        runCatching { selector?.close() }
        selector = null
        pendingQueue.clear()
    }

    private fun runSelectorLoop(sel: Selector) {
        var lastSweepMs = elapsedMsProvider()
        try {
            while (running.get() && sel.isOpen) {
                drainPendingCommands(sel)
                sel.select(SELECTOR_TIMEOUT_MS)
                if (!running.get()) break

                drainPendingCommands(sel)

                val keys = sel.selectedKeys().iterator()
                while (keys.hasNext()) {
                    val key = keys.next()
                    keys.remove()
                    if (!key.isValid) continue
                    when (val attachment = key.attachment()) {
                        is TcpFlow -> handleTcpSelectionKey(key, attachment)
                        is UdpFlow -> handleUdpSelectionKey(key, attachment)
                    }
                }

                val now = elapsedMsProvider()
                if (now - lastSweepMs >= IDLE_SWEEP_INTERVAL_MS) {
                    sweepIdleFlows(now)
                    lastSweepMs = now
                }
            }
        } catch (_: Exception) {
            // Normal termination when service stops and closes selector.
        } finally {
            closeAllFlows()
        }
    }

    private fun drainPendingCommands(sel: Selector) {
        while (running.get()) {
            val cmd = pendingQueue.poll() ?: break
            when (cmd) {
                is PendingCommand.TcpPacket -> handleIncomingTcpPacket(sel, cmd.packet)
                is PendingCommand.UdpPacket -> handleIncomingUdpPacket(sel, cmd.packet)
            }
        }
    }

    private fun handleIncomingTcpPacket(sel: Selector, packet: ByteArray) {
        if (packet.size < 40) return
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || packet.size < ihl + 20) return
        val ipTotalLen = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        if (ipTotalLen < ihl + 20 || ipTotalLen > packet.size) return
        val tcpHeaderLen = ((packet[ihl + 12].toInt() ushr 4) and 0x0F) * 4
        if (tcpHeaderLen < 20 || ihl + tcpHeaderLen > ipTotalLen) return

        val srcIpInt = readInt32(packet, 12)
        val dstIpInt = readInt32(packet, 16)
        val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        val flags = packet[ihl + 13].toInt() and 0xFF
        val seqNum = Ipv4TcpSniInspector.readUint32(packet, ihl + 4)
        val payloadOffset = ihl + tcpHeaderLen
        val payloadLen = ipTotalLen - payloadOffset

        val key = FlowKey(srcIpInt, srcPort, dstIpInt, dstPort)
        val isSyn = (flags and Ipv4TcpSniInspector.TCP_FLAG_SYN) != 0 &&
            (flags and Ipv4TcpSniInspector.TCP_FLAG_ACK) == 0
        val isRst = (flags and Ipv4TcpSniInspector.TCP_FLAG_RST) != 0
        val isFin = (flags and Ipv4TcpSniInspector.TCP_FLAG_FIN) != 0

        if (isRst) {
            closeTcpFlow(key)
            return
        }

        if (isSyn) {
            val dstIpStr = Ipv4UdpPacketProcessor.formatIpv4(packet, 16)
            if (filterEngine.blockDohResolvers &&
                (dstPort == Ipv4TcpSniInspector.DOT_PORT ||
                    (dstPort == Ipv4TcpSniInspector.HTTPS_PORT && filterEngine.isDirectDohIp(dstIpStr)))
            ) {
                onDecision(FilterDecision.BlockDoHBypass)
                writeTunPacket(Ipv4TcpSniInspector.buildRstAckResponse(packet, ihl, payloadLen))
                closeTcpFlow(key)
                return
            }
            openTcpFlow(sel, key, packet.copyOfRange(12, 16), packet.copyOfRange(16, 20), seqNum)
            return
        }

        val flow = tcpFlows[key] ?: return
        flow.lastActivityMs = elapsedMsProvider()

        if (payloadLen > 0) {
            if (seqNum != flow.clientNextSeq) {
                // Retransmitted or out-of-order segment: re-ACK expected seq without corrupting stream.
                sendTcpControl(flow, Ipv4TcpSniInspector.TCP_FLAG_ACK)
                return
            }

            val payload = packet.copyOfRange(payloadOffset, payloadOffset + payloadLen)
            flow.clientNextSeq = (seqNum + payloadLen.toLong()) and 0xFFFF_FFFFL

            if (!flow.sniEvaluated) {
                val remainingCap = (MAX_SNI_REASSEMBLY_BYTES - flow.helloBuffer.size()).coerceAtLeast(0)
                if (remainingCap > 0) {
                    flow.helloBuffer.write(payload, 0, minOf(payload.size, remainingCap))
                }
                val buffered = flow.helloBuffer.toByteArray()
                val looksLikeTlsHandshake = buffered.isNotEmpty() &&
                    (buffered[0].toInt() and 0xFF) == TLS_HANDSHAKE_CONTENT_TYPE

                if (!looksLikeTlsHandshake) {
                    flow.sniEvaluated = true
                    flow.helloBuffer.reset()
                    enqueueTcpOutbound(flow, buffered)
                } else {
                    val completeRecord = if (buffered.size >= 5) {
                        val recordLen = ((buffered[3].toInt() and 0xFF) shl 8) or (buffered[4].toInt() and 0xFF)
                        val expectedLen = minOf(5 + recordLen, MAX_SNI_REASSEMBLY_BYTES)
                        buffered.size >= expectedLen
                    } else {
                        false
                    }

                    if (completeRecord || buffered.size >= MAX_SNI_REASSEMBLY_BYTES) {
                        flow.sniEvaluated = true
                        flow.helloBuffer.reset()
                        val sni = TlsSniExtractor.extractSni(buffered, 0, buffered.size)
                        if (sni != null) {
                            val decision = filterEngine.evaluate(sni)
                            if (decision == FilterDecision.BlockProhibited || decision == FilterDecision.BlockDoHBypass) {
                                onDecision(decision)
                                sendTcpControl(flow, Ipv4TcpSniInspector.TCP_FLAG_RST or Ipv4TcpSniInspector.TCP_FLAG_ACK)
                                closeTcpFlow(key)
                                return
                            }
                        }
                        enqueueTcpOutbound(flow, buffered)
                    }
                }
            } else {
                enqueueTcpOutbound(flow, payload)
            }

            if (isFin) {
                flow.clientNextSeq = (flow.clientNextSeq + 1L) and 0xFFFF_FFFFL
                flow.clientFinReceived = true
                flushHalfCloseIfReady(flow)
            }
            sendTcpControl(flow, Ipv4TcpSniInspector.TCP_FLAG_ACK)
            return
        }

        if (isFin && seqNum == flow.clientNextSeq) {
            flow.clientNextSeq = (flow.clientNextSeq + 1L) and 0xFFFF_FFFFL
            flow.clientFinReceived = true
            flushHalfCloseIfReady(flow)
            sendTcpControl(flow, Ipv4TcpSniInspector.TCP_FLAG_ACK)
        }
    }

    private fun openTcpFlow(
        sel: Selector,
        key: FlowKey,
        srcIpBytes: ByteArray,
        dstIpBytes: ByteArray,
        clientSynSeq: Long,
    ) {
        closeTcpFlow(key)
        if (tcpFlows.size >= maxTcpSessions) {
            val oldest = tcpFlows.values.minByOrNull { it.lastActivityMs }
            if (oldest != null) {
                sendTcpControl(oldest, Ipv4TcpSniInspector.TCP_FLAG_RST or Ipv4TcpSniInspector.TCP_FLAG_ACK)
                closeTcpFlow(oldest.key)
            }
        }

        val channel = try {
            SocketChannel.open().apply {
                configureBlocking(false)
                if (!protectSocket(socket())) {
                    close()
                    return
                }
            }
        } catch (_: Exception) {
            return
        }

        val initialServerSeq = 1_000_000L + (System.nanoTime() and 0x0FFF_FFFFL)
        val connectedImmediately = try {
            channel.connect(InetSocketAddress(InetAddress.getByAddress(dstIpBytes), key.dstPort))
        } catch (_: Exception) {
            runCatching { channel.close() }
            writeRstForSyn(srcIpBytes, dstIpBytes, key.srcPort, key.dstPort, clientSynSeq)
            return
        }

        val interestOps = if (connectedImmediately) SelectionKey.OP_READ else SelectionKey.OP_CONNECT
        val selectionKey = try {
            channel.register(sel, interestOps)
        } catch (_: Exception) {
            runCatching { channel.close() }
            return
        }

        val flow = TcpFlow(
            key = key,
            srcIpBytes = srcIpBytes,
            dstIpBytes = dstIpBytes,
            channel = channel,
            selectionKey = selectionKey,
            initialServerSeq = initialServerSeq,
            serverSeq = (initialServerSeq + 1L) and 0xFFFF_FFFFL,
            clientNextSeq = (clientSynSeq + 1L) and 0xFFFF_FFFFL,
            connected = connectedImmediately,
            lastActivityMs = elapsedMsProvider(),
        )
        selectionKey.attach(flow)
        tcpFlows[key] = flow

        if (connectedImmediately) {
            sendSynAck(flow)
        }
    }

    private fun handleTcpSelectionKey(selKey: SelectionKey, flow: TcpFlow) {
        flow.lastActivityMs = elapsedMsProvider()
        try {
            if (selKey.isConnectable) {
                if (!flow.channel.finishConnect()) return
                flow.connected = true
                sendSynAck(flow)
                updateTcpInterestOps(flow)
            }
            if (selKey.isValid && selKey.isWritable && flow.connected) {
                while (flow.outboundQueue.isNotEmpty()) {
                    val head = flow.outboundQueue.peekFirst() ?: break
                    flow.channel.write(head)
                    if (head.hasRemaining()) break
                    flow.outboundQueue.removeFirst()
                }
                flushHalfCloseIfReady(flow)
                updateTcpInterestOps(flow)
            }
            if (selKey.isValid && selKey.isReadable && flow.connected) {
                val readBuf = ByteBuffer.allocate(TCP_READ_CHUNK_SIZE)
                val read = flow.channel.read(readBuf)
                if (read > 0) {
                    val data = ByteArray(read)
                    readBuf.flip()
                    readBuf.get(data)
                    val pkt = Ipv4TcpSniInspector.buildTcpSegment(
                        srcIp = flow.dstIpBytes,
                        dstIp = flow.srcIpBytes,
                        srcPort = flow.key.dstPort,
                        dstPort = flow.key.srcPort,
                        seqNum = flow.serverSeq,
                        ackNum = flow.clientNextSeq,
                        flags = Ipv4TcpSniInspector.TCP_FLAG_PSH or Ipv4TcpSniInspector.TCP_FLAG_ACK,
                        payload = data,
                    )
                    flow.serverSeq = (flow.serverSeq + read.toLong()) and 0xFFFF_FFFFL
                    writeTunPacket(pkt)
                } else if (read < 0) {
                    sendTcpControl(flow, Ipv4TcpSniInspector.TCP_FLAG_FIN or Ipv4TcpSniInspector.TCP_FLAG_ACK)
                    closeTcpFlow(flow.key)
                }
            }
        } catch (_: Exception) {
            if (!flow.connected) {
                writeRstForSyn(
                    flow.srcIpBytes,
                    flow.dstIpBytes,
                    flow.key.srcPort,
                    flow.key.dstPort,
                    (flow.clientNextSeq - 1L) and 0xFFFF_FFFFL,
                )
            } else {
                sendTcpControl(flow, Ipv4TcpSniInspector.TCP_FLAG_RST or Ipv4TcpSniInspector.TCP_FLAG_ACK)
            }
            closeTcpFlow(flow.key)
        }
    }

    private fun enqueueTcpOutbound(flow: TcpFlow, data: ByteArray) {
        if (data.isEmpty()) return
        flow.outboundQueue.addLast(ByteBuffer.wrap(data))
        updateTcpInterestOps(flow)
    }

    private fun flushHalfCloseIfReady(flow: TcpFlow) {
        if (flow.connected && flow.clientFinReceived && !flow.outputShutDown && flow.outboundQueue.isEmpty()) {
            flow.outputShutDown = true
            runCatching { flow.channel.shutdownOutput() }
        }
    }

    private fun updateTcpInterestOps(flow: TcpFlow) {
        if (!flow.selectionKey.isValid) return
        var ops = if (flow.connected) SelectionKey.OP_READ else SelectionKey.OP_CONNECT
        if (flow.connected && flow.outboundQueue.isNotEmpty()) {
            ops = ops or SelectionKey.OP_WRITE
        }
        flow.selectionKey.interestOps(ops)
    }

    private fun sendSynAck(flow: TcpFlow) {
        val pkt = Ipv4TcpSniInspector.buildTcpSegment(
            srcIp = flow.dstIpBytes,
            dstIp = flow.srcIpBytes,
            srcPort = flow.key.dstPort,
            dstPort = flow.key.srcPort,
            seqNum = flow.initialServerSeq,
            ackNum = flow.clientNextSeq,
            flags = Ipv4TcpSniInspector.TCP_FLAG_SYN or Ipv4TcpSniInspector.TCP_FLAG_ACK,
            payload = ByteArray(0),
        )
        writeTunPacket(pkt)
    }

    private fun sendTcpControl(flow: TcpFlow, flags: Int) {
        val pkt = Ipv4TcpSniInspector.buildTcpSegment(
            srcIp = flow.dstIpBytes,
            dstIp = flow.srcIpBytes,
            srcPort = flow.key.dstPort,
            dstPort = flow.key.srcPort,
            seqNum = flow.serverSeq,
            ackNum = flow.clientNextSeq,
            flags = flags,
            payload = ByteArray(0),
        )
        writeTunPacket(pkt)
    }

    private fun writeRstForSyn(
        srcIpBytes: ByteArray,
        dstIpBytes: ByteArray,
        srcPort: Int,
        dstPort: Int,
        clientSynSeq: Long,
    ) {
        val pkt = Ipv4TcpSniInspector.buildTcpSegment(
            srcIp = dstIpBytes,
            dstIp = srcIpBytes,
            srcPort = dstPort,
            dstPort = srcPort,
            seqNum = 0L,
            ackNum = (clientSynSeq + 1L) and 0xFFFF_FFFFL,
            flags = Ipv4TcpSniInspector.TCP_FLAG_RST or Ipv4TcpSniInspector.TCP_FLAG_ACK,
            payload = ByteArray(0),
        )
        writeTunPacket(pkt)
    }

    private fun handleIncomingUdpPacket(sel: Selector, packet: ByteArray) {
        if (packet.size < 28) return
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || packet.size < ihl + 8) return
        val ipTotalLen = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        if (ipTotalLen < ihl + 8 || ipTotalLen > packet.size) return
        val udpLen = ((packet[ihl + 4].toInt() and 0xFF) shl 8) or (packet[ihl + 5].toInt() and 0xFF)
        if (udpLen < 8 || ihl + udpLen > ipTotalLen) return

        val payloadOffset = ihl + 8
        val payloadLen = udpLen - 8
        val key = FlowKey(
            srcIpInt = readInt32(packet, 12),
            srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF),
            dstIpInt = readInt32(packet, 16),
            dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF),
        )

        val flow = udpFlows[key] ?: openUdpFlow(
            sel = sel,
            key = key,
            srcIpBytes = packet.copyOfRange(12, 16),
            dstIpBytes = packet.copyOfRange(16, 20),
        ) ?: return

        flow.lastActivityMs = elapsedMsProvider()
        if (payloadLen > 0) {
            runCatching {
                flow.channel.write(ByteBuffer.wrap(packet, payloadOffset, payloadLen))
            }.onFailure {
                closeUdpFlow(key)
            }
        }
    }

    private fun openUdpFlow(
        sel: Selector,
        key: FlowKey,
        srcIpBytes: ByteArray,
        dstIpBytes: ByteArray,
    ): UdpFlow? {
        if (udpFlows.size >= maxUdpSessions) {
            val oldest = udpFlows.values.minByOrNull { it.lastActivityMs }
            if (oldest != null) closeUdpFlow(oldest.key)
        }
        return runCatching {
            val channel = DatagramChannel.open().apply {
                configureBlocking(false)
                if (!protectDatagram(socket())) {
                    close()
                    return null
                }
                connect(InetSocketAddress(InetAddress.getByAddress(dstIpBytes), key.dstPort))
            }
            val selKey = channel.register(sel, SelectionKey.OP_READ)
            UdpFlow(
                key = key,
                srcIpBytes = srcIpBytes,
                dstIpBytes = dstIpBytes,
                channel = channel,
                selectionKey = selKey,
                lastActivityMs = elapsedMsProvider(),
            ).also {
                selKey.attach(it)
                udpFlows[key] = it
            }
        }.getOrNull()
    }

    private fun handleUdpSelectionKey(selKey: SelectionKey, flow: UdpFlow) {
        if (!selKey.isReadable) return
        val readBuf = ByteBuffer.allocate(UDP_READ_BUFFER_SIZE)
        try {
            val read = flow.channel.read(readBuf)
            if (read <= 0) return
            flow.lastActivityMs = elapsedMsProvider()
            val payload = ByteArray(read)
            readBuf.flip()
            readBuf.get(payload)
            val responsePkt = buildUdpPacketToClient(
                srcIpBytes = flow.dstIpBytes,
                dstIpBytes = flow.srcIpBytes,
                srcPort = flow.key.dstPort,
                dstPort = flow.key.srcPort,
                payload = payload,
            )
            writeTunPacket(responsePkt)
        } catch (_: Exception) {
            closeUdpFlow(flow.key)
        }
    }

    private fun buildUdpPacketToClient(
        srcIpBytes: ByteArray,
        dstIpBytes: ByteArray,
        srcPort: Int,
        dstPort: Int,
        payload: ByteArray,
    ): ByteArray {
        val ipHeaderLen = 20
        val udpLen = 8 + payload.size
        val totalLen = ipHeaderLen + udpLen
        val pkt = ByteArray(totalLen)
        pkt[0] = 0x45
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[6] = 0x40
        pkt[8] = 64
        pkt[9] = PROTOCOL_UDP.toByte()
        System.arraycopy(srcIpBytes, 0, pkt, 12, 4)
        System.arraycopy(dstIpBytes, 0, pkt, 16, 4)
        val checksum = Ipv4UdpPacketProcessor.computeIpv4Checksum(pkt, 0, ipHeaderLen)
        pkt[10] = ((checksum ushr 8) and 0xFF).toByte()
        pkt[11] = (checksum and 0xFF).toByte()
        pkt[20] = ((srcPort ushr 8) and 0xFF).toByte()
        pkt[21] = (srcPort and 0xFF).toByte()
        pkt[22] = ((dstPort ushr 8) and 0xFF).toByte()
        pkt[23] = (dstPort and 0xFF).toByte()
        pkt[24] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[25] = (udpLen and 0xFF).toByte()
        System.arraycopy(payload, 0, pkt, 28, payload.size)
        return pkt
    }

    private fun sweepIdleFlows(nowMs: Long) {
        val expiredTcp = tcpFlows.values
            .filter { nowMs - it.lastActivityMs >= TCP_IDLE_TIMEOUT_MS }
            .map { it.key }
        expiredTcp.forEach { closeTcpFlow(it) }

        val expiredUdp = udpFlows.values
            .filter { nowMs - it.lastActivityMs >= UDP_IDLE_TIMEOUT_MS }
            .map { it.key }
        expiredUdp.forEach { closeUdpFlow(it) }
    }

    private fun closeTcpFlow(key: FlowKey) {
        tcpFlows.remove(key)?.let { flow ->
            runCatching { flow.selectionKey.cancel() }
            runCatching { flow.channel.close() }
        }
    }

    private fun closeUdpFlow(key: FlowKey) {
        udpFlows.remove(key)?.let { flow ->
            runCatching { flow.selectionKey.cancel() }
            runCatching { flow.channel.close() }
        }
    }

    private fun closeAllFlows() {
        tcpFlows.keys.toList().forEach { closeTcpFlow(it) }
        udpFlows.keys.toList().forEach { closeUdpFlow(it) }
    }

    private fun readInt32(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)

    companion object {
        const val DEFAULT_MAX_TCP_SESSIONS = 256
        const val DEFAULT_MAX_UDP_SESSIONS = 128
        private const val PROTOCOL_UDP = 17
        private const val TLS_HANDSHAKE_CONTENT_TYPE = 0x16
        private const val MAX_SNI_REASSEMBLY_BYTES = 4_096
        private const val TCP_READ_CHUNK_SIZE = 1_360
        private const val UDP_READ_BUFFER_SIZE = 1_472
        private const val SELECTOR_TIMEOUT_MS = 250L
        private const val IDLE_SWEEP_INTERVAL_MS = 5_000L
        private const val TCP_IDLE_TIMEOUT_MS = 60_000L
        private const val UDP_IDLE_TIMEOUT_MS = 30_000L
    }
}

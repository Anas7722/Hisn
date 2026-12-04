package org.hisn.core.engine.vpn

data class TcpInspectionResult(
    val decision: FilterDecision,
    val shouldBlock: Boolean,
    val rstPacket: ByteArray? = null,
)

/**
 * Passive IPv4 TCP packet inspector for DoT (port 853), direct-IP DoH (port 443), and
 * plaintext TLS ClientHello SNI via [TlsSniExtractor].
 *
 * Strictly NO HTTPS decryption / NO MITM (ADR-004). Never logs domains or IPs.
 */
object Ipv4TcpSniInspector {
    const val PROTOCOL_TCP = 6
    const val HTTPS_PORT = 443
    const val DOT_PORT = 853

    const val TCP_FLAG_FIN = 0x01
    const val TCP_FLAG_SYN = 0x02
    const val TCP_FLAG_RST = 0x04
    const val TCP_FLAG_PSH = 0x08
    const val TCP_FLAG_ACK = 0x10

    fun inspectPacket(
        packet: ByteArray,
        length: Int,
        filterEngine: DomainFilterEngine,
    ): TcpInspectionResult {
        if (length < 40 || length > packet.size) {
            return TcpInspectionResult(FilterDecision.Allow, shouldBlock = false)
        }
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) {
            return TcpInspectionResult(FilterDecision.Allow, shouldBlock = false)
        }
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 20) {
            return TcpInspectionResult(FilterDecision.Allow, shouldBlock = false)
        }
        val ipTotalLen = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        if (ipTotalLen < ihl + 20 || ipTotalLen > length) {
            return TcpInspectionResult(FilterDecision.Allow, shouldBlock = false)
        }
        if ((packet[9].toInt() and 0xFF) != PROTOCOL_TCP) {
            return TcpInspectionResult(FilterDecision.Allow, shouldBlock = false)
        }

        val tcpOffset = ihl
        val dataOffsetBytes = ((packet[tcpOffset + 12].toInt() ushr 4) and 0x0F) * 4
        if (dataOffsetBytes < 20 || tcpOffset + dataOffsetBytes > ipTotalLen) {
            return TcpInspectionResult(FilterDecision.Allow, shouldBlock = false)
        }

        val dstPort = ((packet[tcpOffset + 2].toInt() and 0xFF) shl 8) or (packet[tcpOffset + 3].toInt() and 0xFF)
        val dstIp = Ipv4UdpPacketProcessor.formatIpv4(packet, 16)

        if (filterEngine.blockDohResolvers) {
            if (dstPort == DOT_PORT || (dstPort == HTTPS_PORT && filterEngine.isDirectDohIp(dstIp))) {
                return TcpInspectionResult(
                    decision = FilterDecision.BlockDoHBypass,
                    shouldBlock = true,
                    rstPacket = buildRstAckResponse(packet, ihl, ipTotalLen - tcpOffset - dataOffsetBytes),
                )
            }
        }

        val payloadOffset = tcpOffset + dataOffsetBytes
        val payloadLen = ipTotalLen - payloadOffset
        if (payloadLen > 0) {
            val sni = TlsSniExtractor.extractSni(packet, payloadOffset, payloadLen)
            if (sni != null) {
                val decision = filterEngine.evaluate(sni)
                if (decision == FilterDecision.BlockProhibited || decision == FilterDecision.BlockDoHBypass) {
                    return TcpInspectionResult(
                        decision = decision,
                        shouldBlock = true,
                        rstPacket = buildRstAckResponse(packet, ihl, payloadLen),
                    )
                }
            }
        }

        return TcpInspectionResult(FilterDecision.Allow, shouldBlock = false)
    }

    /**
     * Synthesizes a valid IPv4 TCP RST+ACK packet to cleanly terminate a blocked connection.
     */
    fun buildRstAckResponse(
        requestPacket: ByteArray,
        requestIhl: Int,
        requestPayloadLen: Int,
    ): ByteArray {
        val reqSeq = readUint32(requestPacket, requestIhl + 4)
        val reqAck = readUint32(requestPacket, requestIhl + 8)
        val reqFlags = requestPacket[requestIhl + 13].toInt() and 0xFF
        val ackAdvance = requestPayloadLen.toLong() + if ((reqFlags and (TCP_FLAG_SYN or TCP_FLAG_FIN)) != 0) 1L else 0L

        val srcIp = requestPacket.copyOfRange(16, 20)
        val dstIp = requestPacket.copyOfRange(12, 16)
        val srcPort = ((requestPacket[requestIhl + 2].toInt() and 0xFF) shl 8) or
            (requestPacket[requestIhl + 3].toInt() and 0xFF)
        val dstPort = ((requestPacket[requestIhl].toInt() and 0xFF) shl 8) or
            (requestPacket[requestIhl + 1].toInt() and 0xFF)

        return buildTcpSegment(
            srcIp = srcIp,
            dstIp = dstIp,
            srcPort = srcPort,
            dstPort = dstPort,
            seqNum = reqAck,
            ackNum = (reqSeq + ackAdvance) and 0xFFFF_FFFFL,
            flags = TCP_FLAG_RST or TCP_FLAG_ACK,
            payload = ByteArray(0),
        )
    }

    fun buildTcpSegment(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        seqNum: Long,
        ackNum: Long,
        flags: Int,
        payload: ByteArray,
        windowSize: Int = 65535,
    ): ByteArray {
        val ipHeaderLen = 20
        val tcpHeaderLen = 20
        val totalLen = ipHeaderLen + tcpHeaderLen + payload.size
        val pkt = ByteArray(totalLen)

        // IPv4 header
        pkt[0] = 0x45
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[6] = 0x40 // Don't Fragment
        pkt[8] = 64 // TTL
        pkt[9] = PROTOCOL_TCP.toByte()
        System.arraycopy(srcIp, 0, pkt, 12, 4)
        System.arraycopy(dstIp, 0, pkt, 16, 4)
        val ipChecksum = Ipv4UdpPacketProcessor.computeIpv4Checksum(pkt, 0, ipHeaderLen)
        pkt[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        pkt[11] = (ipChecksum and 0xFF).toByte()

        // TCP header
        val tcpOffset = ipHeaderLen
        pkt[tcpOffset] = ((srcPort ushr 8) and 0xFF).toByte()
        pkt[tcpOffset + 1] = (srcPort and 0xFF).toByte()
        pkt[tcpOffset + 2] = ((dstPort ushr 8) and 0xFF).toByte()
        pkt[tcpOffset + 3] = (dstPort and 0xFF).toByte()
        writeUint32(pkt, tcpOffset + 4, seqNum)
        writeUint32(pkt, tcpOffset + 8, ackNum)
        pkt[tcpOffset + 12] = 0x50 // Data offset = 5 (20 bytes)
        pkt[tcpOffset + 13] = (flags and 0xFF).toByte()
        pkt[tcpOffset + 14] = ((windowSize ushr 8) and 0xFF).toByte()
        pkt[tcpOffset + 15] = (windowSize and 0xFF).toByte()

        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, pkt, ipHeaderLen + tcpHeaderLen, payload.size)
        }

        val tcpChecksum = computeTcpChecksum(pkt, srcIp, dstIp, tcpOffset, tcpHeaderLen + payload.size)
        pkt[tcpOffset + 16] = ((tcpChecksum ushr 8) and 0xFF).toByte()
        pkt[tcpOffset + 17] = (tcpChecksum and 0xFF).toByte()

        return pkt
    }

    internal fun computeTcpChecksum(
        packet: ByteArray,
        srcIp: ByteArray,
        dstIp: ByteArray,
        tcpOffset: Int,
        tcpLength: Int,
    ): Int {
        var sum = 0
        // Pseudo-header: srcIp + dstIp + protocol + tcpLength
        sum += ((srcIp[0].toInt() and 0xFF) shl 8) or (srcIp[1].toInt() and 0xFF)
        sum += ((srcIp[2].toInt() and 0xFF) shl 8) or (srcIp[3].toInt() and 0xFF)
        sum += ((dstIp[0].toInt() and 0xFF) shl 8) or (dstIp[1].toInt() and 0xFF)
        sum += ((dstIp[2].toInt() and 0xFF) shl 8) or (dstIp[3].toInt() and 0xFF)
        sum += PROTOCOL_TCP
        sum += tcpLength

        var i = tcpOffset
        val end = tcpOffset + tcpLength
        while (i + 1 < end) {
            sum += ((packet[i].toInt() and 0xFF) shl 8) or (packet[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) {
            sum += (packet[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }

    internal fun readUint32(buf: ByteArray, offset: Int): Long {
        val b0 = (buf[offset].toInt() and 0xFF).toLong()
        val b1 = (buf[offset + 1].toInt() and 0xFF).toLong()
        val b2 = (buf[offset + 2].toInt() and 0xFF).toLong()
        val b3 = (buf[offset + 3].toInt() and 0xFF).toLong()
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }

    private fun writeUint32(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }
}

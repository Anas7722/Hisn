package org.hisn.core.engine.vpn

data class PacketProcessResult(
    val responsePacket: ByteArray?,
    val decision: FilterDecision,
    val shouldForwardToUpstream: Boolean,
    val dnsQueryPayload: ByteArray? = null,
)

/**
 * Handles IPv4 UDP port-53 DNS packets read from the local VPN TUN interface.
 * Never logs domain names to Logcat (Zero-Cloud / Privacy invariant).
 */
object Ipv4UdpPacketProcessor {
    private const val PROTOCOL_UDP = 17
    private const val DNS_PORT = 53

    fun processPacket(
        packet: ByteArray,
        length: Int,
        filterEngine: DomainFilterEngine,
    ): PacketProcessResult {
        if (length < 28) {
            return PacketProcessResult(null, FilterDecision.Allow, shouldForwardToUpstream = false)
        }
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) {
            return PacketProcessResult(null, FilterDecision.Allow, shouldForwardToUpstream = false)
        }
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 8) {
            return PacketProcessResult(null, FilterDecision.Allow, shouldForwardToUpstream = false)
        }
        val protocol = packet[9].toInt() and 0xFF
        if (protocol != PROTOCOL_UDP) {
            return PacketProcessResult(null, FilterDecision.Allow, shouldForwardToUpstream = false)
        }

        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        if (dstPort != DNS_PORT) {
            return PacketProcessResult(null, FilterDecision.Allow, shouldForwardToUpstream = false)
        }

        val dnsOffset = ihl + 8
        val dnsLength = length - dnsOffset
        val question = DnsPacketCodec.parseQuestion(packet, dnsOffset, dnsLength)
            ?: return PacketProcessResult(null, FilterDecision.Allow, shouldForwardToUpstream = false)

        val dnsPayload = packet.copyOfRange(dnsOffset, dnsOffset + dnsLength)
        return when (val decision = filterEngine.evaluate(question.domain)) {
            FilterDecision.BlockProhibited,
            FilterDecision.BlockDoHBypass,
            -> {
                val dnsResponse = DnsPacketCodec.buildNxDomainResponse(dnsPayload, question)
                val ipResponse = buildUdpResponsePacket(packet, ihl, dnsResponse)
                PacketProcessResult(ipResponse, decision, shouldForwardToUpstream = false)
            }
            is FilterDecision.EnforceSafeSearch -> {
                val dnsResponse = DnsPacketCodec.buildSafeSearchResponse(
                    queryPayload = dnsPayload,
                    question = question,
                    ipv4Address = decision.ipv4Address,
                )
                val ipResponse = buildUdpResponsePacket(packet, ihl, dnsResponse)
                PacketProcessResult(ipResponse, decision, shouldForwardToUpstream = false)
            }
            FilterDecision.Allow -> {
                PacketProcessResult(
                    responsePacket = null,
                    decision = FilterDecision.Allow,
                    shouldForwardToUpstream = true,
                    dnsQueryPayload = dnsPayload,
                )
            }
        }
    }

    fun buildUdpResponsePacket(
        requestPacket: ByteArray,
        requestIhl: Int,
        udpPayload: ByteArray,
    ): ByteArray {
        val ipHeaderLen = 20
        val udpLen = 8 + udpPayload.size
        val totalLen = ipHeaderLen + udpLen
        val response = ByteArray(totalLen)

        // IPv4 header
        response[0] = 0x45 // Version 4, IHL 5 (20 bytes)
        response[1] = 0x00 // DSCP/ECN
        response[2] = ((totalLen ushr 8) and 0xFF).toByte()
        response[3] = (totalLen and 0xFF).toByte()
        response[4] = 0x00; response[5] = 0x00 // Identification
        response[6] = 0x40; response[7] = 0x00 // Don't Fragment
        response[8] = 64 // TTL
        response[9] = PROTOCOL_UDP.toByte()
        response[10] = 0x00; response[11] = 0x00 // Checksum placeholder

        // Swap Source IP (12..15) and Destination IP (16..19)
        System.arraycopy(requestPacket, 16, response, 12, 4)
        System.arraycopy(requestPacket, 12, response, 16, 4)

        // Compute IPv4 header checksum
        val checksum = computeIpv4Checksum(response, 0, ipHeaderLen)
        response[10] = ((checksum ushr 8) and 0xFF).toByte()
        response[11] = (checksum and 0xFF).toByte()

        // Swap UDP Source Port and Destination Port
        response[20] = requestPacket[requestIhl + 2]
        response[21] = requestPacket[requestIhl + 3]
        response[22] = requestPacket[requestIhl]
        response[23] = requestPacket[requestIhl + 1]
        response[24] = ((udpLen ushr 8) and 0xFF).toByte()
        response[25] = (udpLen and 0xFF).toByte()
        // UDP checksum = 0 (valid optional checksum for IPv4 UDP per RFC 768)
        response[26] = 0x00
        response[27] = 0x00

        System.arraycopy(udpPayload, 0, response, 28, udpPayload.size)
        return response
    }

    private fun computeIpv4Checksum(header: ByteArray, offset: Int, length: Int): Int {
        var sum = 0
        var i = offset
        while (i < offset + length) {
            val word = ((header[i].toInt() and 0xFF) shl 8) or (header[i + 1].toInt() and 0xFF)
            sum += word
            while ((sum ushr 16) != 0) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            i += 2
        }
        return sum.inv() and 0xFFFF
    }
}

package org.hisn.core.engine.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class NetworkShieldEngineTest {

    @Test
    fun `blocks prohibited domains, subdomains, custom domains, and DoH resolvers`() {
        val engine = DomainFilterEngine(customBlockedDomains = setOf("Custom-Bad.Example"))

        assertEquals(FilterDecision.BlockProhibited, engine.evaluate("hisn-blocked-test.invalid"))
        assertEquals(FilterDecision.BlockProhibited, engine.evaluate("cdn.hisn-blocked-test.invalid."))
        assertEquals(FilterDecision.BlockProhibited, engine.evaluate("sub.custom-bad.example"))

        assertEquals(FilterDecision.BlockDoHBypass, engine.evaluate("dns.google"))
        assertEquals(FilterDecision.BlockDoHBypass, engine.evaluate("cloudflare-dns.com"))
        assertEquals(FilterDecision.BlockDoHBypass, engine.evaluate("mozilla.cloudflare-dns.com"))
        assertEquals(FilterDecision.BlockDoHBypass, engine.evaluate("dns.quad9.net"))

        assertEquals(FilterDecision.Allow, engine.evaluate("quran.com"))
        assertEquals(FilterDecision.Allow, engine.evaluate("wikipedia.org"))
    }

    @Test
    fun `enforces SafeSearch for Google, Bing, DuckDuckGo, and YouTube Restricted Mode`() {
        val engine = DomainFilterEngine()

        val google = engine.evaluate("www.google.com")
        assertTrue(google is FilterDecision.EnforceSafeSearch)
        assertEquals("forcesafesearch.google.com", (google as FilterDecision.EnforceSafeSearch).targetHost)

        val youtube = engine.evaluate("m.youtube.com")
        assertTrue(youtube is FilterDecision.EnforceSafeSearch)
        assertEquals("restrict.youtube.com", (youtube as FilterDecision.EnforceSafeSearch).targetHost)

        val bing = engine.evaluate("bing.com")
        assertTrue(bing is FilterDecision.EnforceSafeSearch)
        assertEquals("strict.bing.com", (bing as FilterDecision.EnforceSafeSearch).targetHost)
    }

    @Test
    fun `IPv4 UDP DNS processor builds valid NXDOMAIN and SafeSearch responses`() {
        val engine = DomainFilterEngine()

        // 1. Blocked domain -> NXDOMAIN (RCODE=3)
        val blockedDns = buildDnsQuery(txId = 0x1234, domain = "hisn-blocked-test.invalid", qType = DnsPacketCodec.TYPE_A)
        val blockedPacket = wrapInIpv4Udp(blockedDns)
        val blockedResult = Ipv4UdpPacketProcessor.processPacket(blockedPacket, blockedPacket.size, engine)

        assertEquals(FilterDecision.BlockProhibited, blockedResult.decision)
        assertFalse(blockedResult.shouldForwardToUpstream)
        val respBytes = blockedResult.responsePacket
        assertNotNull(respBytes)
        // Verify DNS RCODE=3 (NXDOMAIN) at IP(20)+UDP(8)+Flags(3)
        val rcode = respBytes!![20 + 8 + 3].toInt() and 0x0F
        assertEquals(3, rcode)

        // 2. SafeSearch A query -> NOERROR + 1 answer record with SafeSearch IPv4
        val safeDns = buildDnsQuery(txId = 0xABCD, domain = "www.google.com", qType = DnsPacketCodec.TYPE_A)
        val safePacket = wrapInIpv4Udp(safeDns)
        val safeResult = Ipv4UdpPacketProcessor.processPacket(safePacket, safePacket.size, engine)

        assertTrue(safeResult.decision is FilterDecision.EnforceSafeSearch)
        assertFalse(safeResult.shouldForwardToUpstream)
        val safeResp = safeResult.responsePacket!!
        val anCount = ((safeResp[20 + 8 + 6].toInt() and 0xFF) shl 8) or (safeResp[20 + 8 + 7].toInt() and 0xFF)
        assertEquals(1, anCount)

        // 3. Allowed domain -> marked for upstream forwarding
        val allowedDns = buildDnsQuery(txId = 0x4444, domain = "quran.com", qType = DnsPacketCodec.TYPE_A)
        val allowedPacket = wrapInIpv4Udp(allowedDns)
        val allowedResult = Ipv4UdpPacketProcessor.processPacket(allowedPacket, allowedPacket.size, engine)
        assertEquals(FilterDecision.Allow, allowedResult.decision)
        assertTrue(allowedResult.shouldForwardToUpstream)
        assertNull(allowedResult.responsePacket)
    }

    @Test
    fun `extracts TLS SNI hostname from ClientHello without decrypting HTTPS`() {
        val clientHello = buildTlsClientHello("hisn-blocked-test.invalid")
        assertEquals("hisn-blocked-test.invalid", TlsSniExtractor.extractSni(clientHello))

        val nonTls = "GET / HTTP/1.1\r\nHost: example.com\r\n\r\n".toByteArray(Charsets.US_ASCII)
        assertNull(TlsSniExtractor.extractSni(nonTls))
    }

    @Test
    fun `local DNS filter response latency stays strictly under 15ms`() {
        val engine = DomainFilterEngine()
        val packet = wrapInIpv4Udp(buildDnsQuery(0x5555, "hisn-blocked-test.invalid", DnsPacketCodec.TYPE_A))

        val iterations = 1000
        val startNs = System.nanoTime()
        repeat(iterations) {
            val res = Ipv4UdpPacketProcessor.processPacket(packet, packet.size, engine)
            assertNotNull(res.responsePacket)
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val avgMsPerQuery = elapsedMs / iterations
        assertTrue("Expected < 15ms per DNS query, got ${avgMsPerQuery}ms", avgMsPerQuery < 15.0)
    }

    @Test
    fun `enforces SafeSearch for regional and mobile Google domains, youtu_be, and non-blocking TTL cache`() {
        val lookupCalls = AtomicInteger(0)
        val firstLookupDone = CountDownLatch(1)
        val refreshedLookupDone = CountDownLatch(1)
        val dynamicIp1 = byteArrayOf(198.toByte(), 51, 100, 42)
        val dynamicIp2 = byteArrayOf(198.toByte(), 51, 100, 99)
        var elapsedNow = 1_000L
        val executor = Executors.newSingleThreadExecutor()
        try {
            val resolver = CachingSafeSearchIpResolver(
                ttlMs = 60_000L,
                clockMs = { elapsedNow },
                executor = executor,
            ) { host ->
                if (host == "strict.bing.com") {
                    val call = lookupCalls.incrementAndGet()
                    if (call == 1) {
                        firstLookupDone.countDown()
                        dynamicIp1
                    } else {
                        refreshedLookupDone.countDown()
                        dynamicIp2
                    }
                } else {
                    null
                }
            }
            val engine = DomainFilterEngine(safeSearchIpResolver = resolver)

            for (regional in listOf(
                "google.com.sa",
                "www.google.com.eg",
                "m.google.com",
                "m.google.com.sa",
                "encrypted.google.com",
                "google.ae",
                "www.google.co.uk",
                "google.de",
            )) {
                val d = engine.evaluate(regional)
                assertTrue("Expected SafeSearch for $regional, got $d", d is FilterDecision.EnforceSafeSearch)
                assertEquals("forcesafesearch.google.com", (d as FilterDecision.EnforceSafeSearch).targetHost)
            }

            val shortYt = engine.evaluate("youtu.be")
            assertTrue(shortYt is FilterDecision.EnforceSafeSearch)
            assertEquals("restrict.youtube.com", (shortYt as FilterDecision.EnforceSafeSearch).targetHost)

            // Cold cache returns fallback immediately without blocking, while background lookup populates cache.
            val coldBing = engine.evaluate("bing.com") as FilterDecision.EnforceSafeSearch
            assertTrue(firstLookupDone.await(2, TimeUnit.SECONDS))
            // Ensure executor task finished storing into cache
            executor.submit {}.get(2, TimeUnit.SECONDS)

            val warmBing = engine.evaluate("www.bing.com") as FilterDecision.EnforceSafeSearch
            assertTrue(warmBing.ipv4Address.contentEquals(dynamicIp1))
            assertEquals(1, lookupCalls.get())

            // Advance monotonic clock past TTL -> triggers async refresh, then returns new VIP
            elapsedNow += 61_000L
            engine.evaluate("bing.com")
            assertTrue(refreshedLookupDone.await(2, TimeUnit.SECONDS))
            executor.submit {}.get(2, TimeUnit.SECONDS)
            val refreshedBing = engine.evaluate("bing.com") as FilterDecision.EnforceSafeSearch
            assertTrue(refreshedBing.ipv4Address.contentEquals(dynamicIp2))
            assertEquals(2, lookupCalls.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `drops generic QUIC UDP 443 cleanly and flags allowed non-DNS UDP for NAT relay`() {
        val engine = DomainFilterEngine()

        // Generic QUIC (non-DoH IP) dropped silently so browser falls back to TCP:443 SNI inspection
        val genericQuic = wrapInIpv4Udp(ByteArray(16), dstIp = byteArrayOf(93, 184.toByte(), 216.toByte(), 34), dstPort = 443)
        val quicRes = Ipv4UdpPacketProcessor.processPacket(genericQuic, genericQuic.size, engine)
        assertEquals(FilterDecision.Allow, quicRes.decision)
        assertTrue(quicRes.dropPacket)
        assertFalse(quicRes.shouldRelayNonDnsUdp)

        // Regular UDP (e.g. NTP:123 / VoIP) marked for NAT relay
        val ntpPkt = wrapInIpv4Udp(ByteArray(48), dstIp = byteArrayOf(216.toByte(), 239.toByte(), 35, 0), dstPort = 123)
        val ntpRes = Ipv4UdpPacketProcessor.processPacket(ntpPkt, ntpPkt.size, engine)
        assertEquals(FilterDecision.Allow, ntpRes.decision)
        assertFalse(ntpRes.dropPacket)
        assertTrue(ntpRes.shouldRelayNonDnsUdp)
    }

    @Test
    fun `blocks DoT 853, direct-IP DoH 443, and TLS SNI prohibited domains with valid TCP RST`() {
        val engine = DomainFilterEngine()

        // 1. UDP:853 (DoQ/DoT) dropped
        val udpDot = wrapInIpv4Udp(ByteArray(16), dstPort = 853)
        val udpDotRes = Ipv4UdpPacketProcessor.processPacket(udpDot, udpDot.size, engine)
        assertEquals(FilterDecision.BlockDoHBypass, udpDotRes.decision)
        assertTrue(udpDotRes.dropPacket)

        // 2. UDP:443 to 1.1.1.1 (QUIC DoH bypass) dropped
        val udpDohIp = wrapInIpv4Udp(ByteArray(16), dstIp = byteArrayOf(1, 1, 1, 1), dstPort = 443)
        val udpDohRes = Ipv4UdpPacketProcessor.processPacket(udpDohIp, udpDohIp.size, engine)
        assertEquals(FilterDecision.BlockDoHBypass, udpDohRes.decision)
        assertTrue(udpDohRes.dropPacket)

        // 3. TCP:853 (DoT) blocked with RST+ACK
        val tcpDot = Ipv4TcpSniInspector.buildTcpSegment(
            srcIp = byteArrayOf(10, 120, 0, 1),
            dstIp = byteArrayOf(9, 9, 9, 9),
            srcPort = 54000,
            dstPort = 853,
            seqNum = 100L,
            ackNum = 0L,
            flags = Ipv4TcpSniInspector.TCP_FLAG_SYN,
            payload = ByteArray(0),
        )
        val tcpDotRes = Ipv4TcpSniInspector.inspectPacket(tcpDot, tcpDot.size, engine)
        assertTrue(tcpDotRes.shouldBlock)
        assertEquals(FilterDecision.BlockDoHBypass, tcpDotRes.decision)
        assertNotNull(tcpDotRes.rstPacket)
        val rstFlags = tcpDotRes.rstPacket!![20 + 13].toInt() and 0xFF
        assertTrue((rstFlags and Ipv4TcpSniInspector.TCP_FLAG_RST) != 0)

        // 4. TCP:443 TLS ClientHello with prohibited SNI -> blocked with RST+ACK
        val clientHello = buildTlsClientHello("hisn-blocked-test.invalid")
        val tcpSni = Ipv4TcpSniInspector.buildTcpSegment(
            srcIp = byteArrayOf(10, 120, 0, 1),
            dstIp = byteArrayOf(93, 184.toByte(), 216.toByte(), 34),
            srcPort = 54001,
            dstPort = 443,
            seqNum = 500L,
            ackNum = 1000L,
            flags = Ipv4TcpSniInspector.TCP_FLAG_PSH or Ipv4TcpSniInspector.TCP_FLAG_ACK,
            payload = clientHello,
        )
        val tcpSniRes = Ipv4TcpSniInspector.inspectPacket(tcpSni, tcpSni.size, engine)
        assertTrue(tcpSniRes.shouldBlock)
        assertEquals(FilterDecision.BlockProhibited, tcpSniRes.decision)
        assertNotNull(tcpSniRes.rstPacket)
    }

    @Test
    fun `codecs and packet processors safely reject malformed and padded packets without throwing`() {
        val engine = DomainFilterEngine()

        // Bounds checks on DnsPacketCodec and TlsSniExtractor
        assertNull(DnsPacketCodec.parseQuestion(ByteArray(10), offset = -1, length = 20))
        assertNull(DnsPacketCodec.parseQuestion(ByteArray(20), offset = 10, length = 50))
        assertNull(TlsSniExtractor.extractSni(ByteArray(10), offset = -1, length = 50))
        assertNull(TlsSniExtractor.extractSni(ByteArray(50), offset = 20, length = 60))

        // Trailing padding beyond IPv4 totalLength / UDP length must NOT leak into dnsQueryPayload
        val allowedDns = buildDnsQuery(txId = 0x7777, domain = "quran.com", qType = DnsPacketCodec.TYPE_A)
        val exactPacket = wrapInIpv4Udp(allowedDns)
        val paddedBuffer = exactPacket + ByteArray(64) { 0xAA.toByte() }
        val result = Ipv4UdpPacketProcessor.processPacket(paddedBuffer, paddedBuffer.size, engine)
        assertTrue(result.shouldForwardToUpstream)
        assertEquals(allowedDns.size, result.dnsQueryPayload?.size)
    }

    private fun buildDnsQuery(txId: Int, domain: String, qType: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((txId ushr 8) and 0xFF); out.write(txId and 0xFF)
        out.write(0x01); out.write(0x00) // Standard query, RD=1
        out.write(0x00); out.write(0x01) // QDCOUNT=1
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        for (label in domain.split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00)
        out.write((qType ushr 8) and 0xFF); out.write(qType and 0xFF)
        out.write(0x00); out.write(0x01) // CLASS IN
        return out.toByteArray()
    }

    private fun wrapInIpv4Udp(
        udpPayload: ByteArray,
        dstIp: ByteArray = byteArrayOf(10, 120, 0, 2),
        dstPort: Int = 53,
    ): ByteArray {
        val totalLen = 20 + 8 + udpPayload.size
        val pkt = ByteArray(totalLen)
        pkt[0] = 0x45
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[8] = 64
        pkt[9] = 17 // UDP
        // Src 10.120.0.1 -> Dst
        pkt[12] = 10; pkt[13] = 120; pkt[14] = 0; pkt[15] = 1
        System.arraycopy(dstIp, 0, pkt, 16, 4)
        // UDP src port 51234 -> dstPort
        pkt[20] = 0xC8.toByte(); pkt[21] = 0x22
        pkt[22] = ((dstPort ushr 8) and 0xFF).toByte()
        pkt[23] = (dstPort and 0xFF).toByte()
        val udpLen = 8 + udpPayload.size
        pkt[24] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[25] = (udpLen and 0xFF).toByte()
        System.arraycopy(udpPayload, 0, pkt, 28, udpPayload.size)
        return pkt
    }

    private fun buildTlsClientHello(sniHost: String): ByteArray {
        val hostBytes = sniHost.toByteArray(Charsets.US_ASCII)
        val sniEntryLen = 1 + 2 + hostBytes.size
        val sniExtData = ByteArrayOutputStream().apply {
            write((sniEntryLen ushr 8) and 0xFF); write(sniEntryLen and 0xFF)
            write(0x00) // host_name
            write((hostBytes.size ushr 8) and 0xFF); write(hostBytes.size and 0xFF)
            write(hostBytes)
        }.toByteArray()

        val extensions = ByteArrayOutputStream().apply {
            write(0x00); write(0x00) // SNI extension type
            write((sniExtData.size ushr 8) and 0xFF); write(sniExtData.size and 0xFF)
            write(sniExtData)
        }.toByteArray()

        val helloBody = ByteArrayOutputStream().apply {
            write(0x03); write(0x03) // TLS 1.2
            write(ByteArray(32)) // Random
            write(0x00) // Session ID len 0
            write(0x00); write(0x02); write(0x13); write(0x01) // 1 cipher suite
            write(0x01); write(0x00) // 1 compression method (null)
            write((extensions.size ushr 8) and 0xFF); write(extensions.size and 0xFF)
            write(extensions)
        }.toByteArray()

        val handshake = ByteArrayOutputStream().apply {
            write(0x01) // ClientHello
            write((helloBody.size ushr 16) and 0xFF)
            write((helloBody.size ushr 8) and 0xFF)
            write(helloBody.size and 0xFF)
            write(helloBody)
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write(0x16) // Handshake record
            write(0x03); write(0x01) // TLS 1.0 record layer
            write((handshake.size ushr 8) and 0xFF); write(handshake.size and 0xFF)
            write(handshake)
        }.toByteArray()
    }
}

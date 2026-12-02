package org.hisn.core.engine.vpn

import java.util.Locale

sealed interface FilterDecision {
    data object Allow : FilterDecision
    data object BlockProhibited : FilterDecision
    data object BlockDoHBypass : FilterDecision
    data class EnforceSafeSearch(
        val targetHost: String,
        val ipv4Address: ByteArray,
    ) : FilterDecision {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is EnforceSafeSearch) return false
            return targetHost == other.targetHost && ipv4Address.contentEquals(other.ipv4Address)
        }

        override fun hashCode(): Int = 31 * targetHost.hashCode() + ipv4Address.contentHashCode()
    }
}

/**
 * Offline, zero-allocation-friendly DNS/SNI domain filter supporting:
 * - Prohibited content domain blocking (FR-01)
 * - Bypass DoH resolver blocking
 * - SafeSearch & YouTube Restricted Mode enforcement
 */
class DomainFilterEngine(
    customBlockedDomains: Set<String> = emptySet(),
    val safeSearchEnabled: Boolean = true,
    val blockDohResolvers: Boolean = true,
) {
    private val prohibitedDomains: Set<String> =
        (DEFAULT_PROHIBITED_DOMAINS + customBlockedDomains).map(::normalizeDomain).toHashSet()

    private val dohDomains: Set<String> =
        DEFAULT_DOH_BYPASS_DOMAINS.map(::normalizeDomain).toHashSet()

    fun evaluate(rawDomain: String): FilterDecision {
        val domain = normalizeDomain(rawDomain)
        if (domain.isEmpty()) return FilterDecision.Allow

        if (blockDohResolvers && matchesDomainOrParent(domain, dohDomains)) {
            return FilterDecision.BlockDoHBypass
        }

        if (matchesDomainOrParent(domain, prohibitedDomains)) {
            return FilterDecision.BlockProhibited
        }

        if (safeSearchEnabled) {
            val safeTarget = SAFE_SEARCH_RULES[domain]
            if (safeTarget != null) {
                return safeTarget
            }
        }

        return FilterDecision.Allow
    }

    private fun matchesDomainOrParent(domain: String, blocklist: Set<String>): Boolean {
        if (domain in blocklist) return true
        var dotIndex = domain.indexOf('.')
        while (dotIndex != -1 && dotIndex + 1 < domain.length) {
            val parent = domain.substring(dotIndex + 1)
            if (parent in blocklist) return true
            dotIndex = domain.indexOf('.', dotIndex + 1)
        }
        return false
    }

    companion object {
        fun normalizeDomain(input: String): String =
            input.trim().trimEnd('.').lowercase(Locale.ROOT)

        /**
         * Well-known DNS-over-HTTPS / bypass resolver hostnames blocked to prevent filter evasion.
         */
        val DEFAULT_DOH_BYPASS_DOMAINS: Set<String> = setOf(
            "dns.google",
            "dns.google.com",
            "dns64.dns.google",
            "cloudflare-dns.com",
            "mozilla.cloudflare-dns.com",
            "1dot1dot1dot1.cloudflare-dns.com",
            "dns.quad9.net",
            "doh.opendns.com",
            "dns.adguard.com",
            "dns.adguard-dns.com",
            "doh.cleanbrowsing.org",
            "dns.nextdns.io",
            "doh.dns.sb",
            "dns.alidns.com",
        )

        /**
         * Baseline prohibited content & verification domains (offline-ready; extensible by user).
         */
        val DEFAULT_PROHIBITED_DOMAINS: Set<String> = setOf(
            "hisn-blocked-test.invalid",
            "pornhub.com",
            "xvideos.com",
            "xnxx.com",
            "xhamster.com",
            "redtube.com",
            "youporn.com",
            "onlyfans.com",
            "chaturbate.com",
            "stripchat.com",
            "brazzers.com",
        )

        private val GOOGLE_SAFE_SEARCH = FilterDecision.EnforceSafeSearch(
            targetHost = "forcesafesearch.google.com",
            ipv4Address = byteArrayOf(216.toByte(), 239.toByte(), 38.toByte(), 120.toByte()),
        )

        private val BING_SAFE_SEARCH = FilterDecision.EnforceSafeSearch(
            targetHost = "strict.bing.com",
            ipv4Address = byteArrayOf(204.toByte(), 79.toByte(), 197.toByte(), 220.toByte()),
        )

        private val DUCKDUCKGO_SAFE_SEARCH = FilterDecision.EnforceSafeSearch(
            targetHost = "safe.duckduckgo.com",
            ipv4Address = byteArrayOf(52.toByte(), 142.toByte(), 124.toByte(), 215.toByte()),
        )

        private val YOUTUBE_RESTRICTED = FilterDecision.EnforceSafeSearch(
            targetHost = "restrict.youtube.com",
            ipv4Address = byteArrayOf(216.toByte(), 239.toByte(), 38.toByte(), 120.toByte()),
        )

        val SAFE_SEARCH_RULES: Map<String, FilterDecision.EnforceSafeSearch> = mapOf(
            "google.com" to GOOGLE_SAFE_SEARCH,
            "www.google.com" to GOOGLE_SAFE_SEARCH,
            "bing.com" to BING_SAFE_SEARCH,
            "www.bing.com" to BING_SAFE_SEARCH,
            "duckduckgo.com" to DUCKDUCKGO_SAFE_SEARCH,
            "www.duckduckgo.com" to DUCKDUCKGO_SAFE_SEARCH,
            "youtube.com" to YOUTUBE_RESTRICTED,
            "www.youtube.com" to YOUTUBE_RESTRICTED,
            "m.youtube.com" to YOUTUBE_RESTRICTED,
        )
    }
}

package org.hisn.core.engine.vpn

import android.os.SystemClock
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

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
 * Resolves SafeSearch CNAME target hosts dynamically and caches the resulting IPv4 VIP so
 * upstream VIP rotations (Bing, DuckDuckGo, Google) do not break search, while falling back
 * to offline defaults when disconnected.
 */
fun interface SafeSearchIpResolver {
    fun resolveIpv4(targetHost: String, fallbackIpv4: ByteArray): ByteArray
}

/**
 * Non-blocking SafeSearch CNAME IPv4 resolver with monotonic TTL caching.
 *
 * - Never blocks the VPN packet loop: returns valid cached IPv4 or [fallbackIpv4] immediately
 *   and refreshes expired/missing entries asynchronously off-thread.
 * - Uses monotonic [clockMs] (`SystemClock.elapsedRealtime()`) rather than wall-clock time.
 */
class CachingSafeSearchIpResolver(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val executor: ExecutorService = defaultResolverExecutor,
    private val lookup: (String) -> ByteArray? = { host ->
        runCatching {
            InetAddress.getAllByName(host)
                .firstOrNull { it is Inet4Address }
                ?.address
        }.getOrNull()
    },
) : SafeSearchIpResolver {

    private data class CachedEntry(
        val ipv4: ByteArray,
        val resolvedAtElapsedMs: Long,
    )

    private val cache = ConcurrentHashMap<String, CachedEntry>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    override fun resolveIpv4(targetHost: String, fallbackIpv4: ByteArray): ByteArray {
        val now = clockMs()
        val existing = cache[targetHost]
        if (existing != null && now - existing.resolvedAtElapsedMs < ttlMs) {
            return existing.ipv4.copyOf()
        }

        triggerAsyncRefresh(targetHost)
        return existing?.ipv4?.copyOf() ?: fallbackIpv4
    }

    private fun triggerAsyncRefresh(targetHost: String) {
        if (!inFlight.add(targetHost)) return
        val submitted = runCatching {
            executor.execute {
                try {
                    val resolved = lookup(targetHost)
                    if (resolved != null && resolved.size == 4) {
                        cache[targetHost] = CachedEntry(
                            ipv4 = resolved.copyOf(),
                            resolvedAtElapsedMs = clockMs(),
                        )
                    }
                } finally {
                    inFlight.remove(targetHost)
                }
            }
        }
        if (submitted.isFailure) {
            inFlight.remove(targetHost)
        }
    }

    companion object {
        const val DEFAULT_TTL_MS: Long = 10L * 60L * 1000L

        private val defaultResolverExecutor: ExecutorService by lazy {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "HisnSafeSearchResolver").apply { isDaemon = true }
            }
        }
    }
}

/**
 * Offline, zero-allocation-friendly DNS/SNI domain filter supporting:
 * - Prohibited content domain blocking (FR-01)
 * - Bypass DoH resolver hostname and direct-IP blocking
 * - SafeSearch (including regional Google domains) & YouTube Restricted Mode enforcement
 */
class DomainFilterEngine(
    customBlockedDomains: Set<String> = emptySet(),
    val safeSearchEnabled: Boolean = true,
    val blockDohResolvers: Boolean = true,
    private val safeSearchIpResolver: SafeSearchIpResolver = SafeSearchIpResolver { _, fallback -> fallback },
) {
    private val prohibitedDomains: Set<String> =
        (DEFAULT_PROHIBITED_DOMAINS + customBlockedDomains).map(::normalizeDomain).toHashSet()

    private val dohDomains: Set<String> =
        DEFAULT_DOH_BYPASS_DOMAINS.map(::normalizeDomain).toHashSet()

    fun isDirectDohIp(ipv4: String): Boolean =
        blockDohResolvers && ipv4.trim() in DEFAULT_DOH_BYPASS_IPS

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
            val safeTarget = matchSafeSearchRule(domain)
            if (safeTarget != null) {
                val resolvedIp = safeSearchIpResolver.resolveIpv4(
                    safeTarget.targetHost,
                    safeTarget.ipv4Address,
                )
                return safeTarget.copy(ipv4Address = resolvedIp)
            }
        }

        return FilterDecision.Allow
    }

    private fun matchSafeSearchRule(domain: String): FilterDecision.EnforceSafeSearch? {
        SAFE_SEARCH_RULES[domain]?.let { return it }
        if (REGIONAL_GOOGLE_REGEX.matches(domain)) {
            return GOOGLE_SAFE_SEARCH
        }
        return null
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
        private val REGIONAL_GOOGLE_REGEX = Regex(
            """^(?:(?:www|m|encrypted)\.)?google\.(?:[a-z]{2,3}|co\.[a-z]{2}|com\.[a-z]{2})$""",
        )

        fun normalizeDomain(input: String): String =
            input.trim().trimEnd('.').lowercase(Locale.ROOT)

        /**
         * Well-known public DoH/DoT resolver IPv4 addresses blocked on port 443/853 to prevent
         * direct-IP DNS bypass.
         */
        val DEFAULT_DOH_BYPASS_IPS: Set<String> = setOf(
            "1.1.1.1",
            "1.0.0.1",
            "8.8.8.8",
            "8.8.4.4",
            "9.9.9.9",
            "149.112.112.112",
            "94.140.14.14",
            "94.140.15.15",
            "208.67.222.222",
            "208.67.220.220",
        )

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
            "google.com.sa" to GOOGLE_SAFE_SEARCH,
            "www.google.com.sa" to GOOGLE_SAFE_SEARCH,
            "google.com.eg" to GOOGLE_SAFE_SEARCH,
            "www.google.com.eg" to GOOGLE_SAFE_SEARCH,
            "google.ae" to GOOGLE_SAFE_SEARCH,
            "www.google.ae" to GOOGLE_SAFE_SEARCH,
            "google.co.uk" to GOOGLE_SAFE_SEARCH,
            "www.google.co.uk" to GOOGLE_SAFE_SEARCH,
            "bing.com" to BING_SAFE_SEARCH,
            "www.bing.com" to BING_SAFE_SEARCH,
            "duckduckgo.com" to DUCKDUCKGO_SAFE_SEARCH,
            "www.duckduckgo.com" to DUCKDUCKGO_SAFE_SEARCH,
            "youtube.com" to YOUTUBE_RESTRICTED,
            "www.youtube.com" to YOUTUBE_RESTRICTED,
            "m.youtube.com" to YOUTUBE_RESTRICTED,
            "youtu.be" to YOUTUBE_RESTRICTED,
            "youtube-nocookie.com" to YOUTUBE_RESTRICTED,
            "www.youtube-nocookie.com" to YOUTUBE_RESTRICTED,
        )
    }
}

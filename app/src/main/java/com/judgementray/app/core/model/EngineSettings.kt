package com.judgementray.app.core.model

import kotlinx.serialization.Serializable

/** sing-box TUN network stack (replaces v2rayNG's "hev tun" vs core tun choice). */
@Serializable
enum class TunStack(val value: String, val label: String) {
    SYSTEM("system", "System (fastest)"),
    GVISOR("gvisor", "gVisor (compatible)"),
    MIXED("mixed", "Mixed (system TCP + gVisor UDP)"),
}

/** IP version preference: drives DNS strategy, resolver strategy and TUN IPv6. */
@Serializable
enum class IpMode(val strategy: String, val label: String) {
    IPV4_ONLY("ipv4_only", "IPv4 only"),
    PREFER_IPV4("prefer_ipv4", "Prefer IPv4"),
    PREFER_IPV6("prefer_ipv6", "Prefer IPv6"),
    IPV6_ONLY("ipv6_only", "IPv6 only"),
}

/**
 * How smart connect chooses among servers.
 *  - [SPEED]: the app measures real download speed through the best-ping servers
 *    and uses the fastest (re-checked when you use the connection a lot or a server dies).
 *  - [PING]: sing-box's urltest, lowest latency wins.
 *  - [ROUND_ROBIN]: rotates between the healthy, fastest-answering servers every few minutes.
 */
@Serializable
enum class SmartStrategy(val label: String) {
    SPEED("بیشترین سرعت دانلود"),
    PING("کمترین پینگ"),
    ROUND_ROBIN("چرخشی بین سرورهای سالم"),
}

/** Split tunneling by app. */
@Serializable
enum class PerAppMode(val label: String) {
    OFF("All apps through VPN"),
    PROXY_SELECTED("Only selected apps use VPN"),
    BYPASS_SELECTED("Selected apps bypass VPN"),
}

/**
 * Where the Iran geo rule-sets come from. [LOCAL] uses files the app already
 * downloaded (no network needed to start); [REMOTE] lets sing-box fetch them
 * through the direct outbound on start; [NONE] uses only the `.ir` suffix rule.
 */
@Serializable
enum class RuleSetSource { NONE, REMOTE, LOCAL }

/**
 * Every engine-level (non per-server) option the user can change in Settings.
 * Pure Kotlin so the generator and its unit tests do not need Android.
 */
@Serializable
data class EngineSettings(
    val stack: TunStack = TunStack.MIXED,
    val mtu: Int = 9000,
    val ipMode: IpMode = IpMode.PREFER_IPV4,
    /**
     * Give the TUN an IPv6 address/route (ignored when [ipMode] is IPv4 only).
     * Off by default (new key so old saved `true` values don't carry over):
     * most free/Worker servers can't reach IPv6 sites, so phones on IPv6
     * mobile data hung on v6 connections until apps gave up ("context canceled").
     */
    val ipv6Tunnel: Boolean = false,
    val fakeIp: Boolean = false,
    val bypassLan: Boolean = true,
    val bypassIran: Boolean = false,
    val iranRuleSetSource: RuleSetSource = RuleSetSource.REMOTE,
    /** Absolute paths of downloaded geoip-ir.srs / geosite-category-ir.srs (LOCAL source). */
    val iranGeoipPath: String? = null,
    val iranGeositePath: String? = null,
    /** Local mixed (SOCKS5 + HTTP) proxy inbound. */
    val mixedInbound: Boolean = false,
    val mixedPort: Int = 10808,
    val allowLan: Boolean = false,
    val sniffing: Boolean = true,
    /**
     * Send the sniffed domain (TLS SNI / HTTP Host / QUIC) to the server instead
     * of the IP the app resolved (like v2rayNG with routeOnly off). Apps that
     * cached a filtered DNS answer (10.10.34.x) before the VPN came up then
     * still reach the real site.
     */
    val sniffOverride: Boolean = true,
    /** Mux for every server that supports it (a server's own mux setting wins). */
    val muxDefault: Boolean = false,
    val muxProtocol: String = "smux",
    val muxMaxConnections: Int = 4,
    /** Anti-filter: split the TLS ClientHello (fragment + record_fragment). */
    val tlsFragment: Boolean = true,
    val smartStrategy: SmartStrategy = SmartStrategy.SPEED,
    /** Which servers smart connect uses: [SMART_ALL], [SMART_UNGROUPED] or a group id. */
    val smartGroup: String = SMART_ALL,
    /** Smart connect ignores servers whose ping is above this (unless none is below). */
    val smartMaxPingMs: Int = 1000,
    val urlTestUrl: String = DEFAULT_TEST_URL,
    val urlTestIntervalMin: Int = 3,
    val urlTestTolerance: Int = 50,
    val logLevel: String = "warn",
    val perAppMode: PerAppMode = PerAppMode.OFF,
    val perAppPackages: Set<String> = emptySet(),
    // Not Cloudflare: many free servers are Cloudflare Workers, which cannot open
    // connections to Cloudflare IPs, so DoH to 1.1.1.1 through them gets a wrong
    // certificate ("doesn't contain any IP SANs") and every lookup fails.
    val remoteDns: String = "https://8.8.8.8/dns-query",
    /** "local" = the phone's resolver, or an IP / DoH URL used for direct traffic. */
    val directDns: String = "local",
) {
    val effectiveTunIpv6: Boolean get() = when (ipMode) {
        IpMode.IPV4_ONLY -> false
        IpMode.PREFER_IPV6, IpMode.IPV6_ONLY -> true
        IpMode.PREFER_IPV4 -> ipv6Tunnel
    }

    companion object {
        const val SMART_ALL = "__all__"
        const val SMART_UNGROUPED = "__none__"
        /** Smart connect's servers: the chosen group, or all when that group is empty. */
        fun <T> smartPool(all: List<T>, group: String, groupOf: (T) -> String?): List<T> {
            val pool = when (group) {
                SMART_ALL -> all
                SMART_UNGROUPED -> all.filter { groupOf(it).isNullOrBlank() }
                else -> all.filter { groupOf(it) == group }
            }
            return pool.ifEmpty { all }
        }
        const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"
        val LOG_LEVELS = listOf("trace", "debug", "info", "warn", "error")
        val MUX_PROTOCOLS = listOf("smux", "yamux", "h2mux")
        const val GEOIP_IR_URL = "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-ir.srs"
        const val GEOSITE_IR_URL = "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-category-ir.srs"
    }
}

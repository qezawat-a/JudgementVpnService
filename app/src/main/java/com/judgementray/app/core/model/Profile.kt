package com.judgementray.app.core.model

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class Protocol(val label: String) {
    VLESS("VLESS"), VMESS("VMess"), TROJAN("Trojan"), WIREGUARD("WireGuard"),
    SHADOWSOCKS("Shadowsocks"), HYSTERIA2("Hysteria2"), TUIC("TUIC"),
    SOCKS("SOCKS5"), HTTP("HTTP"), SSH("SSH");

    /** Protocols that carry a V2Ray-style stream transport (ws/grpc/...). */
    val supportsTransport: Boolean get() = this == VLESS || this == VMESS || this == TROJAN
    /** Protocols that can run over TLS chosen by the user. */
    val supportsTls: Boolean get() = this == VLESS || this == VMESS || this == TROJAN || this == HTTP
    /** sing-box multiplex is available on these outbounds. */
    val supportsMux: Boolean get() = this == VLESS || this == VMESS || this == TROJAN || this == SHADOWSOCKS
}

@Serializable
enum class Transport(val label: String) {
    TCP("tcp"), WS("ws"), GRPC("grpc"), XHTTP("xhttp"), HTTP_UPGRADE("httpupgrade"), KCP("kcp"), H2("http");

    /** sing-box has no XHTTP / mKCP client; such servers are skipped by the engine. */
    val supportedByCore: Boolean get() = this != XHTTP && this != KCP
}

@Serializable
enum class Security { NONE, TLS, REALITY }

@Serializable
enum class UtlsFingerprint { CHROME, FIREFOX, SAFARI, RANDOM, RANDOMIZED_ALPN, EDGE, IOS }

/**
 * Xray Fragment outbound (Patterniha / anti-DPI). Ranges are Xray's own
 * "min-max" string syntax, passed through verbatim.
 * Emitted by the Xray generator as a chained `freedom` outbound; sing-box and
 * Mihomo have no native fragment outbound, so they ignore it (see generator docs).
 */
@Serializable
data class FragmentSettings(
    val enabled: Boolean = false,
    val packets: String = "tlshello",
    val length: String = "100-200",
    val interval: String = "10-20",
)

/** Xray mux (connection multiplexing) on the proxy outbound. */
@Serializable
data class MuxSettings(
    val enabled: Boolean = false,
    val concurrency: Int = 8,
    /** sing-box multiplex protocol: smux / yamux / h2mux. */
    val protocol: String = "smux",
    val padding: Boolean = false,
)

/**
 * Cloudflare clean-IP / Workers override. When set, dialing uses [address]
 * (clean IP or CF-fronted domain) while SNI / WS Host keep the origin values.
 * Applied to one profile, or bulk-applied to a whole subscription
 * (see `ServerProfile.withOverrides`).
 */
@Serializable
data class CloudflareOverride(
    val address: String? = null,
    val sni: String? = null,
    val host: String? = null,
)

@Serializable
data class WireGuardParams(
    val privateKey: String = "",
    val peerPublicKey: String = "",
    val preSharedKey: String? = null,
    /** Local tunnel addresses, e.g. ["172.16.0.2/32", "fd00::2/128"]. */
    val localAddresses: List<String> = listOf("172.16.0.2/32"),
    val mtu: Int = 1280,
    /** WireGuard reserved bytes (3 ints), used by some WARP endpoints. */
    val reserved: List<Int> = emptyList(),
    /** "amnezia" style junk params, kept for round-tripping wg:// links. */
    val extra: Map<String, String> = emptyMap(),
)

@Serializable
data class SshParams(
    /** OpenSSH/PEM private key text; blank = password auth. */
    val privateKey: String = "",
    val privateKeyPassphrase: String = "",
    /** Optional pinned host keys ("ssh-ed25519 AAAA..."), one per entry. */
    val hostKeys: List<String> = emptyList(),
)

@Serializable
data class Hysteria2Params(
    val upMbps: Int? = null,
    val downMbps: Int? = null,
    /** "salamander" obfuscation password; null = no obfs. */
    val obfsPassword: String? = null,
    /** UDP port-hop range, e.g. "20000:30000". */
    val serverPorts: String? = null,
)

@Serializable
data class TuicParams(
    val congestionControl: String = "bbr",
    val udpRelayMode: String = "native",
)

/**
 * Single source of truth for one server. Every supported URI scheme parses
 * into this, and every exporter (Clash/sing-box/Xray/URI) reads from it.
 * Serialized into Room as [payloadJson] (see data.local.ProfileEntity).
 */
@Serializable
data class ServerProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val protocol: Protocol,
    /** Original address as written in the link. Never mutated by overrides. */
    val address: String,
    val port: Int,
    /** Password (trojan/hy2/ss) or UUID (vless/vmess). TUIC uses [uuid]+[secret]. */
    val secret: String = "",
    /** TUIC client UUID (userinfo user part). Empty for other protocols. */
    val uuid: String = "",
    /** Username for SOCKS5 / HTTP / SSH. */
    val username: String = "",
    val method: String = "", // shadowsocks cipher, e.g. aes-128-gcm
    val transport: Transport = Transport.TCP,
    val security: Security = Security.NONE,
    val sni: String? = null,
    /** WS/gRPC host header (may differ from SNI when fronting via Cloudflare). */
    val host: String? = null,
    val path: String? = null,
    val alpn: List<String> = emptyList(),
    val fingerprint: UtlsFingerprint = UtlsFingerprint.CHROME,
    val allowInsecure: Boolean = false,
    /** XTLS flow, e.g. "xtls-rprx-vision". */
    val flow: String? = null,
    val realityPublicKey: String? = null,
    val realityShortId: String? = null,
    val realitySpiderX: String? = null,
    /** gRPC serviceName / XHTTP mode. */
    val serviceName: String? = null,
    val wireGuard: WireGuardParams? = null,
    val hysteria2: Hysteria2Params? = null,
    val tuic: TuicParams? = null,
    val ssh: SshParams? = null,
    val subscriptionId: String? = null,
    val latencyMs: Int? = null,
    val fragment: FragmentSettings = FragmentSettings(),
    val mux: MuxSettings = MuxSettings(),
    val cloudflare: CloudflareOverride = CloudflareOverride(),
) {
    /** Actual dial address after Cloudflare clean-IP override. */
    val effectiveAddress: String
        get() = (cloudflare.address?.takeIf { it.isNotBlank() } ?: address).trim().removePrefix("[").removeSuffix("]")
    val effectiveSni: String? get() = cloudflare.sni?.takeIf { it.isNotBlank() } ?: sni
    val effectiveHost: String? get() = cloudflare.host?.takeIf { it.isNotBlank() } ?: host

    /** Effective server name for TLS: SNI override, then SNI, then dial address. */
    val tlsServerName: String get() = effectiveSni ?: effectiveAddress

    /**
     * Bulk/single override helper used by the Cloudflare panel and by the
     * Patterniha preset. A null field in [cf] leaves that field untouched.
     */
    fun withOverrides(
        cf: CloudflareOverride? = null,
        fragment: FragmentSettings? = null,
        mux: MuxSettings? = null,
    ): ServerProfile = copy(
        cloudflare = cf?.let {
            CloudflareOverride(
                address = it.address?.takeIf { s -> s.isNotBlank() } ?: cloudflare.address,
                sni = it.sni?.takeIf { s -> s.isNotBlank() } ?: cloudflare.sni,
                host = it.host?.takeIf { s -> s.isNotBlank() } ?: cloudflare.host,
            )
        } ?: cloudflare,
        fragment = fragment ?: this.fragment,
        mux = mux ?: this.mux,
    )
}

@Serializable
data class SubscriptionGroup(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String = "",
    val lastUpdatedEpochMs: Long = 0,
    /** From the `Subscription-Userinfo` response header, when the panel sends it. */
    val userInfo: SubscriptionInfo? = null,
    /** Included in automatic subscription updates. */
    val enabled: Boolean = true,
) {
    /** A user-made group (no URL) rather than a fetched subscription. */
    val isLocal: Boolean get() = url.isBlank()
}

/** Parsed `Subscription-Userinfo: upload=..; download=..; total=..; expire=..` (bytes / epoch s). */
@Serializable
data class SubscriptionInfo(
    val uploadBytes: Long = 0,
    val downloadBytes: Long = 0,
    val totalBytes: Long = 0,
    val expireEpochSec: Long = 0,
) {
    val usedBytes: Long get() = uploadBytes + downloadBytes
    val remainingBytes: Long get() = (totalBytes - usedBytes).coerceAtLeast(0)
    val usedFraction: Float
        get() = if (totalBytes > 0) (usedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

fun Long.formatBytes(): String {
    if (this <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = toDouble()
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0) "${this} B" else String.format(java.util.Locale.US, "%.1f %s", v, units[i])
}

fun Long.formatSpeed(): String = if (this <= 0) "0 B/s" else "${formatBytes()}/s"

/** First flag emoji (two regional-indicator symbols) in a server name, if any. */
fun String.flagEmoji(): String? {
    val cps = codePoints().toArray()
    for (i in 0 until cps.size - 1) {
        val a = cps[i]; val b = cps[i + 1]
        if (a in 0x1F1E6..0x1F1FF && b in 0x1F1E6..0x1F1FF) return String(intArrayOf(a, b), 0, 2)
    }
    return null
}

/** Name with a leading flag emoji removed (the flag is shown separately). */
fun String.withoutFlag(): String {
    val flag = flagEmoji() ?: return this
    return replaceFirst(flag, "").trim()
}

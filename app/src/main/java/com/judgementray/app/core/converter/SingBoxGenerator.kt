package com.judgementray.app.core.converter

import com.judgementray.app.core.model.*
import kotlinx.serialization.json.*

/**
 * sing-box 1.12 JSON:
 *  - `dns` is an object with typed `servers[]` (https/tls/udp/local/fakeip),
 *  - WireGuard is an `endpoint`, groups are `selector`/`urltest` outbounds,
 *  - routing uses rule actions (sniff / hijack-dns / route) — no legacy block/dns outbounds,
 *  - remote rule-sets download through `direct`.
 *
 * Every knob comes from [GeneratorOptions.engine] ([EngineSettings]), so the
 * Settings screen maps 1:1 onto this file. CI runs the real `sing-box check`
 * on samples produced by EngineConfigSampleTest for every option combination.
 */
object SingBoxGenerator : ConfigGenerator {

    const val AUTO_TAG = "⚡ Auto"
    const val PROXY_TAG = "🚀 Proxy"
    /** Internal selector the app points at one server at a time to measure its speed. */
    const val TEST_TAG = "🧪 Test"
    const val SPEED_IN_TAG = "speedtest-in"
    private const val GEOIP_IR = "geoip-ir"
    private const val GEOSITE_IR = "geosite-ir"

    override fun generate(profiles: List<ServerProfile>, options: GeneratorOptions): String {
        require(profiles.isNotEmpty()) { "No profiles to export" }
        val e = options.engine
        val ps = profiles.map(options::effective).withUniqueNames()
        val names = ps.map { it.name }
        val defaultTag = options.preferredProfileId
            ?.let { id -> ps.firstOrNull { it.id == id }?.name } ?: AUTO_TAG
        val iranRuleSets = iranRuleSets(e)

        val root = buildJsonObject {
            put("log", buildJsonObject {
                put("level", e.logLevel.takeIf { it in EngineSettings.LOG_LEVELS } ?: "warn")
                put("timestamp", true)
            })
            put("dns", dns(e, iranRuleSets.isNotEmpty()))

            putJsonArray("endpoints") {
                ps.filter { it.protocol == Protocol.WIREGUARD }.forEach { add(wireGuardEndpoint(it)) }
            }

            putJsonArray("outbounds") {
                ps.filter { it.protocol != Protocol.WIREGUARD }.forEach { add(outbound(it, e)) }
                // Smart group: sing-box probes every server through the tunnel,
                // uses the fastest, and switches automatically when it dies.
                add(buildJsonObject {
                    put("type", "urltest"); put("tag", AUTO_TAG)
                    putJsonArray("outbounds") { names.forEach { add(it) } }
                    put("url", e.urlTestUrl.ifBlank { EngineSettings.DEFAULT_TEST_URL })
                    put("interval", "${e.urlTestIntervalMin.coerceIn(1, 60)}m")
                    put("tolerance", e.urlTestTolerance.coerceIn(0, 2000))
                    put("idle_timeout", "30m")
                    put("interrupt_exist_connections", true)
                })
                add(buildJsonObject {
                    put("type", "selector"); put("tag", PROXY_TAG)
                    putJsonArray("outbounds") { add(AUTO_TAG); names.forEach { add(it) } }
                    put("default", defaultTag)
                    // Rotation must not cut live downloads; every other switch should.
                    put("interrupt_exist_connections", e.smartStrategy != SmartStrategy.ROUND_ROBIN)
                })
                if (options.speedTestPort > 0) {
                    add(buildJsonObject {
                        put("type", "selector"); put("tag", TEST_TAG)
                        putJsonArray("outbounds") { names.forEach { add(it) } }
                        put("default", names.first())
                        put("interrupt_exist_connections", true)
                    })
                }
                add(buildJsonObject { put("type", "direct"); put("tag", "direct") })
            }

            putJsonArray("inbounds") {
                if (options.speedTestPort > 0) {
                    add(buildJsonObject {
                        put("type", "mixed"); put("tag", SPEED_IN_TAG)
                        put("listen", "127.0.0.1"); put("listen_port", options.speedTestPort)
                    })
                }
                if (options.tunEnabled) {
                    add(tunInbound(e))
                    if (e.mixedInbound) add(mixedInbound(e))
                } else if (e.mixedInbound) {
                    add(mixedInbound(e))
                } else {
                    add(buildJsonObject {
                        put("type", "socks"); put("tag", "socks-in")
                        put("listen", "127.0.0.1"); put("listen_port", options.socksPort)
                    })
                }
            }

            put("route", buildJsonObject {
                putJsonArray("rules") {
                    // The app's speed test: everything from this loopback port goes
                    // through whichever single server the test selector points at.
                    if (options.speedTestPort > 0) {
                        add(buildJsonObject {
                            putJsonArray("inbound") { add(SPEED_IN_TAG) }
                            put("outbound", TEST_TAG)
                        })
                    }
                    // With override the inbounds sniff themselves (legacy fields, the
                    // only way 1.12 can swap the destination for the sniffed domain).
                    if (e.sniffing && !e.sniffOverride) add(buildJsonObject { put("action", "sniff") })
                    // DNS from apps (to the TUN's DNS address) must be answered by
                    // the core's DNS module, or nothing resolves while connected.
                    add(buildJsonObject {
                        put("type", "logical"); put("mode", "or")
                        putJsonArray("rules") {
                            add(buildJsonObject { put("protocol", "dns") })
                            add(buildJsonObject { put("port", 53) })
                        }
                        put("action", "hijack-dns")
                    })
                    // Loopback can't be reached from inside the tunnel; Android's
                    // Private DNS (DoT :853) probes to it / to the TUN DNS address
                    // must fail fast so the system falls back to plain DNS (:53).
                    add(buildJsonObject {
                        putJsonArray("ip_cidr") { add("127.0.0.0/8"); add("::1/128") }
                        put("action", "reject")
                    })
                    add(buildJsonObject {
                        putJsonArray("ip_cidr") { add("172.19.0.0/30"); add("fdfe:dcba:9876::/126") }
                        put("port", 853)
                        put("action", "reject")
                    })
                    // Without IPv6 in the tunnel, refuse v6 destinations at once so
                    // apps fall back to IPv4 instead of hanging on a server with no v6.
                    if (!e.effectiveTunIpv6) {
                        add(buildJsonObject { put("ip_version", 6); put("action", "reject") })
                    }
                    if (e.bypassLan) {
                        add(buildJsonObject { put("ip_is_private", true); put("outbound", "direct") })
                    }
                    if (e.bypassIran) {
                        add(buildJsonObject {
                            putJsonArray("domain_suffix") { add("ir") }
                            put("outbound", "direct")
                        })
                        if (iranRuleSets.isNotEmpty()) {
                            add(buildJsonObject {
                                putJsonArray("rule_set") { iranRuleSets.forEach { add(it.first) } }
                                put("outbound", "direct")
                            })
                        }
                    }
                }
                if (iranRuleSets.isNotEmpty()) {
                    putJsonArray("rule_set") { iranRuleSets.forEach { add(it.second) } }
                }
                put("final", PROXY_TAG)
                put("auto_detect_interface", true)
                put("default_domain_resolver", buildJsonObject {
                    put("server", "direct"); put("strategy", e.ipMode.strategy); put("rewrite_ttl", 30)
                })
            })

            put("experimental", buildJsonObject {
                if (options.clashApiPort > 0) {
                    put("clash_api", buildJsonObject {
                        put("external_controller", "127.0.0.1:${options.clashApiPort}")
                        put("secret", options.clashApiSecret)
                    })
                }
                // Keeps downloaded rule-sets / fake-ip mappings across restarts.
                if (options.cacheFile) {
                    put("cache_file", buildJsonObject {
                        put("enabled", true)
                        if (e.fakeIp) put("store_fakeip", true)
                    })
                }
            })
        }
        return prettyJson.encodeToString(JsonElement.serializer(), root)
    }

    /**
     * Minimal config used for "real delay" tests while the VPN is off: just the
     * server outbounds, a local resolver and the Clash API (no inbounds, no TUN).
     * The tester asks `GET /proxies/{tag}/delay` for each server. Returns the
     * config plus a profile-id -> outbound-tag map.
     */
    fun generateDelayTest(
        profiles: List<ServerProfile>,
        engine: EngineSettings,
        clashApiPort: Int,
        clashApiSecret: String,
    ): Pair<String, Map<String, String>> {
        require(profiles.isNotEmpty()) { "No profiles to test" }
        val ps = profiles.withUniqueNames()
        val tags = profiles.zip(ps).associate { (orig, uniq) -> orig.id to uniq.name }
        val root = buildJsonObject {
            put("log", buildJsonObject { put("level", "warn") })
            put("dns", buildJsonObject {
                putJsonArray("servers") { add(buildJsonObject { put("tag", "local"); put("type", "local") }) }
                put("final", "local")
                put("strategy", engine.ipMode.strategy)
            })
            putJsonArray("endpoints") {
                ps.filter { it.protocol == Protocol.WIREGUARD }.forEach { add(wireGuardEndpoint(it)) }
            }
            putJsonArray("outbounds") {
                ps.filter { it.protocol != Protocol.WIREGUARD }.forEach { add(outbound(it, engine)) }
                add(buildJsonObject { put("type", "direct"); put("tag", "direct") })
            }
            put("route", buildJsonObject {
                put("final", "direct")
                put("default_domain_resolver", buildJsonObject {
                    put("server", "local"); put("strategy", engine.ipMode.strategy)
                })
            })
            put("experimental", buildJsonObject {
                put("clash_api", buildJsonObject {
                    put("external_controller", "127.0.0.1:$clashApiPort")
                    put("secret", clashApiSecret)
                })
            })
        }
        return prettyJson.encodeToString(JsonElement.serializer(), root) to tags
    }

    // ------------------------------------------------------------------ DNS

    private fun dns(e: EngineSettings, hasIranRuleSet: Boolean): JsonObject = buildJsonObject {
        val directIsLocal = e.directDns.isBlank() || e.directDns.trim().equals("local", true)
        putJsonArray("servers") {
            add(dnsServer("remote", e.remoteDns.ifBlank { "https://8.8.8.8/dns-query" }, detour = PROXY_TAG, resolver = "direct"))
            if (directIsLocal) {
                add(buildJsonObject { put("tag", "direct"); put("type", "local") })
            } else {
                add(dnsServer("direct", e.directDns, detour = null, resolver = "local"))
                add(buildJsonObject { put("tag", "local"); put("type", "local") })
            }
            if (e.fakeIp) {
                add(buildJsonObject {
                    put("tag", "fakeip"); put("type", "fakeip")
                    put("inet4_range", "198.18.0.0/15")
                    if (e.effectiveTunIpv6) put("inet6_range", "fc00::/18")
                })
            }
        }
        putJsonArray("rules") {
            if (e.bypassIran) {
                add(buildJsonObject { putJsonArray("domain_suffix") { add("ir") }; put("server", "direct") })
                if (hasIranRuleSet) {
                    add(buildJsonObject { putJsonArray("rule_set") { add(GEOSITE_IR) }; put("server", "direct") })
                }
            }
            if (e.fakeIp) {
                add(buildJsonObject {
                    putJsonArray("query_type") { add("A"); add("AAAA") }
                    put("server", "fakeip")
                })
            }
        }
        put("final", "remote")
        put("strategy", e.ipMode.strategy)
    }

    /**
     * Turns a user DNS string into a sing-box 1.12 typed server:
     * `local`, `1.1.1.1`, `1.1.1.1:53`, `udp://`, `tcp://`, `tls://`, `quic://`,
     * `https://host/path`, `h3://host/path`.
     */
    internal fun dnsServer(tag: String, spec: String, detour: String?, resolver: String?): JsonObject = buildJsonObject {
        put("tag", tag)
        val s = spec.trim()
        if (s.equals("local", true)) { put("type", "local"); return@buildJsonObject }
        val scheme = s.substringBefore("://", "").lowercase()
        val rest = if (scheme.isEmpty()) s else s.substringAfter("://")
        val type = when (scheme) {
            "", "udp" -> "udp"
            "tcp" -> "tcp"
            "tls", "dot" -> "tls"
            "quic", "doq" -> "quic"
            "https", "doh" -> "https"
            "h3", "http3" -> "h3"
            else -> "udp"
        }
        put("type", type)
        val authority = rest.substringBefore("/")
        val (host, port) = splitHostPort(authority)
        put("server", host)
        port?.let { put("server_port", it) }
        if (type == "https" || type == "h3") {
            val path = rest.substringAfter("/", "").let { if (it.isBlank()) "/dns-query" else "/$it" }
            put("path", path)
        }
        detour?.let { put("detour", it) }
        if (resolver != null && !isIpLiteral(host)) put("domain_resolver", resolver)
    }

    private fun splitHostPort(authority: String): Pair<String, Int?> {
        if (authority.startsWith("[")) {
            val host = authority.substringAfter("[").substringBefore("]")
            val port = authority.substringAfter("]:", "").toIntOrNull()
            return host to port
        }
        val colons = authority.count { it == ':' }
        if (colons == 1) {
            return authority.substringBefore(":") to authority.substringAfter(":").toIntOrNull()
        }
        return authority to null // bare host or bare IPv6
    }

    private fun isIpLiteral(host: String): Boolean =
        host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) || (':' in host)

    // ------------------------------------------------------------------ inbounds

    private fun tunInbound(e: EngineSettings): JsonObject = buildJsonObject {
        put("type", "tun"); put("tag", "tun-in")
        putJsonArray("address") {
            add("172.19.0.1/30")
            if (e.effectiveTunIpv6) add("fdfe:dcba:9876::1/126")
        }
        put("mtu", e.mtu.coerceIn(1280, 65535))
        put("auto_route", true); put("strict_route", true)
        put("stack", e.stack.value)
        sniffFields(e)
        val pkgs = e.perAppPackages.filter { it.isNotBlank() }.sorted()
        if (pkgs.isNotEmpty()) {
            when (e.perAppMode) {
                PerAppMode.PROXY_SELECTED -> putJsonArray("include_package") { pkgs.forEach { add(it) } }
                PerAppMode.BYPASS_SELECTED -> putJsonArray("exclude_package") { pkgs.forEach { add(it) } }
                PerAppMode.OFF -> Unit
            }
        }
    }

    private fun mixedInbound(e: EngineSettings): JsonObject = buildJsonObject {
        put("type", "mixed"); put("tag", "mixed-in")
        put("listen", if (e.allowLan) "0.0.0.0" else "127.0.0.1")
        put("listen_port", e.mixedPort.coerceIn(1, 65535))
        sniffFields(e)
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.sniffFields(e: EngineSettings) {
        if (e.sniffing && e.sniffOverride) {
            put("sniff", true)
            put("sniff_override_destination", true)
        }
    }

    /** (tag, rule_set definition) pairs for bypass-Iran. */
    private fun iranRuleSets(e: EngineSettings): List<Pair<String, JsonObject>> {
        if (!e.bypassIran) return emptyList()
        return when (e.iranRuleSetSource) {
            RuleSetSource.NONE -> emptyList()
            RuleSetSource.LOCAL -> listOfNotNull(
                e.iranGeoipPath?.takeIf { it.isNotBlank() }?.let { GEOIP_IR to localRuleSet(GEOIP_IR, it) },
                e.iranGeositePath?.takeIf { it.isNotBlank() }?.let { GEOSITE_IR to localRuleSet(GEOSITE_IR, it) },
            )
            RuleSetSource.REMOTE -> listOf(
                GEOIP_IR to remoteRuleSet(GEOIP_IR, EngineSettings.GEOIP_IR_URL),
                GEOSITE_IR to remoteRuleSet(GEOSITE_IR, EngineSettings.GEOSITE_IR_URL),
            )
        }
    }

    private fun localRuleSet(tag: String, path: String) = buildJsonObject {
        put("type", "local"); put("tag", tag); put("format", "binary"); put("path", path)
    }

    private fun remoteRuleSet(tag: String, url: String) = buildJsonObject {
        put("type", "remote"); put("tag", tag); put("format", "binary"); put("url", url)
        put("download_detour", "direct"); put("update_interval", "7d")
    }

    // ------------------------------------------------------------------ outbounds

    private fun tls(p: ServerProfile, e: EngineSettings): JsonObject? {
        val quic = p.protocol == Protocol.HYSTERIA2 || p.protocol == Protocol.TUIC
        if (p.security == Security.NONE && !quic) return null
        return buildJsonObject {
            put("enabled", true)
            put("server_name", p.tlsServerName)
            if (p.allowInsecure) put("insecure", true)
            if (p.alpn.isNotEmpty()) putJsonArray("alpn") { p.alpn.forEach { add(it) } }
            // QUIC protocols use the standard TLS stack; uTLS would fail at dial time.
            if (!quic) {
                put("utls", buildJsonObject {
                    put("enabled", true); put("fingerprint", fingerprint(p.fingerprint))
                })
            }
            // sing-box 1.12 TLS fragmentation (anti-DPI, what "fragment" does in
            // v2rayNG). In 1.12 the client only wraps the connection when
            // record_fragment is set, so both flags are emitted.
            if (!quic && p.security == Security.TLS && (e.tlsFragment || p.fragment.enabled)) {
                put("fragment", true)
                put("record_fragment", true)
            }
            if (p.security == Security.REALITY) {
                put("reality", buildJsonObject {
                    put("enabled", true)
                    put("public_key", p.realityPublicKey ?: "")
                    put("short_id", p.realityShortId ?: "")
                })
            }
        }
    }

    private fun transport(p: ServerProfile): JsonObject? = when (p.transport) {
        Transport.TCP -> null
        Transport.WS -> buildJsonObject {
            val raw = p.path?.ifBlank { null } ?: "/"
            // "/path?ed=2048" is Xray early-data syntax; sing-box wants it as options.
            val ed = Regex("""[?&]ed=(\d+)""").find(raw)?.groupValues?.get(1)?.toIntOrNull()
            val path = if (ed != null) raw.replace(Regex("""[?&]ed=\d+"""), "").ifBlank { "/" } else raw
            put("type", "ws"); put("path", path)
            if (!p.effectiveHost.isNullOrBlank()) {
                put("headers", buildJsonObject { put("Host", p.effectiveHost) })
            }
            if (ed != null) {
                put("max_early_data", ed); put("early_data_header_name", "Sec-WebSocket-Protocol")
            }
        }
        Transport.GRPC -> buildJsonObject {
            put("type", "grpc"); put("service_name", p.serviceName ?: p.path ?: "")
        }
        Transport.HTTP_UPGRADE -> buildJsonObject {
            put("type", "httpupgrade"); put("path", p.path ?: "/")
            if (!p.effectiveHost.isNullOrBlank()) put("host", p.effectiveHost)
        }
        Transport.H2, Transport.XHTTP -> buildJsonObject {
            put("type", "http"); put("path", p.path ?: "/")
            val host = p.effectiveHost
            if (!host.isNullOrBlank()) putJsonArray("host") { host.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) } }
        }
        Transport.KCP -> null // sing-box has no KCP outbound; Xray generator covers it.
    }

    private fun outbound(p: ServerProfile, e: EngineSettings): JsonObject = buildJsonObject {
        put("tag", p.name)
        put("server", p.effectiveAddress); put("server_port", p.port)
        when (p.protocol) {
            Protocol.VLESS -> {
                put("type", "vless"); put("uuid", p.secret)
                if (!p.flow.isNullOrBlank()) put("flow", p.flow)
            }
            Protocol.VMESS -> {
                put("type", "vmess"); put("uuid", p.secret)
                put("security", p.method.ifBlank { "auto" }); put("alter_id", 0)
            }
            Protocol.TROJAN -> { put("type", "trojan"); put("password", p.secret) }
            Protocol.SHADOWSOCKS -> {
                put("type", "shadowsocks")
                put("method", p.method.ifBlank { "aes-128-gcm" }); put("password", p.secret)
            }
            Protocol.HYSTERIA2 -> {
                put("type", "hysteria2"); put("password", p.secret)
                p.hysteria2?.upMbps?.let { put("up_mbps", it) }
                p.hysteria2?.downMbps?.let { put("down_mbps", it) }
                if (!p.hysteria2?.obfsPassword.isNullOrBlank()) {
                    put("obfs", buildJsonObject {
                        put("type", "salamander"); put("password", p.hysteria2!!.obfsPassword)
                    })
                }
                val serverPorts = p.hysteria2?.serverPorts
                if (!serverPorts.isNullOrBlank()) {
                    // Links use "20000-30000"; sing-box wants "20000:30000".
                    putJsonArray("server_ports") {
                        serverPorts.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                            .forEach { add(if (':' in it) it else it.replace('-', ':')) }
                    }
                }
            }
            Protocol.TUIC -> {
                put("type", "tuic"); put("uuid", p.uuid); put("password", p.secret)
                put("congestion_control", p.tuic?.congestionControl ?: "bbr")
                put("udp_relay_mode", p.tuic?.udpRelayMode ?: "native")
            }
            Protocol.SOCKS -> {
                put("type", "socks"); put("version", "5")
                if (p.username.isNotBlank()) put("username", p.username)
                if (p.secret.isNotBlank()) put("password", p.secret)
            }
            Protocol.HTTP -> {
                put("type", "http")
                if (p.username.isNotBlank()) put("username", p.username)
                if (p.secret.isNotBlank()) put("password", p.secret)
                if (!p.path.isNullOrBlank()) put("path", p.path)
            }
            Protocol.SSH -> {
                put("type", "ssh")
                put("user", p.username.ifBlank { "root" })
                if (p.secret.isNotBlank()) put("password", p.secret)
                val ssh = p.ssh
                if (ssh != null && ssh.privateKey.isNotBlank()) {
                    put("private_key", ssh.privateKey)
                    if (ssh.privateKeyPassphrase.isNotBlank()) put("private_key_passphrase", ssh.privateKeyPassphrase)
                }
                if (ssh != null && ssh.hostKeys.isNotEmpty()) putJsonArray("host_key") { ssh.hostKeys.forEach { add(it) } }
            }
            Protocol.WIREGUARD -> error("WireGuard must be emitted as an endpoint")
        }
        if (p.protocol != Protocol.SOCKS && p.protocol != Protocol.SSH) {
            tls(p, e)?.let { put("tls", it) }
        }
        if (p.protocol.supportsTransport) transport(p)?.let { put("transport", it) }
        val vision = !p.flow.isNullOrBlank()
        val muxOn = p.protocol.supportsMux && !vision && (p.mux.enabled || e.muxDefault)
        if (muxOn) {
            put("multiplex", buildJsonObject {
                put("enabled", true)
                val proto = if (p.mux.enabled) p.mux.protocol else e.muxProtocol
                put("protocol", proto.takeIf { it in EngineSettings.MUX_PROTOCOLS } ?: "smux")
                put("max_connections", (if (p.mux.enabled) p.mux.concurrency else e.muxMaxConnections).coerceIn(1, 64))
                if (p.mux.padding) put("padding", true)
            })
        }
    }

    private fun wireGuardEndpoint(p: ServerProfile): JsonObject {
        val w = p.wireGuard ?: WireGuardParams()
        return buildJsonObject {
            put("type", "wireguard"); put("tag", p.name)
            put("private_key", w.privateKey)
            putJsonArray("address") { w.localAddresses.forEach { add(it) } }
            put("mtu", w.mtu)
            putJsonArray("peers") {
                add(buildJsonObject {
                    put("address", p.effectiveAddress); put("port", p.port)
                    put("public_key", w.peerPublicKey)
                    w.preSharedKey?.takeIf { it.isNotBlank() }?.let { put("pre_shared_key", it) }
                    putJsonArray("allowed_ips") { add("0.0.0.0/0"); add("::/0") }
                    if (w.reserved.isNotEmpty()) {
                        putJsonArray("reserved") { w.reserved.forEach { add(JsonPrimitive(it)) } }
                    }
                })
            }
        }
    }

    private fun fingerprint(f: UtlsFingerprint) = when (f) {
        UtlsFingerprint.CHROME -> "chrome"
        UtlsFingerprint.FIREFOX -> "firefox"
        UtlsFingerprint.SAFARI -> "safari"
        UtlsFingerprint.IOS -> "ios"
        UtlsFingerprint.EDGE -> "edge"
        UtlsFingerprint.RANDOM -> "random"
        UtlsFingerprint.RANDOMIZED_ALPN -> "randomized"
    }
}

/** Profile id -> outbound/endpoint tag, exactly as [SingBoxGenerator.generate] names them. */
fun SingBoxGenerator.outboundTags(profiles: List<ServerProfile>): Map<String, String> =
    profiles.zip(profiles.withUniqueNames()).associate { (orig, uniq) -> orig.id to uniq.name }

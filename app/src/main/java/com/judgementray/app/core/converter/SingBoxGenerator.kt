package com.judgementray.app.core.converter

import com.judgementray.app.core.model.*
import kotlinx.serialization.json.*

/**
 * sing-box JSON (1.10+ shape: WireGuard is an `endpoint`, groups are
 * `selector`/`urltest` outbounds, DoH resolver detours through the proxy so
 * DNS cannot leak around the tunnel).
 *
 * sing-box has no Xray-style Fragment outbound; [GeneratorOptions.patternihaMask]
 * is therefore ignored here — use [XrayJsonGenerator] for Patterniha installs.
 */
object SingBoxGenerator : ConfigGenerator {

    override fun generate(profiles: List<ServerProfile>, options: GeneratorOptions): String {
        require(profiles.isNotEmpty()) { "No profiles to export" }
        val ps = profiles.map(options::effective).withUniqueNames()
        val names = ps.map { it.name }
        val defaultTag = options.preferredProfileId
            ?.let { id -> ps.firstOrNull { it.id == id }?.name } ?: "⚡ Auto"

        val root = buildJsonObject {
            put("log", buildJsonObject { put("level", "info"); put("timestamp", true) })

            // sing-box 1.12: "dns" is an object holding "servers" (an array).
            put("dns", buildJsonObject {
                putJsonArray("servers") {
                    add(buildJsonObject {
                        put("tag", "remote"); put("type", "https")
                        // sing-box 1.10+ https servers are {server: host, path: "/dns-query"},
                        // not a full URL. Split our DoH URL accordingly.
                        val doh = runCatching { java.net.URI(options.remoteDns) }.getOrNull()
                        val host = doh?.host
                        if (host != null) {
                            put("server", host)
                            val p = doh.path?.takeIf { it.isNotBlank() } ?: "/dns-query"
                            put("path", if (doh.rawQuery != null) "$p?${doh.rawQuery}" else p)
                        } else {
                            put("server", options.remoteDns)
                        }
                        put("detour", "🚀 Proxy"); put("domain_resolver", "direct")
                    })
                    add(buildJsonObject {
                        put("tag", "direct")
                        val d = options.directDns.trim()
                        if (d.isEmpty() || d.equals("local", true)) {
                            put("type", "local")
                        } else {
                            put("type", "udp"); put("server", d)
                        }
                    })
                    // (Removed an unused `hosts` server whose `predefined` was an array;
                    //  sing-box expects an object there and refused to load the config.)
                }
                put("final", "remote")
            })

            putJsonArray("endpoints") {
                ps.filter { it.protocol == Protocol.WIREGUARD }.forEach { p ->
                    add(wireGuardEndpoint(p))
                }
            }

            putJsonArray("outbounds") {
                ps.filter { it.protocol != Protocol.WIREGUARD }.forEach { p -> add(outbound(p, options)) }
                // Smart group: sing-box probes every server through the tunnel,
                // uses the fastest, and switches automatically when it dies.
                add(buildJsonObject {
                    put("type", "urltest"); put("tag", "⚡ Auto")
                    putJsonArray("outbounds") { names.forEach { add(it) } }
                    put("url", "https://www.gstatic.com/generate_204")
                    put("interval", "3m"); put("tolerance", 50)
                    put("idle_timeout", "30m")
                    put("interrupt_exist_connections", true)
                })
                add(buildJsonObject {
                    put("type", "selector"); put("tag", "🚀 Proxy")
                    putJsonArray("outbounds") {
                        add("⚡ Auto"); names.forEach { add(it) }
                    }
                    put("default", defaultTag)
                    put("interrupt_exist_connections", true)
                })
                // (No legacy `block` outbound: deprecated in 1.11, removed in 1.13;
                //  rule actions replace it.)
                add(buildJsonObject { put("type", "direct"); put("tag", "direct") })
            }

            putJsonArray("inbounds") {
                if (options.tunEnabled) {
                    add(buildJsonObject {
                        put("type", "tun"); put("tag", "tun-in")
                        putJsonArray("address") { add("172.19.0.1/30"); add("fd00::1/126") }
                        put("mtu", 9000); put("auto_route", true); put("strict_route", true)
                        put("stack", "mixed")
                    })
                } else {
                    add(buildJsonObject {
                        put("type", "socks"); put("tag", "socks-in")
                        put("listen", "127.0.0.1"); put("listen_port", options.socksPort)
                    })
                }
            }

            put("route", buildJsonObject {
                put("final", "🚀 Proxy")
                put("auto_detect_interface", true)
                putJsonArray("rules") {
                    if (options.sniffing) {
                        add(buildJsonObject {
                            put("action", "sniff")
                        })
                    }
                    // DNS from apps (to the TUN's DNS address) must be answered by
                    // the core's DNS module, or nothing resolves while connected.
                    add(buildJsonObject {
                        put("protocol", "dns"); put("action", "hijack-dns")
                    })
                    add(buildJsonObject {
                        put("ip_is_private", true); put("outbound", "direct")
                    })
                }
                put("default_domain_resolver", buildJsonObject {
                    put("server", "direct"); put("rewrite_ttl", 30)
                })
            })
            if (options.clashApiPort > 0) {
                put("experimental", buildJsonObject {
                    put("clash_api", buildJsonObject {
                        put("external_controller", "127.0.0.1:${options.clashApiPort}")
                        put("secret", options.clashApiSecret)
                    })
                })
            }
        }
        return prettyJson.encodeToString(JsonElement.serializer(), root)
    }

    private fun tls(p: ServerProfile, options: GeneratorOptions): JsonObject? {
        if (p.security == Security.NONE) return null
        return buildJsonObject {
            put("enabled", true)
            put("server_name", p.tlsServerName)
            if (p.allowInsecure) put("insecure", true)
            if (p.alpn.isNotEmpty()) putJsonArray("alpn") { p.alpn.forEach { add(it) } }
            put("utls", buildJsonObject {
                put("enabled", true); put("fingerprint", fingerprint(p.fingerprint))
            })
            // sing-box 1.12 TLS fragmentation: splits the ClientHello so SNI-based
            // DPI can't read it (what "fragment" does in v2rayNG/Xray).
            if (p.security == Security.TLS && (options.tlsFragment || p.fragment.enabled)) {
                put("fragment", true)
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
            put("type", "ws"); put("path", p.path ?: "/")
            if (!p.effectiveHost.isNullOrBlank()) {
                put("headers", buildJsonObject { put("Host", p.effectiveHost) })
            }
        }
        Transport.GRPC -> buildJsonObject {
            put("type", "grpc"); put("service_name", p.serviceName ?: p.path ?: "")
        }
        Transport.HTTP_UPGRADE -> buildJsonObject {
            put("type", "httpupgrade"); put("path", p.path ?: "/")
            if (!p.effectiveHost.isNullOrBlank()) put("host", p.effectiveHost)
        }
        Transport.XHTTP -> buildJsonObject {
            put("type", "http"); put("path", p.path ?: "/")
            val host = p.effectiveHost
            if (!host.isNullOrBlank()) putJsonArray("host") { add(host) }
        }
        Transport.KCP -> null // sing-box has no KCP outbound; Xray generator covers it.
    }

    private fun outbound(p: ServerProfile, options: GeneratorOptions): JsonObject = buildJsonObject {
        put("tag", p.name)
        put("server", p.effectiveAddress); put("server_port", p.port)
        when (p.protocol) {
            Protocol.VLESS -> {
                put("type", "vless"); put("uuid", p.secret)
                if (!p.flow.isNullOrBlank()) put("flow", p.flow)
            }
            Protocol.VMESS -> {
                put("type", "vmess"); put("uuid", p.secret)
                put("security", "auto"); put("alter_id", 0)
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
                    // sing-box expects ranges verbatim, e.g. ["20000:30000", "40000:50000"]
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
            Protocol.WIREGUARD -> error("WireGuard must be emitted as an endpoint")
        }
        tls(p, options)?.let { put("tls", it) }
        transport(p)?.let { put("transport", it) }
        if (p.mux.enabled) {
            put("multiplex", buildJsonObject {
                put("enabled", true); put("protocol", "smux"); put("max_connections", p.mux.concurrency)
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
                    w.preSharedKey?.let { put("pre_shared_key", it) }
                    putJsonArray("allowed_ips") { add("0.0.0.0/0"); add("::/0") }
                    // sing-box 1.11+ endpoints take `reserved` per peer.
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
        UtlsFingerprint.IOS -> "safari_ios"
        UtlsFingerprint.EDGE -> "edge"
        UtlsFingerprint.RANDOM -> "random"
        UtlsFingerprint.RANDOMIZED_ALPN -> "randomized_alpn"
    }
}

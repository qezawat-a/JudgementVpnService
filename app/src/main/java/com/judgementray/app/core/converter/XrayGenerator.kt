package com.judgementray.app.core.converter

import com.judgementray.app.core.model.*
import kotlinx.serialization.json.*

/**
 * Xray-core JSON (v2rayNG-compatible shape).
 *
 * Patterniha / TLS Fragment: when a profile's [FragmentSettings.enabled] is set
 * (via [GeneratorOptions.patternihaMask] or per-profile), we emit the canonical
 * Xray chaining pattern — the real proxy outbound's `streamSettings.sockopt
 * .dialerProxy` points at a `freedom` outbound tagged `fragment`, which carries
 * `settings.fragment {packets, length, interval}`. Servers that do not speak
 * fragmented ClientHello will fail with this on; it is an anti-DPI preset,
 * not a default.
 */
object XrayJsonGenerator : ConfigGenerator {

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    override fun generate(profiles: List<ServerProfile>, options: GeneratorOptions): String {
        require(profiles.isNotEmpty()) { "No profiles to export" }
        val ps = profiles.map(options::effective).withUniqueNames()

        val root = buildJsonObject {
            put("log", buildJsonObject { put("loglevel", "warning") })

            put("dns", buildJsonObject {
                putJsonArray("servers") {
                    // Remote DoH first: resolved through the proxy outbound (routing below),
                    // so lookups never leak to the local ISP resolver.
                    add(buildJsonObject {
                        put("address", options.remoteDns); put("port", 443); put("tag", "remote-dns")
                    })
                    add(buildJsonObject {
                        putJsonArray("domains") { add("geosite:cn"); add("geosite:private") }
                        put("address", options.directDns.takeUnless { it.equals("local", true) || it.isBlank() } ?: "localhost"); put("port", 53); put("tag", "direct-dns")
                    })
                }
            })

            putJsonArray("inbounds") {
                add(buildJsonObject {
                    put("tag", "socks"); put("listen", "127.0.0.1"); put("port", options.socksPort)
                    put("protocol", "socks")
                    put("settings", buildJsonObject {
                        put("udp", true); put("auth", "noauth")
                    })
                    put("sniffing", buildJsonObject {
                        put("enabled", options.engine.sniffing)
                        putJsonArray("destOverride") { add("http"); add("tls"); add("quic") }
                    })
                })
            }

            putJsonArray("outbounds") {
                // Each fragment-enabled profile chains to the same "fragment" tag;
                // emit it once or Xray fails with a duplicate-tag error.
                ps.flatMapIndexed { index, p -> outboundChain(p, index) }
                    .distinctBy { (it["tag"] as? JsonPrimitive)?.content ?: it.toString() }
                    .forEach { add(it) }
                add(buildJsonObject {
                    put("tag", "direct"); put("protocol", "freedom")
                    put("settings", buildJsonObject {})
                })
                add(buildJsonObject {
                    put("tag", "block"); put("protocol", "blackhole")
                    put("settings", buildJsonObject {
                        put("response", buildJsonObject { put("type", "http") })
                    })
                })
            }

            put("routing", buildJsonObject {
                put("domainStrategy", "IPIfNonMatch")
                putJsonArray("rules") {
                    add(buildJsonObject {
                        putJsonArray("ip") { add("geoip:private") }
                        put("outboundTag", "direct")
                    })
                    add(buildJsonObject {
                        putJsonArray("domain") { add("geosite:private") }
                        put("outboundTag", "direct")
                    })
                    if (ps.size > 1) {
                        // First profile is the default exit for multi-profile exports.
                        add(buildJsonObject { put("outboundTag", ps.first().name) })
                    }
                }
            })
        }
        return prettyJson.encodeToString(JsonElement.serializer(), root)
    }

    /** One profile -> [proxy outbound] plus optional chained fragment freedom outbound. */
    private fun outboundChain(p: ServerProfile, @Suppress("UNUSED_PARAMETER") index: Int): List<JsonObject> {
        val proxy = outbound(p)
        if (!p.fragment.enabled || p.protocol == Protocol.SHADOWSOCKS || p.protocol == Protocol.HYSTERIA2 || p.protocol == Protocol.TUIC) {
            return listOf(proxy)
        }
        val chained = JsonObject(proxy.toMutableMap().also { m ->
            val ss = (m["streamSettings"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            val sockopt = (ss["sockopt"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            sockopt["dialerProxy"] = JsonPrimitive("fragment")
            ss["sockopt"] = JsonObject(sockopt)
            m["streamSettings"] = JsonObject(ss)
        })
        val fragment = buildJsonObject {
            put("tag", "fragment"); put("protocol", "freedom")
            put("settings", buildJsonObject {
                put("fragment", buildJsonObject {
                    put("packets", p.fragment.packets)
                    put("length", p.fragment.length)
                    put("interval", p.fragment.interval)
                })
            })
        }
        return listOf(chained, fragment)
    }

    private fun outbound(p: ServerProfile): JsonObject = buildJsonObject {
        put("tag", p.name)
        put("protocol", p.protocol.name.lowercase())
        put("settings", settings(p))
        put("streamSettings", streamSettings(p))
        if (p.mux.enabled) {
            put("mux", buildJsonObject {
                put("enabled", true); put("concurrency", p.mux.concurrency)
            })
        }
    }

    private fun settings(p: ServerProfile): JsonObject = buildJsonObject {
        when (p.protocol) {
            Protocol.VLESS -> putJsonArray("vnext") {
                add(buildJsonObject {
                    putJsonArray("users") {
                        add(buildJsonObject {
                            put("id", p.secret); put("encryption", "none")
                            p.flow?.let { put("flow", it) }
                        })
                    }
                    put("address", p.effectiveAddress); put("port", p.port)
                })
            }
            Protocol.VMESS -> putJsonArray("vnext") {
                add(buildJsonObject {
                    putJsonArray("users") {
                        add(buildJsonObject { put("id", p.secret); put("alterId", 0); put("security", "auto") })
                    }
                    put("address", p.effectiveAddress); put("port", p.port)
                })
            }
            Protocol.TROJAN -> putJsonArray("servers") {
                add(buildJsonObject {
                    put("address", p.effectiveAddress); put("port", p.port); put("password", p.secret)
                })
            }
            Protocol.SHADOWSOCKS -> putJsonArray("servers") {
                add(buildJsonObject {
                    put("address", p.effectiveAddress); put("port", p.port)
                    put("method", p.method.ifBlank { "aes-128-gcm" }); put("password", p.secret)
                })
            }
            Protocol.WIREGUARD -> {
                val w = p.wireGuard ?: WireGuardParams()
                put("secretKey", w.privateKey)
                putJsonArray("peers") {
                    add(buildJsonObject {
                        put("publicKey", w.peerPublicKey); put("endpoint", "${p.effectiveAddress}:${p.port}")
                        w.preSharedKey?.let { put("preSharedKey", it) }
                        putJsonArray("allowedIPs") { add("0.0.0.0/0"); add("::/0") }
                    })
                }
                putJsonArray("localAddress") { w.localAddresses.forEach { add(it) } }
                put("mtu", w.mtu)
                if (w.reserved.isNotEmpty()) {
                    putJsonArray("reserved") { w.reserved.forEach { add(it) } }
                }
            }
            Protocol.SOCKS, Protocol.HTTP -> putJsonArray("servers") {
                add(buildJsonObject {
                    put("address", p.effectiveAddress); put("port", p.port)
                    if (p.username.isNotBlank() || p.secret.isNotBlank()) {
                        putJsonArray("users") {
                            add(buildJsonObject { put("user", p.username); put("pass", p.secret) })
                        }
                    }
                })
            }
            Protocol.HYSTERIA2, Protocol.TUIC, Protocol.SSH ->
                // Xray-core has no Hy2/TUIC outbound. Consume sing-box for those
                // (the app's default engine); exported Xray configs skip them
                // loudly instead of emitting an invalid outbound.
                error("${p.protocol} is not supported by Xray-core; use the sing-box generator for ${p.name}")
        }
    }

    private fun streamSettings(p: ServerProfile): JsonObject = buildJsonObject {
        put("network", when (p.transport) {
            Transport.H2 -> "h2"
            Transport.HTTP_UPGRADE -> "httpupgrade"
            else -> p.transport.name.lowercase()
        })
        when (p.transport) {
            Transport.WS -> put("wsSettings", buildJsonObject {
                put("path", p.path ?: "/")
                if (!p.effectiveHost.isNullOrBlank()) {
                    put("headers", buildJsonObject { put("Host", p.effectiveHost) })
                }
            })
            Transport.GRPC -> put("grpcSettings", buildJsonObject {
                put("serviceName", p.serviceName ?: p.path ?: "")
                put("multiMode", false)
            })
            Transport.XHTTP -> put("xhttpSettings", buildJsonObject {
                put("path", p.path ?: "/")
                if (!p.effectiveHost.isNullOrBlank()) put("host", p.effectiveHost)
                put("mode", "auto")
            })
            Transport.HTTP_UPGRADE -> put("httpupgradeSettings", buildJsonObject {
                put("path", p.path ?: "/")
                if (!p.effectiveHost.isNullOrBlank()) put("host", p.effectiveHost)
            })
            Transport.KCP -> put("kcpSettings", buildJsonObject {
                put("mtu", 1350); put("tti", 50)
                put("uplinkCapacity", 12); put("downlinkCapacity", 12)
                putJsonArray("header") { add(buildJsonObject { put("type", "none") }) }
            })
            Transport.H2 -> put("httpSettings", buildJsonObject {
                put("path", p.path ?: "/")
                val host = p.effectiveHost
                if (!host.isNullOrBlank()) putJsonArray("host") { add(host) }
            })
            Transport.TCP -> Unit
        }
        if (p.security == Security.TLS) {
            put("security", "tls")
            put("tlsSettings", buildJsonObject {
                put("serverName", p.tlsServerName); put("allowInsecure", p.allowInsecure)
                put("fingerprint", fingerprint(p.fingerprint))
                if (p.alpn.isNotEmpty()) putJsonArray("alpn") { p.alpn.forEach { add(it) } }
            })
        }
        if (p.security == Security.REALITY) {
            put("security", "reality")
            put("realitySettings", buildJsonObject {
                put("serverName", p.tlsServerName); put("fingerprint", fingerprint(p.fingerprint))
                put("publicKey", p.realityPublicKey ?: ""); put("shortId", p.realityShortId ?: "")
                put("spiderX", p.realitySpiderX ?: "")
            })
        }
    }

    private fun fingerprint(f: UtlsFingerprint) = f.name.lowercase()
}

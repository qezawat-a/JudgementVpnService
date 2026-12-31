package com.judgementray.app.core.parser

import com.judgementray.app.core.model.*
import kotlinx.serialization.json.*
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64

/** Thrown on the first malformed link; [uri] keeps the offending input for the UI. */
class UriParseException(val uri: String, message: String) : Exception(message)

/**
 * Parses share links into [ServerProfile]:
 * `vless://`, `trojan://`, `vmess://` (base64 JSON), `ss://`, `wg://`/`wireguard://`,
 * `hy2://`/`hysteria2://`, `tuic://`.
 *
 * Query keys follow the de-facto standards used by v2rayNG / Nekoray / Hiddify
 * (`security`, `sni`, `host`, `path`, `type`, `flow`, `pbk`, `sid`, `spx`, `fp`,
 * `alpn`, `allowInsecure`, gRPC `authority`/`serviceName`/`mode`).
 */
object UriParser {

    fun parse(raw: String): ServerProfile {
        // Panels routinely emit raw spaces in remarks/query ("# My Node");
        // java.net.URI rejects them, so percent-encode spaces up front.
        // vmess bodies are base64, where spaces are meaningless padding.
        val input = if (raw.trim().startsWith("vmess://", true)) raw.trim()
        else raw.trim().replace(" ", "%20")
        return try {
            when {
                input.startsWith("vless://", true) -> parseVlessTrojan(input, Protocol.VLESS)
                input.startsWith("trojan://", true) -> parseVlessTrojan(input, Protocol.TROJAN)
                input.startsWith("vmess://", true) -> parseVmess(input)
                input.startsWith("ss://", true) -> parseShadowsocks(input)
                input.startsWith("wg://", true) || input.startsWith("wireguard://", true) ->
                    parseWireGuard(input)
                input.startsWith("hy2://", true) || input.startsWith("hysteria2://", true) ->
                    parseHysteria2(input)
                input.startsWith("tuic://", true) -> parseTuic(input)
                input.startsWith("ssh://", true) -> parseSsh(input)
                input.startsWith("socks://", true) || input.startsWith("socks5://", true) ||
                    input.startsWith("socks5h://", true) -> parseSocks(input)
                isHttpProxyLink(input) -> parseHttpProxy(input)
                else -> throw UriParseException(input, "Unsupported scheme")
            }
        } catch (e: UriParseException) {
            throw e
        } catch (e: Exception) {
            throw UriParseException(input, e.message ?: "Malformed link")
        }
    }

    /** Parse many links, skipping (and counting) malformed ones instead of failing the batch. */
    fun parseMany(lines: Iterable<String>): Pair<List<ServerProfile>, Int> {
        val out = mutableListOf<ServerProfile>()
        var skipped = 0
        for (line in lines) {
            val t = line.trim()
            if (t.isEmpty()) continue
            try { out += parse(t) } catch (_: UriParseException) { skipped++ }
        }
        return out to skipped
    }

    // ------------------------------------------------------------------ vless/trojan

    private fun parseVlessTrojan(raw: String, protocol: Protocol): ServerProfile {
        val uri = URI(raw)
        val q = query(uri)
        val isVless = protocol == Protocol.VLESS
        val security = when (q["security"]?.lowercase()) {
            "tls" -> Security.TLS
            "reality" -> Security.REALITY
            else -> if (isVless && q.containsKey("pbk")) Security.REALITY else Security.NONE
        }
        // TLS is implied by trojan links without an explicit security param.
        val effectiveSecurity = if (!isVless && security == Security.NONE) Security.TLS else security
        return ServerProfile(
            name = displayName(uri) ?: "${protocol.name.lowercase()}@${uri.host}",
            protocol = protocol,
            address = requireHost(uri, raw),
            port = uri.port.takeIf { it > 0 } ?: if (isVless) 443 else 443,
            secret = decode(uri.userInfo ?: ""),
            transport = parseTransport(q["type"]),
            security = effectiveSecurity,
            sni = q["sni"] ?: q["serverName"] ?: q["authority"],
            host = q["host"],
            path = q["path"],
            alpn = q["alpn"]?.split(",")?.filter { it.isNotBlank() } ?: emptyList(),
            fingerprint = parseFingerprint(q["fp"]),
            allowInsecure = q["allowInsecure"].truthy() || q["insecure"].truthy(),
            flow = q["flow"],
            realityPublicKey = q["pbk"],
            realityShortId = q["sid"],
            realitySpiderX = q["spx"],
            // `authority` is the gRPC :authority (a host), not the service name.
            serviceName = q["serviceName"],
        )
    }

    // ------------------------------------------------------------------ vmess

    private fun parseVmess(raw: String): ServerProfile {
        val b64 = raw.removePrefix("vmess://").substringBefore("#").trim()
        val jsonText = String(base64Decode(b64), StandardCharsets.UTF_8)
        val o = Json.parseToJsonElement(jsonText).jsonObject
        fun s(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val net = s("net").lowercase()
        val tls = s("tls")
        return ServerProfile(
            name = s("ps").ifBlank { "vmess@${s("add")}" },
            protocol = Protocol.VMESS,
            address = s("add"),
            port = s("port").toIntOrNull() ?: 443,
            secret = s("id"),
            method = s("scy").takeIf { it in setOf("auto", "none", "zero", "aes-128-gcm", "chacha20-poly1305", "aes-128-ctr") } ?: "",
            transport = parseTransport(net),
            serviceName = if (net == "grpc") s("path").ifBlank { null } else null,
            security = if (tls.equals("tls", true)) Security.TLS else Security.NONE,
            sni = s("sni").ifBlank { null },
            host = s("host").ifBlank { null },
            path = s("path").ifBlank { null },
            alpn = s("alpn").split(",").filter { it.isNotBlank() },
            fingerprint = parseFingerprint(s("fp").ifBlank { null }),
            allowInsecure = s("allowInsecure").truthy(),
        )
    }

    // ------------------------------------------------------------------ shadowsocks

    private fun parseShadowsocks(raw: String): ServerProfile {
        val body = raw.removePrefix("ss://")
        val name = body.substringAfter("#", "").let { if (it.isBlank()) null else decode(it) }
        val noFrag = body.substringBefore("#")
        // Form A: ss://base64(method:password)@host:port   Form B: ss://base64(method:password@host:port)
        val (credB64, authority) = if (noFrag.contains("@")) {
            noFrag.substringBeforeLast("@") to noFrag.substringAfterLast("@")
        } else {
            String(base64Decode(noFrag), StandardCharsets.UTF_8).let { decoded ->
                decoded.substringBeforeLast("@") to decoded.substringAfterLast("@")
            }
        }
        // SIP002 allows plain percent-encoded userinfo (required for 2022-blake3
        // ciphers): "method:password". Only base64-decode when there's no ':'.
        val plainCred = decode(credB64)
        val cred = if (plainCred.contains(":")) plainCred
        else String(base64Decode(credB64), StandardCharsets.UTF_8)
        val method = cred.substringBefore(":")
        val password = cred.substringAfter(":", "")
        // Drop SIP002 "/?plugin=..." so the port parses instead of silently
        // falling back to 8388.
        val hostPort = authority.substringBefore("?").substringBefore("/")
        val host = hostPort.substringBeforeLast(":").trim('[', ']')
        val port = hostPort.substringAfterLast(":").toIntOrNull() ?: 8388
        return ServerProfile(
            name = name ?: "ss@$host",
            protocol = Protocol.SHADOWSOCKS,
            address = host, port = port, secret = password, method = method,
        )
    }

    // ------------------------------------------------------------------ wireguard

    private fun parseWireGuard(raw: String): ServerProfile {
        val uri = URI(raw)
        val q = query(uri)
        val address = requireHost(uri, raw)
        val local = (q["address"] ?: q["localAddress"] ?: "172.16.0.2/32")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }
        // Compared against lowercased keys, so every entry must be lowercase
        // (the old "localAddress" never matched and leaked into `extra`).
        val known = setOf(
            "publickey", "presharedkey", "privatekey", "address", "localaddress",
            "mtu", "reserved", "name"
        )
        return ServerProfile(
            name = displayName(uri) ?: "wg@$address",
            protocol = Protocol.WIREGUARD,
            address = address,
            port = uri.port.takeIf { it > 0 } ?: 51820,
            wireGuard = WireGuardParams(
                privateKey = q["privatekey"] ?: decode(uri.userInfo ?: ""),
                peerPublicKey = q["publickey"] ?: "",
                preSharedKey = q["presharedkey"],
                localAddresses = local,
                mtu = q["mtu"]?.toIntOrNull() ?: 1280,
                reserved = q["reserved"]?.split(",")?.mapNotNull { it.trim().toIntOrNull() } ?: emptyList(),
                extra = q.filterKeys { it.lowercase() !in known },
            ),
        )
    }

    // ------------------------------------------------------------------ hysteria2 / tuic

    private fun parseHysteria2(raw: String): ServerProfile {
        val uri = URI(raw.replaceFirst("hysteria2://", "hy2://"))
        val q = query(uri)
        val address = requireHost(uri, raw)
        return ServerProfile(
            name = displayName(uri) ?: "hy2@$address",
            protocol = Protocol.HYSTERIA2,
            address = address,
            port = uri.port.takeIf { it > 0 } ?: 443,
            secret = decode(uri.userInfo ?: ""),
            security = Security.TLS,
            sni = q["sni"],
            alpn = q["alpn"]?.split(",")?.filter { it.isNotBlank() } ?: listOf("h3"),
            allowInsecure = q["insecure"].truthy() || q["allowInsecure"].truthy(),
            hysteria2 = Hysteria2Params(
                upMbps = q["upmbps"]?.toIntOrNull(),
                downMbps = q["downmbps"]?.toIntOrNull(),
                obfsPassword = q["obfs-password"]?.takeIf { q["obfs"] == "salamander" }
                    ?: q["obfs-password"],
                serverPorts = q["ports"],
            ),
        )
    }

    private fun parseTuic(raw: String): ServerProfile {
        val uri = URI(raw)
        val q = query(uri)
        val address = requireHost(uri, raw)
        val userInfo = decode(uri.userInfo ?: "")
        return ServerProfile(
            name = displayName(uri) ?: "tuic@$address",
            protocol = Protocol.TUIC,
            address = address,
            port = uri.port.takeIf { it > 0 } ?: 443,
            secret = userInfo.substringAfter(":", ""),
            uuid = userInfo.substringBefore(":"),
            security = Security.TLS,
            sni = q["sni"],
            alpn = q["alpn"]?.split(",")?.filter { it.isNotBlank() } ?: listOf("h3"),
            allowInsecure = q["insecure"].truthy(),
            tuic = TuicParams(
                congestionControl = q["congestion_control"] ?: "bbr",
                udpRelayMode = q["udp_relay_mode"] ?: "native",
            ),
        )
    }

    // ------------------------------------------------------------------ ssh / socks / http

    private fun parseSsh(raw: String): ServerProfile {
        val uri = URI(raw)
        val q = query(uri)
        val address = requireHost(uri, raw)
        val userInfo = decode(uri.rawUserInfo ?: "")
        val user = userInfo.substringBefore(":").ifBlank { q["user"] ?: "root" }
        val pass = if (userInfo.contains(":")) userInfo.substringAfter(":") else q["password"].orEmpty()
        val key = (q["privateKey"] ?: q["pk"] ?: q["private_key"]).orEmpty().let { k ->
            if (k.isNotBlank() && !k.contains("PRIVATE KEY")) {
                // Some exporters base64 the PEM to keep the link on one line.
                runCatching { String(base64Decode(k), StandardCharsets.UTF_8) }.getOrDefault(k)
            } else k
        }
        return ServerProfile(
            name = displayName(uri) ?: "ssh@$address",
            protocol = Protocol.SSH,
            address = address,
            port = uri.port.takeIf { it > 0 } ?: 22,
            username = user,
            secret = pass,
            ssh = SshParams(
                privateKey = key,
                privateKeyPassphrase = (q["passphrase"] ?: q["privateKeyPassphrase"]).orEmpty(),
                hostKeys = (q["hostKey"] ?: q["host_key"])?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                    ?: emptyList(),
            ),
        )
    }

    /**
     * `socks://base64(user:pass)@host:port#name` (v2rayNG), `socks5://user:pass@host:port`,
     * or `socks://host:port` without auth.
     */
    private fun parseSocks(raw: String): ServerProfile {
        val normalized = raw.replaceFirst(Regex("^socks5h?://", RegexOption.IGNORE_CASE), "socks://")
        val uri = URI(normalized)
        val address = requireHost(uri, raw)
        val (user, pass) = userPass(uri.rawUserInfo)
        return ServerProfile(
            name = displayName(uri) ?: "socks@$address",
            protocol = Protocol.SOCKS,
            address = address,
            port = uri.port.takeIf { it > 0 } ?: 1080,
            username = user, secret = pass,
        )
    }

    private fun parseHttpProxy(raw: String): ServerProfile {
        val uri = URI(raw)
        val address = requireHost(uri, raw)
        val tls = raw.startsWith("https://", true)
        val (user, pass) = userPass(uri.rawUserInfo)
        return ServerProfile(
            name = displayName(uri) ?: "http@$address",
            protocol = Protocol.HTTP,
            address = address,
            port = uri.port.takeIf { it > 0 } ?: if (tls) 443 else 8080,
            username = user, secret = pass,
            security = if (tls) Security.TLS else Security.NONE,
        )
    }

    /** user:pass, either percent-encoded or base64("user:pass"). */
    private fun userPass(rawUserInfo: String?): Pair<String, String> {
        if (rawUserInfo.isNullOrBlank()) return "" to ""
        val plain = decode(rawUserInfo)
        if (plain.contains(":")) return plain.substringBefore(":") to plain.substringAfter(":")
        val b64 = runCatching { String(base64Decode(plain), StandardCharsets.UTF_8) }.getOrNull()
        if (b64 != null && b64.contains(":") && b64.all { it.code in 32..126 }) {
            return b64.substringBefore(":") to b64.substringAfter(":")
        }
        return plain to ""
    }

    /**
     * An http(s) line is an HTTP *proxy* only when it looks like one: credentials
     * or a #name, and no path/query. Anything else (e.g. `https://panel/sub?token=`)
     * stays a subscription URL.
     */
    fun isHttpProxyLink(line: String): Boolean {
        val t = line.trim()
        if (!(t.startsWith("http://", true) || t.startsWith("https://", true))) return false
        val uri = runCatching { URI(t.replace(" ", "%20")) }.getOrNull() ?: return false
        if (uri.host == null && uri.authority == null) return false
        val pathEmpty = uri.rawPath.isNullOrEmpty() || uri.rawPath == "/"
        if (!pathEmpty || uri.rawQuery != null) return false
        return !uri.rawUserInfo.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()
    }

    // ------------------------------------------------------------------ export one URI

    /** Serialize back to a share link. WireGuard/Hysteria2/TUIC links are lossy by design in most clients. */
    fun toUri(p: ServerProfile): String {
        val name = "#${encode(p.name)}"
        fun q(params: Map<String, String?>): String =
            params.filterValues { !it.isNullOrBlank() }.entries
                .joinToString("&") { "${it.key}=${encode(it.value!!)}" }
                .let { if (it.isEmpty()) "" else "?$it" }
        val bracketHost = if (":" in p.address && !p.address.startsWith("[")) "[${p.address}]" else p.address
        return when (p.protocol) {
            Protocol.VLESS, Protocol.TROJAN -> {
                val scheme = p.protocol.name.lowercase()
                val params = mutableMapOf(
                    "encryption" to if (p.protocol == Protocol.VLESS) "none" else null,
                    "security" to when (p.security) {
                        Security.TLS -> "tls"; Security.REALITY -> "reality"; Security.NONE -> "none"
                    },
                    "type" to p.transport.label,
                    "sni" to p.effectiveSni,
                    "host" to p.effectiveHost,
                    "path" to p.path,
                    "flow" to p.flow,
                    "fp" to p.fingerprint.name.lowercase(),
                    "alpn" to p.alpn.joinToString(",").ifBlank { null },
                    "allowInsecure" to if (p.allowInsecure) "1" else null,
                    "pbk" to p.realityPublicKey, "sid" to p.realityShortId, "spx" to p.realitySpiderX,
                    "serviceName" to p.serviceName,
                )
                if (p.transport == Transport.TCP) params.remove("type")
                "${scheme}://${encode(p.secret)}@${bracketHost}:${p.port}${q(params)}$name"
            }
            Protocol.WIREGUARD -> {
                val w = p.wireGuard ?: WireGuardParams()
                val params = mutableMapOf(
                    "publickey" to w.peerPublicKey,
                    "presharedkey" to w.preSharedKey,
                    "address" to w.localAddresses.joinToString(","),
                    "mtu" to w.mtu.toString(),
                    "reserved" to w.reserved.joinToString(",").ifBlank { null },
                )
                params.putAll(w.extra)
                "wg://${encode(w.privateKey)}@${bracketHost}:${p.port}${q(params)}$name"
            }
            Protocol.HYSTERIA2 -> {
                val h = p.hysteria2 ?: Hysteria2Params()
                val params = mutableMapOf(
                    "sni" to p.effectiveSni,
                    "insecure" to if (p.allowInsecure) "1" else null,
                    "upmbps" to h.upMbps?.toString(), "downmbps" to h.downMbps?.toString(),
                    "obfs" to if (!h.obfsPassword.isNullOrBlank()) "salamander" else null,
                    "obfs-password" to h.obfsPassword,
                    "ports" to h.serverPorts,
                    "alpn" to p.alpn.joinToString(",").ifBlank { null },
                )
                "hy2://${encode(p.secret)}@${bracketHost}:${p.port}${q(params)}$name"
            }
            Protocol.TUIC -> {
                val uuid = p.uuid
                val params = mutableMapOf(
                    "sni" to p.effectiveSni,
                    "alpn" to p.alpn.joinToString(",").ifBlank { null },
                    "congestion_control" to p.tuic?.congestionControl,
                    "udp_relay_mode" to p.tuic?.udpRelayMode,
                    "insecure" to if (p.allowInsecure) "1" else null,
                )
                "tuic://${encode(uuid)}:${encode(p.secret)}@${bracketHost}:${p.port}${q(params)}$name"
            }
            Protocol.SOCKS -> {
                val auth = if (p.username.isNotBlank() || p.secret.isNotBlank())
                    androidBase64("${p.username}:${p.secret}", urlSafe = true).trimEnd('=') + "@" else ""
                "socks://$auth${bracketHost}:${p.port}$name"
            }
            Protocol.HTTP -> {
                val scheme = if (p.security == Security.TLS) "https" else "http"
                val auth = if (p.username.isNotBlank() || p.secret.isNotBlank())
                    "${encode(p.username)}:${encode(p.secret)}@" else ""
                "$scheme://$auth${bracketHost}:${p.port}$name"
            }
            Protocol.SSH -> {
                val s = p.ssh ?: SshParams()
                val params = mutableMapOf(
                    "privateKey" to s.privateKey.ifBlank { null }?.let { androidBase64(it, urlSafe = true).trimEnd('=') },
                    "passphrase" to s.privateKeyPassphrase.ifBlank { null },
                    "hostKey" to s.hostKeys.joinToString(",").ifBlank { null },
                )
                val auth = encode(p.username.ifBlank { "root" }) + if (p.secret.isNotBlank()) ":${encode(p.secret)}" else ""
                "ssh://$auth@${bracketHost}:${p.port}${q(params)}$name"
            }
            Protocol.SHADOWSOCKS -> {
                val cred = androidBase64("${p.method}:${p.secret}", urlSafe = true).trimEnd('=')
                "ss://$cred@${bracketHost}:${p.port}$name"
            }
            Protocol.VMESS -> {
                val obj = buildJsonObject {
                    put("v", "2"); put("ps", p.name); put("add", p.effectiveAddress)
                    put("port", p.port); put("id", p.secret); put("aid", 0)
                    put("net", if (p.transport == Transport.H2) "h2" else p.transport.label); put("type", "none")
                    put("host", p.effectiveHost ?: ""); put("path", p.path ?: "")
                    put("tls", if (p.security == Security.TLS) "tls" else "")
                    put("sni", p.effectiveSni ?: ""); put("alpn", p.alpn.joinToString(","))
                    put("fp", p.fingerprint.name.lowercase())
                }.toString()
                "vmess://${androidBase64(obj)}" + name
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun displayName(uri: URI): String? =
        uri.fragment?.let { decode(it).trim() }?.takeIf { it.isNotBlank() }

    /** Panels spell booleans as "1", "true", "True", "yes" interchangeably. */
    private fun String?.truthy(): Boolean =
        this == "1" || this.equals("true", true) || this.equals("yes", true)

    // java.net.URI keeps IPv6 hosts bracketed ("[2a06::1]"); store them bare so
    // sockets, sing-box and Xray all accept the address.
    private fun requireHost(uri: URI, raw: String): String =
        uri.host?.trim('[', ']') ?: uri.authority?.substringAfter("@")?.substringBefore(":")?.substringBefore("/")
            ?.trim('[', ']')
            ?: throw UriParseException(raw, "Missing host")

    private fun query(uri: URI): Map<String, String> {
        val raw = uri.rawQuery ?: return emptyMap()
        return raw.split("&").filter { it.isNotBlank() }.associate { part ->
            val k = part.substringBefore("="); val v = part.substringAfter("=", "")
            decode(k) to decode(v)
        }
    }

    private fun parseTransport(raw: String?): Transport = when (raw?.lowercase()) {
        "ws", "websocket" -> Transport.WS
        "grpc" -> Transport.GRPC
        "xhttp", "splithttp" -> Transport.XHTTP
        "httpupgrade" -> Transport.HTTP_UPGRADE
        "h2", "http" -> Transport.H2
        "kcp", "mkcp" -> Transport.KCP
        else -> Transport.TCP
    }

    private fun parseFingerprint(raw: String?): UtlsFingerprint = when (raw?.lowercase()) {
        "firefox" -> UtlsFingerprint.FIREFOX
        "safari" -> UtlsFingerprint.SAFARI
        "ios" -> UtlsFingerprint.IOS
        "edge" -> UtlsFingerprint.EDGE
        "random" -> UtlsFingerprint.RANDOM
        "randomizedalpn", "randomized_alpn" -> UtlsFingerprint.RANDOMIZED_ALPN
        else -> UtlsFingerprint.CHROME
    }

    internal fun decode(s: String): String =
        URLDecoder.decode(s, StandardCharsets.UTF_8.name())

    internal fun encode(s: String): String =
        java.net.URLEncoder.encode(s, StandardCharsets.UTF_8.name())
            .replace("+", "%20")

    internal fun base64Decode(s: String): ByteArray {
        var t = s.trim().replace('-', '+').replace('_', '/').filter { !it.isWhitespace() }
        while (t.length % 4 != 0) t += "="
        return Base64.getDecoder().decode(t)
    }

    internal fun androidBase64(s: String, urlSafe: Boolean = false): String {
        val enc = if (urlSafe) Base64.getUrlEncoder() else Base64.getEncoder()
        return if (urlSafe) enc.encodeToString(s.toByteArray(StandardCharsets.UTF_8))
        else enc.encodeToString(s.toByteArray(StandardCharsets.UTF_8))
    }
}

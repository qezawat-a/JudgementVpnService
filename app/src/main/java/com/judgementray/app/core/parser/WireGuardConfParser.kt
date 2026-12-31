package com.judgementray.app.core.parser

import com.judgementray.app.core.model.Protocol
import com.judgementray.app.core.model.ServerProfile
import com.judgementray.app.core.model.WireGuardParams

/**
 * Standard WireGuard `.conf` (wg-quick) text:
 * ```
 * [Interface]
 * PrivateKey = ...
 * Address = 10.0.0.2/32, fd00::2/128
 * MTU = 1280
 * [Peer]
 * PublicKey = ...
 * PresharedKey = ...
 * Endpoint = host:51820
 * ```
 * A file may hold several [Interface]/[Peer] pairs (one profile per peer).
 * WARP-style `Reserved = 1,2,3` (or a base64 client id) is honoured too.
 */
object WireGuardConfParser {

    fun looksLikeConf(text: String): Boolean =
        text.contains("[Interface]", ignoreCase = true) && text.contains("[Peer]", ignoreCase = true)

    fun parse(text: String, name: String? = null): List<ServerProfile> {
        val out = mutableListOf<ServerProfile>()
        var iface = mutableMapOf<String, String>()
        var peer: MutableMap<String, String>? = null
        var section = ""
        fun flushPeer() {
            val p = peer ?: return
            peer = null
            buildProfile(iface, p, name, out.size)?.let { out += it }
        }
        for (rawLine in text.lines()) {
            val line = rawLine.substringBefore("#").trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                val s = line.substring(1, line.length - 1).trim().lowercase()
                if (s == "interface") { flushPeer(); iface = mutableMapOf() }
                if (s == "peer") { flushPeer(); peer = mutableMapOf() }
                section = s
                continue
            }
            val key = line.substringBefore("=").trim().lowercase()
            val value = line.substringAfter("=", "").trim()
            when (section) {
                "interface" -> iface[key] = if (key == "address" && iface.containsKey(key)) iface[key] + "," + value else value
                "peer" -> peer?.put(key, value)
            }
        }
        flushPeer()
        return out
    }

    private fun buildProfile(
        iface: Map<String, String>, peer: Map<String, String>, name: String?, index: Int,
    ): ServerProfile? {
        val privateKey = iface["privatekey"] ?: return null
        val publicKey = peer["publickey"] ?: return null
        val endpoint = peer["endpoint"] ?: return null
        val (host, port) = splitEndpoint(endpoint)
        if (host.isBlank()) return null
        val addresses = (iface["address"] ?: "172.16.0.2/32").split(",").map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { if ('/' in it) it else if (':' in it) "$it/128" else "$it/32" }
        val reserved = (peer["reserved"] ?: iface["reserved"])?.let(::parseReserved) ?: emptyList()
        val base = name?.takeIf { it.isNotBlank() } ?: "WireGuard $host"
        return ServerProfile(
            name = if (index == 0) base else "$base (${index + 1})",
            protocol = Protocol.WIREGUARD,
            address = host,
            port = port ?: 51820,
            wireGuard = WireGuardParams(
                privateKey = privateKey,
                peerPublicKey = publicKey,
                preSharedKey = peer["presharedkey"]?.takeIf { it.isNotBlank() },
                localAddresses = addresses,
                mtu = iface["mtu"]?.toIntOrNull() ?: 1280,
                reserved = reserved,
            ),
        )
    }

    private fun splitEndpoint(endpoint: String): Pair<String, Int?> {
        val e = endpoint.trim()
        if (e.startsWith("[")) {
            return e.substringAfter("[").substringBefore("]") to e.substringAfter("]:", "").toIntOrNull()
        }
        val colons = e.count { it == ':' }
        return if (colons == 1) e.substringBefore(":") to e.substringAfter(":").toIntOrNull() else e to null
    }

    private fun parseReserved(v: String): List<Int> {
        val nums = v.split(",").mapNotNull { it.trim().toIntOrNull() }
        if (nums.size == 3) return nums
        return runCatching { UriParser.base64Decode(v.trim()).map { it.toInt() and 0xff } }
            .getOrNull()?.takeIf { it.size == 3 } ?: emptyList()
    }
}

package com.judgementray.app.core.parser

import com.judgementray.app.core.model.ServerProfile
import com.judgementray.app.core.model.SubscriptionInfo
import java.nio.charset.StandardCharsets

/**
 * Subscription body formats seen in the wild:
 *  1. Base64 blob of newline-separated share links (most panels)
 *  2. Plain newline-separated share links
 *  3. Clash YAML body (handled by the caller fetching with a Clash UA first,
 *     then falling back here) — see data.remote.SubscriptionFetcher order.
 */
object SubscriptionParser {

    data class Result(
        val profiles: List<ServerProfile>,
        val skippedLines: Int,
        val wasBase64: Boolean,
    )

    fun parse(body: String, subscriptionId: String? = null): Result {
        val trimmed = body.trim()
        if (WireGuardConfParser.looksLikeConf(trimmed)) {
            val wg = WireGuardConfParser.parse(trimmed)
            return Result(
                profiles = if (subscriptionId == null) wg else wg.map { it.copy(subscriptionId = subscriptionId) },
                skippedLines = 0, wasBase64 = false,
            )
        }
        var text: String
        var wasBase64 = false
        val candidateLines = trimmed.lines().filter { it.isNotBlank() }
        val looksLikeLinks = candidateLines.isNotEmpty() && candidateLines.all { isShareLink(it.trim()) }
        if (looksLikeLinks) {
            text = trimmed
        } else {
            // Whole-body base64 (allow missing padding / URL-safe alphabet / embedded newlines).
            try {
                val decoded = String(UriParser.base64Decode(trimmed), StandardCharsets.UTF_8)
                if (decoded.lines().any { isShareLink(it.trim()) }) {
                    text = decoded; wasBase64 = true
                } else {
                    // Maybe only some lines are base64 blobs (rare); fall back to line mode.
                    text = trimmed
                }
            } catch (_: Exception) {
                text = trimmed
            }
        }
        val (profiles, skipped) = UriParser.parseMany(
            text.lines().map { line ->
                // A line may itself be a base64 blob (some providers emit one link per line, encoded).
                val t = line.trim()
                if (!isShareLink(t)) {
                    try {
                        val d = String(UriParser.base64Decode(t), StandardCharsets.UTF_8).trim()
                        if (isShareLink(d)) d else t
                    } catch (_: Exception) { t }
                } else t
            }
        )
        return Result(
            profiles = if (subscriptionId == null) profiles
            else profiles.map { it.copy(subscriptionId = subscriptionId) },
            skippedLines = skipped,
            wasBase64 = wasBase64,
        )
    }

    fun isShareLink(line: String): Boolean {
        val t = line.trim()
        return SCHEMES.any { t.startsWith(it, ignoreCase = true) } || UriParser.isHttpProxyLink(t)
    }

    /** Export profiles as a base64 subscription body (v2rayNG-style). */
    fun encodeSubscription(profiles: List<ServerProfile>): String {
        val joined = profiles.joinToString("\n") { UriParser.toUri(it) }
        return UriParser.androidBase64(joined)
    }

    /**
     * `Subscription-Userinfo: upload=111; download=222; total=333; expire=1893456000`
     * Header name is case-insensitive; values are bytes, expire is epoch seconds.
     */
    fun parseUserInfo(headerValue: String?): SubscriptionInfo? {
        if (headerValue.isNullOrBlank()) return null
        val parts = headerValue.split(";").map { it.trim() }
            .mapNotNull { part ->
                val k = part.substringBefore("=").trim().lowercase()
                val v = part.substringAfter("=", "").trim().toLongOrNull() ?: return@mapNotNull null
                k to v
            }.toMap()
        if (parts.isEmpty()) return null
        return SubscriptionInfo(
            uploadBytes = parts["upload"] ?: 0,
            downloadBytes = parts["download"] ?: 0,
            totalBytes = parts["total"] ?: 0,
            expireEpochSec = parts["expire"] ?: 0,
        )
    }

    private val SCHEMES = listOf(
        "vless://", "vmess://", "trojan://", "ss://", "wg://", "wireguard://",
        "hy2://", "hysteria2://", "tuic://", "ssh://", "socks://", "socks5://", "socks5h://",
    )
}

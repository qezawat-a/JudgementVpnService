package com.judgementray.app.data.remote

import com.judgementray.app.core.model.ServerProfile
import com.judgementray.app.core.model.SubscriptionInfo
import com.judgementray.app.core.parser.SubscriptionParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class FetchedSubscription(
    val profiles: List<ServerProfile>,
    val skippedLines: Int,
    val userInfo: SubscriptionInfo?,
    val profileTitle: String?,
)

/**
 * Fetches a subscription URL and parses whatever the panel returns.
 * Some panels only serve Clash YAML to Clash user-agents, so we retry with a
 * Mihomo UA when the plain-UA body yields zero share links (Clash YAML import
 * itself is Phase 4 work — see README roadmap).
 */
@Singleton
class SubscriptionFetcher @Inject constructor() {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun fetch(url: String, subscriptionId: String): FetchedSubscription {
        val first = fetchOnce(url, userAgent = "JudgementRay/0.1")
        if (first.profiles.isNotEmpty()) {
            return first.copy(profiles = tag(first.profiles, subscriptionId), userInfo = first.userInfo)
        }
        val clashUa = fetchOnce(url, userAgent = "clash.meta/1.18")
        return if (clashUa.profiles.isNotEmpty() || clashUa.userInfo != null) {
            clashUa.copy(profiles = tag(clashUa.profiles, subscriptionId))
        } else first.copy(profiles = tag(first.profiles, subscriptionId))
    }

    private fun tag(profiles: List<ServerProfile>, subscriptionId: String) =
        profiles.map { if (it.subscriptionId == subscriptionId) it else it.copy(subscriptionId = subscriptionId) }

    private fun fetchOnce(url: String, userAgent: String): FetchedSubscription {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "text/plain, application/yaml, application/json")
            .build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code} from subscription URL" }
            val body = response.body?.string().orEmpty()
            val parsed = SubscriptionParser.parse(body)
            return FetchedSubscription(
                profiles = parsed.profiles,
                skippedLines = parsed.skippedLines,
                userInfo = SubscriptionParser.parseUserInfo(
                    response.header("Subscription-Userinfo")
                ),
                profileTitle = response.header("Profile-Title")
                    ?.trim('"', ' ')
                    ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) },
            )
        }
    }
}

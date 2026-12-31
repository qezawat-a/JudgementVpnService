package com.judgementray.app.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class TrafficStats(val uploadBps: Long = 0, val downloadBps: Long = 0)

enum class ConnectionPhase { DISCONNECTED, CONNECTING, CONNECTED }

/** Global connection state observed by the UI (survives Activity recreation). */
object VpnState {
    private val _phase = MutableStateFlow(ConnectionPhase.DISCONNECTED)
    val phase: StateFlow<ConnectionPhase> = _phase

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    private val _stats = MutableStateFlow(TrafficStats())
    val stats: StateFlow<TrafficStats> = _stats

    private val _activeProfileName = MutableStateFlow<String?>(null)
    val activeProfileName: StateFlow<String?> = _activeProfileName

    /** Server the smart (urltest) group is actually using right now, and its delay. */
    private val _currentNode = MutableStateFlow<String?>(null)
    val currentNode: StateFlow<String?> = _currentNode
    private val _currentDelayMs = MutableStateFlow<Int?>(null)
    val currentDelayMs: StateFlow<Int?> = _currentDelayMs

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    internal fun setConnecting(profileName: String?) {
        _lastError.value = null
        _activeProfileName.value = profileName
        _phase.value = ConnectionPhase.CONNECTING
    }

    internal fun setConnected(value: Boolean, profileName: String? = null) {
        _connected.value = value
        _phase.value = if (value) ConnectionPhase.CONNECTED else ConnectionPhase.DISCONNECTED
        _activeProfileName.value = if (value) profileName else null
        if (!value) {
            _stats.value = TrafficStats()
            _currentNode.value = null
            _currentDelayMs.value = null
        }
    }

    internal fun setError(message: String?) { _lastError.value = message }

    internal fun setStats(stats: TrafficStats) { _stats.value = stats }

    internal fun setCurrentNode(name: String?, delayMs: Int?) {
        _currentNode.value = name
        _currentDelayMs.value = delayMs
    }

    fun consumeError() { _lastError.value = null }
}

/**
 * Tiny client for sing-box's Clash API (enabled on 127.0.0.1 with a random
 * secret in the engine config). Used for live traffic and to show which
 * server the smart group picked.
 */
class ClashApiClient(private val port: Int, private val secret: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    private fun get(path: String): String? = runCatching {
        val request = Request.Builder()
            .url("http://127.0.0.1:$port$path")
            .header("Authorization", "Bearer $secret")
            .build()
        http.newCall(request).execute().use { if (it.isSuccessful) it.body?.string() else null }
    }.getOrNull()

    /** Total bytes (upload, download) since the core started. */
    fun totals(): Pair<Long, Long>? {
        val body = get("/connections") ?: return null
        val o = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val up = o["uploadTotal"]?.jsonPrimitive?.longOrNull ?: return null
        val down = o["downloadTotal"]?.jsonPrimitive?.longOrNull ?: return null
        return up to down
    }

    /** Follows a group (selector -> urltest) down to the real server, with its last delay. */
    fun resolveNow(group: String): Pair<String, Int?>? {
        var name = group
        repeat(4) {
            val body = get("/proxies/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")) ?: return null
            val o = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
            val now = o["now"]?.jsonPrimitive?.content
            if (now.isNullOrBlank()) {
                val delay = runCatching {
                    o["history"]?.jsonArray?.lastOrNull()?.jsonObject?.get("delay")?.jsonPrimitive?.intOrNull
                }.getOrNull()
                return name to delay?.takeIf { it > 0 }
            }
            name = now
        }
        return name to null
    }
}

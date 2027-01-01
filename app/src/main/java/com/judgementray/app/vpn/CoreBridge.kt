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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class TrafficStats(
    val uploadBps: Long = 0,
    val downloadBps: Long = 0,
    /** Session totals since the core started. */
    val uploadTotal: Long = 0,
    val downloadTotal: Long = 0,
)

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

    /** Wall-clock time the tunnel came up (for the connection timer); 0 when down. */
    private val _connectedSince = MutableStateFlow(0L)
    val connectedSince: StateFlow<Long> = _connectedSince

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    internal fun setConnecting(profileName: String?) {
        _lastError.value = null
        _activeProfileName.value = profileName
        _phase.value = ConnectionPhase.CONNECTING
    }

    internal fun setConnected(value: Boolean, profileName: String? = null) {
        if (!value) _history.value = emptyList()
        _connected.value = value
        _connectedSince.value = if (value) System.currentTimeMillis() else 0L
        _phase.value = if (value) ConnectionPhase.CONNECTED else ConnectionPhase.DISCONNECTED
        _activeProfileName.value = if (value) profileName else null
        if (!value) {
            _stats.value = TrafficStats()
            _currentNode.value = null
            _currentDelayMs.value = null
        }
    }

    internal fun setError(message: String?) { _lastError.value = message }

    /** Last 60 s of (upload, download) speed for the Home graph; survives leaving the screen. */
    private val _history = MutableStateFlow<List<Pair<Long, Long>>>(emptyList())
    val history: StateFlow<List<Pair<Long, Long>>> = _history

    internal fun setStats(stats: TrafficStats) {
        _stats.value = stats
        _history.value = (_history.value + (stats.uploadBps to stats.downloadBps)).takeLast(60)
    }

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

    /** Switches a selector group (e.g. the main proxy selector) to [name] live. */
    fun select(group: String, name: String): Boolean = runCatching {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("name", kotlinx.serialization.json.JsonPrimitive(name))
        }.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url("http://127.0.0.1:$port/proxies/" + URLEncoder.encode(group, "UTF-8").replace("+", "%20"))
            .header("Authorization", "Bearer $secret")
            .put(body)
            .build()
        http.newCall(request).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    /** Total bytes (upload, download) since the core started. */
    fun totals(): Pair<Long, Long>? {
        val body = get("/connections") ?: return null
        val o = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val up = o["uploadTotal"]?.jsonPrimitive?.longOrNull ?: return null
        val down = o["downloadTotal"]?.jsonPrimitive?.longOrNull ?: return null
        return up to down
    }

    /**
     * Real delay through one outbound (HTTP request via the core), like
     * v2rayNG's "real delay". Null = timeout/failure.
     */
    fun delay(tag: String, url: String, timeoutMs: Int): Int? = runCatching {
        val client = http.newBuilder()
            .readTimeout(timeoutMs + 3000L, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 5000L, TimeUnit.MILLISECONDS)
            .build()
        val path = "/proxies/" + URLEncoder.encode(tag, "UTF-8").replace("+", "%20") +
            "/delay?timeout=$timeoutMs&url=" + URLEncoder.encode(url, "UTF-8")
        val request = Request.Builder()
            .url("http://127.0.0.1:$port$path")
            .header("Authorization", "Bearer $secret")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body?.string() ?: return@use null
            json.parseToJsonElement(body).jsonObject["delay"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
        }
    }.getOrNull()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /**
     * Re-tests every member of a urltest group right now. sing-box updates the
     * group's history and switches it to the fastest live member. Returns how
     * many members answered.
     */
    fun retestGroup(group: String, url: String, timeoutMs: Int): Int = runCatching {
        val client = http.newBuilder()
            .readTimeout(timeoutMs + 5000L, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 8000L, TimeUnit.MILLISECONDS)
            .build()
        val request = Request.Builder()
            .url("http://127.0.0.1:$port/group/${enc(group)}/delay?timeout=$timeoutMs&url=${URLEncoder.encode(url, "UTF-8")}")
            .header("Authorization", "Bearer $secret")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@use 0
            val body = resp.body?.string() ?: return@use 0
            json.parseToJsonElement(body).jsonObject.values.count {
                (it.jsonPrimitive.intOrNull ?: 0) > 0
            }
        }
    }.getOrDefault(0)

    /** Closes every open connection so apps reconnect (through the new server). */
    fun closeAllConnections(): Boolean = runCatching {
        val request = Request.Builder()
            .url("http://127.0.0.1:$port/connections")
            .header("Authorization", "Bearer $secret")
            .delete()
            .build()
        http.newCall(request).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    /** The member a group currently points at (one level, no recursion). */
    fun now(group: String): String? {
        val body = get("/proxies/" + enc(group)) ?: return null
        return runCatching {
            json.parseToJsonElement(body).jsonObject["now"]?.jsonPrimitive?.content
        }.getOrNull()?.takeIf { it.isNotBlank() }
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

    /** Last measured delay of every member of [group] (null = failed / untested). */
    fun memberDelays(group: String): Map<String, Int?> = runCatching {
        val body = get("/proxies") ?: return emptyMap()
        val proxies = json.parseToJsonElement(body).jsonObject["proxies"]?.jsonObject ?: return emptyMap()
        val members = proxies[group]?.jsonObject?.get("all")?.jsonArray?.map { it.jsonPrimitive.content } ?: return emptyMap()
        members.associateWith { name ->
            runCatching {
                proxies[name]?.jsonObject?.get("history")?.jsonArray?.lastOrNull()
                    ?.jsonObject?.get("delay")?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            }.getOrNull()
        }
    }.getOrDefault(emptyMap())
}

package com.judgementray.app.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.HttpURLConnection
import java.net.URL

data class TrafficStats(val uploadBps: Long = 0, val downloadBps: Long = 0)

/** Global connection state observed by the UI (survives Activity recreation). */
object VpnState {
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    private val _stats = MutableStateFlow(TrafficStats())
    val stats: StateFlow<TrafficStats> = _stats

    private val _activeProfileName = MutableStateFlow<String?>(null)
    val activeProfileName: StateFlow<String?> = _activeProfileName

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    internal fun setConnected(value: Boolean, profileName: String? = null) {
        _connected.value = value
        _activeProfileName.value = if (value) profileName else null
        if (!value) _stats.value = TrafficStats()
        if (value) _error.value = null
    }

    internal fun setStats(stats: TrafficStats) { _stats.value = stats }
    internal fun setError(message: String?) { _error.value = message }
}

/**
 * Everything the native core asks the Android side to configure on the
 * `VpnService.Builder`. Values come from the core's TUN inbound options
 * (via libbox `TunOptions`), translated to plain Kotlin types here so the
 * service itself never depends on the gomobile bindings.
 */
data class TunSpec(
    val inet4Addresses: List<Pair<String, Int>> = emptyList(),
    val inet6Addresses: List<Pair<String, Int>> = emptyList(),
    val dnsServers: List<String> = emptyList(),
    val mtu: Int = 1500,
    val autoRoute: Boolean = true,
    val strictRoute: Boolean = false,
    /** Explicit routes (IpPrefix on API 33+, plain address/prefix before). */
    val inet4Routes: List<Pair<String, Int>> = emptyList(),
    val inet6Routes: List<Pair<String, Int>> = emptyList(),
    val inet4RouteRanges: List<Pair<String, Int>> = emptyList(),
    val inet6RouteRanges: List<Pair<String, Int>> = emptyList(),
    val inet4ExcludeRoutes: List<Pair<String, Int>> = emptyList(),
    val inet6ExcludeRoutes: List<Pair<String, Int>> = emptyList(),
    val includePackages: List<String> = emptyList(),
    val excludePackages: List<String> = emptyList(),
)

/** Implemented by JudgementVpnService; called from the native core thread. */
interface TunOpener {
    /** Build the VpnService TUN from [spec] and return its raw fd (ownership stays with the caller). */
    fun openTun(spec: TunSpec): Int

    /** Protect a core socket so it bypasses the VPN (VpnService.protect). */
    fun protect(fd: Int): Boolean
}

/**
 * Boundary between Kotlin and the gomobile native cores.
 *
 * One engine runs at a time (both cores want the TUN fd):
 *  - sing-box `libbox.aar` (preferred: native TUN inbound, Hy2/TUIC/WireGuard/VLESS-Reality)
 *  - Xray-core `libv2ray.aar` (alternative: needs tun2socks glue for the fd)
 *
 * Build steps are in docs/CORE_BUILD.md; CI builds libbox.aar with gomobile
 * (see .github/workflows/release.yml). Without the .aar, the stub bridge
 * throws [NativeCoreMissingException] instead of pretending to tunnel.
 */
interface CoreBridge {
    val name: String

    /** [configJson] is a full engine config with a TUN inbound. */
    suspend fun start(configJson: String, opener: TunOpener)

    suspend fun stop()

    /** Cumulative-ish per-second stats; called from a background dispatcher. */
    fun stats(): TrafficStats
}

class NativeCoreMissingException(engine: String) : IllegalStateException(
    "$engine .aar not integrated yet. Build it with gomobile (docs/CORE_BUILD.md), " +
        "place it in app/libs, and CI/release builds will pick it up automatically."
)

/**
 * Reads tunnel counters from the core's Clash API
 * (`GET /connections` -> uploadTotal/downloadTotal), which the generated
 * sing-box config exposes on 127.0.0.1:9090. Returns per-second deltas
 * smoothed by the caller-agnostic [last] tracking here.
 */
open class ClashApiStats(private val port: Int = 9090) {
    private var lastUp = 0L
    private var lastDown = 0L
    private var lastTimeMs = 0L

    @Synchronized
    fun poll(): TrafficStats {
        val (up, down) = totals() ?: return TrafficStats()
        val now = System.currentTimeMillis()
        val dt = (now - lastTimeMs).coerceAtLeast(1)
        val upBps = if (lastTimeMs == 0L) 0 else ((up - lastUp).coerceAtLeast(0) * 1000 / dt)
        val downBps = if (lastTimeMs == 0L) 0 else ((down - lastDown).coerceAtLeast(0) * 1000 / dt)
        lastUp = up; lastDown = down; lastTimeMs = now
        return TrafficStats(upBps, downBps)
    }

    private fun totals(): Pair<Long, Long>? = runCatching {
        val conn = (URL("http://127.0.0.1:$port/connections").openConnection() as HttpURLConnection).apply {
            connectTimeout = 800
            readTimeout = 800
            requestMethod = "GET"
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        val up = Regex(""""uploadTotal"\s*:\s*(\d+)""").find(body)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val down = Regex(""""downloadTotal"\s*:\s*(\d+)""").find(body)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        up to down
    }.getOrNull()
}

/** Placeholder used when libbox.aar is absent (local builds without the core). */
class SingBoxBridge : CoreBridge {
    override val name = "sing-box (libbox)"
    override suspend fun start(configJson: String, opener: TunOpener) {
        throw NativeCoreMissingException(name)
    }
    override suspend fun stop() {}
    override fun stats(): TrafficStats = TrafficStats()
}

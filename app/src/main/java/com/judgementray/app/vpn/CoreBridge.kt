package com.judgementray.app.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class TrafficStats(val uploadBps: Long = 0, val downloadBps: Long = 0)

/** Global connection state observed by the UI (survives Activity recreation). */
object VpnState {
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    private val _stats = MutableStateFlow(TrafficStats())
    val stats: StateFlow<TrafficStats> = _stats

    private val _activeProfileName = MutableStateFlow<String?>(null)
    val activeProfileName: StateFlow<String?> = _activeProfileName

    internal fun setConnected(value: Boolean, profileName: String? = null) {
        _connected.value = value
        _activeProfileName.value = if (value) profileName else null
        if (!value) _stats.value = TrafficStats()
    }

    internal fun setStats(stats: TrafficStats) { _stats.value = stats }
}

/**
 * Boundary between Kotlin and the gomobile native cores.
 *
 * One engine runs at a time (both cores want the TUN fd):
 *  - sing-box `libbox.aar` (preferred: native TUN inbound, Hy2/TUIC/WireGuard/VLESS-Reality)
 *  - Xray-core `libv2ray.aar` (alternative: needs tun2socks glue for the fd)
 *
 * Build steps are in docs/CORE_BUILD.md. Until an .aar is dropped into
 * app/libs and [SingBoxBridge.start] is wired to it, the app builds and the
 * converter works, but starting the tunnel throws a descriptive error
 * instead of silently pretending to proxy traffic.
 */
interface CoreBridge {
    val name: String

    /** [configJson] is a full sing-box (preferred) or Xray config. [tunFd] is the VpnService fd. */
    suspend fun start(configJson: String, tunFd: Int)

    suspend fun stop()

    fun stats(): TrafficStats
}

class NativeCoreMissingException(engine: String) : IllegalStateException(
    "$engine .aar not integrated yet. Build it with gomobile (docs/CORE_BUILD.md), " +
        "place it in app/libs, uncomment the dependency in app/build.gradle.kts, " +
        "and wire it in CoreBridge.kt."
)

/**
 * sing-box bridge. The real implementation is a few lines once libbox.aar is
 * present — see the commented snippet; the platform interface must hand the
 * VpnService TUN fd to libbox's tun handler (app/libs + CORE_BUILD.md).
 */
class SingBoxBridge : CoreBridge {
    override val name = "sing-box (libbox)"

    private var running = false

    override suspend fun start(configJson: String, tunFd: Int) {
        // INTEGRATION POINT (libbox.aar on the classpath):
        //   val box = Libbox.newService(configJson) // io.nekohasekai.libbox
        //   box.start() // after registering a TunPlatformInterface that
        //                // returns tunFd from open(tunOptions, paths)
        throw NativeCoreMissingException(name)
    }

    override suspend fun stop() { running = false }

    override fun stats(): TrafficStats = TrafficStats() // libbox: box.statsTotal()
}

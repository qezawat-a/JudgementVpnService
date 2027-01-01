package com.judgementray.app.vpn

import com.judgementray.app.core.model.SmartStrategy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * Drives the main selector for the SPEED and ROUND_ROBIN smart strategies
 * (PING is plain sing-box urltest and needs nothing here).
 *
 * SPEED: ping every server (urltest group), take the [CANDIDATES] lowest-ping
 * live ones, download up to [TEST_BYTES] through each (via the loopback speed
 * test inbound + the "🧪 Test" selector, so real traffic is untouched) and put
 * the fastest on the main selector. Re-run on connect, after a watchdog
 * recovery, and when the user has downloaded [RECHECK_AFTER_BYTES] since the
 * last run (so an idle phone burns no data).
 *
 * ROUND_ROBIN: every [ROTATE_MINUTES] move the main selector to the next of the
 * healthy, lowest-ping servers (re-pinged each lap).
 */
class SmartPicker(
    private val scope: CoroutineScope,
    private val strategy: SmartStrategy,
    private val speedPort: Int,
    private val proxyGroup: String,
    private val autoGroup: String,
    private val testGroup: String,
    private val testUrl: String,
    private val maxPingMs: Int = 1000,
) {
    private var job: Job? = null
    @Volatile private var running = false
    @Volatile private var lastRunDown = 0L
    private var rrIndex = 0
    /** Servers that just died: skipped by the picker for [BAD_FOR_MS]. */
    private val bad = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun markBad(name: String?) {
        if (name.isNullOrBlank() || name == autoGroup) return
        bad[name] = System.currentTimeMillis()
        LogBuffer.append("smart: $name marked bad for ${BAD_FOR_MS / 60000} min")
    }

    private fun isBad(name: String): Boolean {
        val t = bad[name] ?: return false
        if (System.currentTimeMillis() - t > BAD_FOR_MS) { bad.remove(name); return false }
        return true
    }

    private val http by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", speedPort)))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun start(api: ClashApiClient) {
        if (strategy == SmartStrategy.PING) return
        job?.cancel()
        job = scope.launch {
            delay(2500) // let the core settle
            when (strategy) {
                SmartStrategy.SPEED -> runSpeed(api, "connect")
                SmartStrategy.ROUND_ROBIN -> while (isActive) {
                    rotate(api)
                    delay(ROTATE_MINUTES * 60_000L)
                }
                SmartStrategy.PING -> Unit
            }
        }
    }

    fun stop() { job?.cancel(); job = null }

    /** Called every second with the total downloaded bytes. */
    fun onTotals(api: ClashApiClient, down: Long) {
        if (strategy != SmartStrategy.SPEED || running) return
        if (lastRunDown == 0L) { lastRunDown = down; return }
        if (down - lastRunDown >= RECHECK_AFTER_BYTES) scope.launch { runSpeed(api, "periodic") }
    }

    /** After the watchdog failed over to Auto: pick again by our own rule. */
    fun onRecovered(api: ClashApiClient) {
        when (strategy) {
            SmartStrategy.SPEED -> scope.launch { runSpeed(api, "recovery") }
            SmartStrategy.ROUND_ROBIN -> scope.launch { rotate(api) }
            SmartStrategy.PING -> Unit
        }
    }

    private fun liveByPing(api: ClashApiClient): List<Pair<String, Int>> {
        api.retestGroup(autoGroup, testUrl, 5000)
        return api.memberDelays(autoGroup)
            .mapNotNull { (name, d) -> d?.takeIf { !isBad(name) }?.let { name to it } }
            .sortedBy { it.second }
            .let { all -> all.filter { it.second <= maxPingMs }.ifEmpty { all } }
    }

    private suspend fun runSpeed(api: ClashApiClient, why: String) {
        if (running) return
        running = true
        try {
            lastRunDown = api.totals()?.second ?: lastRunDown
            val live = liveByPing(api).take(CANDIDATES)
            if (live.isEmpty()) { LogBuffer.append("smart: no server answered ($why)"); return }
            val results = mutableListOf<Pair<String, Long>>()
            for ((name, ping) in live) {
                if (!api.select(testGroup, name)) continue
                val bps = measure()
                LogBuffer.append("smart: $name ping ${ping}ms, speed ${fmt(bps)}")
                if (bps > 0) results += name to bps
            }
            val best = results.maxByOrNull { it.second }
            if (best == null) {
                // Let sing-box's own failover (Auto) handle it rather than forcing one.
                LogBuffer.append("smart: speed test failed on all, using auto")
                api.select(proxyGroup, autoGroup)
                return
            }
            val current = api.now(proxyGroup)
            val currentBps = results.firstOrNull { it.first == current }?.second ?: 0L
            // Don't cut connections for a small gain.
            if (current != best.first && best.second > currentBps * 1.25) {
                api.select(proxyGroup, best.first)
                LogBuffer.append("smart: using ${best.first} (${fmt(best.second)}, $why)")
            }
            api.resolveNow(proxyGroup)?.let { (n, d) -> VpnState.setCurrentNode(n, d) }
        } finally {
            lastRunDown = api.totals()?.second ?: lastRunDown
            running = false
        }
    }

    /** Bytes per second through the test selector; 0 = failed. */
    private fun measure(): Long {
        for (url in SPEED_URLS) {
            val r = runCatching {
                val req = Request.Builder().url(url).header("Range", "bytes=0-${TEST_BYTES - 1}")
                    .header("Cache-Control", "no-cache").build()
                val start = System.nanoTime()
                var got = 0L
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching 0L
                    val src = resp.body?.byteStream() ?: return@runCatching 0L
                    val buf = ByteArray(32 * 1024)
                    while (got < TEST_BYTES) {
                        val n = src.read(buf)
                        if (n < 0) break
                        got += n
                        if (System.nanoTime() - start > MAX_TEST_NANOS) break
                    }
                }
                val secs = (System.nanoTime() - start) / 1e9
                if (got < 64 * 1024 || secs <= 0) 0L else (got / secs).toLong()
            }.getOrDefault(0L)
            if (r > 0) return r
        }
        return 0L
    }

    private fun rotate(api: ClashApiClient) {
        val live = liveByPing(api).take(CANDIDATES)
        if (live.isEmpty()) return
        rrIndex = (rrIndex + 1) % live.size
        val name = live[rrIndex].first
        api.select(proxyGroup, name)
        LogBuffer.append("smart: rotate to $name (${live[rrIndex].second}ms)")
        api.resolveNow(proxyGroup)?.let { (n, d) -> VpnState.setCurrentNode(n, d) }
    }

    private fun fmt(bps: Long): String =
        if (bps <= 0) "failed" else String.format(java.util.Locale.US, "%.1f Mbps", bps * 8 / 1_000_000.0)

    companion object {
        const val CANDIDATES = 5
        const val TEST_BYTES = 1_000_000L
        const val MAX_TEST_NANOS = 6_000_000_000L
        const val RECHECK_AFTER_BYTES = 30L * 1024 * 1024
        const val ROTATE_MINUTES = 5
        const val BAD_FOR_MS = 10 * 60_000L
        // Not on Cloudflare: free Worker servers can't reach Cloudflare IPs.
        val SPEED_URLS = listOf(
            "https://cachefly.cachefly.net/10mb.test",
            "https://ash-speed.hetzner.com/100MB.bin",
            "https://proof.ovh.net/files/10Mb.dat",
        )
    }
}

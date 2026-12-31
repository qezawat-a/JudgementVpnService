package com.judgementray.app.data.remote

import com.judgementray.app.core.model.ServerProfile
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.system.measureTimeMillis

/**
 * Pre-connect latency probes. TCP connect timing is what v2rayNG-style clients
 * show in the list; a true URL delay needs the core running with that profile,
 * so [urlDelay] is a plain direct probe used for the dashboard ping only.
 */
@Singleton
class LatencyTester @Inject constructor() {

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    /** TCP handshake time to the (effective) server address, null on timeout/failure. */
    suspend fun tcpPing(profile: ServerProfile, timeoutMs: Int = 3000): Int? =
        withContext(Dispatchers.IO) {
            runCatching {
                measureTimeMillis {
                    Socket().use { socket ->
                        socket.connect(
                            InetSocketAddress(profile.effectiveAddress, profile.port),
                            timeoutMs,
                        )
                    }
                }.toInt()
            }.getOrNull()
        }

    /** Test many profiles concurrently (bounded), returning id -> ms (null = dead). */
    suspend fun testAll(
        profiles: List<ServerProfile>,
        concurrency: Int = 16,
        onEach: (profileId: String, ms: Int?) -> Unit = { _, _ -> },
    ): Map<String, Int?> = coroutineScope {
        val semaphore = Semaphore(concurrency)
        profiles.map { p ->
            async {
                semaphore.withPermit {
                    val ms = tcpPing(p)
                    onEach(p.id, ms)
                    p.id to ms
                }
            }
        }.awaitAll().toMap()
    }

    /** Lowest-latency profile (auto-select), or null if every probe failed. */
    suspend fun lowestLatency(profiles: List<ServerProfile>): ServerProfile? {
        val results = testAll(profiles)
        val bestId = results.entries.minByOrNull { it.value ?: Int.MAX_VALUE }
            ?.takeIf { it.value != null }?.key ?: return null
        return profiles.firstOrNull { it.id == bestId }
    }

    /** Direct HTTPS delay to a generate_204 endpoint (dashboard ping display). */
    suspend fun urlDelay(
        url: String = "https://www.gstatic.com/generate_204",
    ): Int? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url).head().build()
            var ms = 0L
            ms = measureTimeMillis {
                http.newCall(request).execute().use { it.close() }
            }
            ms.toInt()
        }.getOrNull()
    }
}

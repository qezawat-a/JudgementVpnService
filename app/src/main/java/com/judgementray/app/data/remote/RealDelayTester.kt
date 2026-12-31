package com.judgementray.app.data.remote

import android.content.Context
import com.judgementray.app.core.converter.SingBoxGenerator
import com.judgementray.app.core.model.EngineSettings
import com.judgementray.app.core.model.ServerProfile
import com.judgementray.app.vpn.ClashApiClient
import com.judgementray.app.vpn.ConnectionManager
import com.judgementray.app.vpn.ConnectionPhase
import com.judgementray.app.vpn.HeadlessPlatform
import com.judgementray.app.vpn.VpnState
import dagger.hilt.android.qualifiers.ApplicationContext
import io.nekohasekai.libbox.Libbox
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Real delay" (v2rayNG's HTTP test through the core): the time for an HTTPS
 * request to [EngineSettings.urlTestUrl] *through each server*.
 *
 *  - VPN connected: asks the running core's Clash API (`/proxies/{tag}/delay`).
 *  - VPN off: starts a short-lived libbox service with only the outbounds and
 *    the Clash API (no TUN, no inbounds), measures, then closes it.
 */
@Singleton
class RealDelayTester @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: ConnectionManager,
) {
    private val mutex = Mutex()

    suspend fun test(
        profiles: List<ServerProfile>,
        engine: EngineSettings,
        timeoutMs: Int = 5000,
        concurrency: Int = 10,
        onEach: suspend (profileId: String, ms: Int?) -> Unit,
    ): Map<String, Int?> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val url = engine.urlTestUrl.ifBlank { EngineSettings.DEFAULT_TEST_URL }
            val results = HashMap<String, Int?>()
            val unsupported = profiles.filter { !it.transport.supportedByCore }
            unsupported.forEach { results[it.id] = null; onEach(it.id, null) }
            val supported = profiles.filter { it.transport.supportedByCore }
            if (supported.isEmpty()) return@withContext results

            val running = connection.runningApi
            if (VpnState.phase.value == ConnectionPhase.CONNECTED && running != null) {
                val tags = connection.runningTags
                val inConfig = supported.filter { tags.containsKey(it.id) }
                (supported - inConfig.toSet()).let { notRunning ->
                    // Added after connecting: test those in a headless core.
                    if (notRunning.isNotEmpty()) results += headless(notRunning, engine, url, timeoutMs, concurrency, onEach)
                }
                results += measure(running, inConfig.associate { it.id to tags.getValue(it.id) }, url, timeoutMs, concurrency, onEach)
            } else {
                results += headless(supported, engine, url, timeoutMs, concurrency, onEach)
            }
            results
        }
    }

    private suspend fun headless(
        profiles: List<ServerProfile>, engine: EngineSettings, url: String,
        timeoutMs: Int, concurrency: Int, onEach: suspend (String, Int?) -> Unit,
    ): Map<String, Int?> {
        val results = HashMap<String, Int?>()
        val port = (20000..60000).random()
        val secret = java.util.UUID.randomUUID().toString()
        var list = profiles
        var (config, tags) = SingBoxGenerator.generateDelayTest(list, engine, port, secret)
        if (runCatching { Libbox.checkConfig(config) }.isFailure) {
            // Drop servers the core rejects (bad keys etc.) and mark them failed.
            val ok = list.filter { p ->
                runCatching { Libbox.checkConfig(SingBoxGenerator.generateDelayTest(listOf(p), engine, port, secret).first) }.isSuccess
            }
            (list - ok.toSet()).forEach { results[it.id] = null; onEach(it.id, null) }
            list = ok
            if (list.isEmpty()) return results
            SingBoxGenerator.generateDelayTest(list, engine, port, secret).let { config = it.first; tags = it.second }
        }
        val service = Libbox.newService(config, HeadlessPlatform(context))
        try {
            service.start()
            results += measure(ClashApiClient(port, secret), tags, url, timeoutMs, concurrency, onEach)
        } finally {
            runCatching { service.close() }
        }
        return results
    }

    private suspend fun measure(
        api: ClashApiClient, tags: Map<String, String>, url: String,
        timeoutMs: Int, concurrency: Int, onEach: suspend (String, Int?) -> Unit,
    ): Map<String, Int?> = coroutineScope {
        val sem = Semaphore(concurrency)
        tags.map { (id, tag) ->
            async {
                sem.withPermit {
                    val ms = api.delay(tag, url, timeoutMs)
                    onEach(id, ms)
                    id to ms
                }
            }
        }.awaitAll().toMap()
    }
}

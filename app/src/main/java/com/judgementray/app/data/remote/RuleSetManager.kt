package com.judgementray.app.data.remote

import android.content.Context
import com.judgementray.app.core.model.EngineSettings
import com.judgementray.app.core.model.RuleSetSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps local copies of the Iran rule-sets (SagerNet sing-geoip / sing-geosite
 * `rule-set` branch). sing-box refuses to start when a *remote* rule-set's first
 * download fails, so the engine uses these files ([RuleSetSource.LOCAL]) and falls
 * back to the `.ir` suffix rule alone ([RuleSetSource.NONE]) if they never arrived.
 */
@Singleton
class RuleSetManager @Inject constructor(@ApplicationContext context: Context) {

    private val dir = File(context.filesDir, "rules").apply { mkdirs() }
    val geoip = File(dir, "geoip-ir.srs")
    val geosite = File(dir, "geosite-ir.srs")

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    val available: Boolean get() = geoip.length() > 0 && geosite.length() > 0
    val lastUpdated: Long get() = if (available) minOf(geoip.lastModified(), geosite.lastModified()) else 0L

    /** Downloads both files when missing or older than [maxAgeMs]. Returns true when both exist after. */
    suspend fun ensure(maxAgeMs: Long = 7L * 24 * 3600 * 1000, force: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            val stale = force || !available || System.currentTimeMillis() - lastUpdated > maxAgeMs
            if (stale) {
                download(EngineSettings.GEOIP_IR_URL, geoip)
                download(EngineSettings.GEOSITE_IR_URL, geosite)
            }
            available
        }

    private fun download(url: String, target: File) {
        runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                check(resp.isSuccessful) { "HTTP ${resp.code}" }
                val bytes = resp.body?.bytes() ?: error("empty")
                check(bytes.size > 64) { "too small" }
                val tmp = File(target.path + ".tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) { target.writeBytes(bytes); tmp.delete() }
            }
        }.onFailure { android.util.Log.w("RuleSetManager", "download $url failed: ${it.message}") }
    }

    /** Engine settings with the Iran rule-set source resolved to what is actually on disk. */
    fun resolve(e: EngineSettings): EngineSettings =
        if (!e.bypassIran) e
        else if (available) e.copy(
            iranRuleSetSource = RuleSetSource.LOCAL,
            iranGeoipPath = geoip.absolutePath, iranGeositePath = geosite.absolutePath,
        )
        else e.copy(iranRuleSetSource = RuleSetSource.NONE)
}

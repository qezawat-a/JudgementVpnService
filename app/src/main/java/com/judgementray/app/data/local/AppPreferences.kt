package com.judgementray.app.data.local

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.judgementray.app.core.model.EngineSettings
import com.judgementray.app.core.model.PerAppMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore(name = "judgement_ray_prefs")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Typed wrapper over Preferences DataStore. Secrets (UUIDs/passwords) live in
 * Room, not here. Engine settings are one JSON blob ([EngineSettings]) so a new
 * option never needs a new key; the pre-1.1 individual keys are read once as
 * defaults (so nobody loses their DNS / per-app / fragment choice on update).
 */
@Singleton
class AppPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private object Keys {
        val SELECTED_PROFILE_ID = stringPreferencesKey("selected_profile_id")
        val PER_APP_PROXY = booleanPreferencesKey("per_app_proxy")
        val BYPASSED_PACKAGES = stringSetPreferencesKey("bypassed_packages")
        val PATTERN_IHA = booleanPreferencesKey("patterniha_mask")
        val REMOTE_DNS = stringPreferencesKey("remote_dns")
        val DIRECT_DNS = stringPreferencesKey("direct_dns")
        val SMART_MODE = booleanPreferencesKey("smart_mode")
        val TLS_FRAGMENT = booleanPreferencesKey("tls_fragment")
        val ENGINE = stringPreferencesKey("engine_settings_json")
        val THEME = stringPreferencesKey("theme_mode")
        val SUB_UPDATE_HOURS = intPreferencesKey("sub_update_hours")
        val AUTO_CONNECT_FASTEST = booleanPreferencesKey("select_by_real_delay")
        val DEFAULT_SUB_SEEDED = booleanPreferencesKey("default_sub_seeded")
        val DNS_MIGRATED_1015 = booleanPreferencesKey("dns_migrated_1015")
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val selectedProfileId: Flow<String?> =
        context.dataStore.data.map { it[Keys.SELECTED_PROFILE_ID] }
    val patternihaMask: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.PATTERN_IHA] ?: false }

    /** Smart connect (default): sing-box picks the fastest server and fails over. */
    val smartMode: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.SMART_MODE] ?: true }

    val engineSettings: Flow<EngineSettings> = context.dataStore.data.map(::readEngine)

    val themeMode: Flow<ThemeMode> = context.dataStore.data.map { p ->
        p[Keys.THEME]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM
    }

    /** Subscription auto-update interval in hours; 0 = off. */
    val subscriptionUpdateHours: Flow<Int> =
        context.dataStore.data.map { it[Keys.SUB_UPDATE_HOURS] ?: 12 }

    private fun readEngine(p: Preferences): EngineSettings {
        p[Keys.ENGINE]?.let { raw ->
            runCatching { return json.decodeFromString(EngineSettings.serializer(), raw) }
        }
        // Legacy (pre-settings-screen) keys as defaults.
        val legacyPerApp = p[Keys.PER_APP_PROXY] ?: false
        val legacyPkgs = p[Keys.BYPASSED_PACKAGES] ?: emptySet()
        return EngineSettings(
            tlsFragment = p[Keys.TLS_FRAGMENT] ?: true,
            remoteDns = p[Keys.REMOTE_DNS]?.takeIf { it.isNotBlank() } ?: EngineSettings().remoteDns,
            directDns = p[Keys.DIRECT_DNS]?.takeUnless { it == "223.5.5.5" || it.isBlank() } ?: "local",
            perAppMode = if (legacyPerApp && legacyPkgs.isNotEmpty()) PerAppMode.BYPASS_SELECTED else PerAppMode.OFF,
            perAppPackages = legacyPkgs,
        )
    }

    suspend fun engine(): EngineSettings = engineSettings.first()

    suspend fun updateEngine(transform: (EngineSettings) -> EngineSettings) {
        context.dataStore.edit { p ->
            val next = transform(readEngine(p))
            p[Keys.ENGINE] = json.encodeToString(EngineSettings.serializer(), next)
        }
    }

    suspend fun setEngine(settings: EngineSettings) = updateEngine { settings }

    suspend fun setTlsFragment(enabled: Boolean) = updateEngine { it.copy(tlsFragment = enabled) }

    suspend fun setSmartMode(enabled: Boolean) =
        context.dataStore.edit { it[Keys.SMART_MODE] = enabled }

    suspend fun setSelectedProfileId(id: String?) =
        context.dataStore.edit { if (id == null) it.remove(Keys.SELECTED_PROFILE_ID) else it[Keys.SELECTED_PROFILE_ID] = id }

    suspend fun setPatternihaMask(enabled: Boolean) =
        context.dataStore.edit { it[Keys.PATTERN_IHA] = enabled }

    suspend fun setThemeMode(mode: ThemeMode) =
        context.dataStore.edit { it[Keys.THEME] = mode.name }

    suspend fun setSubscriptionUpdateHours(hours: Int) =
        context.dataStore.edit { it[Keys.SUB_UPDATE_HOURS] = hours }

    /** True once the built-in free subscription was added (never re-added after the user deletes it). */
    suspend fun defaultSubSeeded(): Boolean = context.dataStore.data.first()[Keys.DEFAULT_SUB_SEEDED] ?: false

    suspend fun setDefaultSubSeeded() =
        context.dataStore.edit { it[Keys.DEFAULT_SUB_SEEDED] = true }

    /**
     * One-time move off the old Cloudflare default (1.1.1.1), which fails through
     * Cloudflare Worker servers. A resolver the user typed themselves is kept.
     */
    suspend fun migrateRemoteDnsOnce() {
        context.dataStore.edit { p ->
            if (p[Keys.DNS_MIGRATED_1015] == true) return@edit
            val cur = readEngine(p)
            if (cur.remoteDns.trim() in setOf("https://1.1.1.1/dns-query", "tls://1.1.1.1", "https://cloudflare-dns.com/dns-query")) {
                p[Keys.ENGINE] = json.encodeToString(EngineSettings.serializer(), cur.copy(remoteDns = EngineSettings().remoteDns))
            }
            p[Keys.DNS_MIGRATED_1015] = true
        }
    }
}

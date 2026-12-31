package com.judgementray.app.data.local

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore(name = "judgement_ray_prefs")

/** Small typed wrapper over Preferences DataStore. Secrets (UUIDs/passwords)
 *  live in Room, not here; only selection/UI state lives in DataStore. */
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
    }

    val selectedProfileId: Flow<String?> =
        context.dataStore.data.map { it[Keys.SELECTED_PROFILE_ID] }
    val perAppProxy: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.PER_APP_PROXY] ?: false }
    /** Packages excluded from the tunnel when per-app proxy is enabled. */
    val bypassedPackages: Flow<Set<String>> =
        context.dataStore.data.map { it[Keys.BYPASSED_PACKAGES] ?: emptySet() }
    val patternihaMask: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.PATTERN_IHA] ?: false }
    val remoteDns: Flow<String> =
        context.dataStore.data.map { it[Keys.REMOTE_DNS] ?: "https://dns.google/dns-query" }
    val directDns: Flow<String> =
        context.dataStore.data.map { it[Keys.DIRECT_DNS]?.takeUnless { it == "223.5.5.5" } ?: "local" }

    /** Smart connect (default): sing-box picks the fastest server and fails over. */
    val smartMode: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.SMART_MODE] ?: true }

    /** Anti-filter: TLS ClientHello fragmentation. On by default (needed on filtered networks). */
    val tlsFragment: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.TLS_FRAGMENT] ?: true }

    suspend fun setTlsFragment(enabled: Boolean) =
        context.dataStore.edit { it[Keys.TLS_FRAGMENT] = enabled }

    suspend fun setSmartMode(enabled: Boolean) =
        context.dataStore.edit { it[Keys.SMART_MODE] = enabled }

    suspend fun setSelectedProfileId(id: String?) =
        context.dataStore.edit { if (id == null) it.remove(Keys.SELECTED_PROFILE_ID) else it[Keys.SELECTED_PROFILE_ID] = id }

    suspend fun setPerAppProxy(enabled: Boolean) =
        context.dataStore.edit { it[Keys.PER_APP_PROXY] = enabled }

    suspend fun setBypassedPackages(packages: Set<String>) =
        context.dataStore.edit { it[Keys.BYPASSED_PACKAGES] = packages }

    suspend fun setPatternihaMask(enabled: Boolean) =
        context.dataStore.edit { it[Keys.PATTERN_IHA] = enabled }

    suspend fun setDns(remote: String, direct: String) =
        context.dataStore.edit {
            it[Keys.REMOTE_DNS] = remote; it[Keys.DIRECT_DNS] = direct
        }
}

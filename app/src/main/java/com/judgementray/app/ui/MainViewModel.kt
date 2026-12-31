package com.judgementray.app.ui

import android.content.Context
import android.net.VpnService
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.judgementray.app.core.converter.GeneratorOptions
import com.judgementray.app.core.converter.SingBoxGenerator
import com.judgementray.app.core.model.*
import com.judgementray.app.core.parser.SubscriptionParser
import com.judgementray.app.core.parser.UriParser
import com.judgementray.app.data.local.*
import com.judgementray.app.data.remote.LatencyTester
import com.judgementray.app.data.remote.SubscriptionFetcher
import com.judgementray.app.data.remote.RealDelayTester
import com.judgementray.app.vpn.ConnectionManager
import com.judgementray.app.vpn.JudgementVpnService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val profileDao: ProfileDao,
    private val subscriptionDao: SubscriptionDao,
    private val preferences: AppPreferences,
    private val fetcher: SubscriptionFetcher,
    private val latencyTester: LatencyTester,
    private val realDelayTester: RealDelayTester,
    private val connection: ConnectionManager,
) : ViewModel() {

    val profiles: StateFlow<List<ServerProfile>> = profileDao.observeAll()
        .map { entities -> entities.map { it.toProfile() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val subscriptions: StateFlow<List<SubscriptionGroup>> = subscriptionDao.observeAll()
        .map { entities -> entities.map { it.toGroup() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val selectedProfileId: StateFlow<String?> =
        preferences.selectedProfileId.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val selectedProfile: StateFlow<ServerProfile?> =
        combine(profiles, selectedProfileId) { list, id ->
            list.firstOrNull { it.id == id } ?: list.firstOrNull()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val patternihaMask: StateFlow<Boolean> =
        preferences.patternihaMask.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val smartMode: StateFlow<Boolean> =
        preferences.smartMode.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val engine: StateFlow<EngineSettings> =
        preferences.engineSettings.stateIn(viewModelScope, SharingStarted.Eagerly, EngineSettings())

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing

    fun consumeMessage() { _message.value = null }

    fun setPatterniha(enabled: Boolean) = viewModelScope.launch {
        preferences.setPatternihaMask(enabled)
    }


    /** Picking a server by hand switches off smart mode. */
    fun selectProfile(profile: ServerProfile) = viewModelScope.launch {
        preferences.setSelectedProfileId(profile.id)
        preferences.setSmartMode(false)
    }

    fun importLinks(text: String) = viewModelScope.launch {
        val parsed = SubscriptionParser.parse(text)
        if (parsed.profiles.isEmpty()) {
            _message.value = "No valid links found (vless, vmess, trojan, ss, hy2, tuic, wg, socks, http, ssh or a WireGuard .conf)"
            return@launch
        }
        profileDao.upsertAll(parsed.profiles.map { it.toEntity() })
        preferences.setSelectedProfileId(parsed.profiles.first().id)
        _message.value = "Imported ${parsed.profiles.size} profile(s)" +
            if (parsed.skippedLines > 0) " (${parsed.skippedLines} skipped)" else ""
    }

    fun importSubscription(name: String, url: String) = viewModelScope.launch {
        // Same URL added again = refresh it, don't create a duplicate group.
        subscriptions.value.firstOrNull { it.url.trim() == url.trim() }?.let {
            refreshSubscription(it); return@launch
        }
        runCatching {
            val fallbackName = runCatching { java.net.URI(url).host }.getOrNull() ?: "Subscription"
            val group = SubscriptionGroup(name = name.ifBlank { fallbackName }, url = url)
            val fetched = fetcher.fetch(url, group.id)
            check(fetched.profiles.isNotEmpty()) { "Subscription returned no profiles" }
            profileDao.replaceSubscription(group.id, fetched.profiles.map { it.toEntity() })
            subscriptionDao.upsert(
                group.copy(
                    name = fetched.profileTitle ?: group.name,
                    lastUpdatedEpochMs = System.currentTimeMillis(),
                    userInfo = fetched.userInfo,
                ).toEntity()
            )
            fetched
        }.onSuccess { fetched ->
            _message.value = "Updated: ${fetched.profiles.size} profiles" +
                (fetched.userInfo?.let { ", expires ${it.expireEpochSec}" } ?: "")
        }.onFailure { _message.value = "Subscription failed: ${it.message}" }
    }

    fun refreshSubscription(sub: SubscriptionGroup) = viewModelScope.launch {
        runCatching {
            val fetched = fetcher.fetch(sub.url, sub.id)
            check(fetched.profiles.isNotEmpty()) { "Subscription returned no profiles" }
            profileDao.replaceSubscription(sub.id, fetched.profiles.map { it.toEntity() })
            subscriptionDao.upsert(
                sub.copy(
                    lastUpdatedEpochMs = System.currentTimeMillis(),
                    userInfo = fetched.userInfo ?: sub.userInfo,
                ).toEntity()
            )
            _message.value = "Refreshed ${fetched.profiles.size} profiles from ${sub.name}"
        }.onFailure { _message.value = "Refresh failed: ${it.message}" }
    }

    fun deleteProfile(profile: ServerProfile) = viewModelScope.launch {
        profileDao.deleteById(profile.id)
        if (selectedProfileId.value == profile.id) preferences.setSelectedProfileId(null)
    }

    /** Which test is running ("tcp" / "real"), null when idle. */
    private val _testKind = MutableStateFlow<String?>(null)
    val testKind: StateFlow<String?> = _testKind

    /** TCP ping of [subset] (default: every server). Each row updates as its result lands. */
    fun testAll(subset: List<ServerProfile>? = null) {
        if (_testing.value) return
        val list = subset ?: profiles.value
        if (list.isEmpty()) return
        viewModelScope.launch {
            _testing.value = true; _testKind.value = "tcp"
            try {
                profileDao.clearLatency(list.map { it.id })
                val results = latencyTester.testAll(list) { id, ms ->
                    // -1 = probed and unreachable (shown as "timeout"), null = never tested.
                    viewModelScope.launch { profileDao.setLatency(id, ms ?: -1) }
                }
                val ok = results.values.count { it != null }
                _message.value = "TCP ping: $ok of ${results.size} servers reachable"
            } finally {
                _testing.value = false; _testKind.value = null
            }
        }
    }

    /** Real delay (HTTP through the core) for [subset] (default: every server). */
    fun realDelayAll(subset: List<ServerProfile>? = null, thenSelectFastest: Boolean = false) {
        if (_testing.value) return
        val list = subset ?: profiles.value
        if (list.isEmpty()) return
        viewModelScope.launch {
            _testing.value = true; _testKind.value = "real"
            try {
                profileDao.clearLatency(list.map { it.id })
                val results = realDelayTester.test(list, preferences.engine()) { id, ms ->
                    profileDao.setLatency(id, ms ?: -1)
                }
                val ok = results.values.count { it != null }
                if (thenSelectFastest) {
                    val best = results.entries.filter { it.value != null }.minByOrNull { it.value!! }
                    val profile = best?.let { b -> list.firstOrNull { it.id == b.key } }
                    if (profile != null) {
                        preferences.setSelectedProfileId(profile.id)
                        preferences.setSmartMode(false)
                        _message.value = "Fastest: ${profile.name} (${best.value} ms)"
                    } else _message.value = "No server answered the real-delay test"
                } else {
                    _message.value = "Real delay: $ok of ${results.size} servers working"
                }
            } catch (e: Exception) {
                _message.value = "Real delay test failed: ${e.message}"
            } finally {
                _testing.value = false; _testKind.value = null
            }
        }
    }

    /** Auto-select fastest = real delay, then pin the winner. */
    fun selectLowestLatency(subset: List<ServerProfile>? = null) = realDelayAll(subset, thenSelectFastest = true)

    /** Bulk-apply a Cloudflare address/SNI/Host override to a whole subscription. */
    fun applyCloudflareOverride(subscriptionId: String, cf: CloudflareOverride) =
        viewModelScope.launch {
            val updated = profiles.value.filter { it.subscriptionId == subscriptionId }
                .map { it.withOverrides(cf = cf) }
            profileDao.upsertAll(updated.map { it.toEntity() })
            _message.value = "Cloudflare override applied to ${updated.size} profiles"
        }

    // ------------------------------------------------------------------ VPN lifecycle

    /** Null when VPN permission must be requested first (returns the prepare Intent). */
    fun vpnPrepareIntent(): android.content.Intent? = VpnService.prepare(appContext)

    /**
     * One-tap connect. Smart mode hands EVERY usable server to sing-box's
     * urltest group: the core measures real delay through each server, uses
     * the fastest and switches automatically when it stops working. Manual
     * mode starts on the chosen server (the others stay available as backup
     * entries in the selector).
     */
    fun connect() = viewModelScope.launch {
        runCatching { connection.connect() }
            .onFailure { _message.value = "Connect failed: ${it.message}" }
    }

    fun setSmartMode(enabled: Boolean) = viewModelScope.launch { preferences.setSmartMode(enabled) }

    val tlsFragment: StateFlow<Boolean> =
        preferences.engineSettings.map { it.tlsFragment }.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun setTlsFragment(enabled: Boolean) = viewModelScope.launch { preferences.setTlsFragment(enabled) }

    /**
     * Paste anything: a subscription URL (http/https) is fetched and saved,
     * share links / base64 bodies are imported directly.
     */
    fun addFromText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) { _message.value = "Nothing to add"; return }
        val urls = text.lines().map { it.trim() }.filter {
            (it.startsWith("http://", true) || it.startsWith("https://", true)) && !UriParser.isHttpProxyLink(it)
        }
        if (urls.isNotEmpty() && urls.size == text.lines().count { it.isNotBlank() }) {
            urls.forEach { importSubscription("", it) }
        } else {
            importLinks(text)
        }
    }

    fun disconnect() = connection.disconnect()
}

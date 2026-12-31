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
) : ViewModel() {

    val profiles: StateFlow<List<ServerProfile>> = profileDao.observeAll()
        .map { entities -> entities.map { it.toProfile() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val subscriptions: StateFlow<List<SubscriptionGroup>> = subscriptionDao.observeAll()
        .map { entities -> entities.map { it.toGroup() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val selectedProfileId: StateFlow<String?> =
        preferences.selectedProfileId.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val selectedProfile: StateFlow<ServerProfile?> =
        combine(profiles, selectedProfileId) { list, id ->
            list.firstOrNull { it.id == id } ?: list.firstOrNull()
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val patternihaMask: StateFlow<Boolean> =
        preferences.patternihaMask.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val perAppProxy: StateFlow<Boolean> =
        preferences.perAppProxy.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing

    fun consumeMessage() { _message.value = null }

    fun setPatterniha(enabled: Boolean) = viewModelScope.launch {
        preferences.setPatternihaMask(enabled)
    }

    fun setPerAppProxy(enabled: Boolean) = viewModelScope.launch {
        preferences.setPerAppProxy(enabled)
    }

    fun selectProfile(profile: ServerProfile) = viewModelScope.launch {
        preferences.setSelectedProfileId(profile.id)
    }

    fun importLinks(text: String) = viewModelScope.launch {
        val parsed = SubscriptionParser.parse(text)
        if (parsed.profiles.isEmpty()) {
            _message.value = "No valid vless/trojan/wg/hy2/tuic/ss links found"
            return@launch
        }
        profileDao.upsertAll(parsed.profiles.map { it.toEntity() })
        preferences.setSelectedProfileId(parsed.profiles.first().id)
        _message.value = "Imported ${parsed.profiles.size} profile(s)" +
            if (parsed.skippedLines > 0) " (${parsed.skippedLines} skipped)" else ""
    }

    fun importSubscription(name: String, url: String) = viewModelScope.launch {
        runCatching {
            val group = SubscriptionGroup(name = name.ifBlank { "Subscription" }, url = url)
            val fetched = fetcher.fetch(url, group.id)
            check(fetched.profiles.isNotEmpty()) { "Subscription returned no profiles" }
            profileDao.upsertAll(fetched.profiles.map { it.toEntity() })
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

    fun testAll() {
        if (_testing.value) return
        viewModelScope.launch {
            _testing.value = true
            try {
                latencyTester.testAll(profiles.value) { id, ms ->
                    viewModelScope.launch { profileDao.setLatency(id, ms) }
                }
            } finally {
                _testing.value = false
            }
        }
    }

    fun selectLowestLatency() = viewModelScope.launch {
        val results = latencyTester.testAll(profiles.value)
        results.forEach { (id, ms) -> profileDao.setLatency(id, ms) }
        val best = results.entries.filter { it.value != null }.minByOrNull { it.value!! }
        val profile = best?.let { b -> profiles.value.firstOrNull { it.id == b.key } }
        if (profile != null) preferences.setSelectedProfileId(profile.id)
        _message.value = if (profile != null) "Fastest: ${profile.name} (${best.value} ms)" else "All probes failed"
    }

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

    fun connect() = viewModelScope.launch {
        val profile = selectedProfile.value
        if (profile == null) { _message.value = "Import a profile first"; return@launch }
        startWithProfile(profile)
    }

    /**
     * Smart Connect: probe every profile (TCP handshake), store latencies,
     * then connect through the fastest reachable one. UDP-only protocols
     * (WireGuard/Hysteria2/TUIC) cannot be TCP-probed, so they get a neutral
     * score instead of being excluded -- the core's own URL-test can refine
     * them once connected.
     */
    fun connectSmart() = viewModelScope.launch {
        val all = profiles.value
        if (all.isEmpty()) { _message.value = "Import a profile or subscription first"; return@launch }
        _message.value = "Smart Connect: testing ${all.size} server(s)…"
        val results = latencyTester.testAll(all) { id, ms ->
            viewModelScope.launch { profileDao.setLatency(id, ms) }
        }
        fun score(p: ServerProfile): Int {
            val ms = results[p.id]
            if (ms != null) return ms
            val udpOnly = p.protocol in listOf(Protocol.WIREGUARD, Protocol.HYSTERIA2, Protocol.TUIC)
            return if (udpOnly) 150 else Int.MAX_VALUE
        }
        val best = all.minByOrNull(::score)?.takeIf { score(it) != Int.MAX_VALUE }
        if (best == null) {
            _message.value = "Smart Connect: no server reachable (all probes timed out)"
            return@launch
        }
        preferences.setSelectedProfileId(best.id)
        _message.value = "Smart Connect: ${best.name} (${results[best.id]?.let { "$it ms" } ?: "UDP, unprobed"})"
        startWithProfile(best)
    }

    private suspend fun startWithProfile(profile: ServerProfile) {
        runCatching {
            val config = SingBoxGenerator.generate(
                listOf(profile),
                GeneratorOptions(
                    patternihaMask = patternihaMask.value,
                    tunEnabled = true,
                    remoteDns = preferences.remoteDns.first(),
                    directDns = preferences.directDns.first(),
                ),
            )
            val intent = JudgementVpnService.startIntent(appContext, config, profile.name)
            androidx.core.content.ContextCompat.startForegroundService(appContext, intent)
        }.onFailure { _message.value = "Connect failed: ${it.message}" }
    }

    fun disconnect() {
        appContext.startService(JudgementVpnService.stopIntent(appContext))
    }
}

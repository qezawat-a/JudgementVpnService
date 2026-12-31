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

    /** Picking a server by hand switches off smart mode. */
    fun selectProfile(profile: ServerProfile) = viewModelScope.launch {
        preferences.setSelectedProfileId(profile.id)
        preferences.setSmartMode(false)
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

    fun testAll() {
        if (_testing.value) return
        viewModelScope.launch {
            _testing.value = true
            try {
                val results = latencyTester.testAll(profiles.value) { id, ms ->
                    // -1 = probed and unreachable (shown as "timeout"), null = never tested.
                    viewModelScope.launch { profileDao.setLatency(id, ms ?: -1) }
                }
                val ok = results.values.count { it != null }
                _message.value = "$ok of ${results.size} servers reachable"
            } finally {
                _testing.value = false
            }
        }
    }

    fun selectLowestLatency() = viewModelScope.launch {
        val results = latencyTester.testAll(profiles.value)
        results.forEach { (id, ms) -> profileDao.setLatency(id, ms ?: -1) }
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

    /**
     * One-tap connect. Smart mode hands EVERY usable server to sing-box's
     * urltest group: the core measures real delay through each server, uses
     * the fastest and switches automatically when it stops working. Manual
     * mode starts on the chosen server (the others stay available as backup
     * entries in the selector).
     */
    fun connect() = viewModelScope.launch {
        val all = profiles.value
        if (all.isEmpty()) { _message.value = "Add a subscription or config first"; return@launch }
        // sing-box has no XHTTP or mKCP transport; those would never connect.
        val usable = all.filter { it.transport != Transport.XHTTP && it.transport != Transport.KCP }
        if (usable.isEmpty()) {
            _message.value = "None of your servers use a transport the core supports (XHTTP/mKCP)"
            return@launch
        }
        val smart = smartMode.value
        val chosen = selectedProfile.value?.takeIf { p -> usable.any { it.id == p.id } }
        runCatching {
            val port = (20000..60000).random()
            val secret = java.util.UUID.randomUUID().toString()
            val config = SingBoxGenerator.generate(
                usable,
                GeneratorOptions(
                    tunEnabled = true,
                    remoteDns = preferences.remoteDns.first(),
                    directDns = preferences.directDns.first(),
                    tlsFragment = preferences.tlsFragment.first(),
                    clashApiPort = port,
                    clashApiSecret = secret,
                    preferredProfileId = if (smart) null else chosen?.id,
                ),
            )
            val label = if (smart || chosen == null) "Smart connect (${usable.size} servers)" else chosen.name
            val intent = JudgementVpnService.startIntent(appContext, config, label, port, secret)
            androidx.core.content.ContextCompat.startForegroundService(appContext, intent)
        }.onFailure { _message.value = "Connect failed: ${it.message}" }
    }

    fun setSmartMode(enabled: Boolean) = viewModelScope.launch { preferences.setSmartMode(enabled) }

    val tlsFragment: StateFlow<Boolean> =
        preferences.tlsFragment.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun setTlsFragment(enabled: Boolean) = viewModelScope.launch { preferences.setTlsFragment(enabled) }

    /**
     * Paste anything: a subscription URL (http/https) is fetched and saved,
     * share links / base64 bodies are imported directly.
     */
    fun addFromText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) { _message.value = "Nothing to add"; return }
        val urls = text.lines().map { it.trim() }.filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
        if (urls.isNotEmpty() && urls.size == text.lines().count { it.isNotBlank() }) {
            urls.forEach { importSubscription("", it) }
        } else {
            importLinks(text)
        }
    }

    fun disconnect() {
        appContext.startService(JudgementVpnService.stopIntent(appContext))
    }
}

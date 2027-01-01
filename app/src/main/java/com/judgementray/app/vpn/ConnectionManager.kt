package com.judgementray.app.vpn

import android.content.Context
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.judgementray.app.core.converter.GeneratorOptions
import com.judgementray.app.core.converter.SingBoxGenerator
import com.judgementray.app.core.converter.outboundTags
import com.judgementray.app.core.model.EngineSettings
import com.judgementray.app.core.model.ServerProfile
import com.judgementray.app.data.local.AppPreferences
import com.judgementray.app.data.local.ProfileDao
import com.judgementray.app.data.local.toProfile
import com.judgementray.app.data.remote.RuleSetManager
import dagger.hilt.android.qualifiers.ApplicationContext
import io.nekohasekai.libbox.Libbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds the engine config from the saved servers + settings and starts/stops
 * [JudgementVpnService]. Shared by the UI, the Quick Settings tile and the
 * launcher shortcut so all three connect exactly the same way.
 */
@Singleton
class ConnectionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileDao: ProfileDao,
    private val preferences: AppPreferences,
    private val ruleSets: RuleSetManager,
) {
    /** Profile id -> outbound tag in the running config (for Clash API delay tests). */
    @Volatile var runningTags: Map<String, String> = emptyMap()
        private set
    @Volatile var runningApi: ClashApiClient? = null
        private set

    fun needsPermission(): Boolean = VpnService.prepare(context) != null

    /**
     * Generates and validates the config, then starts the service.
     * Returns a short label of what is being connected. Throws with a
     * user-readable message on failure.
     */
    suspend fun connect(): String = withContext(Dispatchers.IO) {
        val all = profileDao.all().map { it.toProfile() }
        check(all.isNotEmpty()) { "Add a subscription or config first" }
        var usable = all.filter { it.transport.supportedByCore }
        check(usable.isNotEmpty()) { "None of your servers use a transport the core supports (XHTTP/mKCP)" }

        val smart = preferences.smartMode.first()
        val selectedId = preferences.selectedProfileId.first()
        var engine = preferences.engine()
        if (engine.bypassIran) ruleSets.ensure()
        engine = ruleSets.resolve(engine)

        val port = (20000..60000).random()
        val secret = java.util.UUID.randomUUID().toString()
        var speedPort = (20000..60000).random()
        while (speedPort == port) speedPort = (20000..60000).random()
        val smartStrategy = if (smart) engine.smartStrategy else null
        if (smart) {
            // Smart connect only looks at the group chosen in Servers (All = every server).
            usable = EngineSettings.smartPool(usable, engine.smartGroup) { it.subscriptionId }
            // Server addresses that are IPv6 literals can't work on a network without IPv6.
            if (!UnderlyingNetwork.hasGlobalIpv6(context)) {
                usable = usable.filterNot { it.effectiveAddress.contains(':') }.ifEmpty { usable }
            }
        }
        fun build(list: List<ServerProfile>): String {
            val chosen = list.firstOrNull { it.id == selectedId }
            return SingBoxGenerator.generate(
                list,
                GeneratorOptions(
                    tunEnabled = true,
                    engine = engine,
                    clashApiPort = port,
                    clashApiSecret = secret,
                    preferredProfileId = if (smart) null else chosen?.id,
                    cacheFile = true,
                    speedTestPort = if (smartStrategy != null) speedPort else 0,
                ),
            )
        }

        var config = build(usable)
        val error = runCatching { Libbox.checkConfig(config) }.exceptionOrNull()
        if (error != null) {
            // One broken server (bad key, bad cipher...) must not block the rest.
            usable = usable.filter { p -> runCatching { Libbox.checkConfig(build(listOf(p))) }.isSuccess }
            check(usable.isNotEmpty()) { "Config rejected by core: ${error.message}" }
            config = build(usable)
            Libbox.checkConfig(config)
        }

        val chosen = usable.firstOrNull { it.id == selectedId }
        val label = if (smart || chosen == null) "Smart connect (${usable.size} servers)" else chosen.name
        // With one server there is nothing to choose between.
        val pickerStrategy = smartStrategy?.takeIf { usable.size > 1 }?.name
        runningTags = SingBoxGenerator.outboundTags(usable)
        runningApi = ClashApiClient(port, secret)
        val intent = JudgementVpnService.startIntent(context, config, label, port, secret, pickerStrategy, speedPort)
        withContext(Dispatchers.Main) { ContextCompat.startForegroundService(context, intent) }
        label
    }

    fun disconnect() {
        runningApi = null
        runningTags = emptyMap()
        context.startService(JudgementVpnService.stopIntent(context))
    }

    suspend fun engineSettings(): EngineSettings = preferences.engine()
}

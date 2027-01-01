package com.judgementray.app.vpn

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.IpPrefix
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.OsConstants
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification as BoxNotification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.RoutePrefix
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import kotlinx.coroutines.*
import com.judgementray.app.core.model.formatBytes
import com.judgementray.app.core.model.formatSpeed
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.security.KeyStore
import io.nekohasekai.libbox.NetworkInterface as BoxNetworkInterface

/**
 * Foreground [VpnService] running the sing-box core (libbox).
 *
 * Flow: UI builds a sing-box config (smart urltest group over every server)
 * -> start intent -> [Libbox.newService] -> core calls back [openTun] where we
 * establish the TUN with the routes/addresses from the config -> traffic flows.
 * The core protects its own sockets via [autoDetectInterfaceControl] and binds
 * to the real network reported by [UnderlyingNetwork].
 */
class JudgementVpnService : VpnService(), PlatformInterface {

    // A bug in a background job must never take the whole VPN (and app) down.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO +
        kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
            android.util.Log.e(TAG, "background job failed", t)
            LogBuffer.append("ERROR app: ${t.javaClass.simpleName}: ${t.message}")
        })
    private var tunFd: ParcelFileDescriptor? = null
    @Volatile private var box: BoxService? = null
    private var statsJob: Job? = null
    private var startJob: Job? = null
    private var clash: ClashApiClient? = null
    private var picker: SmartPicker? = null
    @Volatile private var profileLabel: String? = null
    private var notificationBuilder: NotificationCompat.Builder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown(); stopSelf(); return START_NOT_STICKY
        }
        val configJson = intent?.getStringExtra(EXTRA_CONFIG_JSON).orEmpty()
        val profileName = intent?.getStringExtra(EXTRA_PROFILE_NAME)
        val apiPort = intent?.getIntExtra(EXTRA_API_PORT, 0) ?: 0
        val apiSecret = intent?.getStringExtra(EXTRA_API_SECRET).orEmpty()
        val strategy = intent?.getStringExtra(EXTRA_SMART_STRATEGY)
            ?.let { runCatching { com.judgementray.app.core.model.SmartStrategy.valueOf(it) }.getOrNull() }
        val speedPort = intent?.getIntExtra(EXTRA_SPEED_PORT, 0) ?: 0
        // Started via startForegroundService(): startForeground() MUST be called
        // before returning, even when we bail out (Android 12+ crashes otherwise).
        profileLabel = profileName
        goForeground(profileName)
        if (configJson.isBlank()) {
            shutdown(); stopSelf(); return START_NOT_STICKY
        }
        VpnState.setConnecting(profileName)
        startJob?.cancel()
        startJob = scope.launch {
            stopCore()
            runCatching {
                UnderlyingNetwork.start()
                // If the last start never finished (core panicked inside Start, e.g.
                // a corrupt cache.db), drop the cache so we don't crash-loop.
                val working = getExternalFilesDir(null) ?: java.io.File(filesDir, "core")
                val marker = java.io.File(filesDir, "core_starting")
                if (marker.exists()) {
                    listOf(java.io.File(working, "cache.db"), java.io.File(filesDir, "cache.db")).forEach {
                        if (it.exists() && it.delete()) LogBuffer.append("core: last start crashed, cache.db removed")
                    }
                }
                runCatching { marker.writeText("1") }
                val service = Libbox.newService(configJson, this@JudgementVpnService)
                service.start()
                marker.delete()
                box = service
                if (apiPort > 0) clash = ClashApiClient(apiPort, apiSecret)
                VpnState.setConnected(true, profileName)
                val api = clash
                if (api != null && strategy != null && speedPort > 0) {
                    picker = SmartPicker(scope, strategy, speedPort, PROXY_GROUP, AUTO_GROUP,
                        com.judgementray.app.core.converter.SingBoxGenerator.TEST_TAG, TEST_URL).also { it.start(api) }
                }
                pollStats()
            }.onFailure { error ->
                if (error is CancellationException) throw error
                android.util.Log.e(TAG, "Core failed to start", error)
                VpnState.setError(error.message ?: error.toString())
                withContext(Dispatchers.Main) { shutdown(); stopSelf() }
            }
        }
        // The config lives only in the start intent; a sticky restart would
        // come back with a null intent and no way to reconnect.
        return START_NOT_STICKY
    }

    private fun goForeground(profileName: String?) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(profileName), type)
    }

    override fun onRevoke() {
        shutdown()
        stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        scope.cancel()
        super.onDestroy()
    }

    /** Stops the core and closes the TUN. Safe to call more than once. */
    private fun stopCore() {
        statsJob?.cancel()
        statsJob = null
        picker?.stop()
        picker = null
        clash = null
        val old = box
        box = null
        runCatching { old?.close() }
        runCatching { tunFd?.close() }
        tunFd = null
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun shutdown() {
        startJob?.cancel()
        startJob = null
        statsJob?.cancel()
        statsJob = null
        clash = null
        val old = box
        box = null
        val fd = tunFd
        tunFd = null
        // close() can block for a moment; never on the main thread.
        GlobalScope.launch(Dispatchers.IO) {
            runCatching { old?.close() }
            runCatching { fd?.close() }
            UnderlyingNetwork.setListener(null)
            UnderlyingNetwork.stop()
        }
        VpnState.setConnected(false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun pollStats() {
        statsJob?.cancel()
        statsJob = scope.launch {
            var last: Pair<Long, Long>? = null
            var tick = 0
            var node: String? = null
            while (isActive) {
                val api = clash
                if (api != null) {
                    val totals = api.totals()
                    if (totals != null) {
                        val prev = last
                        val stats = TrafficStats(
                            uploadBps = if (prev != null) (totals.first - prev.first).coerceAtLeast(0) else 0,
                            downloadBps = if (prev != null) (totals.second - prev.second).coerceAtLeast(0) else 0,
                            uploadTotal = totals.first,
                            downloadTotal = totals.second,
                        )
                        VpnState.setStats(stats)
                        updateNotification(node, stats)
                        last = totals
                    }
                    if (tick % 3 == 0) {
                        api.resolveNow(PROXY_GROUP)?.let { (name, delay) ->
                            node = name
                            VpnState.setCurrentNode(name, delay)
                        }
                    }
                    totals?.let { watchdog.onTick(api, it, node); picker?.onTotals(api, it.second) }
                }
                tick++
                delay(1000)
            }
        }
    }

    private val watchdog = Watchdog()

    /**
     * Keeps the tunnel alive without the user toggling it off and on:
     *  - stall: apps keep sending but nothing comes back for STALL_SECONDS
     *    (typical of a dead free/Worker server whose TLS still handshakes, so
     *    sing-box's urltest doesn't notice until its next interval);
     *  - health check every HEALTH_SECONDS on the server in use;
     *  - the phone switched network (Wi-Fi <-> mobile), leaving dead sockets.
     * Recovery: re-test the smart group now (sing-box moves to the fastest live
     * server) and close every connection so apps reconnect through it.
     */
    private inner class Watchdog {
        private var lastDown = -1L
        private var lastUp = -1L
        private var stalledFor = 0
        private var sinceHealth = 0
        private var healthFails = 0
        private var cooldown = 0
        private var lastNetwork: android.net.Network? = null
        @Volatile private var busy = false

        fun onTick(api: ClashApiClient, totals: Pair<Long, Long>, node: String?) {
            val (up, down) = totals
            if (cooldown > 0) cooldown--
            if (lastDown >= 0) {
                val sent = up - lastUp
                val got = down - lastDown
                stalledFor = when {
                    got > 0 -> 0
                    sent > 0 -> stalledFor + 1
                    else -> stalledFor
                }
            }
            lastUp = up; lastDown = down

            val net = UnderlyingNetwork.current
            if (net != null && lastNetwork != null && net != lastNetwork) {
                LogBuffer.append("watchdog: network changed, resetting connections")
                scope.launch { delay(1500); api.closeAllConnections() }
                stalledFor = 0
            }
            if (net != null) lastNetwork = net

            sinceHealth++
            if (busy || cooldown > 0) return
            if (stalledFor >= STALL_SECONDS) {
                recover(api, "no data for ${stalledFor}s")
                return
            }
            if (sinceHealth >= HEALTH_SECONDS && node != null) {
                sinceHealth = 0
                busy = true
                scope.launch {
                    try {
                        // One miss can be a blip: confirm right away with a second try.
                        val ok = api.delay(node, TEST_URL, 4000) != null ||
                            api.delay(node, TEST_URL, 4000) != null
                        if (!ok) recover(api, "$node stopped answering")
                    } finally { busy = false }
                }
            }
        }

        private fun recover(api: ClashApiClient, reason: String) {
            busy = true
            stalledFor = 0; healthFails = 0; cooldown = COOLDOWN_SECONDS
            scope.launch {
                try {
                    LogBuffer.append("watchdog: $reason, re-testing servers")
                    // A server picked by hand that died: hand control back to smart
                    // connect instead of leaving the user stuck on it.
                    val selected = api.now(PROXY_GROUP)
                    picker?.markBad(api.resolveNow(PROXY_GROUP)?.first)
                    if (selected != null && selected != AUTO_GROUP) {
                        api.select(PROXY_GROUP, AUTO_GROUP)
                        LogBuffer.append("watchdog: $selected failed, back to smart connect")
                    }
                    val alive = api.retestGroup(AUTO_GROUP, TEST_URL, 5000)
                    api.closeAllConnections()
                    api.resolveNow(PROXY_GROUP)?.let { (name, d) -> VpnState.setCurrentNode(name, d) }
                    LogBuffer.append("watchdog: $alive servers alive, connections reset")
                    picker?.onRecovered(api)
                } finally { busy = false }
            }
        }
    }

    private fun updateNotification(node: String?, stats: TrafficStats) {
        val builder = notificationBuilder ?: return
        val speed = "↑ ${stats.uploadBps.formatSpeed()}   ↓ ${stats.downloadBps.formatSpeed()}"
        val total = "Total ↑ ${stats.uploadTotal.formatBytes()}  ↓ ${stats.downloadTotal.formatBytes()}"
        builder
            .setContentTitle(node?.let { "Connected · $it" } ?: (profileLabel ?: "Connected"))
            .setContentText(speed)
            .setSubText(total)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$speed\n$total"))
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, builder.build())
        }
    }

    private fun buildNotification(profileName: String?): Notification {
        val channelId = "vpn_status"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(channelId, "VPN status", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, com.judgementray.app.MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, JudgementVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Judgement Ray")
            .setContentText(profileName ?: "Smart connect")
            .setSmallIcon(com.judgementray.app.R.drawable.ic_stat_vpn)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Disconnect", stopIntent)
        notificationBuilder = builder
        return builder.build()
    }

    // ================================================================ PlatformInterface

    override fun localDNSTransport(): LocalDNSTransport = SystemDns

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    /** Every socket the core opens must skip the tunnel, or it would loop into itself. */
    override fun autoDetectInterfaceControl(fd: Int) {
        protect(fd)
    }

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) error("VPN permission missing")
        val builder = Builder()
            .setSession("Judgement Ray")
            .setMtu(options.mtu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        options.inet4Address.forEachPrefix { builder.addAddress(it.address(), it.prefix()) }
        options.inet6Address.forEachPrefix { builder.addAddress(it.address(), it.prefix()) }

        if (options.autoRoute) {
            builder.addDnsServer(options.dnsServerAddress.value)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                var any4 = false
                options.inet4RouteAddress.forEachPrefix { any4 = true; builder.addRoute(it.toIpPrefix()) }
                if (!any4 && options.inet4Address.hasNext()) builder.addRoute("0.0.0.0", 0)
                var any6 = false
                options.inet6RouteAddress.forEachPrefix { any6 = true; builder.addRoute(it.toIpPrefix()) }
                if (!any6 && options.inet6Address.hasNext()) builder.addRoute("::", 0)
                options.inet4RouteExcludeAddress.forEachPrefix { builder.excludeRoute(it.toIpPrefix()) }
                options.inet6RouteExcludeAddress.forEachPrefix { builder.excludeRoute(it.toIpPrefix()) }
            } else {
                options.inet4RouteRange.forEachPrefix { builder.addRoute(it.address(), it.prefix()) }
                options.inet6RouteRange.forEachPrefix { builder.addRoute(it.address(), it.prefix()) }
            }

            // Per-app split tunneling comes from the config (tun include_package /
            // exclude_package). Android forbids mixing allowed and disallowed lists.
            val include = options.includePackage
            var anyAllowed = false
            while (include.hasNext()) {
                val pkg = include.next()
                if (runCatching { builder.addAllowedApplication(pkg) }.isSuccess) anyAllowed = true
            }
            if (anyAllowed) {
                // Keep our own app inside so Clash API / tests keep working consistently.
                runCatching { builder.addAllowedApplication(packageName) }
            } else {
                val exclude = options.excludePackage
                while (exclude.hasNext()) {
                    val pkg = exclude.next()
                    if (pkg != packageName) runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
        }

        val pfd = builder.establish() ?: error("VPN not prepared or revoked")
        tunFd = pfd
        return pfd.fd
    }

    override fun writeLog(message: String) {
        LogBuffer.append(message)
    }

    override fun useProcFS(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    override fun findConnectionOwner(
        ipProtocol: Int, sourceAddress: String, sourcePort: Int,
        destinationAddress: String, destinationPort: Int,
    ): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) error("unsupported")
        val uid = UnderlyingNetwork.connectivity().getConnectionOwnerUid(
            ipProtocol,
            InetSocketAddress(sourceAddress, sourcePort),
            InetSocketAddress(destinationAddress, destinationPort),
        )
        if (uid == Process.INVALID_UID) error("connection owner not found")
        return uid
    }

    override fun packageNameByUid(uid: Int): String =
        packageManager.getPackagesForUid(uid)?.firstOrNull() ?: error("package not found")

    @Suppress("DEPRECATION")
    override fun uidByPackageName(packageName: String): Int = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageUid(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            packageManager.getPackageUid(packageName, 0)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        error("package not found")
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        UnderlyingNetwork.setListener(listener)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        UnderlyingNetwork.setListener(null)
    }

    override fun getInterfaces(): NetworkInterfaceIterator =
        PlatformCommon.interfaces(UnderlyingNetwork.connectivity())

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun readWIFIState(): WIFIState? = null

    override fun systemCertificates(): StringIterator = PlatformCommon.systemCertificates()

    override fun clearDNSCache() {}

    override fun sendNotification(notification: BoxNotification) {}

    private inline fun io.nekohasekai.libbox.RoutePrefixIterator.forEachPrefix(block: (RoutePrefix) -> Unit) {
        while (hasNext()) block(next())
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun RoutePrefix.toIpPrefix() = IpPrefix(InetAddress.getByName(address()), prefix())

    companion object {
        private const val TAG = "JudgementVpnService"
        private const val NOTIFICATION_ID = 1001
        /** Tag of the top-level selector in the engine config (see SingBoxGenerator). */
        const val PROXY_GROUP = "🚀 Proxy"
        const val AUTO_GROUP = "⚡ Auto"
        private const val TEST_URL = "https://www.gstatic.com/generate_204"
        private const val STALL_SECONDS = 10
        private const val HEALTH_SECONDS = 20
        private const val COOLDOWN_SECONDS = 15
        const val EXTRA_CONFIG_JSON = "config_json"
        const val EXTRA_PROFILE_NAME = "profile_name"
        const val EXTRA_API_PORT = "api_port"
        const val EXTRA_API_SECRET = "api_secret"
        const val EXTRA_SMART_STRATEGY = "smart_strategy"
        const val EXTRA_SPEED_PORT = "speed_port"
        const val ACTION_STOP = "com.judgementray.app.STOP_VPN"

        fun startIntent(
            context: Context, configJson: String, profileName: String?,
            apiPort: Int = 0, apiSecret: String = "",
            smartStrategy: String? = null, speedPort: Int = 0,
        ): Intent =
            Intent(context, JudgementVpnService::class.java)
                .putExtra(EXTRA_CONFIG_JSON, configJson)
                .putExtra(EXTRA_PROFILE_NAME, profileName)
                .putExtra(EXTRA_API_PORT, apiPort)
                .putExtra(EXTRA_API_SECRET, apiSecret)
                .putExtra(EXTRA_SMART_STRATEGY, smartStrategy)
                .putExtra(EXTRA_SPEED_PORT, speedPort)

        fun stopIntent(context: Context): Intent =
            Intent(context, JudgementVpnService::class.java).setAction(ACTION_STOP)
    }
}

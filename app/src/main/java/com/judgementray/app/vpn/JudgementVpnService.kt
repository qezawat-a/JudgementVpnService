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
import com.judgementray.app.data.local.AppPreferences
import dagger.hilt.android.AndroidEntryPoint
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
import kotlinx.coroutines.flow.first
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.security.KeyStore
import javax.inject.Inject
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
@AndroidEntryPoint
class JudgementVpnService : VpnService(), PlatformInterface {

    @Inject lateinit var preferences: AppPreferences

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunFd: ParcelFileDescriptor? = null
    @Volatile private var box: BoxService? = null
    private var statsJob: Job? = null
    private var startJob: Job? = null
    private var clash: ClashApiClient? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown(); stopSelf(); return START_NOT_STICKY
        }
        val configJson = intent?.getStringExtra(EXTRA_CONFIG_JSON).orEmpty()
        val profileName = intent?.getStringExtra(EXTRA_PROFILE_NAME)
        val apiPort = intent?.getIntExtra(EXTRA_API_PORT, 0) ?: 0
        val apiSecret = intent?.getStringExtra(EXTRA_API_SECRET).orEmpty()
        // Started via startForegroundService(): startForeground() MUST be called
        // before returning, even when we bail out (Android 12+ crashes otherwise).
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
                val service = Libbox.newService(configJson, this@JudgementVpnService)
                service.start()
                box = service
                if (apiPort > 0) clash = ClashApiClient(apiPort, apiSecret)
                VpnState.setConnected(true, profileName)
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
            while (isActive) {
                val api = clash
                if (api != null) {
                    val totals = api.totals()
                    if (totals != null) {
                        val prev = last
                        if (prev != null) {
                            VpnState.setStats(
                                TrafficStats(
                                    uploadBps = (totals.first - prev.first).coerceAtLeast(0),
                                    downloadBps = (totals.second - prev.second).coerceAtLeast(0),
                                )
                            )
                        }
                        last = totals
                    }
                    if (tick % 3 == 0) {
                        api.resolveNow(PROXY_GROUP)?.let { (name, delay) ->
                            VpnState.setCurrentNode(name, delay)
                        }
                    }
                }
                tick++
                delay(1000)
            }
        }
    }

    private fun buildNotification(profileName: String?): Notification {
        val channelId = "vpn_status"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(channelId, "VPN status", NotificationManager.IMPORTANCE_LOW)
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
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Judgement Ray")
            .setContentText(profileName ?: "Smart connect")
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Disconnect", stopIntent)
            .build()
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

            // Per-app bypass list from settings (apps that go direct).
            val bypass = runBlocking {
                if (preferences.perAppProxy.first()) preferences.bypassedPackages.first() else emptySet()
            }
            bypass.filter { it != packageName }.forEach {
                runCatching { builder.addDisallowedApplication(it) }
            }
            val include = options.includePackage
            while (include.hasNext()) runCatching { builder.addAllowedApplication(include.next()) }
            val exclude = options.excludePackage
            while (exclude.hasNext()) runCatching { builder.addDisallowedApplication(exclude.next()) }
        }

        val pfd = builder.establish() ?: error("VPN not prepared or revoked")
        tunFd = pfd
        return pfd.fd
    }

    override fun writeLog(message: String) {
        android.util.Log.i("sing-box", message)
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

    @Suppress("DEPRECATION")
    override fun getInterfaces(): NetworkInterfaceIterator {
        val cm = UnderlyingNetwork.connectivity()
        val javaIfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        val out = mutableListOf<BoxNetworkInterface>()
        for (network in cm.allNetworks) {
            val lp = cm.getLinkProperties(network) ?: continue
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val iface = javaIfaces.find { it.name == lp.interfaceName } ?: continue
            val item = BoxNetworkInterface()
            item.name = lp.interfaceName
            item.index = iface.index
            runCatching { item.mtu = iface.mtu }
            item.dnsServer = Strings(lp.dnsServers.mapNotNull { it.hostAddress })
            item.addresses = Strings(iface.interfaceAddresses.map {
                val host = if (it.address is Inet6Address) {
                    Inet6Address.getByAddress(it.address.address).hostAddress
                } else it.address.hostAddress
                "$host/${it.networkPrefixLength}"
            })
            item.type = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                else -> Libbox.InterfaceTypeOther
            }
            var flags = 0
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING
            }
            if (iface.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
            if (iface.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
            if (iface.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
            item.flags = flags
            item.metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            out += item
        }
        val it = out.iterator()
        return object : NetworkInterfaceIterator {
            override fun hasNext(): Boolean = it.hasNext()
            override fun next(): BoxNetworkInterface = it.next()
        }
    }

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun readWIFIState(): WIFIState? = null

    override fun systemCertificates(): StringIterator {
        val certs = mutableListOf<String>()
        runCatching {
            val ks = KeyStore.getInstance("AndroidCAStore")
            ks.load(null, null)
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val cert = ks.getCertificate(aliases.nextElement()) ?: continue
                certs += "-----BEGIN CERTIFICATE-----\n" +
                    Base64.encodeToString(cert.encoded, Base64.NO_WRAP) +
                    "\n-----END CERTIFICATE-----"
            }
        }
        return Strings(certs)
    }

    override fun clearDNSCache() {}

    override fun sendNotification(notification: BoxNotification) {}

    private class Strings(values: List<String>) : StringIterator {
        private val list = values
        private var i = 0
        override fun len(): Int = list.size
        override fun hasNext(): Boolean = i < list.size
        override fun next(): String = list[i++]
    }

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
        const val EXTRA_CONFIG_JSON = "config_json"
        const val EXTRA_PROFILE_NAME = "profile_name"
        const val EXTRA_API_PORT = "api_port"
        const val EXTRA_API_SECRET = "api_secret"
        const val ACTION_STOP = "com.judgementray.app.STOP_VPN"

        fun startIntent(
            context: Context, configJson: String, profileName: String?,
            apiPort: Int = 0, apiSecret: String = "",
        ): Intent =
            Intent(context, JudgementVpnService::class.java)
                .putExtra(EXTRA_CONFIG_JSON, configJson)
                .putExtra(EXTRA_PROFILE_NAME, profileName)
                .putExtra(EXTRA_API_PORT, apiPort)
                .putExtra(EXTRA_API_SECRET, apiSecret)

        fun stopIntent(context: Context): Intent =
            Intent(context, JudgementVpnService::class.java).setAction(ACTION_STOP)
    }
}

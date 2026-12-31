package com.judgementray.app.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import io.nekohasekai.libbox.Notification as LibboxNotification
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.NetworkInterface as JavaNetworkInterface

/**
 * Real sing-box bridge via gomobile libbox.aar (sing-box v1.12.9,
 * io.nekohasekai.libbox). This file is excluded from compilation when
 * app/libs/libbox.aar is absent (see app/build.gradle.kts); CI builds the
 * .aar with gomobile and dumps the generated API (`javap`) into the build
 * log, which is the source of truth for these signatures.
 *
 * Flow: Libbox.setup(dirs) once -> newService(config, platform) -> start().
 * The core calls back openTun() with its TUN inbound options; we translate
 * them to [TunSpec] primitives and let the VpnService build the interface.
 */
fun createCoreBridge(context: Context): CoreBridge = SingBoxLibboxBridge(context)

class SingBoxLibboxBridge(private val context: Context) : CoreBridge {
    override val name = "sing-box (libbox)"

    private val statsTracker = ClashApiStats()
    private var service: BoxService? = null

    override suspend fun start(configJson: String, opener: TunOpener) {
        withContext(Dispatchers.IO) {
            runCatching { setupLibbox() }
                .onFailure { Log.w(TAG, "Libbox.setup failed (continuing)", it) }
            val platform = JudgementPlatformInterface(context, opener)
            val box = Libbox.newService(configJson, platform)
            box.start()
            service = box
        }
    }

    override suspend fun stop() {
        withContext(Dispatchers.IO) {
            runCatching { service?.close() }
            service = null
        }
    }

    override fun stats(): TrafficStats = statsTracker.poll()

    private fun setupLibbox() {
        if (setupDone) return
        val base = File(context.filesDir, "libbox").apply { mkdirs() }
        val working = File(base, "working").apply { mkdirs() }
        val temp = File(context.cacheDir, "libbox-temp").apply { mkdirs() }
        val options = SetupOptions(
            base.absolutePath,
            working.absolutePath,
            temp.absolutePath,
            "",
            false,
            true, // fixAndroidStack: Go runtime workaround, see sing-box setup.go
        )
        Libbox.setup(options)
        setupDone = true
    }

    companion object {
        private const val TAG = "SingBoxBridge"
        @Volatile private var setupDone = false
    }
}

private class JudgementPlatformInterface(
    private val context: Context,
    private val opener: TunOpener,
) : PlatformInterface {

    private val connectivity =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Volatile private var updateListener: InterfaceUpdateListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    // ---- TUN -----------------------------------------------------------------

    override fun openTun(options: TunOptions): Int {
        val spec = TunSpec(
            inet4Addresses = options.inet4Address.map { it.address to it.prefix },
            inet6Addresses = options.inet6Address.map { it.address to it.prefix },
            dnsServers = options.dnsServerAddress?.value
                ?.takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList(),
            mtu = options.mtu.toInt().takeIf { it > 0 } ?: 1500,
            autoRoute = options.autoRoute,
            strictRoute = options.strictRoute,
            inet4Routes = options.inet4RouteAddress.map { it.address to it.prefix },
            inet6Routes = options.inet6RouteAddress.map { it.address to it.prefix },
            inet4RouteRanges = options.inet4RouteRange.map { it.address to it.prefix },
            inet6RouteRanges = options.inet6RouteRange.map { it.address to it.prefix },
            inet4ExcludeRoutes = options.inet4RouteExcludeAddress.map { it.address to it.prefix },
            inet6ExcludeRoutes = options.inet6RouteExcludeAddress.map { it.address to it.prefix },
            includePackages = options.includePackage.toList(),
            excludePackages = options.excludePackage.toList(),
        )
        return opener.openTun(spec)
    }

    // ---- interface detection / monitoring ------------------------------------

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        opener.protect(fd)
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        updateListener = listener
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = reportDefault(network)
            override fun onLost(network: Network) = reportActiveDefault()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                reportDefault(network)
            }
        }
        networkCallback = callback
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }
        runCatching { connectivity.activeNetwork?.let { reportDefault(it) } }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        networkCallback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        networkCallback = null
        updateListener = null
    }

    private fun reportActiveDefault() {
        connectivity.activeNetwork?.let { reportDefault(it) }
    }

    private fun reportDefault(network: Network) {
        val listener = updateListener ?: return
        val props = connectivity.getLinkProperties(network) ?: return
        val caps = connectivity.getNetworkCapabilities(network) ?: return
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
        val name = props.interfaceName ?: return
        val index = runCatching { JavaNetworkInterface.getByName(name)?.index ?: -1 }.getOrDefault(-1)
        val expensive = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        listener.updateDefaultInterface(name, index, expensive, false)
    }

    override fun getInterfaces(): List<LibboxNetworkInterface> {
        val result = mutableListOf<LibboxNetworkInterface>()
        val javaInterfaces = runCatching { JavaNetworkInterface.getNetworkInterfaces()?.toList() }
            .getOrDefault(emptyList())
        for (network in connectivity.allNetworks) {
            val props = connectivity.getLinkProperties(network) ?: continue
            val caps = connectivity.getNetworkCapabilities(network) ?: continue
            val name = props.interfaceName ?: continue
            val javaIface = javaInterfaces.firstOrNull { it.name == name } ?: continue
            val type = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                else -> Libbox.InterfaceTypeOther
            }
            result += LibboxNetworkInterface(
                index = javaIface.index,
                mtu = runCatching { javaIface.mtu }.getOrDefault(0),
                name = name,
                addresses = javaIface.interfaceAddresses.mapNotNull { addr ->
                    val host = addr.address?.hostAddress ?: return@mapNotNull null
                    "$host/${addr.networkPrefixLength}"
                },
                flags = 0,
                type = type,
                dnsServer = props.dnsServers.mapNotNull { it.hostAddress },
                metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            )
        }
        return result
    }

    override fun underNetworkExtension(): Boolean = false
    override fun includeAllNetworks(): Boolean = false

    // ---- process / connection owner (per-app rules, process matching) ---------

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val uid = connectivity.getConnectionOwnerUid(
                ipProtocol,
                InetSocketAddress(sourceAddress, sourcePort),
                InetSocketAddress(destinationAddress, destinationPort),
            )
            if (uid == android.os.Process.INVALID_UID) error("connection owner not found")
            return uid
        }
        error("findConnectionOwner requires Android 10+")
    }

    override fun packageNameByUid(uid: Int): String =
        context.packageManager.getPackagesForUid(uid)?.firstOrNull() ?: ""

    override fun uidByPackageName(packageName: String): Int =
        context.packageManager.getApplicationInfo(packageName, 0).uid

    // ---- misc ------------------------------------------------------------------

    override fun localDNSTransport(): LocalDNSTransport? = null

    override fun writeLog(message: String) {
        Log.d("sing-box", message)
    }

    override fun useProcFS(): Boolean = true

    override fun readWIFIState(): WIFIState = WIFIState("", "")

    override fun systemCertificates(): List<String> = emptyList()

    override fun clearDNSCache() {}

    override fun sendNotification(notification: LibboxNotification) {
        Log.i("sing-box", "notification: ${notification.title} ${notification.body}")
    }
}

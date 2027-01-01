package com.judgementray.app.vpn

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.system.ErrnoException
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Tracks the device's real (non-VPN) default network and reports it to
 * sing-box, which binds its outgoing sockets to that interface.
 */
@SuppressLint("StaticFieldLeak")
object UnderlyingNetwork {
    private lateinit var cm: ConnectivityManager
    @Volatile var current: Network? = null
        private set
    @Volatile private var listener: InterfaceUpdateListener? = null
    private var registered = false
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { current = network; notifyListener() }
        override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
            if (network == current) notifyListener()
        }
        override fun onLost(network: Network) {
            if (network == current) { current = null; notifyListener() }
        }
    }

    fun init(context: Context) {
        cm = context.getSystemService(ConnectivityManager::class.java)
    }

    @Synchronized
    fun start() {
        if (registered) return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        // Plain default-network callbacks report our own VPN once it is up, so
        // ask for the best matching non-VPN network instead.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            cm.registerBestMatchingNetworkCallback(request, callback, handler)
        } else {
            cm.requestNetwork(request, callback, handler)
        }
        registered = true
        if (current == null) current = cm.activeNetwork
    }

    @Synchronized
    fun stop() {
        if (!registered) return
        runCatching { cm.unregisterNetworkCallback(callback) }
        registered = false
        current = null
    }

    fun setListener(l: InterfaceUpdateListener?) {
        listener = l
        notifyListener()
    }

    fun connectivity(): ConnectivityManager = cm

    /**
     * True when the phone's current (non-VPN) network has a global IPv6 address.
     * Unknown -> true, so nothing is dropped by mistake.
     */
    fun hasGlobalIpv6(context: Context): Boolean = runCatching {
        val c = context.getSystemService(ConnectivityManager::class.java)
        val net = c.allNetworks.firstOrNull { n ->
            val caps = c.getNetworkCapabilities(n) ?: return@firstOrNull false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
        } ?: return@runCatching true
        val lp = c.getLinkProperties(net) ?: return@runCatching true
        lp.linkAddresses.any { la ->
            val a = la.address
            a is java.net.Inet6Address && !a.isLinkLocalAddress && !a.isSiteLocalAddress &&
                !a.isLoopbackAddress && (a.address[0].toInt() and 0xfe) != 0xfc
        }
    }.getOrDefault(true)

    private fun notifyListener() {
        val l = listener ?: return
        val network = current
        Thread {
            if (network == null) {
                runCatching { l.updateDefaultInterface("", -1, false, false) }
                return@Thread
            }
            val name = cm.getLinkProperties(network)?.interfaceName ?: return@Thread
            var index = -1
            for (attempt in 0 until 10) {
                index = runCatching { NetworkInterface.getByName(name)?.index ?: -1 }.getOrDefault(-1)
                if (index >= 0) break
                Thread.sleep(100)
            }
            val caps = cm.getNetworkCapabilities(network)
            val expensive = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
            runCatching { l.updateDefaultInterface(name, index, expensive, false) }
        }.start()
    }
}

/** Resolves hosts for the core's `local`/system DNS through the real network. */
object SystemDns : LocalDNSTransport {
    private const val RCODE_NXDOMAIN = 3
    private val executor = Executors.newCachedThreadPool()

    override fun raw(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) error("raw DNS needs Android 10")
        val network = UnderlyingNetwork.current ?: UnderlyingNetwork.connectivity().activeNetwork ?: error("no underlying network")
        val latch = CountDownLatch(1)
        val signal = CancellationSignal()
        ctx.onCancel { signal.cancel() }
        DnsResolver.getInstance().rawQuery(
            network, message, DnsResolver.FLAG_NO_RETRY, executor, signal,
            object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) {
                    if (rcode == 0) ctx.rawSuccess(answer) else ctx.errorCode(rcode)
                    latch.countDown()
                }
                override fun onError(error: DnsResolver.DnsException) {
                    val cause = error.cause
                    if (cause is ErrnoException) ctx.errnoCode(cause.errno) else ctx.errorCode(2)
                    latch.countDown()
                }
            },
        )
        latch.await(15, TimeUnit.SECONDS)
    }

    override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
        val net = UnderlyingNetwork.current ?: UnderlyingNetwork.connectivity().activeNetwork ?: error("no underlying network")
        val all = try {
            net.getAllByName(domain).toList()
        } catch (_: UnknownHostException) {
            ctx.errorCode(RCODE_NXDOMAIN); return
        }
        val filtered = all.filter {
            when {
                network.endsWith("4") -> it is java.net.Inet4Address
                network.endsWith("6") -> it is java.net.Inet6Address
                else -> true
            }
        }
        if (filtered.isEmpty()) { ctx.errorCode(RCODE_NXDOMAIN); return }
        ctx.success(filtered.mapNotNull(InetAddress::getHostAddress).joinToString("\n"))
    }
}

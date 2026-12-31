package com.judgementray.app.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.system.OsConstants
import android.util.Base64
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification as BoxNotification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.Inet6Address
import java.net.NetworkInterface
import java.security.KeyStore
import io.nekohasekai.libbox.NetworkInterface as BoxNetworkInterface

/** Pieces of the libbox PlatformInterface shared by the VPN service and the delay tester. */
object PlatformCommon {

    class Strings(values: List<String>) : StringIterator {
        private val list = values
        private var i = 0
        override fun len(): Int = list.size
        override fun hasNext(): Boolean = i < list.size
        override fun next(): String = list[i++]
    }

    @Suppress("DEPRECATION")
    fun interfaces(cm: ConnectivityManager): NetworkInterfaceIterator {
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

    fun systemCertificates(): StringIterator {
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
}

/**
 * Minimal PlatformInterface for a short-lived core with NO TUN (real-delay
 * tests while the VPN is off). Sockets need no protect() because no VPN of
 * ours is running; the default interface is whatever the phone uses now.
 */
class HeadlessPlatform(context: Context) : PlatformInterface {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    override fun localDNSTransport(): LocalDNSTransport = SystemDns
    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true
    override fun autoDetectInterfaceControl(fd: Int) {}
    override fun openTun(options: TunOptions): Int = error("no TUN in test mode")
    override fun writeLog(message: String) { LogBuffer.append("[test] $message") }
    override fun useProcFS(): Boolean = false
    override fun findConnectionOwner(
        ipProtocol: Int, sourceAddress: String, sourcePort: Int,
        destinationAddress: String, destinationPort: Int,
    ): Int = error("unsupported")
    override fun packageNameByUid(uid: Int): String = error("unsupported")
    override fun uidByPackageName(packageName: String): Int = error("unsupported")

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        val network = cm.activeNetwork ?: return
        val name = cm.getLinkProperties(network)?.interfaceName ?: return
        val index = runCatching { NetworkInterface.getByName(name)?.index ?: -1 }.getOrDefault(-1)
        val caps = cm.getNetworkCapabilities(network)
        val expensive = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
        runCatching { listener.updateDefaultInterface(name, index, expensive, false) }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {}
    override fun getInterfaces(): NetworkInterfaceIterator = PlatformCommon.interfaces(cm)
    override fun underNetworkExtension(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState? = null
    override fun systemCertificates(): StringIterator = PlatformCommon.systemCertificates()
    override fun clearDNSCache() {}
    override fun sendNotification(notification: BoxNotification) {}
}

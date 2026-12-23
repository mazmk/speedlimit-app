package com.mazmk.speedbreaker

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

enum class Connection { WIFI, MOBILE, ETHERNET, OTHER }

data class NetworkInfo(
    /** Null without any connection. */
    val connection: Connection? = null,
    /** Android has checked that the connection reaches the internet. */
    val hasInternet: Boolean = false,
    val interfaceName: String? = null,
    /**
     * A VPN is running that isn't known to be ours. Android 10 doesn't say whose it is, so this only
     * means something while the limiter is off.
     */
    val otherVpn: Boolean = false,
)

/** The real network behind any VPN. */
fun networkInfo(context: Context): Flow<NetworkInfo> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val handler = Handler(Looper.getMainLooper())  // so that everything below runs in order
    var info = NetworkInfo()
    var current: Network? = null
    fun publish(next: NetworkInfo) {
        info = next
        trySend(next)
    }
    publish(info)

    val real = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            current = network
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val connection = when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Connection.WIFI
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Connection.MOBILE
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Connection.ETHERNET
                else -> Connection.OTHER
            }
            val works = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            publish(info.copy(connection = connection, hasInternet = works))
        }

        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) =
            publish(info.copy(interfaceName = properties.interfaceName))

        override fun onLost(network: Network) {
            if (network != current) return
            publish(NetworkInfo(otherVpn = info.otherVpn))
        }
    }
    val vpns = object : ConnectivityManager.NetworkCallback() {
        private val others = mutableSetOf<Network>()

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val ours = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                capabilities.ownerUid == Process.myUid()
            if (ours) others -= network else others += network
            publish(info.copy(otherVpn = others.isNotEmpty()))
        }

        override fun onLost(network: Network) {
            others -= network
            publish(info.copy(otherVpn = others.isNotEmpty()))
        }
    }

    val realRequest = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        connectivity.registerBestMatchingNetworkCallback(realRequest, real, handler)
    } else {
        connectivity.requestNetwork(realRequest, real, handler)
    }
    val vpnRequest = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()
    connectivity.registerNetworkCallback(vpnRequest, vpns, handler)
    awaitClose {
        connectivity.unregisterNetworkCallback(real)
        connectivity.unregisterNetworkCallback(vpns)
    }
}

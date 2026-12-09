package io.github.mattburns.maglet

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import io.github.mattburns.maglet.core.Node
import io.github.mattburns.maglet.core.PeerAddress
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService

/**
 * Finds other slates on the Wi-Fi with Android NSD (mDNS/DNS-SD) and hands
 * their addresses to the [Node]. It only finds; the node does the talking.
 */
class Discovery(
    context: Context,
    deviceId: String,
    private val port: Int,
    private val node: Node,
    private val io: ExecutorService,
    /** Called when the slate joins a Wi-Fi network: a good moment to look around. */
    private val onWifi: () -> Unit,
) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val ownName = "Maglet-${deviceId.take(8)}"

    private var registration: NsdManager.RegistrationListener? = null
    private var search: NsdManager.DiscoveryListener? = null
    private var stopped = false

    private val addresses = ConcurrentHashMap<String, PeerAddress>()

    // Older Androids can only resolve one service at a time, so they queue.
    private val toResolve = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    private val wifiWatcher = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onWifi()
    }

    /** Announces this slate. Searching for others is separate: see [lookAgain] and [stopLooking]. */
    @Synchronized fun start() {
        register()
        runCatching {
            connectivity.registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                wifiWatcher,
            )
        }
    }

    @Synchronized fun stop() {
        stopped = true
        runCatching { connectivity.unregisterNetworkCallback(wifiWatcher) }
        registration?.let { runCatching { nsd.unregisterService(it) } }
        search?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration = null
        search = null
    }

    /** Starts the search afresh (after joining Wi-Fi, and every so often in case mDNS went quiet). */
    @Synchronized fun lookAgain() {
        if (stopped) return
        search?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        search()
    }

    /** Stops searching, but stays announced so that others can still find this slate. */
    @Synchronized fun stopLooking() {
        search?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        search = null
    }

    private fun register() {
        val info = NsdServiceInfo().apply {
            serviceName = ownName
            serviceType = TYPE
            port = this@Discovery.port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { Log.w(TAG, "registration failed: $code") }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        registration = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { Log.w(TAG, "could not register", it) }
    }

    private fun search() {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.w(TAG, "discovery failed: $code") }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}

            override fun onServiceFound(info: NsdServiceInfo) {
                // Our own announcement comes back too (possibly renamed "Maglet-1234abcd (2)").
                if (info.serviceName.startsWith(ownName)) return
                enqueue(info)
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                val address = addresses.remove(info.serviceName) ?: return
                io.execute { runCatching { node.verify(address) } }
            }
        }
        search = listener
        runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { Log.w(TAG, "could not discover", it) }
    }

    @Synchronized private fun enqueue(info: NsdServiceInfo) {
        toResolve += info
        resolveNext()
    }

    @Synchronized private fun resolveNext() {
        if (resolving || stopped) return
        val info = toResolve.poll() ?: return
        resolving = true
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) = done()

            override fun onServiceResolved(resolved: NsdServiceInfo) {
                @Suppress("DEPRECATION") // The newer callback API needs Android 14; this works on every version.
                val host = resolved.host?.hostAddress
                if (host != null && resolved.port > 0) {
                    val address = PeerAddress(host, resolved.port)
                    addresses[resolved.serviceName] = address
                    io.execute { runCatching { node.contact(address) }.onFailure { Log.i(TAG, "no answer from $address") } }
                }
                done()
            }

            private fun done() {
                synchronized(this@Discovery) { resolving = false }
                resolveNext()
            }
        }
        @Suppress("DEPRECATION")
        runCatching { nsd.resolveService(info, listener) }.onFailure {
            resolving = false
            resolveNext()
        }
    }

    private companion object {
        const val TAG = "Maglet"
        const val TYPE = "_maglet._tcp."
    }
}

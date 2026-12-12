package org.fossify.messages.remote.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** One default-network callback; coalesces handovers and releases registrations when unused. */
internal class RemoteNetworkMonitor(context: Context, private val changed: () -> Unit) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val scheduler = Executors.newSingleThreadScheduledExecutor {
        Thread(it, "remote-network-change").apply { isDaemon = true }
    }
    private var registered = false
    private var generation = 0L
    private var scheduled: ScheduledFuture<*>? = null
    private val route = RouteState<Network>()
    @Volatile private var offline = false

    fun isOffline(): Boolean = offline

    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = signal()

            override fun onLost(network: Network) = signal()

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                synchronized(this@RemoteNetworkMonitor) {
                    if (registered && route.observe(network, capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))) {
                        signal()
                    }
                }
            }
        }

    // Framework/OEM boundary: retain durable state and report unclassified platform failures.
    @Suppress("TooGenericExceptionCaught")
    @Synchronized
    fun update(enabled: Boolean) {
        if (enabled == registered) return
        if (enabled) {
            try {
                // The first callback describes the network already used by the new clients.
                val initial = connectivity.activeNetwork
                route.reset(initial, validated(initial))
                connectivity.registerDefaultNetworkCallback(callback)
                registered = true
                offline = initial == null
            } catch (error: Exception) {
                Log.w("RemoteNetwork", "registration failed: ${error.javaClass.simpleName}")
            }
        } else {
            generation++
            scheduled?.cancel(false)
            scheduled = null
            try {
                connectivity.unregisterNetworkCallback(callback)
            } catch (_: IllegalArgumentException) {}
            registered = false
            route.reset(null, false)
            offline = false
        }
    }

    private fun validated(network: Network?) = network != null &&
        connectivity.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    @Synchronized
    private fun signal() {
        if (!registered) return
        // Query after the callback burst. Android may still expose the previous
        // default route inside onLost/onAvailable during a handover.
        val token = ++generation
        scheduled?.cancel(false)
        scheduled =
            scheduler.schedule(
                {
                    val reconnect = synchronized(this) {
                        if (!registered || generation != token) return@synchronized false
                        val network = try {
                            connectivity.activeNetwork
                        } catch (_: SecurityException) {
                            offline = false
                            return@synchronized false
                        }
                        offline = network == null
                        try {
                            route.settle(network, validated(network))
                        } catch (_: SecurityException) {
                            false
                        }
                    }
                    if (reconnect) changed()
                },
                NETWORK_DEBOUNCE_MS,
                TimeUnit.MILLISECONDS,
            )
    }

    companion object {
        private const val NETWORK_DEBOUNCE_MS = 500L
    }
}

// A LAN can remain useful without internet validation. Only wake clients on recovery.
internal class RouteState<T : Any> {
    private var current: T? = null
    private var validated = false
    private var recoveryPending = false

    fun reset(network: T?, valid: Boolean) {
        current = network
        validated = valid
        recoveryPending = false
    }

    fun observe(network: T, valid: Boolean): Boolean {
        if (network != current || valid == validated) return false
        validated = valid
        recoveryPending = valid
        return true
    }

    fun settle(network: T?, valid: Boolean): Boolean {
        val reconnect = network != null && (network != current || (valid && (!validated || recoveryPending)))
        reset(network, valid)
        return reconnect
    }
}

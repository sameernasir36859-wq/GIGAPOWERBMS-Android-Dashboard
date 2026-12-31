package com.solarwatch.bmspro.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log

/**
 * Device-agnostic network availability monitor backed by ConnectivityManager.NetworkCallback.
 *
 * Uses NET_CAPABILITY_INTERNET and NET_CAPABILITY_VALIDATED to report genuinely usable
 * internet connectivity (handling Wi-Fi <-> cellular transitions cleanly).
 * Never interacts with Bluetooth or BluetoothGatt.
 */
class NetworkConnectivityMonitor(
    context: Context,
    private val onAvailabilityChanged: (Boolean) -> Unit
) {
    companion object {
        private const val TAG = "NetworkMonitor"
    }

    private val appContext = context.applicationContext
    private val lock = Any()
    private var connectivityManager: ConnectivityManager? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var registered: Boolean = false
    @Volatile
    private var lastReported: Boolean? = null

    fun isCurrentlyAvailable(): Boolean {
        val cm = connectivityManager
            ?: (appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
            ?: return false
        return hasValidatedInternet(cm)
    }

    private fun hasValidatedInternet(cm: ConnectivityManager, targetNetwork: Network? = null): Boolean =
        runCatching {
            val active = targetNetwork ?: cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(false)

    private fun hasValidatedCapabilities(caps: NetworkCapabilities): Boolean =
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    private fun dispatchIfChanged(available: Boolean, force: Boolean = false) {
        val shouldEmit = synchronized(lock) {
            if (!force && lastReported == available) {
                false
            } else {
                lastReported = available
                true
            }
        }
        if (shouldEmit) {
            runCatching { onAvailabilityChanged(available) }
                .onFailure { err ->
                    runCatching {
                        Log.e(TAG, "Error handling network availability change ($available): ${err.message}", err)
                    }
                }
        }
    }

    fun start() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: run {
            dispatchIfChanged(false, force = true)
            return
        }
        synchronized(lock) {
            if (registered) return
            connectivityManager = cm
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    dispatchIfChanged(hasValidatedInternet(cm))
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities
                ) {
                    val active = runCatching { cm.activeNetwork }.getOrNull()
                    val available = if (active == null || active == network) {
                        hasValidatedCapabilities(networkCapabilities)
                    } else {
                        hasValidatedInternet(cm, active)
                    }
                    dispatchIfChanged(available)
                }

                override fun onLost(network: Network) {
                    val active = runCatching { cm.activeNetwork }.getOrNull()
                    val available = if (active == null || active == network) {
                        false
                    } else {
                        hasValidatedInternet(cm, active)
                    }
                    dispatchIfChanged(available)
                }

                override fun onUnavailable() {
                    dispatchIfChanged(false)
                }
            }
            callback = cb
            val ok = runCatching {
                cm.registerDefaultNetworkCallback(cb)
                true
            }.onFailure { err ->
                runCatching {
                    Log.w(TAG, "Failed to register default NetworkCallback: ${err.message}", err)
                }
            }.getOrDefault(false)
            if (ok) {
                registered = true
            } else {
                callback = null
            }
        }
        // Emit initial real state immediately so offline startup never queues Firebase tasks.
        dispatchIfChanged(hasValidatedInternet(cm), force = true)
    }

    fun stop() {
        val (cm, cb) = synchronized(lock) {
            if (!registered) return
            registered = false
            val pair = connectivityManager to callback
            callback = null
            pair
        }
        if (cm != null && cb != null) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
    }
}

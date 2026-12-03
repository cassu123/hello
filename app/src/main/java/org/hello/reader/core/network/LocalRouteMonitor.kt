package org.hello.reader.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import org.hello.reader.core.model.ServerProfile
import org.hello.reader.core.security.SecurityVault

/**
 * SU9: re-evaluates [LocalRoute] whenever the network changes or the active profile changes.
 * Wi-Fi + unmetered comes from [NetworkCapabilities]: no location permission, no Wi-Fi name.
 */
class LocalRouteMonitor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val vault: SecurityVault,
    private val probe: suspend (String) -> String?,
) {
    fun start() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val networkChanges = callbackFlow {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    trySend(Unit)
                }
                override fun onLost(network: Network) {
                    trySend(Unit)
                }
            }
            cm.registerDefaultNetworkCallback(callback)
            awaitClose { cm.unregisterNetworkCallback(callback) }
        }.onStart { emit(Unit) }

        scope.launch {
            combine(vault.activeProfile, networkChanges) { profile, _ -> profile }
                .collectLatest { profile -> evaluate(cm, profile) }
        }
    }

    private suspend fun evaluate(cm: ConnectivityManager, profile: ServerProfile?) {
        if (profile == null) return
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val onUnmeteredWifi = caps != null &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val useLocal = LocalRoute.decide(profile, onUnmeteredWifi, probe)
        LocalRoute.setActive(profile.id, if (useLocal) profile.localUrl else null)
    }
}

package com.acutis.firewall.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Android allows exactly one VpnService. While another app holds the slot Acutis
 * cannot filter anything, so an automatic start has to stand down instead of
 * trading the slot back and forth, and the reason has to be reported rather than
 * looking like a silent failure.
 */
internal object VpnConflictDetector {

    /**
     * True when the device's active network is carried by a VPN.
     *
     * The transport flag is used rather than enumerating interfaces because
     * [NetworkCapabilities.TRANSPORT_VPN] is set on the tunnel that currently owns
     * the slot. Missing network or capabilities (airplane mode, no permission on
     * an OEM build) means "no conflict" rather than a crash.
     */
    fun isVpnActive(context: Context): Boolean {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    /**
     * Only a start the user did not ask for yields the slot: boot, update restore
     * and a START_STICKY redelivery. A manual start proceeds so the platform can
     * show its consent prompt or refuse establish(), which is the answer the user
     * asked for.
     */
    fun shouldDeferToActiveVpn(automatic: Boolean, vpnActive: Boolean): Boolean =
        automatic && vpnActive
}

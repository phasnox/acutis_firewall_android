package com.acutis.firewall.service

/**
 * Apps kept out of the tunnel.
 *
 * A VpnService tunnel is device-wide, and some apps refuse to work while any tunnel
 * is up, whatever routes it carries: wireless Android Auto and Chromecast both stop
 * connecting. [android.net.VpnService.Builder.addDisallowedApplication] makes an
 * app's UID bypass the tunnel entirely, so that app never sees the VPN.
 *
 * The price is that an excluded app resolves DNS on the underlying network, so
 * blocklists and time rules do not apply to it. That is why [BUILT_IN] holds only
 * projection and casting apps with no browsing surface, and why parent-chosen
 * additions are PIN-gated in Settings. Never add a browser here.
 */
internal object VpnAppExclusions {

    /** Always excluded when installed; not stored, so it cannot be edited away. */
    val BUILT_IN: List<BuiltIn> = listOf(
        BuiltIn("com.google.android.projection.gearhead", "Android Auto"),
        BuiltIn("com.google.android.apps.chromecast.app", "Google Home"),
    )

    data class BuiltIn(val packageName: String, val label: String)
}

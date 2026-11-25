package com.acutis.firewall.service

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The deferral matrix for Android's single VpnService slot. Exercised through
 * [VpnConflictDetector.shouldDeferToActiveVpn], the exact policy the service calls
 * before prepare()/establish(), so the tests cannot drift from the shipped rule.
 */
class VpnConflictDetectorTest {

    @Test
    fun `an automatic start defers while another vpn is active`() {
        // Boot, update restore, sticky redelivery and their retry must yield the
        // slot instead of displacing the VPN that already owns it.
        assertThat(
            VpnConflictDetector.shouldDeferToActiveVpn(automatic = true, vpnActive = true)
        ).isTrue()
    }

    @Test
    fun `an automatic start proceeds when no vpn is active`() {
        assertThat(
            VpnConflictDetector.shouldDeferToActiveVpn(automatic = true, vpnActive = false)
        ).isFalse()
    }

    @Test
    fun `a manual start never defers, even while another vpn is active`() {
        // A user tap is a deliberate request: it goes on to prepare()/establish()
        // so the platform can show its consent prompt or refuse, and the user gets
        // the answer they asked for.
        assertThat(
            VpnConflictDetector.shouldDeferToActiveVpn(automatic = false, vpnActive = true)
        ).isFalse()
    }

    @Test
    fun `a manual start proceeds when no vpn is active`() {
        assertThat(
            VpnConflictDetector.shouldDeferToActiveVpn(automatic = false, vpnActive = false)
        ).isFalse()
    }
}

package com.acutis.firewall.service

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The interleavings that used to resurrect a stopped tunnel. These exercise the
 * exact [VpnLifecycleGate] the service uses, not a copy of its rules: a stop can
 * land before the start coroutine runs, during DNS/blocklist setup, while
 * establish() is blocked, or during the single automatic retry delay.
 */
class VpnLifecycleGateTest {

    @Test
    fun `a stop before the start coroutine runs refuses the late commit`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!

        var teardowns = 0
        assertThat(gate.stop { teardowns++ }).isTrue()
        assertThat(teardowns).isEqualTo(1)

        var published = false
        val committed = gate.commit(attempt, "established-after-stop") {
            published = true
        }

        assertThat(committed).isFalse()
        assertThat(published).isFalse()
        assertThat(gate.isCurrent(attempt)).isFalse()
    }

    @Test
    fun `a stop during setup or the retry delay leaves nothing for the start to do`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!

        // This is the check after the DNS/blocklist setup and again after the
        // retry delay; the retry reuses `attempt`, so both see the same stop.
        gate.stop { }

        assertThat(gate.isCurrent(attempt)).isFalse()
        assertThat(
            gate.commit(attempt, "retry-tunnel") { error("must not publish") }
        ).isFalse()
    }

    @Test
    fun `a stop while establish is blocked leaves the descriptor with the start`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!

        var tornDownTunnel: String? = null
        assertThat(gate.stop { tornDownTunnel = it }).isTrue()

        // establish() returned after the stop. The gate never took custody, so it
        // hands nothing to the teardown and commit() tells the start to close it.
        assertThat(
            gate.commit(attempt, "late-tunnel") { error("must not publish") }
        ).isFalse()
        assertThat(tornDownTunnel).isNull()
    }

    @Test
    fun `a committed tunnel is published and torn down exactly once`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!

        var publications = 0
        assertThat(gate.commit(attempt, "fd") { publications++ }).isTrue()
        assertThat(publications).isEqualTo(1)
        assertThat(gate.isRunning(attempt)).isTrue()

        var tornDownTunnel: String? = null
        assertThat(gate.stopIfRunning(attempt) { tornDownTunnel = it }).isTrue()
        assertThat(tornDownTunnel).isEqualTo("fd")

        // onRevoke, an intentional stop and the packet loop race for the same
        // tunnel; only the first one may persist state or touch notification 4.
        var loserRan = false
        assertThat(gate.stop { loserRan = true }).isFalse()
        assertThat(gate.stopIfRunning(attempt) { loserRan = true }).isFalse()
        assertThat(loserRan).isFalse()
    }

    @Test
    fun `an automatic start that defers tears down only its own lifecycle`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!

        var teardownRan = false
        assertThat(gate.stopIfCurrent(attempt) { teardownRan = true }).isTrue()
        assertThat(teardownRan).isTrue()

        // A later stop must not repeat the conflict stop or its notification.
        var repeated = false
        assertThat(gate.stop { repeated = true }).isFalse()
        assertThat(repeated).isFalse()
    }

    @Test
    fun `onRevoke and the packet loop share one winner in either order`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!
        gate.commit(attempt, "fd") { }

        // onRevoke reaches the gate first; the loop's own teardown is the loser.
        var revokeTunnel: String? = null
        assertThat(gate.stop { revokeTunnel = it }).isTrue()
        assertThat(revokeTunnel).isEqualTo("fd")

        var loopRan = false
        assertThat(gate.stopIfRunning(attempt) { loopRan = true }).isFalse()
        assertThat(loopRan).isFalse()
    }

    @Test
    fun `a fresh start after a completed stop establishes and can be stopped again`() {
        val gate = VpnLifecycleGate<String>()
        val first = gate.begin()!!
        gate.stop { }

        val second = gate.begin()
        assertThat(second).isNotNull()
        assertThat(gate.isCurrent(second!!)).isTrue()

        // The previous lifecycle's establish() completion is stale now.
        assertThat(
            gate.commit(first, "old-fd") { error("must not publish") }
        ).isFalse()

        var published = false
        assertThat(gate.commit(second, "fresh-fd") { published = true }).isTrue()
        assertThat(published).isTrue()

        var tornDownTunnel: String? = null
        assertThat(gate.stopIfRunning(second) { tornDownTunnel = it }).isTrue()
        assertThat(tornDownTunnel).isEqualTo("fresh-fd")
    }

    @Test
    fun `a finished lifecycle cannot tear down the fresh start that followed it`() {
        val gate = VpnLifecycleGate<String>()
        val old = gate.begin()!!
        gate.commit(old, "old-fd") { }
        gate.stopIfRunning(old) { }

        val fresh = gate.begin()!!
        gate.commit(fresh, "fresh-fd") { }

        // The old packet loop wakes after its tunnel was closed; the fresh tunnel
        // belongs to a different lifecycle and must survive.
        var oldTeardownRan = false
        assertThat(gate.stopIfRunning(old) { oldTeardownRan = true }).isFalse()
        assertThat(gate.stopIfCurrent(old) { oldTeardownRan = true }).isFalse()
        assertThat(oldTeardownRan).isFalse()
        assertThat(gate.isRunning(fresh)).isTrue()

        var freshTunnel: String? = null
        assertThat(gate.stopIfRunning(fresh) { freshTunnel = it }).isTrue()
        assertThat(freshTunnel).isEqualTo("fresh-fd")
    }

    @Test
    fun `a start already in progress or running is not replaced`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!

        assertThat(gate.begin()).isNull()

        gate.commit(attempt, "fd") { }
        assertThat(gate.begin()).isNull()
    }

    @Test
    fun `an abandoned start returns the gate to idle for the next fresh start`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!

        var abandoned = false
        assertThat(gate.abandon(attempt) { abandoned = true }).isTrue()
        assertThat(abandoned).isTrue()
        assertThat(gate.isCurrent(attempt)).isFalse()
        assertThat(gate.begin()).isNotNull()
    }

    @Test
    fun `a start that lost to a stop cannot record a failed start over it`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!
        gate.stop { }

        var abandoned = false
        assertThat(gate.abandon(attempt) { abandoned = true }).isFalse()
        assertThat(abandoned).isFalse()
    }

    @Test
    fun `destroy invalidates an in-flight start and releases only an owned tunnel`() {
        val gate = VpnLifecycleGate<String>()
        val attempt = gate.begin()!!

        assertThat(gate.destroy()).isNull()
        assertThat(
            gate.commit(attempt, "late-fd") { error("must not publish") }
        ).isFalse()

        val fresh = gate.begin()!!
        gate.commit(fresh, "fd") { }
        assertThat(gate.destroy()).isEqualTo("fd")

        // The teardown already owns whatever it closed; destroy is not a second
        // stop that could cancel or repost the conflict notification.
        assertThat(gate.stop { error("must not run") }).isFalse()
    }
}

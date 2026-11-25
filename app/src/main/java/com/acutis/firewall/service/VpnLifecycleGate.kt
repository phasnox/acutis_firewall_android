package com.acutis.firewall.service

/**
 * Identity of one tunnel-start lifecycle. Only [VpnLifecycleGate.begin] creates
 * one, so a coroutine cannot mint a token that outranks a stop it never saw.
 */
internal class VpnStartAttempt internal constructor(internal val generation: Long)

/**
 * Ordering for the one tunnel this service can own, where a stop, onRevoke and a
 * packet-loop exit can land at any point of a start:
 *
 *  - before the launched coroutine runs,
 *  - during DNS/blocklist setup,
 *  - while establish() is blocked,
 *  - during the single automatic retry delay.
 *
 * The previous protocol reset a boolean "teardown started" latch at the top of
 * the start coroutine and again after establish(). Both resets could erase a
 * stop: a picked-up coroutine turned an earlier stop back into "not stopped",
 * and an establish() that outlived a stop published a live tunnel after it.
 *
 * The gate replaces that latch with a generation:
 *
 *  - [begin] claims a new lifecycle synchronously on the caller's thread and
 *    only while none is starting or running. The automatic retry keeps its
 *    attempt, so it can neither start a second lifecycle nor clear a stop.
 *  - [stop] moves the gate to STOPPED and its first caller is the only one that
 *    runs a teardown. [stopIfCurrent] and [stopIfRunning] additionally refuse to
 *    act for a stale attempt, so a packet loop from a finished lifecycle cannot
 *    kill a later fresh start.
 *  - [commit] publishes a live tunnel only while its attempt is still current.
 *    When a stop won first it returns false and the caller must close the
 *    descriptor: the gate never took custody.
 *
 * All transitions and the callbacks that make them visible (persisted state,
 * notifications, packet-loop launch) run under one lock. A stop that arrives
 * after commit therefore reverses the published running state rather than
 * interleaving with it, and a fresh [begin] cannot start until that teardown has
 * finished.
 */
internal class VpnLifecycleGate<T : Any> {

    private enum class State { IDLE, STARTING, RUNNING, STOPPED }

    private val lock = Any()
    private var generation = 0L
    private var state = State.IDLE
    private var tunnel: T? = null

    /**
     * Claims a new lifecycle. Returns null when one is already starting or
     * running, so a duplicate start cannot replace the attempt in flight.
     */
    fun begin(): VpnStartAttempt? = synchronized(lock) {
        if (state == State.STARTING || state == State.RUNNING) return null
        generation += 1
        state = State.STARTING
        VpnStartAttempt(generation)
    }

    /** True while [attempt] still owns the start and has not published. */
    fun isCurrent(attempt: VpnStartAttempt): Boolean = synchronized(lock) {
        isCurrentLocked(attempt)
    }

    /** True while [attempt] is the lifecycle that published the live tunnel. */
    fun isRunning(attempt: VpnStartAttempt): Boolean = synchronized(lock) {
        isRunningLocked(attempt)
    }

    /**
     * Publishes a live tunnel on behalf of [attempt]. [publish] runs only when no
     * stop has won since [begin], under the lock [stop] uses, so the running state
     * becomes visible exactly once and only before a teardown can observe the
     * tunnel. [publish] must not re-enter the gate.
     *
     * Returns false when a stop or a newer lifecycle won; nothing was published,
     * the gate does not own [tunnel], and the caller must close it.
     */
    fun commit(
        attempt: VpnStartAttempt,
        tunnel: T,
        publish: () -> Unit,
    ): Boolean = synchronized(lock) {
        if (!isCurrentLocked(attempt)) return false
        publish()
        this.tunnel = tunnel
        state = State.RUNNING
        true
    }

    /**
     * Ends a start that never published (consent missing, establish() returned
     * null, or setup threw). Runs only while [attempt] still owns the lifecycle:
     * a start that lost to a stop must not write "disabled" over the winner's
     * conflict record or stop a newer lifecycle. The gate returns to IDLE.
     */
    fun abandon(attempt: VpnStartAttempt, abandon: () -> Unit): Boolean = synchronized(lock) {
        if (!isCurrentLocked(attempt)) return false
        try {
            abandon()
        } finally {
            state = State.IDLE
        }
        true
    }

    /**
     * The first stop of the lifecycle wins and runs [teardown] under the lock,
     * receiving the tunnel the gate still owns (null when the start never
     * published). Every later stop, revoke or packet-loop exit returns false, so
     * only the winner persists conflict state and posts or cancels notifications.
     *
     * Running the whole teardown under the lock also keeps a fresh start (which
     * calls [begin]) from interleaving with the stop it follows.
     */
    fun stop(teardown: (T?) -> Unit): Boolean = synchronized(lock) {
        if (state == State.STOPPED) return false
        tearDownLocked(teardown)
    }

    /** Starts the teardown only while [attempt] still owns an unpublished start. */
    fun stopIfCurrent(attempt: VpnStartAttempt, teardown: (T?) -> Unit): Boolean =
        synchronized(lock) {
            if (!isCurrentLocked(attempt)) return false
            tearDownLocked(teardown)
        }

    /** Starts the teardown only while [attempt] owns the live tunnel. */
    fun stopIfRunning(attempt: VpnStartAttempt, teardown: (T?) -> Unit): Boolean =
        synchronized(lock) {
            if (!isRunningLocked(attempt)) return false
            tearDownLocked(teardown)
        }

    /**
     * Ends the lifecycle when the service is destroyed, invalidating an in-flight
     * start. Returns the descriptor the caller must close; a tunnel already handed
     * to a teardown is not returned twice.
     */
    fun destroy(): T? = synchronized(lock) {
        state = State.STOPPED
        val owned = tunnel
        tunnel = null
        owned
    }

    private fun isCurrentLocked(attempt: VpnStartAttempt): Boolean =
        attempt.generation == generation && state == State.STARTING

    private fun isRunningLocked(attempt: VpnStartAttempt): Boolean =
        attempt.generation == generation && state == State.RUNNING

    private fun tearDownLocked(teardown: (T?) -> Unit): Boolean {
        state = State.STOPPED
        val owned = tunnel
        tunnel = null
        teardown(owned)
        return true
    }
}

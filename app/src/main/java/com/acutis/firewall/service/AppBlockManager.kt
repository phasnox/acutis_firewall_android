package com.acutis.firewall.service

import android.util.Log
import com.acutis.firewall.admin.AppBlockPolicyManager
import com.acutis.firewall.admin.SuspensionState
import com.acutis.firewall.data.preferences.SettingsDataStore
import com.acutis.firewall.data.repository.AppBlockRuleRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reconciles scheduled app windows with the platform's suspension state.
 *
 * All platform work is serialized by one mutex: rule edits, alarms, boot, the
 * periodic worker, and the device-owner disable path can overlap. The persisted
 * tracked set records which packages Acutis itself requested to suspend, so
 * unrelated suspensions are left alone and rules can be deleted while a window
 * is still active.
 */
@Singleton
class AppBlockManager @Inject constructor(
    private val repository: AppBlockRuleRepository,
    private val policy: AppBlockPolicyManager,
    private val settings: SettingsDataStore,
    private val scheduler: AppBlockScheduler
) {
    private val mutex = Mutex()

    private val _lastFailures = MutableStateFlow<Set<String>>(emptySet())
    val lastFailures: StateFlow<Set<String>> = _lastFailures.asStateFlow()

    suspend fun reconcileAndSchedule(now: ZonedDateTime? = null) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                when (policy.ownerStatus()) {
                    false -> clearInactiveState()
                    null -> retryWhenOwnerUnknown(now)
                    true -> reconcileAsOwner(now)
                }
            }
        }
    }

    /**
     * Releases every suspension Acutis requested before running [disable]. The
     * callback runs while the mutex is still held so no reconcile can re-suspend
     * a package between release and clearing device owner.
     */
    suspend fun releaseAll(disable: () -> Boolean = { true }): Boolean {
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val owner = policy.ownerStatus()
                if (owner == false) {
                    return@withContext disableAndFinish(disable)
                }

                val tracked = settings.appBlockSuspendedPackages.first()
                if (owner == null && tracked.isNotEmpty()) {
                    Log.w(TAG, "Owner status unavailable; keeping tracked suspensions for retry")
                    scheduler.setPeriodic(true)
                    return@withContext false
                }

                val states = tracked.associateWith { policy.suspensionState(it) }
                val missing = states.filterValues { it == SuspensionState.MISSING }.keys
                val toRelease = tracked - missing
                val failures = if (toRelease.isEmpty()) {
                    emptySet()
                } else {
                    policy.setSuspended(toRelease, false)
                }
                val remaining = toRelease.filterTo(mutableSetOf()) { it in failures }

                if (remaining != tracked) {
                    settings.setAppBlockSuspendedPackages(remaining)
                }
                if (remaining.isNotEmpty()) {
                    Log.w(TAG, "Failed to release app suspensions: ${remaining.sorted()}")
                    _lastFailures.value = remaining
                    scheduler.setPeriodic(true)
                    return@withContext false
                }

                disableAndFinish(disable)
            }
        }
    }

    private suspend fun reconcileAsOwner(now: ZonedDateTime?) {
        val rules = repository.getAllRulesList()
        val tracked = settings.appBlockSuspendedPackages.first()
        val effectiveNow = now ?: ZonedDateTime.now()
        val desired = AppBlockSchedule.blockedPackages(rules, effectiveNow)

        val states = (tracked + desired).associateWith { policy.suspensionState(it) }
        val missing = states.filterValues { it == SuspensionState.MISSING }.keys
        val trackedPresent = tracked - missing
        val newlyDesired = desired - tracked - missing

        val lostSuspensions = trackedPresent.filterTo(mutableSetOf()) { pkg ->
            pkg in desired && states[pkg] == SuspensionState.ACTIVE
        }
        val toSuspend = newlyDesired + lostSuspensions

        // Write ahead so a cancellation between the request and the final save
        // cannot leave a package suspended without being tracked for later release.
        val writeAhead = trackedPresent + newlyDesired
        if (writeAhead != tracked) {
            settings.setAppBlockSuspendedPackages(writeAhead)
        }

        // Release outside-window packages first so the retry decision is final,
        // then arm the alarm and worker before the first suspension. A ViewModel
        // cancellation must not leave a newly suspended app without recovery work.
        val toUnsuspend = trackedPresent - desired
        val unsuspendFailures = if (toUnsuspend.isEmpty()) {
            emptySet()
        } else {
            policy.setSuspended(toUnsuspend, false)
        }
        var currentTracked = writeAhead - (toUnsuspend - unsuspendFailures)

        val next = AppBlockSchedule.nextTransition(rules, effectiveNow)
        if (next != null) {
            scheduler.schedule(next.toInstant().toEpochMilli())
        } else {
            scheduler.cancel()
        }
        scheduler.setPeriodic(rules.any { it.isEnabled } || currentTracked.isNotEmpty())

        val suspendFailures = if (toSuspend.isEmpty()) {
            emptySet()
        } else {
            policy.setSuspended(toSuspend, true)
        }
        val failedNew = suspendFailures intersect newlyDesired
        currentTracked = currentTracked - failedNew

        if (currentTracked != writeAhead) {
            settings.setAppBlockSuspendedPackages(currentTracked)
        }

        if (suspendFailures.isNotEmpty()) {
            Log.w(TAG, "Failed to suspend app packages: ${suspendFailures.sorted()}")
        }
        if (unsuspendFailures.isNotEmpty()) {
            Log.w(TAG, "Failed to unsuspend app packages: ${unsuspendFailures.sorted()}")
        }
        _lastFailures.value = suspendFailures + unsuspendFailures
    }

    private suspend fun clearInactiveState() {
        settings.setAppBlockSuspendedPackages(emptySet())
        scheduler.cancel()
        scheduler.setPeriodic(false)
        _lastFailures.value = emptySet()
    }

    private suspend fun retryWhenOwnerUnknown(now: ZonedDateTime?) {
        val rules = repository.getAllRulesList()
        val tracked = settings.appBlockSuspendedPackages.first()
        val effectiveNow = now ?: ZonedDateTime.now()

        // Keep existing tracking and scheduling; only retry paths are touched so
        // a transient owner-probe failure never cancels recovery work.
        val next = AppBlockSchedule.nextTransition(rules, effectiveNow)
        if (next != null) {
            scheduler.schedule(next.toInstant().toEpochMilli())
        }
        if (rules.any { it.isEnabled } || tracked.isNotEmpty()) {
            scheduler.setPeriodic(true)
        }
    }

    private fun disableAndFinish(disable: () -> Boolean): Boolean {
        val disabled = runCatching(disable)
            .onFailure { Log.w(TAG, "Failed to disable uninstall protection", it) }
            .getOrDefault(false)
        if (!disabled) return false

        scheduler.cancel()
        scheduler.setPeriodic(false)
        _lastFailures.value = emptySet()
        return true
    }

    private companion object {
        const val TAG = "AppBlockManager"
    }
}

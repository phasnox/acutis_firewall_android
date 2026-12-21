package com.acutis.firewall.service

import com.acutis.firewall.admin.AppBlockPolicyManager
import com.acutis.firewall.admin.SuspensionState
import com.acutis.firewall.data.db.entities.AppBlockRule
import com.acutis.firewall.data.preferences.SettingsDataStore
import com.acutis.firewall.data.repository.AppBlockRuleRepository
import com.google.common.truth.Truth.assertThat
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class AppBlockManagerTest {

    private lateinit var repository: AppBlockRuleRepository
    private lateinit var policy: AppBlockPolicyManager
    private lateinit var settings: SettingsDataStore
    private lateinit var scheduler: AppBlockScheduler
    private lateinit var manager: AppBlockManager

    private lateinit var tracked: MutableStateFlow<Set<String>>
    private val rules = MutableStateFlow<List<AppBlockRule>>(emptyList())
    private lateinit var ownSuspended: MutableSet<String>
    private lateinit var externallySuspended: MutableSet<String>
    private lateinit var missingPackages: MutableSet<String>
    private var suspendFailures: Set<String> = emptySet()
    private var unsuspendFailures: Set<String> = emptySet()
    private lateinit var setSuspendedCalls: MutableList<Pair<Set<String>, Boolean>>
    private var afterSetSuspended: ((Set<String>, Boolean) -> Unit)? = null

    // Monday, 2026-01-05 at 09:15 UTC. Every rule below uses Monday ("1").
    private val now: ZonedDateTime =
        ZonedDateTime.of(2026, 1, 5, 9, 15, 0, 0, ZoneId.of("UTC"))
    private val tenAmMillis: Long =
        Instant.parse("2026-01-05T10:00:00Z").toEpochMilli()

    @Before
    fun setup() {
        tracked = MutableStateFlow(emptySet())
        rules.value = emptyList()
        ownSuspended = mutableSetOf()
        externallySuspended = mutableSetOf()
        missingPackages = mutableSetOf()
        suspendFailures = emptySet()
        unsuspendFailures = emptySet()
        setSuspendedCalls = mutableListOf()
        afterSetSuspended = null

        repository = mockk()
        every { repository.getAllRules() } returns rules
        coEvery { repository.getAllRulesList() } answers { rules.value }
        coEvery { repository.getEnabledRulesList() } answers {
            rules.value.filter { it.isEnabled }
        }

        settings = mockk()
        every { settings.appBlockSuspendedPackages } returns tracked
        coEvery { settings.setAppBlockSuspendedPackages(any()) } answers {
            tracked.value = firstArg<Set<String>>()
        }

        policy = mockk()
        every { policy.isAvailable() } returns true
        every { policy.ownerStatus() } returns true
        every { policy.suspensionState(any()) } answers {
            currentState(firstArg<String>())
        }
        every { policy.setSuspended(any(), any()) } answers {
            val packages = firstArg<Set<String>>()
            val suspended = secondArg<Boolean>()
            setSuspendedCalls += packages to suspended
            val failures = (if (suspended) suspendFailures else unsuspendFailures)
                .intersect(packages)
            val succeeded = packages - failures
            if (suspended) {
                ownSuspended += succeeded
            } else {
                ownSuspended -= succeeded
            }
            afterSetSuspended?.invoke(packages, suspended)
            failures
        }

        scheduler = mockk(relaxed = true)
        manager = AppBlockManager(repository, policy, settings, scheduler)
    }

    @Test
    fun `reconcile suspends desired packages and only releases tracked packages outside the window`() =
        runTest {
            givenRules(
                rule("com.example.new", startHour = 9, endHour = 10),
                rule("com.example.already", startHour = 9, endHour = 10),
                rule("com.example.outside", startHour = 11, endHour = 12),
                rule("com.example.disabled", startHour = 9, endHour = 10, isEnabled = false)
            )
            givenTracked("com.example.already", "com.example.removed")
            ownSuspended += "com.example.already"
            ownSuspended += "com.example.removed"

            manager.reconcileAndSchedule(now)

            assertThat(setSuspendedCalls).containsExactly(
                setOf("com.example.new") to true,
                setOf("com.example.removed") to false
            )
            assertThat(tracked.value).containsExactly("com.example.new", "com.example.already")
            assertThat(ownSuspended).containsExactly("com.example.new", "com.example.already")
            assertThat(manager.lastFailures.value).isEmpty()
        }

    @Test
    fun `deleting a rule releases its tracked suspension`() = runTest {
        givenRules()
        givenTracked("com.example.deleted")
        ownSuspended += "com.example.deleted"

        manager.reconcileAndSchedule(now)

        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.deleted") to false
        )
        assertThat(tracked.value).isEmpty()
        assertThat(ownSuspended).isEmpty()
        assertThat(manager.lastFailures.value).isEmpty()
        verify(exactly = 0) { scheduler.schedule(any()) }
        verify { scheduler.cancel() }
        verify { scheduler.setPeriodic(false) }
    }

    @Test
    fun `failed policy calls are reported and retried on the next reconcile`() = runTest {
        givenRules(rule("com.example.refused", startHour = 9, endHour = 10))
        givenTracked("com.example.stuck")
        ownSuspended += "com.example.stuck"
        suspendFailures = setOf("com.example.refused")
        unsuspendFailures = setOf("com.example.stuck")

        manager.reconcileAndSchedule(now)

        assertThat(manager.lastFailures.value)
            .containsExactly("com.example.refused", "com.example.stuck")
        assertThat(tracked.value).containsExactly("com.example.stuck")
        assertThat(ownSuspended).containsExactly("com.example.stuck")
        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.refused") to true,
            setOf("com.example.stuck") to false
        )
        verify { scheduler.setPeriodic(true) }

        suspendFailures = emptySet()
        unsuspendFailures = emptySet()
        setSuspendedCalls.clear()

        manager.reconcileAndSchedule(now)

        assertThat(manager.lastFailures.value).isEmpty()
        assertThat(tracked.value).containsExactly("com.example.refused")
        assertThat(ownSuspended).containsExactly("com.example.refused")
        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.refused") to true,
            setOf("com.example.stuck") to false
        )
    }

    @Test
    fun `failed unsuspend retries after the last rule is disabled even with no alarm`() = runTest {
        givenRules(rule("com.example.locked", startHour = 9, endHour = 10, isEnabled = false))
        givenTracked("com.example.locked")
        ownSuspended += "com.example.locked"
        unsuspendFailures = setOf("com.example.locked")

        manager.reconcileAndSchedule(now)

        assertThat(manager.lastFailures.value).containsExactly("com.example.locked")
        assertThat(tracked.value).containsExactly("com.example.locked")
        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.locked") to false
        )
        verify(exactly = 0) { scheduler.schedule(any()) }
        verify { scheduler.cancel() }
        verify(exactly = 1) { scheduler.setPeriodic(true) }
        verify(exactly = 0) { scheduler.setPeriodic(false) }

        unsuspendFailures = emptySet()
        setSuspendedCalls.clear()
        givenRules()

        manager.reconcileAndSchedule(now)

        assertThat(manager.lastFailures.value).isEmpty()
        assertThat(tracked.value).isEmpty()
        assertThat(ownSuspended).isEmpty()
        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.locked") to false
        )
        verify(exactly = 0) { scheduler.schedule(any()) }
        verify(exactly = 1) { scheduler.setPeriodic(false) }
    }

    @Test
    fun `external suspensions are not treated as ours and unrelated ones are left alone`() =
        runTest {
            givenRules(
                rule("com.example.oursActive", startHour = 9, endHour = 10),
                rule("com.example.externalOutside", startHour = 11, endHour = 12)
            )
            externallySuspended += "com.example.oursActive"
            externallySuspended += "com.example.externalOutside"

            manager.reconcileAndSchedule(now)

            assertThat(setSuspendedCalls).containsExactly(
                setOf("com.example.oursActive") to true
            )
            assertThat(tracked.value).containsExactly("com.example.oursActive")
            assertThat(ownSuspended).containsExactly("com.example.oursActive")
            assertThat(externallySuspended)
                .containsExactly("com.example.oursActive", "com.example.externalOutside")

            givenRules(
                rule("com.example.oursActive", startHour = 11, endHour = 12),
                rule("com.example.externalOutside", startHour = 11, endHour = 12)
            )
            setSuspendedCalls.clear()

            manager.reconcileAndSchedule(now)

            assertThat(setSuspendedCalls).containsExactly(
                setOf("com.example.oursActive") to false
            )
            assertThat(tracked.value).isEmpty()
            assertThat(ownSuspended).isEmpty()
            assertThat(externallySuspended)
                .containsExactly("com.example.oursActive", "com.example.externalOutside")
        }

    @Test
    fun `missing packages are skipped and removed from tracked state`() = runTest {
        givenRules(rule("com.example.gone", startHour = 9, endHour = 10))
        givenTracked("com.example.goneTracked")
        ownSuspended += "com.example.goneTracked"
        missingPackages += "com.example.gone"
        missingPackages += "com.example.goneTracked"

        manager.reconcileAndSchedule(now)

        assertThat(setSuspendedCalls).isEmpty()
        assertThat(tracked.value).isEmpty()
        assertThat(manager.lastFailures.value).isEmpty()
        verify { scheduler.schedule(tenAmMillis) }
        verify { scheduler.setPeriodic(true) }
    }

    @Test
    fun `owner probe failure preserves tracking and retry work`() = runTest {
        every { policy.ownerStatus() } returns null
        givenRules(rule("com.example.locked", startHour = 9, endHour = 10))
        givenTracked("com.example.locked")
        ownSuspended += "com.example.locked"

        manager.reconcileAndSchedule(now)

        assertThat(tracked.value).containsExactly("com.example.locked")
        verify(exactly = 0) { policy.suspensionState(any()) }
        verify(exactly = 0) { policy.setSuspended(any(), any()) }
        verify(exactly = 1) { scheduler.schedule(tenAmMillis) }
        verify(exactly = 0) { scheduler.cancel() }
        verify(exactly = 1) { scheduler.setPeriodic(true) }
    }

    @Test
    fun `not device owner clears tracking and cancels alarm and worker`() = runTest {
        every { policy.ownerStatus() } returns false
        givenRules(rule("com.example.active", startHour = 9, endHour = 10))
        givenTracked("com.example.locked")
        ownSuspended += "com.example.locked"

        manager.reconcileAndSchedule(now)

        assertThat(tracked.value).isEmpty()
        assertThat(manager.lastFailures.value).isEmpty()
        verify(exactly = 0) { policy.suspensionState(any()) }
        verify(exactly = 0) { policy.setSuspended(any(), any()) }
        verify(exactly = 0) { scheduler.schedule(any()) }
        verify { scheduler.cancel() }
        verify { scheduler.setPeriodic(false) }
    }

    @Test
    fun `disabled rules do not suspend and cancel alarm and worker`() = runTest {
        givenRules(rule("com.example.disabled", startHour = 9, endHour = 10, isEnabled = false))

        manager.reconcileAndSchedule(now)

        assertThat(setSuspendedCalls).isEmpty()
        assertThat(tracked.value).isEmpty()
        verify(exactly = 0) { scheduler.schedule(any()) }
        verify { scheduler.cancel() }
        verify { scheduler.setPeriodic(false) }
    }

    @Test
    fun `reconcile schedules the earliest transition and enables the worker`() = runTest {
        givenRules(
            rule("com.example.active", startHour = 9, endHour = 10),
            rule("com.example.upcoming", startHour = 11, endHour = 12),
            rule("com.example.disabled", startHour = 9, endHour = 9, endMinute = 30, isEnabled = false)
        )
        givenTracked("com.example.active")
        ownSuspended += "com.example.active"

        manager.reconcileAndSchedule(now)

        verify(exactly = 1) { scheduler.schedule(tenAmMillis) }
        verify(exactly = 0) { scheduler.cancel() }
        verify(exactly = 1) { scheduler.setPeriodic(true) }
    }

    @Test
    fun `releaseAll unsuspends tracked packages before running disable`() = runTest {
        givenTracked("com.example.one", "com.example.two")
        ownSuspended += "com.example.one"
        ownSuspended += "com.example.two"
        externallySuspended += "com.example.two"
        externallySuspended += "com.example.unrelated"

        var callsAtDisable: List<Pair<Set<String>, Boolean>> = emptyList()
        var disableCalls = 0

        val result = manager.releaseAll {
            disableCalls += 1
            callsAtDisable = setSuspendedCalls.toList()
            true
        }

        assertThat(result).isTrue()
        assertThat(disableCalls).isEqualTo(1)
        assertThat(callsAtDisable).containsExactly(
            setOf("com.example.one", "com.example.two") to false
        )
        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.one", "com.example.two") to false
        )
        assertThat(tracked.value).isEmpty()
        assertThat(ownSuspended).isEmpty()
        assertThat(externallySuspended).containsExactly("com.example.two", "com.example.unrelated")
        verify { scheduler.cancel() }
        verify { scheduler.setPeriodic(false) }
    }

    @Test
    fun `releaseAll does not run disable when a release fails and retries later`() = runTest {
        givenTracked("com.example.stuck")
        ownSuspended += "com.example.stuck"
        unsuspendFailures = setOf("com.example.stuck")

        var disableCalls = 0
        val failed = manager.releaseAll {
            disableCalls += 1
            true
        }

        assertThat(failed).isFalse()
        assertThat(disableCalls).isEqualTo(0)
        assertThat(tracked.value).containsExactly("com.example.stuck")
        assertThat(manager.lastFailures.value).containsExactly("com.example.stuck")
        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.stuck") to false
        )

        unsuspendFailures = emptySet()
        setSuspendedCalls.clear()

        val retried = manager.releaseAll {
            disableCalls += 1
            true
        }

        assertThat(retried).isTrue()
        assertThat(disableCalls).isEqualTo(1)
        assertThat(tracked.value).isEmpty()
        assertThat(manager.lastFailures.value).isEmpty()
        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.stuck") to false
        )
    }

    @Test
    fun `releaseAll failed release arms cleanup with no rules and never disables`() = runTest {
        givenRules()
        givenTracked("com.example.stuck")
        ownSuspended += "com.example.stuck"
        unsuspendFailures = setOf("com.example.stuck")

        var disableCalls = 0
        val result = manager.releaseAll {
            disableCalls += 1
            true
        }

        assertThat(result).isFalse()
        assertThat(disableCalls).isEqualTo(0)
        assertThat(tracked.value).containsExactly("com.example.stuck")
        assertThat(manager.lastFailures.value).containsExactly("com.example.stuck")
        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.stuck") to false
        )
        verify(exactly = 1) { scheduler.setPeriodic(true) }
        verify(exactly = 0) { scheduler.setPeriodic(false) }
        verify(exactly = 0) { scheduler.cancel() }
    }

    @Test
    fun `reconcile arms alarm and periodic work before first suspension`() = runTest {
        givenRules(rule("com.example.first", startHour = 9, endHour = 10))
        val events = mutableListOf<String>()
        every { scheduler.schedule(any()) } answers { events += "schedule" }
        every { scheduler.setPeriodic(any()) } answers {
            events += if (firstArg<Boolean>()) "periodic-true" else "periodic-false"
        }
        afterSetSuspended = { packages, suspended ->
            if (suspended) {
                events += "suspend:${packages.sorted().joinToString(",")}"
            }
        }

        manager.reconcileAndSchedule(now)

        assertThat(events).containsExactly(
            "schedule",
            "periodic-true",
            "suspend:com.example.first"
        ).inOrder()
        verify(exactly = 1) { scheduler.schedule(tenAmMillis) }
        verify(exactly = 0) { scheduler.cancel() }
        verify(exactly = 1) { scheduler.setPeriodic(true) }
        verify(exactly = 0) { scheduler.setPeriodic(false) }
    }

    @Test
    fun `reconcile and owner disable are serialized by the same lock`() = runTest {
        val events = mutableListOf<String>()
        val reconcileEntered = CompletableDeferred<Unit>()
        val allowReconcile = CompletableDeferred<Unit>()
        givenRules(rule("com.example.locked", startHour = 9, endHour = 10))
        givenTracked("com.example.locked")
        ownSuspended += "com.example.locked"

        coEvery { repository.getAllRulesList() } coAnswers {
            events += "reconcile-start"
            reconcileEntered.complete(Unit)
            allowReconcile.await()
            events += "reconcile-end"
            rules.value
        }
        afterSetSuspended = { _, suspended ->
            if (!suspended) events += "release-unsuspend"
        }

        val reconcileJob = async { manager.reconcileAndSchedule(now) }
        reconcileEntered.await()
        val releaseJob = async(start = CoroutineStart.UNDISPATCHED) {
            manager.releaseAll {
                events += "disable"
                true
            }
        }
        allowReconcile.complete(Unit)

        reconcileJob.await()
        assertThat(releaseJob.await()).isTrue()
        assertThat(events).containsExactly(
            "reconcile-start",
            "reconcile-end",
            "release-unsuspend",
            "disable"
        ).inOrder()
        assertThat(tracked.value).isEmpty()
        assertThat(setSuspendedCalls).containsExactly(
            setOf("com.example.locked") to false
        )
    }

    private fun currentState(packageName: String): SuspensionState = when {
        packageName in missingPackages -> SuspensionState.MISSING
        packageName in ownSuspended || packageName in externallySuspended ->
            SuspensionState.SUSPENDED
        else -> SuspensionState.ACTIVE
    }

    private fun givenRules(vararg newRules: AppBlockRule) {
        rules.value = newRules.toList()
    }

    private fun givenTracked(vararg packages: String) {
        tracked.value = packages.toSet()
    }

    private fun rule(
        packageName: String,
        startHour: Int = 9,
        startMinute: Int = 0,
        endHour: Int = 10,
        endMinute: Int = 0,
        isEnabled: Boolean = true
    ) = AppBlockRule(
        packageName = packageName,
        startHour = startHour,
        startMinute = startMinute,
        endHour = endHour,
        endMinute = endMinute,
        daysOfWeek = "1",
        isEnabled = isEnabled
    )
}

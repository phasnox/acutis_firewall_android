package com.acutis.firewall.viewmodel

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import androidx.lifecycle.viewModelScope
import com.acutis.firewall.admin.AppBlockPolicyManager
import com.acutis.firewall.data.db.entities.AppBlockRule
import com.acutis.firewall.data.preferences.SettingsDataStore
import com.acutis.firewall.data.repository.AppBlockRuleRepository
import com.acutis.firewall.service.AppBlockManager
import com.acutis.firewall.service.AppBlockScheduler
import com.acutis.firewall.ui.screens.appblocking.AppBlockingViewModel
import com.acutis.firewall.ui.screens.appblocking.BlockableApp
import com.acutis.firewall.ui.screens.appblocking.LaunchableAppsLoader
import com.google.common.truth.Truth.assertThat
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppBlockingViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var context: Context
    private lateinit var repository: AppBlockRuleRepository
    private lateinit var policy: AppBlockPolicyManager
    private lateinit var settings: SettingsDataStore
    private lateinit var scheduler: AppBlockScheduler
    private lateinit var manager: AppBlockManager
    private lateinit var launchableApps: LaunchableAppsLoader
    private lateinit var rulesFlow: MutableStateFlow<List<AppBlockRule>>
    private lateinit var failuresFlow: MutableStateFlow<Set<String>>
    private lateinit var pinEnabledFlow: MutableStateFlow<Boolean>
    private lateinit var viewModel: AppBlockingViewModel

    private val defaultApps = listOf(
        BlockableApp("com.example.kid", "Kid App"),
        BlockableApp("com.example.other", "Other App")
    )

    private val validRule = AppBlockRule(
        id = 0,
        packageName = "com.example.kid",
        startHour = 8,
        startMinute = 0,
        endHour = 9,
        endMinute = 0,
        daysOfWeek = "1,2,3,4,5",
        isEnabled = true
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)

        context = mockk(relaxed = true)
        every { context.packageName } returns "com.acutis.firewall"
        repository = mockk(relaxed = true)
        policy = mockk(relaxed = true)
        settings = mockk(relaxed = true)
        scheduler = mockk(relaxed = true)
        manager = mockk(relaxed = true)
        launchableApps = mockk(relaxed = true)
        rulesFlow = MutableStateFlow(emptyList())
        failuresFlow = MutableStateFlow(emptySet())
        pinEnabledFlow = MutableStateFlow(false)

        every { repository.getAllRules() } returns rulesFlow
        coEvery { repository.getAllRulesList() } returns emptyList()
        coEvery { repository.addRule(any()) } returns 1L
        coEvery { repository.updateRule(any()) } just Runs
        coEvery { repository.deleteRule(any()) } just Runs
        coEvery { repository.setRuleEnabled(any(), any()) } just Runs
        every { manager.lastFailures } returns failuresFlow
        coEvery { manager.reconcileAndSchedule() } just Runs
        every { policy.isAvailable() } returns true
        every { settings.hasPin() } returns true
        every { settings.pinEnabled } returns pinEnabledFlow
        every { scheduler.canScheduleExactAlarms() } returns true
        coEvery { launchableApps.load() } returns defaultApps
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): AppBlockingViewModel =
        AppBlockingViewModel(
            context,
            repository,
            policy,
            settings,
            scheduler,
            manager,
            launchableApps
        )

    // ---- refresh / platform state ----

    @Test
    fun `refresh reads owner pin and alarm state`() = runTest {
        every { policy.isAvailable() } returns false
        every { settings.hasPin() } returns false
        every { scheduler.canScheduleExactAlarms() } returns false

        viewModel = createViewModel()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.isDeviceOwner).isFalse()
        assertThat(state.hasPin).isFalse()
        assertThat(state.exactAlarmsAllowed).isFalse()
    }

    @Test
    fun `refresh picks up owner pin and alarm changes on resume`() = runTest {
        every { policy.isAvailable() } returns false
        every { settings.hasPin() } returns false
        every { scheduler.canScheduleExactAlarms() } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        every { policy.isAvailable() } returns true
        every { settings.hasPin() } returns true
        every { scheduler.canScheduleExactAlarms() } returns true
        viewModel.refresh()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.isDeviceOwner).isTrue()
        assertThat(state.hasPin).isTrue()
        assertThat(state.exactAlarmsAllowed).isTrue()
        coVerify(exactly = 2) { manager.reconcileAndSchedule() }
    }

    @Test
    fun `exact alarm settings intent delegates to scheduler`() = runTest {
        val intent = mockk<Intent>(relaxed = true)
        every { scheduler.exactAlarmSettingsIntent() } returns intent

        viewModel = createViewModel()
        advanceUntilIdle()

        assertThat(viewModel.exactAlarmSettingsIntent()).isSameInstanceAs(intent)
    }

    @Test
    fun `init loads picker apps and reconciles`() = runTest {
        viewModel = createViewModel()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.apps).isEqualTo(defaultApps)
        assertThat(viewModel.uiState.value.rules).isEmpty()
        coVerify(exactly = 1) { launchableApps.load() }
        coVerify(exactly = 1) { manager.reconcileAndSchedule() }
    }

    // ---- picker loader ----

    @Test
    fun `launchable loader excludes own package dedupes sorts and falls back to package name`() =
        runTest {
            val packageManager = mockk<PackageManager>(relaxed = true)
            val loaderContext = mockk<Context>(relaxed = true)
            every { loaderContext.packageName } returns "com.acutis.firewall"
            every { loaderContext.packageManager } returns packageManager
            every { packageManager.queryIntentActivities(any<Intent>(), any<Int>()) } returns listOf(
                resolveInfo(packageManager, "com.example.zebra", "Zebra"),
                resolveInfo(packageManager, "com.acutis.firewall", "Acutis"),
                resolveInfo(packageManager, "com.example.fallback", label = null),
                resolveInfo(packageManager, "com.example.alpha", "Alpha"),
                resolveInfo(packageManager, "com.example.alpha", "Alpha duplicate")
            )

            val apps = LaunchableAppsLoader(loaderContext).load()

            assertThat(apps).containsExactly(
                BlockableApp("com.example.alpha", "Alpha"),
                BlockableApp("com.example.fallback", "com.example.fallback"),
                BlockableApp("com.example.zebra", "Zebra")
            ).inOrder()
            verify(exactly = 1) { packageManager.queryIntentActivities(any<Intent>(), 0) }
        }

    private fun resolveInfo(
        packageManager: PackageManager,
        packageName: String,
        label: String?
    ): ResolveInfo {
        val info = mockk<ResolveInfo>(relaxed = true)
        info.activityInfo = ActivityInfo().apply { this.packageName = packageName }
        if (label == null) {
            every { info.loadLabel(packageManager) } throws IllegalStateException("no label")
        } else {
            every { info.loadLabel(packageManager) } returns label
        }
        return info
    }

    // ---- write guards ----

    @Test
    fun `no device owner blocks every rule write`() = runTest {
        every { policy.isAvailable() } returns false
        val existing = validRule.copy(id = 5)
        coEvery { repository.getAllRulesList() } returns listOf(existing)
        viewModel = createViewModel()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.isDeviceOwner).isFalse()
        viewModel.saveRule(validRule)
        viewModel.saveRule(existing.copy(startHour = 10, endHour = 11))
        viewModel.toggleRule(existing)
        viewModel.deleteRule(existing)
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.addRule(any()) }
        coVerify(exactly = 0) { repository.updateRule(any()) }
        coVerify(exactly = 0) { repository.setRuleEnabled(any(), any()) }
        coVerify(exactly = 0) { repository.deleteRule(any()) }
        assertThat(viewModel.uiState.value.showPinDialog).isFalse()
    }

    @Test
    fun `no pin blocks every rule write and never shows pin prompt`() = runTest {
        every { settings.hasPin() } returns false
        pinEnabledFlow.value = true
        val existing = validRule.copy(id = 5)
        coEvery { repository.getAllRulesList() } returns listOf(existing)
        viewModel = createViewModel()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hasPin).isFalse()
        viewModel.saveRule(validRule)
        viewModel.saveRule(existing.copy(startHour = 10, endHour = 11))
        viewModel.toggleRule(existing)
        viewModel.deleteRule(existing)
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.addRule(any()) }
        coVerify(exactly = 0) { repository.updateRule(any()) }
        coVerify(exactly = 0) { repository.setRuleEnabled(any(), any()) }
        coVerify(exactly = 0) { repository.deleteRule(any()) }
        assertThat(viewModel.uiState.value.showPinDialog).isFalse()
    }

    @Test
    fun `write guards recheck ownership and pin on each action`() = runTest {
        viewModel = createViewModel()
        advanceUntilIdle()

        every { policy.isAvailable() } returns false
        viewModel.toggleRule(validRule.copy(id = 4))
        viewModel.deleteRule(validRule.copy(id = 4))
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.setRuleEnabled(any(), any()) }
        coVerify(exactly = 0) { repository.deleteRule(any()) }

        every { policy.isAvailable() } returns true
        every { settings.hasPin() } returns false
        viewModel.saveRule(validRule)
        viewModel.toggleRule(validRule.copy(id = 4))
        viewModel.deleteRule(validRule.copy(id = 4))
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.addRule(any()) }
        coVerify(exactly = 0) { repository.setRuleEnabled(any(), any()) }
        coVerify(exactly = 0) { repository.deleteRule(any()) }
    }

    // ---- validation and adds ----

    @Test
    fun `invalid rule payloads are never written`() = runTest {
        val existing = validRule.copy(id = 3)
        rulesFlow.value = listOf(existing)
        coEvery { repository.getAllRulesList() } returns listOf(existing)
        viewModel = createViewModel()
        advanceUntilIdle()

        val invalidRules = listOf(
            validRule.copy(startHour = 9, startMinute = 0, endHour = 9, endMinute = 0),
            validRule.copy(startMinute = 15),
            validRule.copy(endMinute = 45),
            validRule.copy(startHour = 24),
            validRule.copy(endHour = -1),
            validRule.copy(daysOfWeek = ""),
            validRule.copy(daysOfWeek = "1,8"),
            validRule.copy(daysOfWeek = "1,,2")
        )
        invalidRules.forEach { viewModel.saveRule(it) }
        viewModel.saveRule(existing.copy(startHour = 12, endHour = 12))
        viewModel.saveRule(existing.copy(daysOfWeek = "0"))
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.addRule(any()) }
        coVerify(exactly = 0) { repository.updateRule(any()) }
        coVerify(exactly = 0) { repository.getAllRulesList() }
    }

    @Test
    fun `add rejects packages outside picker and the app itself`() = runTest {
        coEvery { launchableApps.load() } returns
            defaultApps + BlockableApp("com.acutis.firewall", "Acutis")
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.saveRule(validRule.copy(packageName = " "))
        viewModel.saveRule(validRule.copy(packageName = "com.example.unknown"))
        viewModel.saveRule(validRule.copy(packageName = "com.acutis.firewall"))
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.addRule(any()) }
        coVerify(exactly = 1) { manager.reconcileAndSchedule() }
    }

    @Test
    fun `add writes rule then reconciles without pin prompt`() = runTest {
        pinEnabledFlow.value = true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.saveRule(validRule)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showPinDialog).isFalse()
        coVerify { repository.addRule(validRule) }
        coVerify(exactly = 0) { repository.updateRule(any()) }
        coVerifyOrder {
            repository.addRule(validRule)
            manager.reconcileAndSchedule()
        }
    }

    @Test
    fun `failed repository write reports package and does not reconcile`() = runTest {
        coEvery { repository.addRule(any()) } throws IllegalStateException("disk")
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.saveRule(validRule)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.failures).containsExactly("com.example.kid")
        coVerify(exactly = 1) { manager.reconcileAndSchedule() }
    }

    @Test
    fun `cancelling scope during write still completes write and reconcile`() = runTest {
        viewModel = createViewModel()
        advanceUntilIdle()

        val writeStarted = CompletableDeferred<Unit>()
        val allowWrite = CompletableDeferred<Unit>()
        val reconcileStarted = CompletableDeferred<Unit>()
        val allowReconcile = CompletableDeferred<Unit>()
        var reconcileFinished = false
        coEvery { repository.addRule(any()) } coAnswers {
            writeStarted.complete(Unit)
            allowWrite.await()
            1L
        }
        coEvery { manager.reconcileAndSchedule() } coAnswers {
            reconcileStarted.complete(Unit)
            allowReconcile.await()
            reconcileFinished = true
        }

        viewModel.saveRule(validRule)
        advanceUntilIdle()
        assertThat(writeStarted.isCompleted).isTrue()

        viewModel.viewModelScope.cancel()
        allowWrite.complete(Unit)
        advanceUntilIdle()
        assertThat(reconcileStarted.isCompleted).isTrue()

        allowReconcile.complete(Unit)
        advanceUntilIdle()

        assertThat(reconcileFinished).isTrue()
        coVerifyOrder {
            repository.addRule(validRule)
            manager.reconcileAndSchedule()
        }
    }

    // ---- edits ----

    @Test
    fun `edit without pin protection preserves id package and enabled`() = runTest {
        val existing = validRule.copy(id = 7, isEnabled = true)
        rulesFlow.value = listOf(existing)
        coEvery { repository.getAllRulesList() } returns listOf(existing)
        viewModel = createViewModel()
        advanceUntilIdle()

        val payload = existing.copy(
            packageName = "com.example.other",
            startHour = 10,
            startMinute = 30,
            endHour = 11,
            endMinute = 0,
            daysOfWeek = "6,7",
            isEnabled = false
        )
        viewModel.saveRule(payload)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showPinDialog).isFalse()
        coVerify {
            repository.updateRule(
                match {
                    it.id == 7L &&
                        it.packageName == "com.example.kid" &&
                        it.isEnabled &&
                        it.startHour == 10 &&
                        it.startMinute == 30 &&
                        it.endHour == 11 &&
                        it.endMinute == 0 &&
                        it.daysOfWeek == "6,7"
                }
            )
        }
        coVerifyOrder {
            repository.updateRule(any())
            manager.reconcileAndSchedule()
        }
    }

    @Test
    fun `edit with protection enabled prompts for pin and writes only after correct pin`() = runTest {
        pinEnabledFlow.value = true
        val existing = validRule.copy(id = 7)
        rulesFlow.value = listOf(existing)
        coEvery { repository.getAllRulesList() } returns listOf(existing)
        every { settings.verifyPin("1234") } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.saveRule(existing.copy(startHour = 10, endHour = 11))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showPinDialog).isTrue()
        coVerify(exactly = 0) { repository.updateRule(any()) }

        viewModel.onPinEntered("1234")
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showPinDialog).isFalse()
        assertThat(viewModel.uiState.value.pinError).isFalse()
        coVerify {
            repository.updateRule(
                match {
                    it.id == 7L &&
                        it.packageName == "com.example.kid" &&
                        it.isEnabled &&
                        it.startHour == 10 &&
                        it.endHour == 11
                }
            )
        }
        coVerifyOrder {
            repository.updateRule(any())
            manager.reconcileAndSchedule()
        }
    }

    @Test
    fun `edit with wrong pin does not write`() = runTest {
        pinEnabledFlow.value = true
        val existing = validRule.copy(id = 7)
        rulesFlow.value = listOf(existing)
        coEvery { repository.getAllRulesList() } returns listOf(existing)
        every { settings.verifyPin(any()) } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.saveRule(existing.copy(startHour = 10, endHour = 11))
        advanceUntilIdle()
        viewModel.onPinEntered("0000")
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.pinError).isTrue()
        assertThat(viewModel.uiState.value.showPinDialog).isTrue()
        coVerify(exactly = 0) { repository.updateRule(any()) }
        coVerify(exactly = 1) { manager.reconcileAndSchedule() }
    }

    // ---- deletes ----

    @Test
    fun `delete without pin protection writes immediately`() = runTest {
        val rule = validRule.copy(id = 4)
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.deleteRule(rule)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showPinDialog).isFalse()
        coVerify { repository.deleteRule(rule) }
        coVerifyOrder {
            repository.deleteRule(rule)
            manager.reconcileAndSchedule()
        }
    }

    @Test
    fun `delete with protection enabled prompts and writes after correct pin`() = runTest {
        pinEnabledFlow.value = true
        val rule = validRule.copy(id = 4)
        every { settings.verifyPin("1234") } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.deleteRule(rule)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showPinDialog).isTrue()
        coVerify(exactly = 0) { repository.deleteRule(any()) }

        viewModel.onPinEntered("1234")
        advanceUntilIdle()

        coVerify { repository.deleteRule(rule) }
        coVerifyOrder {
            repository.deleteRule(rule)
            manager.reconcileAndSchedule()
        }
    }

    @Test
    fun `delete with wrong pin does not write`() = runTest {
        pinEnabledFlow.value = true
        val rule = validRule.copy(id = 4)
        every { settings.verifyPin(any()) } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.deleteRule(rule)
        advanceUntilIdle()
        viewModel.onPinEntered("0000")
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.pinError).isTrue()
        coVerify(exactly = 0) { repository.deleteRule(any()) }
        coVerify(exactly = 1) { manager.reconcileAndSchedule() }
    }

    @Test
    fun `dismissPinDialog cancels the pending action`() = runTest {
        pinEnabledFlow.value = true
        val rule = validRule.copy(id = 4)
        every { settings.verifyPin("1234") } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.deleteRule(rule)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.showPinDialog).isTrue()

        viewModel.dismissPinDialog()
        assertThat(viewModel.uiState.value.showPinDialog).isFalse()
        assertThat(viewModel.uiState.value.pinError).isFalse()

        viewModel.onPinEntered("1234")
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.deleteRule(any()) }
    }

    // ---- toggles ----

    @Test
    fun `disabling with protection enabled prompts and writes after correct pin`() = runTest {
        pinEnabledFlow.value = true
        val rule = validRule.copy(id = 9, isEnabled = true)
        every { settings.verifyPin("1234") } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.toggleRule(rule)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showPinDialog).isTrue()
        coVerify(exactly = 0) { repository.setRuleEnabled(any(), any()) }

        viewModel.onPinEntered("1234")
        advanceUntilIdle()

        coVerify { repository.setRuleEnabled(9L, false) }
        coVerifyOrder {
            repository.setRuleEnabled(9L, false)
            manager.reconcileAndSchedule()
        }
    }

    @Test
    fun `disabling with wrong pin does not write`() = runTest {
        pinEnabledFlow.value = true
        val rule = validRule.copy(id = 9, isEnabled = true)
        every { settings.verifyPin(any()) } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.toggleRule(rule)
        advanceUntilIdle()
        viewModel.onPinEntered("0000")
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.pinError).isTrue()
        coVerify(exactly = 0) { repository.setRuleEnabled(any(), any()) }
        coVerify(exactly = 1) { manager.reconcileAndSchedule() }
    }

    @Test
    fun `enabling a rule is not pin gated`() = runTest {
        pinEnabledFlow.value = true
        val rule = validRule.copy(id = 9, isEnabled = false)
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.toggleRule(rule)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showPinDialog).isFalse()
        coVerify { repository.setRuleEnabled(9L, true) }
        coVerifyOrder {
            repository.setRuleEnabled(9L, true)
            manager.reconcileAndSchedule()
        }
    }

    // ---- failures ----

    @Test
    fun `failures reflect manager state and stay dismissed until they change`() = runTest {
        viewModel = createViewModel()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failures).isEmpty()

        failuresFlow.value = setOf("com.example.kid")
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failures).containsExactly("com.example.kid")

        viewModel.dismissFailures()
        assertThat(viewModel.uiState.value.failures).isEmpty()

        rulesFlow.value = listOf(validRule.copy(id = 1))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failures).isEmpty()

        failuresFlow.value = emptySet()
        advanceUntilIdle()
        failuresFlow.value = setOf("com.example.kid")
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failures).containsExactly("com.example.kid")
    }

    @Test
    fun `repeated reconcile failure for same package reappears after a user write`() = runTest {
        viewModel = createViewModel()
        advanceUntilIdle()
        failuresFlow.value = setOf("com.example.kid")
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failures).containsExactly("com.example.kid")

        viewModel.dismissFailures()
        assertThat(viewModel.uiState.value.failures).isEmpty()

        viewModel.saveRule(validRule)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.failures).containsExactly("com.example.kid")
    }
}

package com.acutis.firewall.viewmodel

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import app.cash.turbine.test
import com.acutis.firewall.blocklist.BlocklistDownloader
import com.acutis.firewall.data.db.entities.BlockCategory
import com.acutis.firewall.admin.UninstallProtectionManager
import com.acutis.firewall.data.preferences.SettingsDataStore
import com.acutis.firewall.service.AppBlockManager
import com.acutis.firewall.ui.screens.settings.SettingsPendingAction
import com.acutis.firewall.ui.screens.settings.SettingsViewModel
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import com.google.common.truth.Truth.assertThat

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private lateinit var context: Context
    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var blocklistDownloader: BlocklistDownloader
    private lateinit var uninstallProtection: UninstallProtectionManager
    private lateinit var appBlockManager: AppBlockManager
    private lateinit var viewModel: SettingsViewModel

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)

        context = mockk(relaxed = true)
        val packageManager = mockk<PackageManager>(relaxed = true)
        every { context.packageManager } returns packageManager
        // Nothing installed: the exclusion picker lists nothing and the built-in
        // exclusions resolve to nothing.
        every { packageManager.queryIntentActivities(any<Intent>(), any<Int>()) } returns emptyList()
        every { packageManager.getApplicationInfo(any<String>(), any<Int>()) } throws
            PackageManager.NameNotFoundException()
        settingsDataStore = mockk(relaxed = true)
        blocklistDownloader = mockk(relaxed = true)
        uninstallProtection = mockk(relaxed = true)
        every { uninstallProtection.isProtectionActive() } returns false
        every { uninstallProtection.isDeviceOwner() } returns false
        appBlockManager = mockk(relaxed = true)
        // Release succeeds, so run the removal callback exactly as the real
        // manager does once tracked suspensions have been cleared.
        coEvery { appBlockManager.releaseAll(any()) } coAnswers {
            val disable = firstArg<() -> Boolean>()
            disable()
        }

        every { settingsDataStore.pinEnabled } returns flowOf(false)
        every { settingsDataStore.autoStartEnabled } returns flowOf(true)
        every { settingsDataStore.customDnsServer } returns flowOf(null)
        every { settingsDataStore.excludedApps } returns flowOf(emptySet())
        every { settingsDataStore.hasPin() } returns false
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): SettingsViewModel {
        return SettingsViewModel(
            context,
            settingsDataStore,
            blocklistDownloader,
            uninstallProtection,
            appBlockManager
        )
    }

    @Test
    fun `initial state has correct default values`() = runTest {
        // Given
        viewModel = createViewModel()
        advanceUntilIdle()

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.isPinEnabled).isFalse()
            assertThat(state.hasPin).isFalse()
            assertThat(state.isDeviceOwner).isFalse()
            assertThat(state.autoStartEnabled).isTrue()
            assertThat(state.customDnsServer).isNull()
            assertThat(state.showDnsDialog).isFalse()
            assertThat(state.showPinSetupDialog).isFalse()
            assertThat(state.showPinVerifyDialog).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `onPinToggle enables shows setup dialog when no pin exists`() = runTest {
        // Given
        every { settingsDataStore.hasPin() } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onPinToggle(true)

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.showPinSetupDialog).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `onPinToggle enables pin directly when pin already exists`() = runTest {
        // Given
        every { settingsDataStore.hasPin() } returns true
        coEvery { settingsDataStore.setPinEnabled(true) } just Runs
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onPinToggle(true)
        advanceUntilIdle()

        // Then
        coVerify { settingsDataStore.setPinEnabled(true) }
    }

    @Test
    fun `onPinToggle disable shows verify dialog`() = runTest {
        // Given
        every { settingsDataStore.pinEnabled } returns flowOf(true)
        every { settingsDataStore.hasPin() } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onPinToggle(false)

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.showPinVerifyDialog).isTrue()
            assertThat(state.pendingAction).isEqualTo(SettingsPendingAction.DISABLE_PIN)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `onChangePin shows verify dialog`() = runTest {
        // Given
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onChangePin()

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.showPinVerifyDialog).isTrue()
            assertThat(state.pendingAction).isEqualTo(SettingsPendingAction.CHANGE_PIN)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `onPinSetup saves pin and enables`() = runTest {
        // Given
        coEvery { settingsDataStore.setPinEnabled(true) } just Runs
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onPinSetup("1234")
        advanceUntilIdle()

        // Then
        verify { settingsDataStore.setPin("1234") }
        coVerify { settingsDataStore.setPinEnabled(true) }
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.showPinSetupDialog).isFalse()
            assertThat(state.hasPin).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `onPinVerified with correct pin disables pin`() = runTest {
        // Given
        every { settingsDataStore.pinEnabled } returns flowOf(true)
        every { settingsDataStore.hasPin() } returns true
        every { settingsDataStore.verifyPin("1234") } returns true
        coEvery { settingsDataStore.setPinEnabled(false) } just Runs
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onPinToggle(false)

        // When
        viewModel.onPinVerified("1234")
        advanceUntilIdle()

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.showPinVerifyDialog).isFalse()
            assertThat(state.pinError).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
        coVerify { settingsDataStore.setPinEnabled(false) }
    }

    @Test
    fun `onPinVerified with correct pin for change shows setup dialog`() = runTest {
        // Given
        every { settingsDataStore.hasPin() } returns true
        every { settingsDataStore.verifyPin("1234") } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onChangePin()

        // When
        viewModel.onPinVerified("1234")

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.showPinVerifyDialog).isFalse()
            assertThat(state.showPinSetupDialog).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `onPinVerified with wrong pin shows error`() = runTest {
        // Given
        every { settingsDataStore.hasPin() } returns true
        every { settingsDataStore.verifyPin("0000") } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onChangePin()

        // When
        viewModel.onPinVerified("0000")

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.pinError).isTrue()
            assertThat(state.showPinVerifyDialog).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `dismissPinSetupDialog hides dialog`() = runTest {
        // Given
        viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onPinToggle(true)

        // When
        viewModel.dismissPinSetupDialog()

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.showPinSetupDialog).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `dismissPinVerifyDialog hides dialog and clears pending`() = runTest {
        // Given
        every { settingsDataStore.hasPin() } returns true
        viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onChangePin()

        // When
        viewModel.dismissPinVerifyDialog()

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.showPinVerifyDialog).isFalse()
            assertThat(state.pinError).isFalse()
            assertThat(state.pendingAction).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `onAutoStartToggle calls datastore`() = runTest {
        // Given
        coEvery { settingsDataStore.setAutoStartEnabled(any()) } just Runs
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onAutoStartToggle(false)
        advanceUntilIdle()

        // Then
        coVerify { settingsDataStore.setAutoStartEnabled(false) }
    }

    @Test
    fun `saving a custom DNS server trims and persists it`() = runTest {
        // Given
        viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onDnsServerClick()

        // When
        viewModel.onDnsServerSave(" 9.9.9.9 ")
        advanceUntilIdle()

        // Then
        coVerify(exactly = 1) { settingsDataStore.setCustomDnsServer("9.9.9.9") }
        viewModel.uiState.test {
            assertThat(awaitItem().showDnsDialog).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `saving a blank DNS server clears the override and closes the dialog`() = runTest {
        // Given
        every { settingsDataStore.customDnsServer } returns flowOf("9.9.9.9")
        viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onDnsServerClick()

        // When
        viewModel.onDnsServerSave(null)
        advanceUntilIdle()

        // Then
        coVerify(exactly = 1) { settingsDataStore.setCustomDnsServer(null) }
        viewModel.uiState.test {
            assertThat(awaitItem().showDnsDialog).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `downloadBlocklists updates state during download`() = runTest {
        // Given
        val adultResult = BlocklistDownloader.DownloadResult(true, 1000)
        val malwareResult = BlocklistDownloader.DownloadResult(true, 500)
        val gamblingResult = BlocklistDownloader.DownloadResult(true, 200)
        val socialMediaResult = BlocklistDownloader.DownloadResult(true, 100)
        coEvery { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.ADULT) } returns adultResult
        coEvery { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.MALWARE) } returns malwareResult
        coEvery { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.GAMBLING) } returns gamblingResult
        coEvery { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.SOCIAL_MEDIA) } returns socialMediaResult
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.downloadBlocklists()
        advanceUntilIdle()

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.isDownloading).isFalse()
            assertThat(state.lastDownloadResult!!.totalDomains).isEqualTo(1800)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `downloadBlocklists downloads all categories`() = runTest {
        // Given
        val adultResult = BlocklistDownloader.DownloadResult(true, 100)
        val malwareResult = BlocklistDownloader.DownloadResult(true, 50)
        val gamblingResult = BlocklistDownloader.DownloadResult(true, 25)
        val socialMediaResult = BlocklistDownloader.DownloadResult(true, 10)
        coEvery { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.ADULT) } returns adultResult
        coEvery { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.MALWARE) } returns malwareResult
        coEvery { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.GAMBLING) } returns gamblingResult
        coEvery { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.SOCIAL_MEDIA) } returns socialMediaResult
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.downloadBlocklists()
        advanceUntilIdle()

        // Then - all four categories should be downloaded
        coVerify { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.ADULT) }
        coVerify { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.MALWARE) }
        coVerify { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.GAMBLING) }
        coVerify { blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.SOCIAL_MEDIA) }
    }

    @Test
    fun `clearDownloadResult clears result`() = runTest {
        // Given
        val adultResult = BlocklistDownloader.DownloadResult(true, 100)
        coEvery { blocklistDownloader.downloadAndSaveBlocklist(any()) } returns adultResult
        viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.downloadBlocklists()
        advanceUntilIdle()

        // When
        viewModel.clearDownloadResult()

        // Then
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.lastDownloadResult).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ---- Uninstall protection ----

    @Test
    fun `enabling uninstall protection without a pin prompts to set one`() = runTest {
        every { settingsDataStore.hasPin() } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onUninstallProtectionToggle(true)
        advanceUntilIdle()

        viewModel.uiState.test {
            assertThat(awaitItem().showUninstallProtectionNeedsPinDialog).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `disabling uninstall protection asks for the pin`() = runTest {
        every { settingsDataStore.hasPin() } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onUninstallProtectionToggle(false)
        advanceUntilIdle()

        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.showPinVerifyDialog).isTrue()
            assertThat(state.pendingAction)
                .isEqualTo(SettingsPendingAction.DISABLE_UNINSTALL_PROTECTION)
            cancelAndIgnoreRemainingEvents()
        }
        verify(exactly = 0) { uninstallProtection.disableProtection() }
    }

    @Test
    fun `correct pin removes the admin and flags the removal as self-initiated first`() = runTest {
        every { settingsDataStore.hasPin() } returns true
        every { settingsDataStore.verifyPin("1234") } returns true
        every { uninstallProtection.disableProtection() } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onUninstallProtectionToggle(false)
        viewModel.onPinVerified("1234")
        advanceUntilIdle()

        // Ordering is the point: if the admin were removed first, onDisabled could
        // arrive before the flag was persisted and report the parent as a tamperer.
        coVerifyOrder {
            settingsDataStore.setUninstallProtectionSelfDisable(true)
            uninstallProtection.disableProtection()
        }
        coVerify { settingsDataStore.setUninstallProtectionEnabled(false) }
    }

    @Test
    fun `clearing device owner releases app suspensions before removing protection`() = runTest {
        every { settingsDataStore.hasPin() } returns false
        val order = mutableListOf<String>()
        coEvery { appBlockManager.releaseAll(any()) } coAnswers {
            order += "release"
            val disable = firstArg<() -> Boolean>()
            val result = disable()
            order += "release-complete"
            result
        }
        every { uninstallProtection.disableProtection() } answers {
            order += "disable"
            true
        }
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onUninstallProtectionToggle(false)
        advanceUntilIdle()

        // disableProtection must run inside releaseAll's callback, after the
        // suspensions have been cleared and before releaseAll returns.
        assertThat(order).containsExactly("release", "disable", "release-complete").inOrder()
    }

    @Test
    fun `release failure blocks removal, resets self-disable, and keeps protection active`() = runTest {
        every { settingsDataStore.hasPin() } returns false
        every { uninstallProtection.isProtectionActive() } returns true
        coEvery { appBlockManager.releaseAll(any()) } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onUninstallProtectionToggle(false)
        advanceUntilIdle()

        verify(exactly = 0) { uninstallProtection.disableProtection() }
        coVerifyOrder {
            settingsDataStore.setUninstallProtectionSelfDisable(true)
            appBlockManager.releaseAll(any())
            settingsDataStore.setUninstallProtectionSelfDisable(false)
        }
        coVerify(exactly = 0) { settingsDataStore.setUninstallProtectionEnabled(false) }
        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.uninstallProtectionError).isTrue()
            assertThat(state.isUninstallProtectionActive).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `wrong pin does not remove the admin`() = runTest {
        every { settingsDataStore.hasPin() } returns true
        every { settingsDataStore.verifyPin(any()) } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onUninstallProtectionToggle(false)
        viewModel.onPinVerified("0000")
        advanceUntilIdle()

        viewModel.uiState.test {
            assertThat(awaitItem().pinError).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
        verify(exactly = 0) { uninstallProtection.disableProtection() }
    }

    @Test
    fun `disabling with no pin set is ungated so a data wipe cannot strand the parent`() = runTest {
        // Clearing app data wipes the PIN but leaves the admin registered.
        every { settingsDataStore.hasPin() } returns false
        every { uninstallProtection.disableProtection() } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onUninstallProtectionToggle(false)
        advanceUntilIdle()

        coVerify { appBlockManager.releaseAll(any()) }
        verify { uninstallProtection.disableProtection() }
        viewModel.uiState.test {
            assertThat(awaitItem().showPinVerifyDialog).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `failed removal surfaces an error and clears the self-disable flag`() = runTest {
        every { settingsDataStore.hasPin() } returns false
        every { uninstallProtection.disableProtection() } returns false
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onUninstallProtectionToggle(false)
        advanceUntilIdle()

        viewModel.uiState.test {
            assertThat(awaitItem().uninstallProtectionError).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
        coVerify { settingsDataStore.setUninstallProtectionSelfDisable(false) }
        coVerify(exactly = 0) { settingsDataStore.setUninstallProtectionEnabled(false) }
    }

    @Test
    fun `refresh reads protection state from the platform not the datastore`() = runTest {
        every { uninstallProtection.isProtectionActive() } returns true
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.refreshUninstallProtectionState()

        viewModel.uiState.test {
            assertThat(awaitItem().isUninstallProtectionActive).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `refresh reads device owner state from the platform and reconciles`() = runTest {
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.uiState.test {
            assertThat(awaitItem().isDeviceOwner).isFalse()
            cancelAndIgnoreRemainingEvents()
        }

        every { uninstallProtection.isDeviceOwner() } returns true
        viewModel.refreshUninstallProtectionState()
        advanceUntilIdle()

        viewModel.uiState.test {
            assertThat(awaitItem().isDeviceOwner).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
        coVerify(exactly = 2) { appBlockManager.reconcileAndSchedule() }
    }
}
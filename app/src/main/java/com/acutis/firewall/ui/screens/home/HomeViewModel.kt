package com.acutis.firewall.ui.screens.home

import android.app.Application
import android.content.Intent
import android.net.VpnService
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.acutis.firewall.admin.UninstallProtectionManager
import com.acutis.firewall.admin.UninstallProtectionNotifier
import com.acutis.firewall.blocklist.BlocklistDownloader
import com.acutis.firewall.data.db.entities.BlockCategory
import com.acutis.firewall.data.db.entities.TimeRuleAction
import com.acutis.firewall.data.preferences.SettingsDataStore
import com.acutis.firewall.data.repository.BlocklistRepository
import com.acutis.firewall.data.repository.TimeRuleRepository
import com.acutis.firewall.service.FirewallVpnService
import com.acutis.firewall.service.VpnConflictDetector
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HomeUiState(
    val isFirewallEnabled: Boolean = false,
    val isPinEnabled: Boolean = false,
    val blockedSitesCount: Int = 0,
    val showPinDialog: Boolean = false,
    val pinError: Boolean = false,
    val pendingAction: PendingAction? = null,
    val isUpdatingBlocklists: Boolean = false,
    val updateStatus: String = "",
    val showUpdateResult: Boolean = false,
    val updateResultTitle: String = "",
    val updateResultMessage: String = "",
    val updateResultIsError: Boolean = false,
    val showVpnConflictAlert: Boolean = false,
    val showLockdownWarning: Boolean = false,
    val showUninstallProtectionRemovedAlert: Boolean = false,
    val isTogglingFirewall: Boolean = false,
    val showInitialDownloadPrompt: Boolean = false
)

enum class PendingAction {
    TOGGLE_FIREWALL
}

/**
 * Persisted fields Home renders. Session-only state (PIN dialog, update result)
 * is deliberately absent so a persisted emission cannot close an open dialog.
 */
private data class PersistedHomeFlags(
    val firewallEnabled: Boolean,
    val pinEnabled: Boolean,
    val blockedSitesCount: Int,
    val lockdownDetected: Boolean,
    val protectionRemoved: Boolean
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val application: Application,
    private val settingsDataStore: SettingsDataStore,
    private val blocklistRepository: BlocklistRepository,
    private val blocklistDownloader: BlocklistDownloader,
    private val timeRuleRepository: TimeRuleRepository,
    private val uninstallProtection: UninstallProtectionManager
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    /**
     * Session-only. Unlike the lockdown warning, dismissing a tamper alert must not
     * clear the persisted flag - otherwise a child can remove protection, dismiss the
     * dialog, and hide the evidence. It reappears every launch until protection is
     * actually restored.
     */
    private var tamperAlertDismissedThisSession = false

    init {
        viewModelScope.launch {
            persistedHomeFlags().collect { (flags, vpnConflictDetected) ->
                // Copy the latest state rather than a snapshot taken when the
                // persisted flows last emitted: session-only dialogs must survive
                // an unrelated persisted change.
                _uiState.value = _uiState.value.copy(
                    isFirewallEnabled = flags.firewallEnabled,
                    isPinEnabled = flags.pinEnabled,
                    blockedSitesCount = flags.blockedSitesCount,
                    showLockdownWarning = flags.lockdownDetected,
                    showUninstallProtectionRemovedAlert =
                        flags.protectionRemoved && !tamperAlertDismissedThisSession,
                    // Persisted by the service when another VPN displaced us, so the
                    // alert still appears after the process is recreated.
                    showVpnConflictAlert = vpnConflictDetected,
                    // Clear toggling state when persisted state changes
                    isTogglingFirewall = false
                )
            }
        }

        detectClearedAppData()

        // First launch: ask the user before reaching out to remote blocklist
        // sources. We only consider it "first launch" if the prompt has never
        // been shown AND no blocklist data has been downloaded yet.
        viewModelScope.launch {
            if (!settingsDataStore.isInitialDownloadPromptShown()) {
                val count = blocklistRepository.getEnabledCount().first()
                if (count == 0) {
                    _uiState.value = _uiState.value.copy(showInitialDownloadPrompt = true)
                }
            }
        }

        // Create default time rules on first launch
        viewModelScope.launch {
            if (!settingsDataStore.areDefaultTimeRulesCreated()) {
                createDefaultTimeRules()
                settingsDataStore.setDefaultTimeRulesCreated(true)
            }
        }
    }

    /**
     * The persisted fields Home renders, paired with the conflict flag. combine()
     * has no typed overload for six flows, so the conflict flow is folded in last.
     */
    private fun persistedHomeFlags(): Flow<Pair<PersistedHomeFlags, Boolean>> =
        combine(
            settingsDataStore.firewallEnabled,
            settingsDataStore.pinEnabled,
            blocklistRepository.getEnabledCount(),
            settingsDataStore.lockdownModeDetected,
            settingsDataStore.uninstallProtectionRemoved
        ) { firewallEnabled, pinEnabled, blockedCount, lockdownDetected, protectionRemoved ->
            PersistedHomeFlags(
                firewallEnabled = firewallEnabled,
                pinEnabled = pinEnabled,
                blockedSitesCount = blockedCount,
                lockdownDetected = lockdownDetected,
                protectionRemoved = protectionRemoved
            )
        }.combine(settingsDataStore.vpnConflictDetected) { flags, vpnConflictDetected ->
            flags to vpnConflictDetected
        }

    /**
     * Clearing app storage wipes the PIN and every setting, but the device admin
     * registration lives in system state and survives. Admin active with no PIN is
     * therefore a reliable "someone wiped the data" signal - the one tamper route
     * device admin cannot itself block.
     */
    private fun detectClearedAppData() {
        if (!uninstallProtection.isProtectionActive() || settingsDataStore.hasPin()) return
        viewModelScope.launch {
            settingsDataStore.setUninstallProtectionRemoved(true)
            UninstallProtectionNotifier.showTamperAlert(application.applicationContext)
        }
    }

    fun dismissUninstallProtectionRemovedAlert() {
        tamperAlertDismissedThisSession = true
        _uiState.value = _uiState.value.copy(showUninstallProtectionRemovedAlert = false)
    }

    fun buildAddAdminIntent(): Intent = uninstallProtection.buildAddAdminIntent()

    private suspend fun createDefaultTimeRules() {
        // Create a default rule: Allow social media for 30 minutes per day (disabled by default)
        val socialMediaRule = timeRuleRepository.createDailyLimitRule(
            domain = null,
            category = BlockCategory.SOCIAL_MEDIA,
            customListId = null,
            action = TimeRuleAction.ALLOW,
            limitMinutes = 30,
            daysOfWeek = listOf(1, 2, 3, 4, 5, 6, 7) // All days
        ).copy(isEnabled = false)
        timeRuleRepository.addRule(socialMediaRule)
    }

    fun onToggleFirewall() {
        // Only require PIN when DISABLING the firewall (to prevent children from turning it off)
        val isDisabling = _uiState.value.isFirewallEnabled
        if (isDisabling && _uiState.value.isPinEnabled && settingsDataStore.hasPin()) {
            _uiState.value = _uiState.value.copy(
                showPinDialog = true,
                pendingAction = PendingAction.TOGGLE_FIREWALL
            )
        } else {
            toggleFirewallInternal()
        }
    }

    fun onPinEntered(pin: String) {
        if (settingsDataStore.verifyPin(pin)) {
            _uiState.value = _uiState.value.copy(
                showPinDialog = false,
                pinError = false
            )
            when (_uiState.value.pendingAction) {
                PendingAction.TOGGLE_FIREWALL -> toggleFirewallInternal()
                null -> {}
            }
            _uiState.value = _uiState.value.copy(pendingAction = null)
        } else {
            _uiState.value = _uiState.value.copy(pinError = true)
        }
    }

    fun onPinDialogDismiss() {
        _uiState.value = _uiState.value.copy(
            showPinDialog = false,
            pinError = false,
            pendingAction = null
        )
    }

    private fun toggleFirewallInternal() {
        _uiState.value = _uiState.value.copy(isTogglingFirewall = true)

        val context = application.applicationContext
        val intent = Intent(context, FirewallVpnService::class.java)

        try {
            if (_uiState.value.isFirewallEnabled) {
                intent.action = FirewallVpnService.ACTION_STOP
                // Reaching here means the PIN was verified (or none is set).
                intent.putExtra(FirewallVpnService.EXTRA_PIN_VERIFIED, true)
                context.startService(intent)
            } else {
                intent.action = FirewallVpnService.ACTION_START
                context.startForegroundService(intent)
            }
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException / SecurityException on some
            // OEM builds: surface the failure instead of crashing, and clear the
            // spinner because no state change will arrive from the service.
            _uiState.value = _uiState.value.copy(
                isTogglingFirewall = false,
                showUpdateResult = true,
                updateResultTitle = "Could Not Start Firewall",
                updateResultMessage = "Android refused to start the firewall service (${e.javaClass.simpleName}). Please try again.",
                updateResultIsError = true
            )
        }
    }

    fun checkVpnPermission(): Intent? {
        return VpnService.prepare(application.applicationContext)
    }

    /**
     * One detector for the whole app: the service and this preflight must agree on
     * what counts as another VPN, so the check is not duplicated here.
     */
    fun isOtherVpnActive(): Boolean = VpnConflictDetector.isVpnActive(application)

    /**
     * Persisted rather than session-only: the next launch must still explain that
     * protection stopped. The service records and clears the same flag.
     */
    fun showVpnConflictAlert() {
        viewModelScope.launch {
            settingsDataStore.setVpnConflictDetected(true)
        }
    }

    /** Clears the persisted flag; the alert hides as the flow emits false. */
    fun dismissVpnConflictAlert() {
        viewModelScope.launch {
            settingsDataStore.setVpnConflictDetected(false)
        }
    }

    fun dismissLockdownWarning() {
        viewModelScope.launch {
            settingsDataStore.setLockdownModeDetected(false)
        }
    }

    fun updateBlocklists() {
        if (_uiState.value.isUpdatingBlocklists) return
        viewModelScope.launch {
            downloadBlocklistsInternal(isInitialDownload = false)
        }
    }

    fun onAcceptInitialDownload() {
        _uiState.value = _uiState.value.copy(showInitialDownloadPrompt = false)
        viewModelScope.launch {
            settingsDataStore.setInitialDownloadPromptShown(true)
            downloadBlocklistsInternal(isInitialDownload = true)
        }
    }

    fun onDeclineInitialDownload() {
        _uiState.value = _uiState.value.copy(showInitialDownloadPrompt = false)
        viewModelScope.launch {
            settingsDataStore.setInitialDownloadPromptShown(true)
        }
    }

    private suspend fun enabledCategories(): List<BlockCategory> {
        val enabled = mutableListOf<BlockCategory>()
        if (settingsDataStore.adultBlockEnabled.first()) enabled += BlockCategory.ADULT
        if (settingsDataStore.malwareBlockEnabled.first()) enabled += BlockCategory.MALWARE
        if (settingsDataStore.gamblingBlockEnabled.first()) enabled += BlockCategory.GAMBLING
        if (settingsDataStore.socialMediaBlockEnabled.first()) enabled += BlockCategory.SOCIAL_MEDIA
        return enabled
    }

    private suspend fun downloadBlocklistsInternal(isInitialDownload: Boolean) {
        _uiState.value = _uiState.value.copy(
            isUpdatingBlocklists = true,
            updateStatus = if (isInitialDownload) "Setting up blocklists..." else "Updating blocklists..."
        )

        var totalDomains = 0
        val successLines = mutableListOf<String>()
        val failureLines = mutableListOf<String>()

        fun record(label: String, result: BlocklistDownloader.DownloadResult) {
            if (result.success) {
                totalDomains += result.domainsAdded
                successLines.add("$label: ${result.domainsAdded}")
            } else {
                failureLines.add("$label: ${result.error ?: "download failed"}")
            }
        }

        try {
            // Only fetch the categories the user has enabled. A disabled
            // category has no rules in effect, so reaching out to its
            // upstream source would be unnecessary network activity.
            val enabled = enabledCategories()

            if (BlockCategory.ADULT in enabled) {
                _uiState.value = _uiState.value.copy(updateStatus = "Downloading filter for adult content...")
                record("Adult", blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.ADULT))
            }
            if (BlockCategory.MALWARE in enabled) {
                _uiState.value = _uiState.value.copy(updateStatus = "Downloading filter for malware...")
                record("Malware", blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.MALWARE))
            }
            if (BlockCategory.GAMBLING in enabled) {
                _uiState.value = _uiState.value.copy(updateStatus = "Downloading filter for gambling...")
                record("Gambling", blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.GAMBLING))
            }
            if (BlockCategory.SOCIAL_MEDIA in enabled) {
                _uiState.value = _uiState.value.copy(updateStatus = "Downloading filter for social media...")
                record("Social Media", blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.SOCIAL_MEDIA))
            }

            val nothingEnabled = enabled.isEmpty()
            val anyFailed = failureLines.isNotEmpty()
            val anySucceeded = successLines.isNotEmpty()
            val title = when {
                nothingEnabled -> "Nothing to Update"
                !anySucceeded -> "Update Failed"
                anyFailed -> "Update Incomplete"
                else -> "Update Complete"
            }
            val message = buildString {
                if (nothingEnabled) {
                    append("All categories are disabled. Enable a category in Blocked Sites to download its rules.")
                } else {
                    if (anySucceeded) {
                        append("Downloaded $totalDomains domains\n")
                        append(successLines.joinToString("\n"))
                    }
                    if (anyFailed) {
                        if (isNotEmpty()) append("\n\n")
                        append("Failed:\n")
                        append(failureLines.joinToString("\n"))
                    }
                }
            }

            _uiState.value = _uiState.value.copy(
                isUpdatingBlocklists = false,
                updateStatus = "",
                showUpdateResult = !isInitialDownload || anyFailed || nothingEnabled,
                updateResultTitle = title,
                updateResultMessage = message,
                updateResultIsError = nothingEnabled || !anySucceeded || anyFailed
            )

        } catch (e: Exception) {
            _uiState.value = _uiState.value.copy(
                isUpdatingBlocklists = false,
                updateStatus = "",
                showUpdateResult = true,
                updateResultTitle = "Update Failed",
                updateResultMessage = "Error downloading blocklists: ${e.message}",
                updateResultIsError = true
            )
        }
    }

    fun dismissUpdateResult() {
        _uiState.value = _uiState.value.copy(showUpdateResult = false)
    }
}

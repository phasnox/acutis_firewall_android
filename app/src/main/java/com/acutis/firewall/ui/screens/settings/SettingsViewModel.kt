package com.acutis.firewall.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.acutis.firewall.admin.UninstallProtectionManager
import com.acutis.firewall.blocklist.BlocklistDownloader
import com.acutis.firewall.data.db.entities.BlockCategory
import com.acutis.firewall.data.preferences.SettingsDataStore
import com.acutis.firewall.service.AppBlockManager
import com.acutis.firewall.service.FirewallVpnService
import com.acutis.firewall.service.VpnAppExclusions
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val isPinEnabled: Boolean = false,
    val hasPin: Boolean = false,
    val autoStartEnabled: Boolean = true,
    val customDnsServer: String? = null,
    val showPinSetupDialog: Boolean = false,
    val showPinChangeDialog: Boolean = false,
    val showPinVerifyDialog: Boolean = false,
    val showDnsDialog: Boolean = false,
    val pinError: Boolean = false,
    val pendingAction: SettingsPendingAction? = null,
    val isUninstallProtectionActive: Boolean = false,
    val isDeviceOwner: Boolean = false,
    val showUninstallProtectionNeedsPinDialog: Boolean = false,
    val uninstallProtectionError: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: String = "",
    val lastDownloadResult: String? = null,
    val excludedApps: List<ExcludedApp> = emptyList(),
    val addableApps: List<ExcludedApp> = emptyList(),
    val showExcludedAppsDialog: Boolean = false
)

/** One row of the exclusion picker. [builtIn] rows cannot be removed. */
data class ExcludedApp(
    val packageName: String,
    val label: String,
    val builtIn: Boolean
)

enum class SettingsPendingAction {
    DISABLE_PIN,
    CHANGE_PIN,
    DISABLE_UNINSTALL_PROTECTION,
    MANAGE_EXCLUDED_APPS
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsDataStore: SettingsDataStore,
    private val blocklistDownloader: BlocklistDownloader,
    private val uninstallProtection: UninstallProtectionManager,
    private val appBlockManager: AppBlockManager
) : ViewModel() {

    private companion object {
        const val TAG = "SettingsViewModel"
    }

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                settingsDataStore.pinEnabled,
                settingsDataStore.autoStartEnabled,
                settingsDataStore.customDnsServer
            ) { pinEnabled, autoStart, customDnsServer ->
                Triple(pinEnabled, autoStart, customDnsServer)
            }.collect { (pinEnabled, autoStart, customDnsServer) ->
                val hasPin = settingsDataStore.hasPin()
                _uiState.update {
                    it.copy(
                        isPinEnabled = pinEnabled,
                        hasPin = hasPin,
                        autoStartEnabled = autoStart,
                        customDnsServer = customDnsServer
                    )
                }
            }
        }
        refreshUninstallProtectionState()
        refreshExcludedApps()
    }

    /**
     * The platform, not our DataStore, is the source of truth: the admin can be
     * revoked from system Settings without the app running. Called from the screen
     * on every resume.
     */
    fun refreshUninstallProtectionState() {
        val active = uninstallProtection.isProtectionActive()
        if (active) {
            // Idempotent, and a no-op unless the device was provisioned as device
            // owner via the documented adb setup.
            uninstallProtection.applyDeviceOwnerHardening()
        }
        val isDeviceOwner = uninstallProtection.isDeviceOwner()
        _uiState.update {
            it.copy(
                isUninstallProtectionActive = active,
                isDeviceOwner = isDeviceOwner
            )
        }
        // Reconcile after resume so a device provisioned (or revoked) as device
        // owner without a reboot picks up the stored rules.
        viewModelScope.launch {
            appBlockManager.reconcileAndSchedule()
        }
    }

    fun buildAddAdminIntent(): Intent = uninstallProtection.buildAddAdminIntent()

    fun onUninstallProtectionToggle(enabled: Boolean) {
        if (enabled) {
            // Enabling is never PIN-gated, matching onPinToggle and onToggleFirewall.
            // The screen launches the system activation screen; we only block the
            // case where there is no PIN to unlock it with later.
            if (!settingsDataStore.hasPin()) {
                _uiState.update { it.copy(showUninstallProtectionNeedsPinDialog = true) }
            }
            return
        }

        // Recovery path: clearing app data wipes the PIN but the admin registration
        // survives in system state. Without this the parent is left with an active
        // admin, no PIN, and no way to remove the app.
        if (!settingsDataStore.hasPin()) {
            disableUninstallProtectionInternal()
            return
        }

        _uiState.update {
            it.copy(
                showPinVerifyDialog = true,
                pendingAction = SettingsPendingAction.DISABLE_UNINSTALL_PROTECTION
            )
        }
    }

    private fun disableUninstallProtectionInternal() {
        viewModelScope.launch {
            // Awaited before releaseAll/removal so onDisabled cannot fire first and
            // report the parent's own removal as tampering. The removal is the
            // callback releaseAll runs only after every suspended package is
            // released: once the device owner is cleared this app cannot unsuspend.
            settingsDataStore.setUninstallProtectionSelfDisable(true)

            val disabled = appBlockManager.releaseAll {
                uninstallProtection.disableProtection()
            }
            if (disabled) {
                settingsDataStore.setUninstallProtectionEnabled(false)
            } else {
                settingsDataStore.setUninstallProtectionSelfDisable(false)
                _uiState.update { it.copy(uninstallProtectionError = true) }
            }
            refreshUninstallProtectionState()
        }
    }

    fun dismissUninstallProtectionNeedsPinDialog() {
        _uiState.update { it.copy(showUninstallProtectionNeedsPinDialog = false) }
    }

    fun clearUninstallProtectionError() {
        _uiState.update { it.copy(uninstallProtectionError = false) }
    }

    fun onPinToggle(enabled: Boolean) {
        if (enabled) {
            if (!_uiState.value.hasPin) {
                _uiState.update { it.copy(showPinSetupDialog = true) }
            } else {
                viewModelScope.launch {
                    settingsDataStore.setPinEnabled(true)
                }
            }
        } else {
            _uiState.update {
                it.copy(
                    showPinVerifyDialog = true,
                    pendingAction = SettingsPendingAction.DISABLE_PIN
                )
            }
        }
    }

    fun onChangePin() {
        _uiState.update {
            it.copy(
                showPinVerifyDialog = true,
                pendingAction = SettingsPendingAction.CHANGE_PIN
            )
        }
    }

    fun onPinSetup(pin: String) {
        settingsDataStore.setPin(pin)
        viewModelScope.launch {
            settingsDataStore.setPinEnabled(true)
        }
        _uiState.update {
            it.copy(
                showPinSetupDialog = false,
                hasPin = true
            )
        }
    }

    fun onPinVerified(pin: String) {
        if (settingsDataStore.verifyPin(pin)) {
            _uiState.update {
                it.copy(
                    showPinVerifyDialog = false,
                    pinError = false
                )
            }
            when (_uiState.value.pendingAction) {
                SettingsPendingAction.DISABLE_PIN -> {
                    viewModelScope.launch {
                        settingsDataStore.setPinEnabled(false)
                    }
                }
                SettingsPendingAction.CHANGE_PIN -> {
                    _uiState.update { it.copy(showPinSetupDialog = true) }
                }
                SettingsPendingAction.DISABLE_UNINSTALL_PROTECTION -> {
                    disableUninstallProtectionInternal()
                }
                SettingsPendingAction.MANAGE_EXCLUDED_APPS -> {
                    openExcludedAppsDialog()
                }
                null -> {}
            }
            _uiState.update { it.copy(pendingAction = null) }
        } else {
            _uiState.update { it.copy(pinError = true) }
        }
    }

    fun dismissPinSetupDialog() {
        _uiState.update { it.copy(showPinSetupDialog = false) }
    }

    fun dismissPinVerifyDialog() {
        _uiState.update {
            it.copy(
                showPinVerifyDialog = false,
                pinError = false,
                pendingAction = null
            )
        }
    }

    /**
     * Excluding an app takes it out of filtering, so the picker is PIN-gated the same
     * way turning the firewall off is: only when a PIN is set and enabled.
     */
    fun onExcludedAppsClick() {
        if (_uiState.value.isPinEnabled && settingsDataStore.hasPin()) {
            _uiState.update {
                it.copy(
                    showPinVerifyDialog = true,
                    pendingAction = SettingsPendingAction.MANAGE_EXCLUDED_APPS
                )
            }
        } else {
            openExcludedAppsDialog()
        }
    }

    fun dismissExcludedAppsDialog() {
        _uiState.update { it.copy(showExcludedAppsDialog = false) }
    }

    fun onAddExcludedApp(packageName: String) {
        updateExcludedApps { it + packageName }
    }

    fun onRemoveExcludedApp(packageName: String) {
        updateExcludedApps { it - packageName }
    }

    private fun openExcludedAppsDialog() {
        _uiState.update { it.copy(showExcludedAppsDialog = true) }
        refreshExcludedApps()
    }

    private fun updateExcludedApps(change: (Set<String>) -> Set<String>) {
        viewModelScope.launch {
            settingsDataStore.setExcludedApps(change(settingsDataStore.excludedApps.first()))
            refreshExcludedApps()
            rebuildTunnelIfRunning()
        }
    }

    /**
     * The exclusion list is fixed when the tunnel is established, so a saved change
     * only takes effect after a rebuild. With the firewall off the next start reads it.
     */
    private suspend fun rebuildTunnelIfRunning() {
        if (!settingsDataStore.isFirewallEnabled()) return
        val intent = Intent(context, FirewallVpnService::class.java).apply {
            action = FirewallVpnService.ACTION_REFRESH_EXCLUSIONS
        }
        runCatching { context.startForegroundService(intent) }
            .onFailure { Log.w(TAG, "Could not rebuild the tunnel for the new exclusion list", it) }
    }

    /**
     * Rebuilds both picker lists from the package manager and the stored set. A stored
     * package that is no longer installed stays listed under its package name so it
     * can still be removed; the tunnel skips it on its own.
     *
     * The whole refresh runs on IO, never hopping back to Main: with many apps
     * installed the queries take tens of milliseconds, and a StateFlow update is safe
     * from any dispatcher.
     */
    private fun refreshExcludedApps() {
        viewModelScope.launch(Dispatchers.IO) {
            val stored = settingsDataStore.excludedApps.first()
            val builtIn = VpnAppExclusions.BUILT_IN.mapNotNull { app ->
                installedLabel(app.packageName)
                    ?.let { ExcludedApp(app.packageName, it, builtIn = true) }
            }
            val userApps = stored
                .map { ExcludedApp(it, installedLabel(it) ?: it, builtIn = false) }
                .sortedBy { it.label.lowercase() }
            val builtInPackages = VpnAppExclusions.BUILT_IN.map { it.packageName }.toSet()
            val addable = launchableApps()
                .filterKeys { it != context.packageName && it !in builtInPackages && it !in stored }
                .map { (packageName, label) -> ExcludedApp(packageName, label, builtIn = false) }
                .sortedBy { it.label.lowercase() }
            _uiState.update {
                it.copy(
                    excludedApps = builtIn + userApps,
                    addableApps = addable
                )
            }
        }
    }

    /** Label of an installed package, or null when it is not installed or not visible. */
    private fun installedLabel(packageName: String): String? = runCatching {
        val packageManager = context.packageManager
        packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString()
    }.getOrNull()

    private fun launchableApps(): Map<String, String> {
        val packageManager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN)
        intent.addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { packageManager.queryIntentActivities(intent, 0) }
            .getOrDefault(emptyList())
        return resolved.associate { info ->
            val packageName = info.activityInfo.packageName
            packageName to runCatching { info.loadLabel(packageManager).toString() }
                .getOrDefault(packageName)
        }
    }

    fun onAutoStartToggle(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setAutoStartEnabled(enabled)
        }
    }

    fun onDnsServerClick() {
        _uiState.update { it.copy(showDnsDialog = true) }
    }

    fun dismissDnsServerDialog() {
        _uiState.update { it.copy(showDnsDialog = false) }
    }

    /**
     * Persists the upstream override (null = automatic) and tells the running VPN to
     * pick it up. The preference write does not depend on the service starting: with
     * the firewall off the next start reads the same value.
     */
    fun onDnsServerSave(dnsServer: String?) {
        val normalized = dnsServer?.trim()?.takeIf { it.isNotEmpty() }
        viewModelScope.launch {
            settingsDataStore.setCustomDnsServer(normalized)
            notifyDnsServerChanged()
            _uiState.update { it.copy(showDnsDialog = false) }
        }
    }

    private fun notifyDnsServerChanged() {
        val intent = Intent(context, FirewallVpnService::class.java).apply {
            action = FirewallVpnService.ACTION_REFRESH_DNS
        }
        try {
            context.startService(intent)
        } catch (e: Exception) {
            // Service might not be running, that's OK
        }
    }

    fun downloadBlocklists() {
        if (_uiState.value.isDownloading) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloading = true,
                    downloadProgress = "Downloading adult content list...",
                    lastDownloadResult = null
                )
            }

            var totalDomains = 0
            val results = mutableListOf<String>()

            // Download adult content list
            val adultResult = blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.ADULT)
            if (adultResult.success) {
                totalDomains += adultResult.domainsAdded
                results.add("Adult: ${adultResult.domainsAdded}")
            }

            _uiState.update { it.copy(downloadProgress = "Downloading malware list...") }

            // Download malware list
            val malwareResult = blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.MALWARE)
            if (malwareResult.success) {
                totalDomains += malwareResult.domainsAdded
                results.add("Malware: ${malwareResult.domainsAdded}")
            }

            _uiState.update { it.copy(downloadProgress = "Downloading gambling list...") }

            // Download gambling list
            val gamblingResult = blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.GAMBLING)
            if (gamblingResult.success) {
                totalDomains += gamblingResult.domainsAdded
                results.add("Gambling: ${gamblingResult.domainsAdded}")
            }

            _uiState.update { it.copy(downloadProgress = "Downloading social media list...") }

            // Download social media list
            val socialMediaResult = blocklistDownloader.downloadAndSaveBlocklist(BlockCategory.SOCIAL_MEDIA)
            if (socialMediaResult.success) {
                totalDomains += socialMediaResult.domainsAdded
                results.add("Social Media: ${socialMediaResult.domainsAdded}")
            }

            _uiState.update {
                it.copy(
                    isDownloading = false,
                    downloadProgress = "",
                    lastDownloadResult = "Downloaded $totalDomains domains\n${results.joinToString(", ")}"
                )
            }
        }
    }

    fun clearDownloadResult() {
        _uiState.update { it.copy(lastDownloadResult = null) }
    }
}

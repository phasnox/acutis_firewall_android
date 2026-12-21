package com.acutis.firewall.ui.screens.appblocking

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.acutis.firewall.admin.AppBlockPolicyManager
import com.acutis.firewall.data.db.entities.AppBlockRule
import com.acutis.firewall.data.preferences.SettingsDataStore
import com.acutis.firewall.data.repository.AppBlockRuleRepository
import com.acutis.firewall.service.AppBlockManager
import com.acutis.firewall.service.AppBlockScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class BlockableApp(
    val packageName: String,
    val label: String
)

data class AppBlockingUiState(
    val isDeviceOwner: Boolean = false,
    val hasPin: Boolean = false,
    val exactAlarmsAllowed: Boolean = true,
    val rules: List<AppBlockRule> = emptyList(),
    val apps: List<BlockableApp> = emptyList(),
    val showPinDialog: Boolean = false,
    val pinError: Boolean = false,
    val failures: Set<String> = emptySet()
)

/**
 * Resolves launchable apps off the main thread because querying [PackageManager] for
 * every installed app is slow. Kept as a separate injectable class so the ViewModel
 * tests do not touch Android's package manager.
 */
class LaunchableAppsLoader @Inject constructor(
    @ApplicationContext private val context: Context
) {
    suspend fun load(): List<BlockableApp> = withContext(Dispatchers.IO) {
        val packageManager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN)
        intent.addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { packageManager.queryIntentActivities(intent, 0) }
            .getOrDefault(emptyList())
        val ownPackage = context.packageName

        resolved
            .mapNotNull { info ->
                val packageName = runCatching { info.activityInfo.packageName }.getOrNull()
                if (packageName.isNullOrBlank() || packageName == ownPackage) {
                    return@mapNotNull null
                }
                val label = runCatching { info.loadLabel(packageManager)?.toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: packageName
                BlockableApp(packageName = packageName, label = label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }
}

@HiltViewModel
class AppBlockingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: AppBlockRuleRepository,
    private val policy: AppBlockPolicyManager,
    private val settings: SettingsDataStore,
    private val scheduler: AppBlockScheduler,
    private val manager: AppBlockManager,
    private val launchableApps: LaunchableAppsLoader
) : ViewModel() {

    private val _uiState = MutableStateFlow(AppBlockingUiState())
    val uiState: StateFlow<AppBlockingUiState> = _uiState.asStateFlow()

    private val writeFailures = MutableStateFlow<Set<String>>(emptySet())
    private var pendingPinAction: PendingPinAction? = null
    private var lastObservedFailures: Set<String> = emptySet()
    private var dismissedFailures: Set<String> = emptySet()

    init {
        viewModelScope.launch {
            combine(
                repository.getAllRules(),
                manager.lastFailures,
                writeFailures
            ) { rules, managerFailures, localFailures ->
                rules to (managerFailures + localFailures)
            }
                .collect { (rules, failures) ->
                    if (failures != lastObservedFailures) {
                        lastObservedFailures = failures
                        if (failures.isEmpty()) dismissedFailures = emptySet()
                    }
                    val shownFailures =
                        if (failures.isNotEmpty() && failures == dismissedFailures) {
                            emptySet()
                        } else {
                            failures
                        }
                    _uiState.update { it.copy(rules = rules, failures = shownFailures) }
                }
        }
        refresh()
    }

    /**
     * Reloads every platform-owned fact the screen displays: Device Owner state, PIN
     * existence, exact alarm access and the launchable app list. Called on init and on
     * every screen resume, so re-checks bypass potentially stale UI state.
     */
    fun refresh() {
        val isDeviceOwner = policy.isAvailable()
        val hasPin = settings.hasPin()
        val exactAlarmsAllowed = scheduler.canScheduleExactAlarms()
        _uiState.update {
            it.copy(
                isDeviceOwner = isDeviceOwner,
                hasPin = hasPin,
                exactAlarmsAllowed = exactAlarmsAllowed
            )
        }
        viewModelScope.launch {
            manager.reconcileAndSchedule()
            val apps = launchableApps.load()
            _uiState.update { it.copy(apps = apps) }
        }
    }

    fun saveRule(rule: AppBlockRule) {
        if (!isValidSchedule(rule)) return

        viewModelScope.launch {
            if (!canWriteNow()) return@launch

            if (rule.id == 0L) {
                if (!isAllowedAddTarget(rule.packageName)) return@launch
                performWrite(rule.packageName) { repository.addRule(rule) }
                return@launch
            }

            val existing = repository.getAllRulesList().firstOrNull { it.id == rule.id }
                ?: return@launch
            val updated = rule.copy(
                id = existing.id,
                packageName = existing.packageName,
                isEnabled = existing.isEnabled
            )
            if (requiresPin()) {
                pendingPinAction = PendingPinAction.Save(updated)
                _uiState.update { it.copy(showPinDialog = true, pinError = false) }
            } else {
                performWrite(updated.packageName) { repository.updateRule(updated) }
            }
        }
    }

    fun toggleRule(rule: AppBlockRule) {
        viewModelScope.launch {
            if (!canWriteNow()) return@launch

            if (rule.isEnabled && requiresPin()) {
                pendingPinAction = PendingPinAction.Toggle(rule)
                _uiState.update { it.copy(showPinDialog = true, pinError = false) }
            } else {
                performWrite(rule.packageName) {
                    repository.setRuleEnabled(rule.id, !rule.isEnabled)
                }
            }
        }
    }

    fun deleteRule(rule: AppBlockRule) {
        viewModelScope.launch {
            if (!canWriteNow()) return@launch

            if (requiresPin()) {
                pendingPinAction = PendingPinAction.Delete(rule)
                _uiState.update { it.copy(showPinDialog = true, pinError = false) }
            } else {
                performWrite(rule.packageName) { repository.deleteRule(rule) }
            }
        }
    }

    fun onPinEntered(pin: String) {
        if (!settings.verifyPin(pin)) {
            _uiState.update { it.copy(pinError = true) }
            return
        }

        val action = pendingPinAction
        pendingPinAction = null
        _uiState.update { it.copy(showPinDialog = false, pinError = false) }
        if (action == null) return

        viewModelScope.launch {
            if (!canWriteNow()) return@launch
            when (action) {
                is PendingPinAction.Save ->
                    performWrite(action.rule.packageName) {
                        repository.updateRule(action.rule)
                    }
                is PendingPinAction.Delete ->
                    performWrite(action.rule.packageName) {
                        repository.deleteRule(action.rule)
                    }
                is PendingPinAction.Toggle ->
                    performWrite(action.rule.packageName) {
                        repository.setRuleEnabled(action.rule.id, !action.rule.isEnabled)
                    }
            }
        }
    }

    fun dismissPinDialog() {
        pendingPinAction = null
        _uiState.update { it.copy(showPinDialog = false, pinError = false) }
    }

    fun dismissFailures() {
        dismissedFailures = lastObservedFailures
        _uiState.update { it.copy(failures = emptySet()) }
    }

    fun exactAlarmSettingsIntent(): Intent = scheduler.exactAlarmSettingsIntent()

    private suspend fun canWriteNow(): Boolean =
        policy.isAvailable() && settings.hasPin()

    private suspend fun requiresPin(): Boolean =
        settings.hasPin() && settings.pinEnabled.first()

    private fun isAllowedAddTarget(packageName: String): Boolean =
        packageName.isNotBlank() &&
            packageName != context.packageName &&
            _uiState.value.apps.any { it.packageName == packageName }

    private suspend fun performWrite(packageName: String, write: suspend () -> Unit) {
        withContext(NonCancellable) {
            val written = try {
                write()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!written) {
                reportWriteFailure(packageName)
                return@withContext
            }
            clearWriteFailure(packageName)
            manager.reconcileAndSchedule()
            revealFailuresAfterReconcile()
        }
    }

    private fun reportWriteFailure(packageName: String) {
        writeFailures.update { it + packageName }
        showFailures(manager.lastFailures.value + writeFailures.value)
    }

    private fun clearWriteFailure(packageName: String) {
        writeFailures.update { it - packageName }
    }

    private fun revealFailuresAfterReconcile() {
        val failures = manager.lastFailures.value + writeFailures.value
        if (failures.isNotEmpty()) showFailures(failures)
    }

    private fun showFailures(failures: Set<String>) {
        dismissedFailures = emptySet()
        lastObservedFailures = failures
        _uiState.update { it.copy(failures = failures) }
    }

    private fun isValidSchedule(rule: AppBlockRule): Boolean {
        if (rule.startHour !in 0..23 || rule.endHour !in 0..23) return false
        if (rule.startMinute != 0 && rule.startMinute != 30) return false
        if (rule.endMinute != 0 && rule.endMinute != 30) return false
        if (rule.startHour == rule.endHour && rule.startMinute == rule.endMinute) return false
        if (rule.daysOfWeek.isBlank()) return false
        return rule.daysOfWeek.split(",").all { day ->
            val dayNumber = day.trim().toIntOrNull()
            dayNumber != null && dayNumber in 1..7
        }
    }

    private sealed interface PendingPinAction {
        data class Save(val rule: AppBlockRule) : PendingPinAction
        data class Toggle(val rule: AppBlockRule) : PendingPinAction
        data class Delete(val rule: AppBlockRule) : PendingPinAction
    }
}

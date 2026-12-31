package com.acutis.firewall.ui.screens.blocklist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.acutis.firewall.blocklist.BlocklistDownloader
import com.acutis.firewall.data.db.entities.BlockCategory
import com.acutis.firewall.data.db.entities.BlockedSite
import com.acutis.firewall.data.db.entities.CustomBlocklist
import com.acutis.firewall.data.preferences.SettingsDataStore
import com.acutis.firewall.data.repository.BlocklistRepository
import com.acutis.firewall.data.repository.CustomBlocklistRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BlocklistUiState(
    val customLists: List<CustomBlocklist> = emptyList(),
    val adultEnabled: Boolean = true,
    val malwareEnabled: Boolean = true,
    val gamblingEnabled: Boolean = false,
    val socialMediaEnabled: Boolean = false,
    val adultCount: Int = 0,
    val malwareCount: Int = 0,
    val gamblingCount: Int = 0,
    val socialMediaCount: Int = 0,
    val showAddDialog: Boolean = false,
    val showAddListDialog: Boolean = false,
    val selectedTab: Int = 0,
    val pinEnabled: Boolean = false,
    val showPinDialog: Boolean = false,
    val pinError: Boolean = false,
    val downloadingCategories: Set<BlockCategory> = emptySet(),
    val downloadError: CategoryDownloadError? = null
)

data class CategoryDownloadError(
    val category: BlockCategory,
    /** Raw exception text from the download; null when the source gave no reason. */
    val error: String?
)

sealed class PendingAction {
    data class ToggleAdult(val enabled: Boolean) : PendingAction()
    data class ToggleMalware(val enabled: Boolean) : PendingAction()
    data class ToggleGambling(val enabled: Boolean) : PendingAction()
    data class ToggleSocialMedia(val enabled: Boolean) : PendingAction()
    data class ToggleList(val list: CustomBlocklist) : PendingAction()
    data class DeleteList(val list: CustomBlocklist) : PendingAction()
    data class ToggleSite(val site: BlockedSite) : PendingAction()
    data class DeleteSite(val site: BlockedSite) : PendingAction()
}

@HiltViewModel
class BlocklistViewModel @Inject constructor(
    private val blocklistRepository: BlocklistRepository,
    private val customBlocklistRepository: CustomBlocklistRepository,
    private val settingsDataStore: SettingsDataStore,
    private val blocklistDownloader: BlocklistDownloader
) : ViewModel() {

    private val _uiState = MutableStateFlow(BlocklistUiState())
    val uiState: StateFlow<BlocklistUiState> = _uiState.asStateFlow()

    private var pendingAction: PendingAction? = null

    init {
        viewModelScope.launch {
            val countsFlow = combine(
                blocklistRepository.getCountByCategory(BlockCategory.ADULT),
                blocklistRepository.getCountByCategory(BlockCategory.MALWARE),
                blocklistRepository.getCountByCategory(BlockCategory.GAMBLING),
                blocklistRepository.getCountByCategory(BlockCategory.SOCIAL_MEDIA)
            ) { adult, malware, gambling, social ->
                listOf(adult, malware, gambling, social)
            }

            val settingsFlow = combine(
                settingsDataStore.adultBlockEnabled,
                settingsDataStore.malwareBlockEnabled,
                settingsDataStore.gamblingBlockEnabled,
                settingsDataStore.socialMediaBlockEnabled,
                settingsDataStore.pinEnabled
            ) { adult, malware, gambling, social, pinEnabled ->
                listOf(adult, malware, gambling, social, pinEnabled)
            }

            combine(
                customBlocklistRepository.getAllLists(),
                countsFlow,
                settingsFlow
            ) { customLists, counts, settings ->
                _uiState.value.copy(
                    customLists = customLists,
                    adultEnabled = settings[0],
                    malwareEnabled = settings[1],
                    gamblingEnabled = settings[2],
                    socialMediaEnabled = settings[3],
                    adultCount = counts[0],
                    malwareCount = counts[1],
                    gamblingCount = counts[2],
                    socialMediaCount = counts[3],
                    pinEnabled = settings[4]
                )
            }.collect { state ->
                _uiState.value = state
            }
        }
    }

    private fun requiresPinForAction(action: PendingAction): Boolean {
        if (!_uiState.value.pinEnabled) return false
        // PIN is required for disabling/deleting actions
        return when (action) {
            is PendingAction.ToggleAdult -> !action.enabled
            is PendingAction.ToggleMalware -> !action.enabled
            is PendingAction.ToggleGambling -> !action.enabled
            is PendingAction.ToggleSocialMedia -> !action.enabled
            is PendingAction.ToggleList -> action.list.isEnabled // disabling requires PIN
            is PendingAction.DeleteList -> true
            is PendingAction.ToggleSite -> action.site.isEnabled // disabling requires PIN
            is PendingAction.DeleteSite -> true
        }
    }

    private fun executeAction(action: PendingAction) {
        viewModelScope.launch {
            when (action) {
                is PendingAction.ToggleAdult -> {
                    settingsDataStore.setAdultBlockEnabled(action.enabled)
                    blocklistRepository.setCategoryEnabled(BlockCategory.ADULT, action.enabled)
                    if (action.enabled && _uiState.value.adultCount == 0) {
                        downloadCategory(BlockCategory.ADULT)
                    }
                }
                is PendingAction.ToggleMalware -> {
                    settingsDataStore.setMalwareBlockEnabled(action.enabled)
                    blocklistRepository.setCategoryEnabled(BlockCategory.MALWARE, action.enabled)
                    if (action.enabled && _uiState.value.malwareCount == 0) {
                        downloadCategory(BlockCategory.MALWARE)
                    }
                }
                is PendingAction.ToggleGambling -> {
                    settingsDataStore.setGamblingBlockEnabled(action.enabled)
                    blocklistRepository.setCategoryEnabled(BlockCategory.GAMBLING, action.enabled)
                    if (action.enabled && _uiState.value.gamblingCount == 0) {
                        downloadCategory(BlockCategory.GAMBLING)
                    }
                }
                is PendingAction.ToggleSocialMedia -> {
                    settingsDataStore.setSocialMediaBlockEnabled(action.enabled)
                    blocklistRepository.setCategoryEnabled(BlockCategory.SOCIAL_MEDIA, action.enabled)
                    if (action.enabled && _uiState.value.socialMediaCount == 0) {
                        downloadCategory(BlockCategory.SOCIAL_MEDIA)
                    }
                }
                is PendingAction.ToggleList -> {
                    customBlocklistRepository.toggleListEnabled(action.list.id, !action.list.isEnabled)
                }
                is PendingAction.DeleteList -> {
                    customBlocklistRepository.deleteList(action.list.id)
                }
                is PendingAction.ToggleSite -> {
                    blocklistRepository.toggleSite(action.site)
                }
                is PendingAction.DeleteSite -> {
                    blocklistRepository.removeSite(action.site)
                }
            }
        }
    }

    private fun downloadCategory(category: BlockCategory) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                downloadingCategories = _uiState.value.downloadingCategories + category
            )
            val result = blocklistDownloader.downloadAndSaveBlocklist(category)
            _uiState.value = _uiState.value.copy(
                downloadingCategories = _uiState.value.downloadingCategories - category,
                downloadError = if (!result.success) {
                    CategoryDownloadError(category, result.error)
                } else {
                    _uiState.value.downloadError
                }
            )
        }
    }

    fun dismissDownloadError() {
        _uiState.value = _uiState.value.copy(downloadError = null)
    }

    private fun requestAction(action: PendingAction) {
        if (requiresPinForAction(action)) {
            pendingAction = action
            _uiState.value = _uiState.value.copy(showPinDialog = true, pinError = false)
        } else {
            executeAction(action)
        }
    }

    fun verifyPin(pin: String) {
        if (settingsDataStore.verifyPin(pin)) {
            _uiState.value = _uiState.value.copy(showPinDialog = false, pinError = false)
            pendingAction?.let { executeAction(it) }
            pendingAction = null
        } else {
            _uiState.value = _uiState.value.copy(pinError = true)
        }
    }

    fun dismissPinDialog() {
        pendingAction = null
        _uiState.value = _uiState.value.copy(showPinDialog = false, pinError = false)
    }

    fun setSelectedTab(index: Int) {
        _uiState.value = _uiState.value.copy(selectedTab = index)
    }

    fun toggleAdultBlock(enabled: Boolean) {
        requestAction(PendingAction.ToggleAdult(enabled))
    }

    fun toggleMalwareBlock(enabled: Boolean) {
        requestAction(PendingAction.ToggleMalware(enabled))
    }

    fun toggleGamblingBlock(enabled: Boolean) {
        requestAction(PendingAction.ToggleGambling(enabled))
    }

    fun toggleSocialMediaBlock(enabled: Boolean) {
        requestAction(PendingAction.ToggleSocialMedia(enabled))
    }

    fun toggleSite(site: BlockedSite) {
        requestAction(PendingAction.ToggleSite(site))
    }

    fun showAddDialog() {
        _uiState.value = _uiState.value.copy(showAddDialog = true)
    }

    fun hideAddDialog() {
        _uiState.value = _uiState.value.copy(showAddDialog = false)
    }

    fun addCustomSite(domain: String) {
        viewModelScope.launch {
            blocklistRepository.addCustomSite(domain)
            hideAddDialog()
        }
    }

    fun deleteCustomSite(site: BlockedSite) {
        requestAction(PendingAction.DeleteSite(site))
    }

    // Custom list management
    fun showAddListDialog() {
        _uiState.value = _uiState.value.copy(showAddListDialog = true)
    }

    fun hideAddListDialog() {
        _uiState.value = _uiState.value.copy(showAddListDialog = false)
    }

    fun createList(name: String, description: String = "") {
        viewModelScope.launch {
            customBlocklistRepository.createList(name, description)
            hideAddListDialog()
        }
    }

    fun deleteList(list: CustomBlocklist) {
        requestAction(PendingAction.DeleteList(list))
    }

    fun toggleListEnabled(list: CustomBlocklist) {
        requestAction(PendingAction.ToggleList(list))
    }
}
package com.acutis.firewall.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.acutis.firewall.R
import com.acutis.firewall.data.db.entities.BlockCategory

/**
 * Resource-free description of what a blocklist download is doing, so ViewModels stay
 * free of Context and the screen resolves the wording in the user's language.
 */
enum class UpdatePhase { SETTING_UP, UPDATING, DOWNLOADING }

data class UpdateStatus(
    val phase: UpdatePhase,
    val category: BlockCategory? = null
)

enum class UpdateResultKind {
    NOTHING_TO_UPDATE,
    FAILED,
    INCOMPLETE,
    COMPLETE,
    START_REFUSED,
    ERROR
}

data class CategoryOutcome(
    val category: BlockCategory,
    val domainsAdded: Int
)

data class CategoryFailure(
    val category: BlockCategory,
    /** Raw exception text from the download; null when the source gave no reason. */
    val error: String?
)

data class UpdateResult(
    val kind: UpdateResultKind,
    val totalDomains: Int = 0,
    val successes: List<CategoryOutcome> = emptyList(),
    val failures: List<CategoryFailure> = emptyList(),
    /** Raw exception detail for START_REFUSED and ERROR. */
    val errorMessage: String? = null
) {
    val isError: Boolean get() = kind != UpdateResultKind.COMPLETE
}

data class SettingsDownloadResult(
    val totalDomains: Int,
    val categories: List<CategoryOutcome>
)

@Composable
fun categoryLabel(category: BlockCategory): String = stringResource(
    when (category) {
        BlockCategory.ADULT -> R.string.adult_content
        BlockCategory.MALWARE -> R.string.malware
        BlockCategory.GAMBLING -> R.string.gambling
        BlockCategory.SOCIAL_MEDIA -> R.string.social_media
        BlockCategory.CUSTOM -> R.string.custom_blocklist
    }
)

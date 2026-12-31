package com.acutis.firewall.ui.screens.home

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.acutis.firewall.R
import com.acutis.firewall.data.db.entities.BlockCategory
import com.acutis.firewall.ui.components.PinDialog
import com.acutis.firewall.ui.screens.CategoryFailure
import com.acutis.firewall.ui.screens.CategoryOutcome
import com.acutis.firewall.ui.screens.UpdatePhase
import com.acutis.firewall.ui.screens.UpdateResult
import com.acutis.firewall.ui.screens.UpdateResultKind
import com.acutis.firewall.ui.screens.UpdateStatus
import com.acutis.firewall.ui.screens.categoryLabel
import com.acutis.firewall.ui.theme.FirewallColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    requestDisableFirewall: Boolean = false,
    onNavigateToBlocklist: () -> Unit,
    onNavigateToTimeRules: () -> Unit,
    onNavigateToSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    // Arrived from the notification's "Disable Firewall" action: run the normal
    // toggle so the existing PIN prompt gates it.
    LaunchedEffect(requestDisableFirewall) {
        if (requestDisableFirewall && uiState.isFirewallEnabled) {
            viewModel.onToggleFirewall()
        }
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.onToggleFirewall()
        }
    }

    if (uiState.showPinDialog) {
        PinDialog(
            onDismiss = viewModel::onPinDialogDismiss,
            onPinEntered = viewModel::onPinEntered,
            isError = uiState.pinError
        )
    }

    if (uiState.showUpdateResult) {
        val result = uiState.updateResult
        if (result != null) {
            AlertDialog(
                onDismissRequest = viewModel::dismissUpdateResult,
                title = { Text(updateResultTitle(result.kind)) },
                text = { Text(updateResultMessage(result)) },
                confirmButton = {
                    TextButton(onClick = viewModel::dismissUpdateResult) {
                        Text(stringResource(R.string.ok))
                    }
                }
            )
        }
    }

    if (uiState.showInitialDownloadPrompt) {
        AlertDialog(
            onDismissRequest = viewModel::onDeclineInitialDownload,
            title = { Text(stringResource(R.string.home_download_prompt_title)) },
            text = { Text(stringResource(R.string.home_download_prompt_message)) },
            confirmButton = {
                TextButton(onClick = viewModel::onAcceptInitialDownload) {
                    Text(stringResource(R.string.home_download_prompt_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::onDeclineInitialDownload) {
                    Text(stringResource(R.string.home_download_prompt_dismiss))
                }
            }
        )
    }

    if (uiState.showVpnConflictAlert) {
        AlertDialog(
            onDismissRequest = viewModel::dismissVpnConflictAlert,
            title = { Text(stringResource(R.string.vpn_conflict_title)) },
            text = { Text(stringResource(R.string.vpn_conflict_message)) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissVpnConflictAlert) {
                    Text(stringResource(R.string.ok))
                }
            }
        )
    }

    if (uiState.showLockdownWarning) {
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = viewModel::dismissLockdownWarning,
            title = { Text(stringResource(R.string.home_lockdown_title)) },
            text = { Text(stringResource(R.string.home_lockdown_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
                        viewModel.dismissLockdownWarning()
                    }
                ) {
                    Text(stringResource(R.string.home_lockdown_open_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissLockdownWarning) {
                    Text(stringResource(R.string.dismiss))
                }
            }
        )
    }

    if (uiState.showUninstallProtectionRemovedAlert) {
        val reAddAdminLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { viewModel.dismissUninstallProtectionRemovedAlert() }

        AlertDialog(
            onDismissRequest = viewModel::dismissUninstallProtectionRemovedAlert,
            title = { Text(stringResource(R.string.uninstall_protection_removed_title)) },
            text = { Text(stringResource(R.string.uninstall_protection_removed_message)) },
            confirmButton = {
                TextButton(
                    onClick = { reAddAdminLauncher.launch(viewModel.buildAddAdminIntent()) }
                ) {
                    Text(stringResource(R.string.uninstall_protection_turn_back_on))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissUninstallProtectionRemovedAlert) {
                    Text(stringResource(R.string.dismiss))
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = stringResource(R.string.settings)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Update status banner
            if (uiState.isUpdatingBlocklists) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = updateStatusText(uiState.updateStatus),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Main shield toggle
            ShieldToggle(
                isEnabled = uiState.isFirewallEnabled,
                isToggling = uiState.isTogglingFirewall,
                onClick = {
                    // Don't allow clicks while toggling
                    if (uiState.isTogglingFirewall) return@ShieldToggle

                    // Only check for VPN conflict when enabling (not disabling)
                    if (!uiState.isFirewallEnabled && viewModel.isOtherVpnActive()) {
                        viewModel.showVpnConflictAlert()
                        return@ShieldToggle
                    }

                    val intent = viewModel.checkVpnPermission()
                    if (intent != null) {
                        vpnPermissionLauncher.launch(intent)
                    } else {
                        viewModel.onToggleFirewall()
                    }
                }
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Status text with loading indicator
            if (uiState.isTogglingFirewall) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            if (uiState.isFirewallEnabled) {
                                R.string.home_deactivating
                            } else {
                                R.string.home_activating
                            }
                        ),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Text(
                    text = if (uiState.isFirewallEnabled) {
                        stringResource(R.string.firewall_enabled)
                    } else {
                        stringResource(R.string.firewall_disabled)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (uiState.isFirewallEnabled) FirewallColors.enabled else FirewallColors.disabled
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.sites_blocked_count, uiState.blockedSitesCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(32.dp))

            // Update blocklists button
            OutlinedButton(
                onClick = viewModel::updateBlocklists,
                enabled = !uiState.isUpdatingBlocklists,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.home_update_blocklists))
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Quick actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                QuickActionCard(
                    icon = Icons.Default.Block,
                    title = stringResource(R.string.blocked_sites),
                    onClick = onNavigateToBlocklist,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(16.dp))
                QuickActionCard(
                    icon = Icons.Default.Schedule,
                    title = stringResource(R.string.time_rules),
                    onClick = onNavigateToTimeRules,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            // Footer info
            if (!uiState.isTogglingFirewall) {
                Text(
                    text = stringResource(
                        if (uiState.isFirewallEnabled) {
                            R.string.home_tap_shield_disable
                        } else {
                            R.string.home_tap_shield_enable
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun updateStatusText(status: UpdateStatus?): String = when (status?.phase) {
    UpdatePhase.SETTING_UP -> stringResource(R.string.home_status_setting_up)
    UpdatePhase.UPDATING -> stringResource(R.string.home_status_updating)
    UpdatePhase.DOWNLOADING -> stringResource(
        R.string.home_status_downloading,
        categoryLabel(status.category ?: BlockCategory.CUSTOM)
    )
    null -> ""
}

@Composable
private fun updateResultTitle(kind: UpdateResultKind): String = stringResource(
    when (kind) {
        UpdateResultKind.NOTHING_TO_UPDATE -> R.string.home_result_title_nothing
        UpdateResultKind.FAILED -> R.string.home_result_title_failed
        UpdateResultKind.INCOMPLETE -> R.string.home_result_title_incomplete
        UpdateResultKind.COMPLETE -> R.string.home_result_title_complete
        UpdateResultKind.START_REFUSED -> R.string.home_result_title_start_refused
        UpdateResultKind.ERROR -> R.string.home_result_title_failed
    }
)

@Composable
private fun updateResultMessage(result: UpdateResult): String = when (result.kind) {
    UpdateResultKind.NOTHING_TO_UPDATE -> stringResource(R.string.home_result_message_nothing)
    UpdateResultKind.START_REFUSED -> stringResource(
        R.string.home_result_message_start_refused,
        result.errorMessage.orEmpty()
    )
    UpdateResultKind.ERROR -> stringResource(
        R.string.home_result_message_error,
        result.errorMessage.orEmpty()
    )
    else -> {
        // map, not joinToString's transform: composable calls need an inline lambda.
        val successLines = result.successes.map { successLine(it) }
        val failureLines = result.failures.map { failureLine(it) }
        buildString {
            if (successLines.isNotEmpty()) {
                append(stringResource(R.string.home_result_message_downloaded, result.totalDomains))
                append("\n")
                append(successLines.joinToString("\n"))
            }
            if (failureLines.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(stringResource(R.string.home_result_message_failed_header))
                append("\n")
                append(failureLines.joinToString("\n"))
            }
        }
    }
}

@Composable
private fun successLine(outcome: CategoryOutcome): String = stringResource(
    R.string.home_result_line,
    categoryLabel(outcome.category),
    outcome.domainsAdded.toString()
)

@Composable
private fun failureLine(failure: CategoryFailure): String = stringResource(
    R.string.home_result_line,
    categoryLabel(failure.category),
    failure.error ?: stringResource(R.string.download_failed)
)

@Composable
private fun ShieldToggle(
    isEnabled: Boolean,
    isToggling: Boolean = false,
    onClick: () -> Unit
) {
    val backgroundColor by animateColorAsState(
        targetValue = if (isEnabled) FirewallColors.enabled else FirewallColors.disabled,
        label = "background"
    )
    val scale by animateFloatAsState(
        targetValue = if (isEnabled) 1f else 0.95f,
        label = "scale"
    )
    val alpha by animateFloatAsState(
        targetValue = when {
            isToggling -> 0.3f
            isEnabled -> 1f
            else -> 0.5f
        },
        label = "alpha"
    )

    Box(
        modifier = Modifier
            .size(200.dp)
            .scale(scale)
            .background(backgroundColor.copy(alpha = 0.1f), CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !isToggling,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.acutis_logo),
            contentDescription = stringResource(
                if (isEnabled) R.string.home_protection_enabled else R.string.home_protection_disabled
            ),
            modifier = Modifier
                .size(160.dp)
                .scale(alpha),
            alpha = alpha
        )
    }
}

@Composable
private fun QuickActionCard(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .height(100.dp)
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
        }
    }
}
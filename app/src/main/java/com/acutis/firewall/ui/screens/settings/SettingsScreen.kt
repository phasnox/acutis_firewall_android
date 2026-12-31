package com.acutis.firewall.ui.screens.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.acutis.firewall.R
import com.acutis.firewall.service.parseDnsServerAddress
import com.acutis.firewall.ui.components.PinDialog
import com.acutis.firewall.ui.components.PinSetupDialog
import com.acutis.firewall.ui.screens.categoryLabel
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    onNavigateToAppBlocking: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    val context = LocalContext.current
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }

    val addAdminLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // Deliberately ignores resultCode: several OEMs return RESULT_CANCELED even
        // when the admin was activated. Ask the platform instead.
        viewModel.refreshUninstallProtectionState()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshUninstallProtectionState()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (uiState.showUninstallProtectionNeedsPinDialog) {
        AlertDialog(
            onDismissRequest = viewModel::dismissUninstallProtectionNeedsPinDialog,
            title = { Text(stringResource(R.string.uninstall_protection_needs_pin_title)) },
            text = { Text(stringResource(R.string.uninstall_protection_needs_pin_message)) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissUninstallProtectionNeedsPinDialog) {
                    Text(stringResource(R.string.ok))
                }
            }
        )
    }

    if (uiState.uninstallProtectionError) {
        AlertDialog(
            onDismissRequest = viewModel::clearUninstallProtectionError,
            title = { Text(stringResource(R.string.uninstall_protection)) },
            text = {
                Text(
                    stringResource(
                        if (uiState.isDeviceOwner) {
                            R.string.app_blocking_disable_failed
                        } else {
                            R.string.uninstall_protection_disable_failed
                        }
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::clearUninstallProtectionError) {
                    Text(stringResource(R.string.ok))
                }
            }
        )
    }

    if (uiState.showPinSetupDialog) {
        PinSetupDialog(
            onDismiss = viewModel::dismissPinSetupDialog,
            onPinSet = viewModel::onPinSetup
        )
    }

    if (uiState.showPinVerifyDialog) {
        PinDialog(
            onDismiss = viewModel::dismissPinVerifyDialog,
            onPinEntered = viewModel::onPinVerified,
            isError = uiState.pinError
        )
    }

    if (uiState.showDnsDialog) {
        DnsServerDialog(
            currentDnsServer = uiState.customDnsServer,
            onDismiss = viewModel::dismissDnsServerDialog,
            onSave = viewModel::onDnsServerSave
        )
    }

    if (uiState.showExcludedAppsDialog) {
        ExcludedAppsDialog(
            excluded = uiState.excludedApps,
            addable = uiState.addableApps,
            onAdd = viewModel::onAddExcludedApp,
            onRemove = viewModel::onRemoveExcludedApp,
            onDismiss = viewModel::dismissExcludedAppsDialog
        )
    }

    if (uiState.lastDownloadResult != null) {
        AlertDialog(
            onDismissRequest = viewModel::clearDownloadResult,
            title = { Text(stringResource(R.string.settings_download_complete_title)) },
            text = {
                val result = uiState.lastDownloadResult!!
                // map, not joinToString's transform: composable calls need an inline lambda.
                val lines = result.categories.map {
                    stringResource(
                        R.string.home_result_line,
                        categoryLabel(it.category),
                        it.domainsAdded.toString()
                    )
                }
                Text(
                    stringResource(
                        R.string.settings_download_result,
                        result.totalDomains,
                        lines.joinToString(", ")
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::clearDownloadResult) {
                    Text(stringResource(R.string.ok))
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            item {
                SettingsSection(title = stringResource(R.string.settings_section_blocklists))
            }

            item {
                SettingsDownloadItem(
                    icon = Icons.Default.CloudDownload,
                    title = stringResource(R.string.settings_download_blocklists),
                    description = uiState.downloadProgressCategory?.let {
                        stringResource(R.string.settings_downloading_list, categoryLabel(it))
                    } ?: stringResource(R.string.settings_download_blocklists_description),
                    isLoading = uiState.isDownloading,
                    onClick = viewModel::downloadBlocklists
                )
            }

            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            }

            item {
                SettingsSection(title = stringResource(R.string.network))
            }

            item {
                SettingsClickableItem(
                    icon = Icons.Default.Dns,
                    title = stringResource(R.string.dns_server),
                    description = uiState.customDnsServer ?: stringResource(R.string.dns_server_automatic),
                    onClick = viewModel::onDnsServerClick
                )
            }

            item {
                SettingsClickableItem(
                    icon = Icons.Default.Apps,
                    title = stringResource(R.string.excluded_apps),
                    description = pluralStringResource(
                        R.plurals.excluded_apps_summary,
                        uiState.excludedApps.size,
                        uiState.excludedApps.size
                    ),
                    onClick = viewModel::onExcludedAppsClick
                )
            }

            item {
                SettingsNote(
                    title = stringResource(R.string.filtering_limits_title),
                    body = stringResource(R.string.filtering_limits_body)
                )
            }

            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_security))
            }

            item {
                SettingsSwitchItem(
                    icon = Icons.Default.Lock,
                    title = stringResource(R.string.enable_pin),
                    description = stringResource(R.string.settings_pin_description),
                    checked = uiState.isPinEnabled,
                    onCheckedChange = viewModel::onPinToggle
                )
            }

            if (uiState.hasPin) {
                item {
                    SettingsClickableItem(
                        icon = Icons.Default.Key,
                        title = stringResource(R.string.change_pin),
                        description = stringResource(R.string.settings_change_pin_description),
                        onClick = viewModel::onChangePin
                    )
                }
            }

            item {
                SettingsSwitchItem(
                    icon = Icons.Default.AdminPanelSettings,
                    title = stringResource(R.string.uninstall_protection),
                    description = stringResource(R.string.uninstall_protection_summary),
                    checked = uiState.isUninstallProtectionActive,
                    onCheckedChange = { enabled ->
                        if (enabled && uiState.hasPin) {
                            addAdminLauncher.launch(viewModel.buildAddAdminIntent())
                        } else {
                            viewModel.onUninstallProtectionToggle(enabled)
                        }
                    }
                )
            }

            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            }

            item {
                SettingsClickableItem(
                    icon = Icons.Default.AppBlocking,
                    title = stringResource(R.string.app_blocking),
                    description = stringResource(
                        if (uiState.isDeviceOwner) {
                            R.string.app_blocking_summary
                        } else {
                            R.string.app_blocking_owner_required
                        }
                    ),
                    onClick = onNavigateToAppBlocking
                )
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_startup))
            }

            item {
                SettingsSwitchItem(
                    icon = Icons.Default.PowerSettingsNew,
                    title = stringResource(R.string.settings_auto_start),
                    description = stringResource(R.string.settings_auto_start_description),
                    checked = uiState.autoStartEnabled,
                    onCheckedChange = viewModel::onAutoStartToggle
                )
            }

            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_about))
            }

            item {
                SettingsInfoItem(
                    icon = Icons.Default.Info,
                    title = stringResource(R.string.settings_version),
                    value = versionName
                )
            }

            item {
                SettingsInfoItem(
                    icon = Icons.Default.Shield,
                    title = stringResource(R.string.settings_app_name),
                    value = stringResource(R.string.app_name)
                )
            }

            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            }

            item {
                SettingsSection(title = stringResource(R.string.support_title))
            }

            item {
                DonationItem(
                    address = stringResource(R.string.bitcoin_address),
                    instructionsUrl = stringResource(R.string.donate_url)
                )
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }

            item {
                Text(
                    text = stringResource(R.string.settings_blocklist_sources),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }
    }
}

@Composable
private fun DnsServerDialog(
    currentDnsServer: String?,
    onDismiss: () -> Unit,
    onSave: (String?) -> Unit
) {
    // Seeded only when the dialog enters composition, so typing survives recomposition.
    var draft by remember { mutableStateOf(currentDnsServer.orEmpty()) }
    var isError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.dns_server_dialog_title))
        },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it
                    isError = false
                },
                label = { Text(stringResource(R.string.dns_server)) },
                singleLine = true,
                isError = isError,
                supportingText = {
                    Text(
                        stringResource(
                            if (isError) R.string.dns_server_invalid else R.string.dns_server_hint
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = draft.trim()
                    when {
                        // Blank means automatic, whatever the row shows now.
                        trimmed.isEmpty() -> onSave(null)
                        parseDnsServerAddress(trimmed) != null -> onSave(trimmed)
                        else -> isError = true
                    }
                }
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun DonationItem(address: String, instructionsUrl: String) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val copiedMessage = stringResource(R.string.address_copied)
    val noWalletMessage = stringResource(R.string.no_bitcoin_wallet)
    var message by remember { mutableStateOf<String?>(null) }

    // Feedback clears itself; keeping it on screen would make the row look stale.
    LaunchedEffect(message) {
        if (message != null) {
            delay(3000)
            message = null
        }
    }

    fun copyAddress(): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("Bitcoin address", address))
        return true
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text = stringResource(R.string.support_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(12.dp))

        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            SelectionContainer {
                Text(
                    text = address,
                    // 42 characters have to stay on one line at 360dp width; monospace at
                    // bodySmall with zero tracking is the largest size that fits.
                    style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { message = if (copyAddress()) copiedMessage else null },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.copy_address), maxLines = 1)
            }
            Button(
                onClick = {
                    val opened = runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, "bitcoin:$address".toUri()))
                    }.isSuccess
                    if (!opened) {
                        copyAddress()
                        message = noWalletMessage
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.AccountBalanceWallet,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.open_in_wallet), maxLines = 1)
            }
        }

        message?.let { status ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        TextButton(
            onClick = { uriHandler.openUri(instructionsUrl) },
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
        ) {
            Text(stringResource(R.string.donation_instructions))
        }
    }
}

@Composable
private fun SettingsSection(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

/** Plain explanatory text, for the limits a parent should know before trusting the filter. */
@Composable
private fun SettingsNote(title: String, body: String) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingsSwitchItem(
    icon: ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun SettingsClickableItem(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingsDownloadItem(
    icon: ImageVector,
    title: String,
    description: String,
    isLoading: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isLoading, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp
            )
        } else {
            Icon(
                imageVector = Icons.Default.Download,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun ExcludedAppsDialog(
    excluded: List<ExcludedApp>,
    addable: List<ExcludedApp>,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.excluded_apps)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.excluded_apps_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(excluded, key = { it.packageName }) { app ->
                        val onRemoveClick: (() -> Unit)? =
                            if (app.builtIn) null else ({ onRemove(app.packageName) })
                        ExcludedAppRow(
                            app = app,
                            trailingIcon = if (app.builtIn) Icons.Default.Lock else Icons.Default.Close,
                            trailingDescription = if (app.builtIn) {
                                null
                            } else {
                                stringResource(R.string.excluded_apps_remove_item)
                            },
                            onTrailingClick = onRemoveClick
                        )
                    }

                    if (addable.isNotEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.excluded_apps_add),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }

                        items(addable, key = { it.packageName }) { app ->
                            ExcludedAppRow(
                                app = app,
                                trailingIcon = Icons.Default.Add,
                                trailingDescription = stringResource(R.string.excluded_apps_add_item),
                                onTrailingClick = { onAdd(app.packageName) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dismiss))
            }
        }
    )
}

@Composable
private fun ExcludedAppRow(
    app: ExcludedApp,
    trailingIcon: ImageVector,
    trailingDescription: String?,
    onTrailingClick: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.label,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = if (app.builtIn) {
                    stringResource(R.string.excluded_apps_always)
                } else {
                    app.packageName
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (onTrailingClick != null) {
            IconButton(onClick = onTrailingClick) {
                Icon(imageVector = trailingIcon, contentDescription = trailingDescription)
            }
        } else {
            Icon(
                imageVector = trailingIcon,
                contentDescription = trailingDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SettingsInfoItem(
    icon: ImageVector,
    title: String,
    value: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
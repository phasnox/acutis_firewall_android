package com.acutis.firewall.ui.screens.appblocking

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.acutis.firewall.R
import com.acutis.firewall.data.db.entities.AppBlockRule
import com.acutis.firewall.ui.components.PinDialog
import com.acutis.firewall.ui.components.formatScheduleTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppBlockingScreen(
    onNavigateBack: () -> Unit,
    viewModel: AppBlockingViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val guideUrl = stringResource(R.string.app_blocking_guide_url)
    val lifecycleOwner = LocalLifecycleOwner.current

    var showRuleDialog by rememberSaveable { mutableStateOf(false) }
    var editingRuleId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editingRule = editingRuleId?.let { id -> uiState.rules.firstOrNull { it.id == id } }
    val canManageRules = uiState.isDeviceOwner && uiState.hasPin
    val appLabels = remember(uiState.apps) {
        uiState.apps.associate { it.packageName to it.label }
    }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (uiState.showPinDialog) {
        PinDialog(
            onDismiss = viewModel::dismissPinDialog,
            onPinEntered = viewModel::onPinEntered,
            isError = uiState.pinError
        )
    }

    if (uiState.failures.isNotEmpty()) {
        val failedPackages = uiState.failures.sorted().joinToString(", ")
        AlertDialog(
            onDismissRequest = viewModel::dismissFailures,
            title = { Text(stringResource(R.string.app_blocking)) },
            text = {
                Text(
                    text = stringResource(R.string.app_blocking_failures, failedPackages),
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::dismissFailures) {
                    Text(stringResource(R.string.dismiss))
                }
            }
        )
    }

    if (canManageRules && showRuleDialog && (editingRuleId == null || editingRule != null)) {
        AppBlockRuleDialog(
            rule = editingRule,
            apps = uiState.apps,
            onSave = { rule ->
                viewModel.saveRule(rule)
                showRuleDialog = false
                editingRuleId = null
            },
            onDismiss = {
                showRuleDialog = false
                editingRuleId = null
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_blocking)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.app_blocking_back)
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            if (canManageRules) {
                FloatingActionButton(
                    onClick = {
                        editingRuleId = null
                        showRuleDialog = true
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.app_blocking_add)
                    )
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!uiState.isDeviceOwner) {
                item(key = "owner-required") {
                    OwnerRequiredCard(
                        onOpenGuide = { runCatching { uriHandler.openUri(guideUrl) } }
                    )
                }
            } else {
                if (!uiState.hasPin) {
                    item(key = "pin-required") {
                        PinRequiredCard()
                    }
                }
                if (!uiState.exactAlarmsAllowed) {
                    item(key = "exact-alarms") {
                        ExactAlarmWarningCard(
                            onOpenSettings = {
                                runCatching { context.startActivity(viewModel.exactAlarmSettingsIntent()) }
                            }
                        )
                    }
                }
            }

            if (uiState.rules.isEmpty()) {
                if (canManageRules) {
                    item(key = "empty") {
                        EmptyRulesState()
                    }
                }
            } else {
                items(uiState.rules, key = { it.id }) { rule ->
                    AppBlockRuleItem(
                        rule = rule,
                        label = appLabels[rule.packageName] ?: rule.packageName,
                        canManage = canManageRules,
                        onToggle = { viewModel.toggleRule(rule) },
                        onEdit = {
                            editingRuleId = rule.id
                            showRuleDialog = true
                        },
                        onDelete = { viewModel.deleteRule(rule) }
                    )
                }
            }
        }
    }
}

@Composable
private fun OwnerRequiredCard(onOpenGuide: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.AdminPanelSettings,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.app_blocking_owner_required),
                    style = MaterialTheme.typography.titleMedium
                )
            }
            Text(
                text = stringResource(R.string.app_blocking_owner_info),
                style = MaterialTheme.typography.bodyMedium
            )
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                SelectionContainer {
                    Text(
                        text = stringResource(R.string.app_blocking_command),
                        style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
            TextButton(
                onClick = onOpenGuide,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                ),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
            ) {
                Text(stringResource(R.string.app_blocking_guide))
            }
        }
    }
}

@Composable
private fun PinRequiredCard() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.uninstall_protection_needs_pin_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(R.string.app_blocking_pin_info),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ExactAlarmWarningCard(onOpenSettings: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.app_blocking_alarm_warning),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
            }
            TextButton(
                onClick = onOpenSettings,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
            ) {
                Text(stringResource(R.string.app_blocking_alarm_settings))
            }
        }
    }
}

@Composable
private fun EmptyRulesState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.Schedule,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.app_blocking_empty),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun AppBlockRuleItem(
    rule: AppBlockRule,
    label: String,
    canManage: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val locale = LocalConfiguration.current.locales[0]
    val startTotal = rule.startHour * 60 + rule.startMinute
    val endTotal = rule.endHour * 60 + rule.endMinute
    val overnight = endTotal < startTotal
    val timeRange = "${formatScheduleTime(rule.startHour, rule.startMinute)} – " +
        formatScheduleTime(rule.endHour, rule.endMinute)
    val daysLabel = formatDaysOfWeek(rule.daysOfWeek, locale)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clickable(enabled = canManage, onClick = onEdit),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 12.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppBlockIcon(packageName = rule.packageName, size = 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (label != rule.packageName) {
                        Text(
                            text = rule.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = timeRange,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (overnight) {
                        Text(
                            text = stringResource(R.string.app_blocking_overnight),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (daysLabel.isNotEmpty()) {
                        Text(
                            text = daysLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            if (canManage) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Spacer(Modifier.weight(1f))
                    Switch(
                        checked = rule.isEnabled,
                        onCheckedChange = { onToggle() },
                        modifier = Modifier.semantics { contentDescription = label }
                    )
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = stringResource(R.string.delete),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            } else {
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
internal fun AppBlockIcon(packageName: String, size: Dp = 44.dp) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(initialValue = null, key1 = packageName) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager
                    .getApplicationIcon(packageName)
                    .toBitmap(width = 96, height = 96)
                    .asImageBitmap()
            }.getOrNull()
        }
    }
    val modifier = Modifier
        .size(size)
        .clip(RoundedCornerShape(8.dp))
    val bitmap = icon
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Apps,
                contentDescription = null,
                modifier = Modifier.size(size * 0.6f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun formatDaysOfWeek(daysOfWeek: String, locale: Locale): String =
    parseIsoDays(daysOfWeek).joinToString(", ") { isoDay ->
        DayOfWeek.of(isoDay).getDisplayName(TextStyle.SHORT, locale)
    }

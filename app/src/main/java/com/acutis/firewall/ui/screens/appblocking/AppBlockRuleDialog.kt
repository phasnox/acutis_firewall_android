package com.acutis.firewall.ui.screens.appblocking

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.acutis.firewall.R
import com.acutis.firewall.data.db.entities.AppBlockRule
import com.acutis.firewall.ui.components.DaySelector
import com.acutis.firewall.ui.components.ScheduleTimeSelector

private val ALL_ISO_DAYS = (1..7).toList()

@Composable
internal fun AppBlockRuleDialog(
    rule: AppBlockRule?,
    apps: List<BlockableApp>,
    onSave: (AppBlockRule) -> Unit,
    onDismiss: () -> Unit
) {
    val isEditing = rule != null
    val stateKey = rule?.id ?: 0L

    var selectedPackage by rememberSaveable(stateKey) {
        mutableStateOf(rule?.packageName.orEmpty())
    }
    var startHour by rememberSaveable(stateKey) { mutableIntStateOf(rule?.startHour ?: 8) }
    var startMinute by rememberSaveable(stateKey) { mutableIntStateOf(rule?.startMinute ?: 0) }
    var endHour by rememberSaveable(stateKey) { mutableIntStateOf(rule?.endHour ?: 22) }
    var endMinute by rememberSaveable(stateKey) { mutableIntStateOf(rule?.endMinute ?: 0) }
    var selectedDaysCsv by rememberSaveable(stateKey) {
        mutableStateOf(
            parseIsoDays(rule?.daysOfWeek ?: ALL_ISO_DAYS.joinToString(",")).joinToString(",")
        )
    }

    val selectedDays = remember(selectedDaysCsv) { parseIsoDays(selectedDaysCsv) }
    val startTotal = startHour * 60 + startMinute
    val endTotal = endHour * 60 + endMinute
    val invalidTime = startTotal == endTotal
    val invalidDays = selectedDays.isEmpty()
    val canSave = selectedPackage.isNotBlank() && !invalidTime && !invalidDays

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (isEditing) R.string.app_blocking_edit else R.string.app_blocking_add
                )
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (rule != null) {
                    FixedAppTarget(rule = rule, apps = apps)
                } else {
                    ChooseAppPicker(
                        apps = apps,
                        selectedPackage = selectedPackage,
                        onSelect = { selectedPackage = it }
                    )
                }

                ScheduleTimeSelector(
                    startHour = startHour,
                    startMinute = startMinute,
                    endHour = endHour,
                    endMinute = endMinute,
                    onStartChange = { hour, minute ->
                        startHour = hour
                        startMinute = minute
                    },
                    onEndChange = { hour, minute ->
                        endHour = hour
                        endMinute = minute
                    }
                )

                if (invalidTime) {
                    Text(
                        text = stringResource(R.string.app_blocking_invalid_time),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else if (endTotal < startTotal) {
                    Text(
                        text = stringResource(R.string.app_blocking_overnight),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                DaySelector(
                    selectedDays = selectedDays,
                    onDaysChange = { days ->
                        selectedDaysCsv = parseIsoDays(days.joinToString(",")).joinToString(",")
                    }
                )

                if (invalidDays) {
                    Text(
                        text = stringResource(R.string.app_blocking_invalid_days),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (canSave) {
                        onSave(
                            AppBlockRule(
                                id = rule?.id ?: 0L,
                                packageName = rule?.packageName ?: selectedPackage,
                                startHour = startHour,
                                startMinute = startMinute,
                                endHour = endHour,
                                endMinute = endMinute,
                                daysOfWeek = selectedDays.joinToString(","),
                                isEnabled = rule?.isEnabled ?: true
                            )
                        )
                    }
                },
                enabled = canSave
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
private fun FixedAppTarget(rule: AppBlockRule, apps: List<BlockableApp>) {
    val label = apps.firstOrNull { it.packageName == rule.packageName }?.label ?: rule.packageName
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppBlockIcon(packageName = rule.packageName, size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge
                )
                if (label != rule.packageName) {
                    Text(
                        text = rule.packageName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ChooseAppPicker(
    apps: List<BlockableApp>,
    selectedPackage: String,
    onSelect: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.app_blocking_choose),
            style = MaterialTheme.typography.labelMedium
        )
        if (apps.isEmpty()) {
            Text(
                text = stringResource(R.string.app_blocking_no_apps),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .selectableGroup(),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    items(apps) { app ->
                        val selected = app.packageName == selectedPackage
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selected,
                                    onClick = { onSelect(app.packageName) },
                                    role = Role.RadioButton
                                )
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            AppBlockIcon(packageName = app.packageName, size = 32.dp)
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                if (app.label != app.packageName) {
                                    Text(
                                        text = app.packageName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun parseIsoDays(daysOfWeek: String): List<Int> =
    daysOfWeek.split(",")
        .mapNotNull { it.trim().toIntOrNull() }
        .filter { it in 1..7 }
        .distinct()
        .sorted()

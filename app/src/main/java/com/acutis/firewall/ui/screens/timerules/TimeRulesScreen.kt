package com.acutis.firewall.ui.screens.timerules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.acutis.firewall.R
import com.acutis.firewall.data.db.entities.BlockCategory
import com.acutis.firewall.data.db.entities.CustomBlocklist
import com.acutis.firewall.data.db.entities.TimeRule
import com.acutis.firewall.data.db.entities.TimeRuleAction
import com.acutis.firewall.ui.components.DaySelector
import com.acutis.firewall.ui.components.PinDialog
import com.acutis.firewall.ui.components.ScheduleTimeSelector
import com.acutis.firewall.ui.components.formatScheduleTime
import com.acutis.firewall.ui.screens.categoryLabel
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeRulesScreen(
    onNavigateBack: () -> Unit,
    viewModel: TimeRulesViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val newRuleData by viewModel.newRuleData.collectAsState()

    if (uiState.showPinDialog) {
        PinDialog(
            onDismiss = viewModel::onPinDialogDismiss,
            onPinEntered = viewModel::onPinEntered,
            isError = uiState.pinError
        )
    }

    if (uiState.showAddDialog) {
        AddEditRuleDialog(
            data = newRuleData,
            customLists = uiState.customLists,
            isEditing = uiState.editingRule != null,
            onDataChange = viewModel::updateNewRuleData,
            onSave = viewModel::saveRule,
            onDismiss = viewModel::hideAddDialog
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.time_rules)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = viewModel::showAddDialog) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = stringResource(R.string.time_rules_add_rule)
                )
            }
        }
    ) { padding ->
        if (uiState.rules.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.time_rules_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(uiState.rules, key = { it.id }) { rule ->
                    TimeRuleItem(
                        rule = rule,
                        customLists = uiState.customLists,
                        onToggle = { viewModel.toggleRule(rule) },
                        onEdit = { viewModel.showEditDialog(rule) },
                        onDelete = { viewModel.deleteRule(rule) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeRuleItem(
    rule: TimeRule,
    customLists: List<CustomBlocklist>,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val targetName = when {
        rule.domain != null -> rule.domain
        rule.category != null ->
            stringResource(R.string.time_rules_target_category, categoryLabel(rule.category))
        rule.customListId != null -> {
            val listName = customLists.find { it.id == rule.customListId }?.name
                ?: stringResource(R.string.time_rules_unknown_list)
            stringResource(R.string.time_rules_target_list, listName)
        }
        else -> stringResource(R.string.time_rules_all_sites)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable(onClick = onEdit),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = targetName,
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = buildRuleDescription(rule),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = formatDaysOfWeek(rule.daysOfWeek),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(R.string.delete),
                    tint = MaterialTheme.colorScheme.error
                )
            }
            Switch(
                checked = rule.isEnabled,
                onCheckedChange = { onToggle() }
            )
        }
    }
}

@Composable
private fun actionLabel(action: TimeRuleAction): String = stringResource(
    if (action == TimeRuleAction.BLOCK) R.string.action_block else R.string.action_allow
)

@Composable
private fun buildRuleDescription(rule: TimeRule): String {
    val action = actionLabel(rule.action)

    return when {
        rule.dailyLimitMinutes != null -> stringResource(
            R.string.time_rules_description_daily_limit,
            action,
            rule.dailyLimitMinutes
        )
        rule.startHour != null && rule.endHour != null -> stringResource(
            R.string.time_rules_description_schedule,
            action,
            formatScheduleTime(rule.startHour, rule.startMinute ?: 0),
            formatScheduleTime(rule.endHour, rule.endMinute ?: 0)
        )
        else -> action
    }
}

@Composable
private fun formatDaysOfWeek(daysStr: String): String {
    val days = daysStr.split(",").mapNotNull { it.toIntOrNull() }
    val locale = LocalConfiguration.current.locales[0]

    return when {
        days.size == 7 -> stringResource(R.string.time_rules_every_day)
        days == listOf(1, 2, 3, 4, 5) -> stringResource(R.string.time_rules_weekdays)
        days == listOf(6, 7) -> stringResource(R.string.time_rules_weekends)
        else -> days.joinToString(", ") { isoDay ->
            DayOfWeek.of(isoDay).getDisplayName(TextStyle.SHORT, locale)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddEditRuleDialog(
    data: NewRuleData,
    customLists: List<CustomBlocklist>,
    isEditing: Boolean,
    onDataChange: (NewRuleData) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    var categoryExpanded by remember { mutableStateOf(false) }
    var customListExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (isEditing) R.string.time_rules_edit_title else R.string.time_rules_add_title
                )
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Target type selection
                Text(
                    stringResource(R.string.time_rules_apply_to),
                    style = MaterialTheme.typography.labelMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TargetType.entries.forEach { targetType ->
                        Row(
                            modifier = Modifier
                                .selectable(
                                    selected = data.targetType == targetType,
                                    onClick = { onDataChange(data.copy(targetType = targetType)) },
                                    role = Role.RadioButton
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = data.targetType == targetType,
                                onClick = null
                            )
                            Text(
                                text = stringResource(
                                    when (targetType) {
                                        TargetType.DOMAIN -> R.string.domain_label
                                        TargetType.PRESET_CATEGORY -> R.string.time_rules_category_label
                                        TargetType.CUSTOM_LIST -> R.string.time_rules_custom_list_label
                                    }
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(start = 2.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Target input based on type
                when (data.targetType) {
                    TargetType.DOMAIN -> {
                        OutlinedTextField(
                            value = data.domain,
                            onValueChange = { onDataChange(data.copy(domain = it)) },
                            label = { Text(stringResource(R.string.domain_label)) },
                            placeholder = { Text("youtube.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    TargetType.PRESET_CATEGORY -> {
                        ExposedDropdownMenuBox(
                            expanded = categoryExpanded,
                            onExpandedChange = { categoryExpanded = it }
                        ) {
                            OutlinedTextField(
                                value = data.category?.let { categoryLabel(it) }
                                    ?: stringResource(R.string.time_rules_select_category),
                                onValueChange = {},
                                readOnly = true,
                                label = { Text(stringResource(R.string.time_rules_category_label)) },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryExpanded) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .menuAnchor()
                            )
                            ExposedDropdownMenu(
                                expanded = categoryExpanded,
                                onDismissRequest = { categoryExpanded = false }
                            ) {
                                BlockCategory.entries.forEach { category ->
                                    DropdownMenuItem(
                                        text = { Text(categoryLabel(category)) },
                                        onClick = {
                                            onDataChange(data.copy(category = category))
                                            categoryExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    TargetType.CUSTOM_LIST -> {
                        if (customLists.isEmpty()) {
                            Text(
                                text = stringResource(R.string.time_rules_no_custom_lists),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        } else {
                            ExposedDropdownMenuBox(
                                expanded = customListExpanded,
                                onExpandedChange = { customListExpanded = it }
                            ) {
                                val selectedListName = customLists.find { it.id == data.customListId }?.name
                                    ?: stringResource(R.string.time_rules_select_list)
                                OutlinedTextField(
                                    value = selectedListName,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text(stringResource(R.string.time_rules_custom_list_label)) },
                                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = customListExpanded) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .menuAnchor()
                                )
                                ExposedDropdownMenu(
                                    expanded = customListExpanded,
                                    onDismissRequest = { customListExpanded = false }
                                ) {
                                    customLists.forEach { list ->
                                        DropdownMenuItem(
                                            text = { Text(list.name) },
                                            onClick = {
                                                onDataChange(data.copy(customListId = list.id))
                                                customListExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    stringResource(R.string.time_rules_action),
                    style = MaterialTheme.typography.labelMedium
                )
                Row(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TimeRuleAction.entries.forEach { action ->
                        Row(
                            modifier = Modifier
                                .selectable(
                                    selected = data.action == action,
                                    onClick = { onDataChange(data.copy(action = action)) },
                                    role = Role.RadioButton
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = data.action == action,
                                onClick = null
                            )
                            Text(actionLabel(action), modifier = Modifier.padding(start = 4.dp))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    stringResource(R.string.time_rules_rule_type),
                    style = MaterialTheme.typography.labelMedium
                )
                Row(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RuleType.entries.forEach { type ->
                        Row(
                            modifier = Modifier
                                .selectable(
                                    selected = data.ruleType == type,
                                    onClick = { onDataChange(data.copy(ruleType = type)) },
                                    role = Role.RadioButton
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = data.ruleType == type,
                                onClick = null
                            )
                            Text(
                                text = stringResource(
                                    if (type == RuleType.SCHEDULE) {
                                        R.string.schedule
                                    } else {
                                        R.string.daily_limit
                                    }
                                ),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                when (data.ruleType) {
                    RuleType.SCHEDULE -> {
                        ScheduleTimeSelector(
                            startHour = data.startHour,
                            startMinute = data.startMinute,
                            endHour = data.endHour,
                            endMinute = data.endMinute,
                            onStartChange = { hour, minute ->
                                onDataChange(data.copy(startHour = hour, startMinute = minute))
                            },
                            onEndChange = { hour, minute ->
                                onDataChange(data.copy(endHour = hour, endMinute = minute))
                            }
                        )
                    }
                    RuleType.DAILY_LIMIT -> {
                        Text(
                            stringResource(
                                R.string.time_rules_daily_limit_value,
                                data.dailyLimitMinutes
                            )
                        )
                        Slider(
                            value = data.dailyLimitMinutes.toFloat(),
                            onValueChange = { onDataChange(data.copy(dailyLimitMinutes = it.toInt())) },
                            valueRange = 15f..480f,
                            steps = 30
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                DaySelector(
                    selectedDays = data.selectedDays,
                    onDaysChange = { days ->
                        onDataChange(data.copy(selectedDays = days))
                    }
                )
            }
        },
        confirmButton = {
            val isValid = when (data.targetType) {
                TargetType.DOMAIN -> data.domain.isNotBlank()
                TargetType.PRESET_CATEGORY -> data.category != null
                TargetType.CUSTOM_LIST -> data.customListId != null
            }
            TextButton(
                onClick = onSave,
                enabled = isValid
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
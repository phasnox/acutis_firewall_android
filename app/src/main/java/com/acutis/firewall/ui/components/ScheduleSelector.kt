package com.acutis.firewall.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.acutis.firewall.R
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

private const val SLOT_COUNT = 48
private const val LAST_SLOT = SLOT_COUNT - 1

@Composable
fun ScheduleTimeSelector(
    startHour: Int,
    startMinute: Int,
    endHour: Int,
    endMinute: Int,
    onStartChange: (Int, Int) -> Unit,
    onEndChange: (Int, Int) -> Unit
) {
    val startSlot = toSlot(startHour, startMinute)
    val endSlot = toSlot(endHour, endMinute)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text(
                text = stringResource(R.string.schedule_start),
                style = MaterialTheme.typography.labelSmall
            )
            Text(
                text = formatScheduleTime(startHour, startMinute),
                style = MaterialTheme.typography.bodyLarge
            )
        }
        Column {
            Text(
                text = stringResource(R.string.schedule_end),
                style = MaterialTheme.typography.labelSmall
            )
            Text(
                text = formatScheduleTime(endHour, endMinute),
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }

    Text(
        text = stringResource(R.string.schedule_start_time),
        style = MaterialTheme.typography.labelSmall
    )
    Slider(
        value = startSlot.toFloat(),
        onValueChange = { value -> onSlotChange(value, onStartChange) },
        valueRange = 0f..LAST_SLOT.toFloat(),
        steps = SLOT_COUNT - 2
    )
    Text(
        text = stringResource(R.string.schedule_end_time),
        style = MaterialTheme.typography.labelSmall
    )
    Slider(
        value = endSlot.toFloat(),
        onValueChange = { value -> onSlotChange(value, onEndChange) },
        valueRange = 0f..LAST_SLOT.toFloat(),
        steps = SLOT_COUNT - 2
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DaySelector(
    selectedDays: List<Int>,
    onDaysChange: (List<Int>) -> Unit
) {
    val locale = LocalConfiguration.current.locales[0]

    Column {
        Text(
            text = stringResource(R.string.schedule_days),
            style = MaterialTheme.typography.labelMedium
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            (1..7).forEach { day ->
                val isSelected = day in selectedDays
                val label = remember(day, locale) {
                    DayOfWeek.of(day).getDisplayName(TextStyle.SHORT, locale)
                }
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        val updated = if (isSelected) selectedDays - day else selectedDays + day
                        onDaysChange(updated.sorted())
                    },
                    label = { Text(label) }
                )
            }
        }
    }
}

private fun toSlot(hour: Int, minute: Int): Int =
    (hour * 2f + minute / 30f).roundToInt().coerceIn(0, LAST_SLOT)

private fun onSlotChange(value: Float, onChange: (Int, Int) -> Unit) {
    val slot = value.roundToInt().coerceIn(0, LAST_SLOT)
    onChange(slot / 2, (slot % 2) * 30)
}

internal fun formatScheduleTime(hour: Int, minute: Int): String =
    String.format(Locale.getDefault(), "%02d:%02d", hour, minute)

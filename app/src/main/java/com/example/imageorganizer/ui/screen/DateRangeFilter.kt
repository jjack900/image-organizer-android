package com.example.imageorganizer.ui.screen

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** 起止日期过滤状态：enabled=false 表示全部图片；起止日期可只填一端。 */
data class DateRangeFilterState(
    val enabled: Boolean = false,
    val start: LocalDate? = null,
    val end: LocalDate? = null
)

private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

fun formatDateRangeDate(date: LocalDate?): String = date?.format(dateFormatter) ?: "未选择"

/** 按图片日期（MediaStore.DATE_ADDED，秒）判断是否落在起止日期内（含当天）。 */
fun matchesDateRange(dateAddedSec: Long, range: DateRangeFilterState): Boolean {
    if (!range.enabled) return true
    val date = Instant.ofEpochSecond(dateAddedSec)
        .atZone(ZoneId.systemDefault()).toLocalDate()
    if (range.start != null && date.isBefore(range.start)) return false
    if (range.end != null && date.isAfter(range.end)) return false
    return true
}

fun loadDateRangeFilter(prefs: SharedPreferences): DateRangeFilterState {
    val enabled = prefs.getBoolean("date_filter_enabled", false)
    val start = prefs.getString("date_filter_start", null)?.let {
        runCatching { LocalDate.parse(it, dateFormatter) }.getOrNull()
    }
    val end = prefs.getString("date_filter_end", null)?.let {
        runCatching { LocalDate.parse(it, dateFormatter) }.getOrNull()
    }
    return DateRangeFilterState(enabled, start, end)
}

fun saveDateRangeFilter(prefs: SharedPreferences, state: DateRangeFilterState) {
    prefs.edit()
        .putBoolean("date_filter_enabled", state.enabled)
        .putString("date_filter_start", state.start?.format(dateFormatter))
        .putString("date_filter_end", state.end?.format(dateFormatter))
        .apply()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateRangeFilter(
    state: DateRangeFilterState,
    onChange: (DateRangeFilterState) -> Unit,
    matchedCount: Int,
    totalCount: Int,
    modifier: Modifier = Modifier
) {
    // 用 remember 的可变容器保存当前弹窗目标，避免重组丢失
    val picker = remember { mutableStateOf<String?>(null) }
    val pickerTarget = picker.value

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !state.enabled,
                onClick = { onChange(state.copy(enabled = false)) },
                label = { Text("全部图片") }
            )
            FilterChip(
                selected = state.enabled,
                onClick = { onChange(state.copy(enabled = true)) },
                label = { Text("按起止日期") }
            )
        }
        if (state.enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { picker.value = "start" },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("起：${formatDateRangeDate(state.start)}", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { picker.value = "end" },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("止：${formatDateRangeDate(state.end)}", maxLines = 1)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "符合日期 ${matchedCount} 张 / 共 ${totalCount} 张",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
                TextButton(
                    onClick = { onChange(DateRangeFilterState(enabled = true)) },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                ) {
                    Text("清除日期", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }

    val target = pickerTarget
    if (target != null) {
        val current = if (target == "start") state.start else state.end
        key(target) {
            DateRangePickerDialog(
                title = if (target == "start") "选择开始日期" else "选择结束日期",
                initial = current,
                onConfirm = { picked ->
                    val next = if (target == "start") {
                        val end = state.end
                        state.copy(start = picked, end = if (end != null && picked.isAfter(end)) picked else end)
                    } else {
                        val start = state.start
                        state.copy(end = picked, start = if (start != null && picked.isBefore(start)) picked else start)
                    }
                    onChange(next)
                    picker.value = null
                },
                onDismiss = { picker.value = null }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateRangePickerDialog(
    title: String,
    initial: LocalDate?,
    onConfirm: (LocalDate) -> Unit,
    onDismiss: () -> Unit
) {
    val pickerState = rememberDatePickerState(
        initialSelectedDateMillis = initial
            ?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                val millis = pickerState.selectedDateMillis
                if (millis != null) {
                    onConfirm(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate())
                } else {
                    onDismiss()
                }
            }) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    ) {
        Column {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 4.dp)
            )
            DatePicker(state = pickerState)
        }
    }
}

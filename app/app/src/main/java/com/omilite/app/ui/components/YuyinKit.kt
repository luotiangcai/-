package com.omilite.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Shared helpers for the Yuyin screens ("今日" / "总结").
 *
 * The backend speaks epoch milliseconds for every timestamp (`YuyinLine.t`, `YuyinScene.a/b`, ...)
 * and ISO `yyyy-MM-dd` for day keys. Keeping the formatting and the date switcher here makes both
 * pages show exactly the same clock, date title and navigation behaviour.
 */

private val yuyinClockFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private val yuyinWeekdayLabels: List<String> =
    listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

/** `HH:mm` in the device timezone for a backend epoch-millis timestamp (invalid -> `--:--`). */
fun yuyinClock(ms: Long): String = try {
    yuyinClockFormatter.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
} catch (e: Exception) {
    "--:--"
}

/** `12月15日 周一` — matches the Swift reference title (`M 月 d 日 · EEE`). */
fun yuyinDateTitle(date: LocalDate): String {
    val weekday = yuyinWeekdayLabels[date.dayOfWeek.value - 1]
    return "${date.monthValue}月${date.dayOfMonth}日 $weekday"
}

/** ISO day key passed to `YuyinClient.day(date)` / `YuyinClient.summary(date)`. */
fun yuyinDateKey(date: LocalDate): String = date.toString()

/**
 * Date switcher used by "今日" and "总结": `◀ 12月15日 周一 ▶` plus "今天" and "刷新".
 *
 * [onDateChange] is only ever invoked with a date not later than [today]: the forward arrow is
 * disabled on today and the "今天" shortcut is disabled when already there.
 */
@Composable
fun DateSwitcher(
    date: LocalDate,
    today: LocalDate,
    refreshing: Boolean,
    onDateChange: (LocalDate) -> Unit,
    onRefresh: () -> Unit
) {
    val canGoForward = date.isBefore(today)
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { onDateChange(date.minusDays(1)) }) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowLeft,
                    contentDescription = "前一天",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = yuyinDateTitle(date),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            IconButton(
                onClick = { onDateChange(date.plusDays(1)) },
                enabled = canGoForward
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowRight,
                    contentDescription = "后一天",
                    tint = if (canGoForward) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                    }
                )
            }
        }
        Spacer(modifier = Modifier.size(2.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = { onDateChange(today) },
                enabled = date != today
            ) {
                Text("今天")
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = onRefresh,
                enabled = !refreshing
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (refreshing) "刷新中…" else "刷新")
            }
        }
    }
}

package com.omilite.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.omilite.app.core.Format
import com.omilite.app.network.BackendClient
import com.omilite.app.network.ConversationSummary
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.EmptyHint
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.StatusBanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * "记录" tab: one day of the recording timeline.
 *
 * The whole list is fetched once with `GET /api/v1/conversations?limit=200`; switching the day only
 * re-filters it locally, while the refresh button (or a pull-down) re-fetches from the backend. The
 * backend timestamps are converted to the device timezone and grouped by local calendar day.
 */
@Composable
fun TimelineScreen(onOpenConversation: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val thresholdPx = with(density) { 64.dp.toPx() }

    var items by remember { mutableStateOf<List<ConversationSummary>>(emptyList()) }
    val today = LocalDate.now()
    // Epoch day keeps the selection stable across tab switches and configuration changes.
    var selectedEpochDay by rememberSaveable { mutableStateOf(today.toEpochDay()) }
    val selectedDate = LocalDate.ofEpochDay(selectedEpochDay)

    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var loadedOnce by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf("") }
    var pullOffset by remember { mutableStateOf(0f) }

    fun reload(showRefreshIndicator: Boolean) {
        if (showRefreshIndicator) refreshing = true
        if (loading) {
            if (showRefreshIndicator) refreshing = false
            return
        }
        loading = true
        scope.launch {
            val client = BackendClient.fromSettings()
            if (client == null) {
                errorText = "请先在「设置」页填写服务器地址和 TOKEN"
                loading = false
                refreshing = false
                loadedOnce = true
                return@launch
            }
            try {
                val page = withContext(Dispatchers.IO) { client.listConversations(200) }
                items = page.items
                errorText = ""
            } catch (e: Exception) {
                errorText = e.message ?: "加载记录失败"
            } finally {
                loading = false
                refreshing = false
                loadedOnce = true
            }
        }
    }

    LaunchedEffect(Unit) {
        reload(false)
    }

    // Parsing/grouping is only redone when the fetched list changes, not when the day changes.
    val entriesByDate = remember(items) { groupTimelineEntries(items) }
    val dayEntries = entriesByDate[selectedDate].orEmpty()
    val dayDurationMs = dayEntries.fold(0L) { total, entry -> total + entry.item.durationMs }

    val nestedScrollConnection = remember(thresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < 0f && pullOffset > 0f) {
                    val consumed = minOf(pullOffset, -available.y)
                    pullOffset -= consumed
                    return Offset(0f, -consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (available.y > 0f && !refreshing) {
                    pullOffset = (pullOffset + available.y * 0.5f).coerceAtMost(thresholdPx * 2.5f)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pullOffset >= thresholdPx && !refreshing) {
                    pullOffset = 0f
                    reload(true)
                } else if (pullOffset > 0f) {
                    pullOffset = 0f
                }
                return Velocity.Zero
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().nestedScroll(nestedScrollConnection)) {
        ScreenHeader("记录", "按天回看录音时间线；点一条进入详情")

        // Day switcher: ◀  12月12日 周五  ▶ with a "今天" shortcut. Never navigates into the future.
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { selectedEpochDay -= 1L }) {
                Text("◀")
            }
            Text(
                text = selectedDate.format(timelineDateFormatter) + " " +
                    timelineWeekdayLabel(selectedDate.dayOfWeek),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = { selectedEpochDay += 1L },
                enabled = selectedDate < today
            ) {
                Text("▶")
            }
            TextButton(
                onClick = { selectedEpochDay = today.toEpochDay() },
                enabled = selectedDate != today
            ) {
                Text("今天")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (loadedOnce) {
                    "共 ${dayEntries.size} 段记录 · ${timelineMinutesText(dayDurationMs)}"
                } else {
                    "加载中…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = { reload(true) }, enabled = !loading) {
                Text("刷新")
            }
        }

        // Simple pull-to-refresh indicator that appears while the finger drags the list down.
        if (pullOffset > 0f || refreshing) {
            Row(
                modifier = Modifier.fillMaxWidth().height(36.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (refreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = "刷新中…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = if (pullOffset >= thresholdPx) "松开刷新" else "下拉刷新",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (errorText.isNotBlank()) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                StatusBanner(errorText, BannerTone.ERROR)
                TextButton(onClick = { reload(true) }, enabled = !loading) {
                    Text("重试")
                }
            }
        }

        when {
            loading && items.isEmpty() -> {
                Box(
                    modifier = Modifier.fillMaxWidth().height(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
            dayEntries.isEmpty() -> {
                EmptyHint("这一天还没有记录。\n先去「录音」页录一段，转写完成后会出现在这里。")
            }
            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(dayEntries) { entry ->
                        TimelineCard(entry = entry, onClick = { onOpenConversation(entry.item.id) })
                    }
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

/** One conversation placed on a local calendar day; [dateTime] is used for ascending sort. */
private data class TimelineEntry(
    val date: LocalDate,
    val dateTime: LocalDateTime,
    val item: ConversationSummary
)

private val timelineDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")
private val timelineTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val timelineWeekdayLabels = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

@Composable
private fun TimelineCard(entry: TimelineEntry, onClick: () -> Unit) {
    val item = entry.item
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Column(modifier = Modifier.width(56.dp)) {
                Text(
                    text = entry.dateTime.format(timelineTimeFormatter),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                if (item.durationMs > 0L) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = Format.duration(item.durationMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title.ifBlank { "未命名录音" },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.summary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val status = timelineStatusLabel(item.status)
                if (status.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.hasFailed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        }
                    )
                }
            }
        }
    }
}

/**
 * Parses a backend timestamp into the device timezone (offset-aware first, then the usual
 * fallbacks) and groups the conversations by local calendar day, ascending by time.
 */
private fun groupTimelineEntries(
    items: List<ConversationSummary>
): Map<LocalDate, List<TimelineEntry>> {
    val entries = ArrayList<TimelineEntry>(items.size)
    items.forEach { item ->
        val stamp = parseTimelineStamp(item.startedAt.ifBlank { item.createdAt }) ?: return@forEach
        entries.add(TimelineEntry(stamp.toLocalDate(), stamp.toLocalDateTime(), item))
    }
    return entries.sortedBy { it.dateTime }.groupBy { it.date }
}

private fun parseTimelineStamp(iso: String): ZonedDateTime? {
    if (iso.isBlank()) return null
    return try {
        OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())
    } catch (e: Exception) {
        try {
            Instant.parse(iso).atZone(ZoneId.systemDefault())
        } catch (e2: Exception) {
            try {
                LocalDateTime.parse(iso).atZone(ZoneId.systemDefault())
            } catch (e3: Exception) {
                null
            }
        }
    }
}

private fun timelineWeekdayLabel(day: DayOfWeek): String = timelineWeekdayLabels[day.value - 1]

/** "共 N 段记录 · X 分钟"; sub-minute totals still count as one minute for readability. */
private fun timelineMinutesText(ms: Long): String {
    if (ms <= 0L) return "0 分钟"
    val minutes = ((ms + 30_000L) / 60_000L).coerceAtLeast(1L)
    return "$minutes 分钟"
}

private fun timelineStatusLabel(status: String): String = when (status) {
    "processing", "transcribing", "pending" -> "处理中"
    "failed", "error" -> "失败"
    else -> ""
}

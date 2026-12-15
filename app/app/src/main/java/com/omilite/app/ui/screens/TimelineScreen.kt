package com.omilite.app.ui.screens

import androidx.compose.material3.FilterChip
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.omilite.app.core.Format
import com.omilite.app.network.BackendClient
import com.omilite.app.network.ConversationSummary
import com.omilite.app.repo.RecordingRepository
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.EmptyHint
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.StatChip
import com.omilite.app.ui.components.StatusBanner
import com.omilite.app.ui.theme.OmiCardShape
import com.omilite.app.ui.theme.OmiColors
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
internal fun TimelineScreen(recall: RecallState, onOpenConversation: (String) -> Unit) {
    var mode by rememberSaveable { mutableStateOf(0) }
    ScreenContent(mode, { if (it != mode) { recall.reset(); recall.query = ""; mode = it } }, recall, onOpenConversation)
}

@Composable
private fun ScreenContent(mode: Int, select: (Int) -> Unit, recall: RecallState, onOpenConversation: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val thresholdPx = with(density) { 64.dp.toPx() }
    val context = LocalContext.current
    val pendingStats by RecordingRepository.pending.collectAsState()
    LaunchedEffect(Unit) { RecordingRepository.refreshPendingInfo(context) }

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

    LaunchedEffect(mode) {
        if (mode == 0) reload(false)
    }

    // Parsing/grouping is only redone when the fetched list changes, not when the day changes.
    val entriesByDate = remember(items) { groupTimelineEntries(items) }
    val dayEntries = entriesByDate[selectedDate].orEmpty()
    val dayDurationMs = dayEntries.fold(0L) { total, entry -> total + entry.item.durationMs }
    val isToday = selectedDate == today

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

    Column(modifier = Modifier.fillMaxSize().then(if (mode == 0) Modifier.nestedScroll(nestedScrollConnection) else Modifier)) {
        ScreenHeader(
            title = "记录",
            subtitle = null,
            action = {
                if (mode == 0) TextButton(onClick = { reload(true) }, enabled = !loading) {
                    Text(if (refreshing) "刷新中…" else "刷新")
                }
            }
        )

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("按日期", "搜原文", "问录音").forEachIndexed { i, label ->
                FilterChip(selected = i == mode, onClick = { select(i) }, label = { Text(label) })
            }
        }
        Spacer(Modifier.height(6.dp))
        if (mode != 0) {
            androidx.compose.runtime.key(mode) { RecallPanel(recall, mode == 2, onOpenConversation) }
            return@Column
        }
        // Date card: ←  12月12日 周五  →  plus a "今天" shortcut. Never navigates into the future.
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            shape = OmiCardShape,
            colors = CardDefaults.cardColors(containerColor = OmiColors.cardBg),
            border = BorderStroke(1.dp, OmiColors.cardBorder)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { selectedEpochDay -= 1L }) {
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = selectedDate.format(timelineDateFormatter),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (isToday) {
                                Spacer(modifier = Modifier.width(6.dp))
                                TodayPill()
                            }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = timelineWeekdayLabel(selectedDate.dayOfWeek),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { selectedEpochDay += 1L },
                        enabled = selectedDate < today
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowRight,
                            contentDescription = "后一天",
                            tint = if (selectedDate < today) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            }
                        )
                    }
                    TextButton(
                        onClick = { selectedEpochDay = today.toEpochDay() },
                        enabled = !isToday
                    ) {
                        Text("今天")
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatChip(label = "记录", value = "${dayEntries.size} 段")
                    StatChip(
                        label = "总时长",
                        value = timelineMinutesText(dayDurationMs),
                        valueColor = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = if (loadedOnce) "已加载 ${items.size} 条" else "加载中…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 本地还有没上传的录音（被划掉/崩溃/断网留下的队列）：提示出来，避免用户以为录音丢了。
        if (pendingStats.frames > 0L) {
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                shape = OmiCardShape,
                colors = CardDefaults.cardColors(containerColor = OmiColors.chipBg),
                border = BorderStroke(1.dp, OmiColors.warning.copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "本地还有 ${pendingStats.sessions} 段录音未上传",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "共 ${Format.count(pendingStats.frames)} 帧；打开 App/联网后会自动补传，也可手动上传",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = { RecordingRepository.uploadPending(context) }) {
                        Text("立即上传")
                    }
                }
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
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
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
            errorText.isNotBlank() && items.isEmpty() -> Unit
            dayEntries.isEmpty() -> {
                EmptyHint(
                    message = "最近 200 条中没有当天的记录。\n先去「录音」页录一段，转写完成后会出现在这里。",
                    emoji = "🗓️"
                )
            }
            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    items(dayEntries) { entry ->
                        TimelineRow(entry = entry, onClick = { onOpenConversation(entry.item.id) })
                    }
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

/** "今天" pill shown next to the selected date. */
@Composable
private fun TodayPill() {
    Text(
        text = "今天",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/**
 * One row of the timeline: fixed HH:mm column, a rail (vertical line + status dot) drawn behind the
 * row, and the conversation card. The rail is drawn with [drawBehind] so it lines up on every row
 * without needing intrinsic measurements.
 */
@Composable
private fun TimelineRow(entry: TimelineEntry, onClick: () -> Unit) {
    val item = entry.item
    val statusColor = when {
        item.hasFailed -> MaterialTheme.colorScheme.error
        item.isProcessing -> OmiColors.warning
        else -> MaterialTheme.colorScheme.primary
    }
    val railColor = OmiColors.cardBorder
    val dotColor = statusColor

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val railX = 58.dp.toPx() + 11.dp.toPx()
                drawLine(
                    color = railColor,
                    start = Offset(railX, 0f),
                    end = Offset(railX, size.height),
                    strokeWidth = 1.dp.toPx()
                )
                drawCircle(
                    color = dotColor,
                    radius = 4.dp.toPx(),
                    center = Offset(railX, 24.dp.toPx())
                )
            }
    ) {
        Column(modifier = Modifier.width(58.dp).padding(top = 12.dp)) {
            Text(
                text = entry.dateTime.format(timelineTimeFormatter),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(modifier = Modifier.width(22.dp))
        Card(
            onClick = onClick,
            modifier = Modifier.weight(1f).padding(vertical = 6.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = OmiColors.cardBg),
            border = BorderStroke(1.dp, OmiColors.cardBorder)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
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
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.durationMs > 0L) {
                        Text(
                            text = Format.duration(item.durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    val status = timelineStatusLabel(item.status)
                    if (status.isNotBlank()) {
                        StatusPill(text = status, color = statusColor)
                    }
                }
            }
        }
    }
}

/** Small tinted status label used inside timeline cards. */
@Composable
private fun StatusPill(text: String, color: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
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

/** "共 N 段记录 · X 分钟" style duration text; sub-minute totals count as one minute. */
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

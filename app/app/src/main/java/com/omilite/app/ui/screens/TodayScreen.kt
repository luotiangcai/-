package com.omilite.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.omilite.app.core.Format
import com.omilite.app.core.SettingsStore
import com.omilite.app.network.YuyinClient
import com.omilite.app.network.YuyinDay
import com.omilite.app.network.YuyinLine
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.DateSwitcher
import com.omilite.app.ui.components.EmptyHint
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SecondaryButton
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatChip
import com.omilite.app.ui.components.StatusBanner
import com.omilite.app.ui.components.yuyinClock
import com.omilite.app.ui.components.yuyinDateKey
import com.omilite.app.ui.theme.OmiChipShape
import com.omilite.app.ui.theme.OmiColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * "今日" tab: one day of Yuyin recordings.
 *
 * Data comes from `YuyinClient.day(date)` (`GET /v1/day`). The page is a narrative timeline:
 * overview (headline + sentence/duration/mine chips + "和平时比" line), then one card per scene
 * (falling back to per-segment cards when the server sends no scenes), then the optional AI day
 * summary. Hidden ("听不清") lines are filtered out but counted per card.
 */
@Composable
fun TodayScreen() {
    val today = LocalDate.now()
    // Epoch day keeps the selected day stable across tab switches and configuration changes.
    var selectedEpochDay by rememberSaveable { mutableStateOf(today.toEpochDay()) }
    val date = remember(selectedEpochDay) {
        try {
            LocalDate.ofEpochDay(selectedEpochDay)
        } catch (e: Exception) {
            today
        }
    }
    val dateKey = remember(date) { yuyinDateKey(date) }

    var day by remember { mutableStateOf<YuyinDay?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorText by remember { mutableStateOf("") }
    var reloadKey by remember { mutableStateOf(0) }

    val configured = SettingsStore.isConfigured

    LaunchedEffect(dateKey, reloadKey) {
        if (!SettingsStore.isConfigured) {
            day = null
            errorText = ""
            loading = false
            return@LaunchedEffect
        }
        loading = true
        errorText = ""
        day = null
        try {
            val client = YuyinClient(SettingsStore.normalizedServerUrl(), SettingsStore.token)
            val result = withContext(Dispatchers.IO) { client.day(dateKey) }
            day = result
            loading = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorText = e.message ?: e.javaClass.simpleName
            loading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 20.dp)
    ) {
        ScreenHeader("今日", "录音、对话与 AI 日总结")

        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            DateSwitcher(
                date = date,
                today = today,
                refreshing = loading,
                onDateChange = { picked ->
                    // Never allow jumping into the future, even if the system clock moved back.
                    val clamped = if (picked.isAfter(today)) today else picked
                    selectedEpochDay = clamped.toEpochDay()
                },
                onRefresh = { reloadKey += 1 }
            )

            when {
                !configured -> {
                    StatusBanner(
                        "还没有配置 Yuyin 服务器：请先到「设置」页填写服务器地址和 TOKEN，再回来查看今日记录。",
                        BannerTone.INFO
                    )
                }
                errorText.isNotBlank() -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusBanner("加载失败：$errorText", BannerTone.ERROR)
                        SecondaryButton(
                            onClick = { reloadKey += 1 },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("重试")
                        }
                    }
                }
            }

            if (loading) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 44.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else if (configured && errorText.isBlank()) {
                val current = day
                if (current == null) {
                    EmptyHint("这一天还没有记录")
                } else {
                    DayContent(current)
                }
            }
        }
    }
}

/** Everything below the date bar for a successfully loaded day. */
@Composable
private fun DayContent(day: YuyinDay) {
    val hasData = day.scenes.isNotEmpty() || day.segments.isNotEmpty()
    if (!hasData) {
        EmptyHint("这一天还没有记录")
        return
    }

    val groups = remember(day) { buildTimelineGroups(day) }
    val mineCount = remember(day) { day.segments.sumOf { it.nMine } }
    val hasAiSummary = day.dayAiBody.isNotBlank() ||
        day.dayAiHighlights.isNotEmpty() ||
        day.dayAiTip.isNotBlank()

    // Overview: headline (optional), three chips, "和平时比" (optional).
    SectionCard {
        if (day.headline.isNotBlank()) {
            Text(
                text = day.headline,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatChip(
                label = "句子数",
                value = day.sentences.toString(),
                modifier = Modifier.weight(1f)
            )
            StatChip(
                label = "录音时长",
                value = Format.duration(day.recordedMs),
                modifier = Modifier.weight(1f)
            )
            StatChip(
                label = "我几句",
                value = mineCount.toString(),
                modifier = Modifier.weight(1f)
            )
        }
        if (day.vsUsual.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = day.vsUsual,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    groups.forEach { group ->
        TimelineGroupCard(group)
    }

    if (hasAiSummary) {
        SectionCard("AI 日总结") {
            if (day.dayAiBody.isNotBlank()) {
                Text(
                    text = day.dayAiBody,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (day.dayAiHighlights.isNotEmpty()) {
                if (day.dayAiBody.isNotBlank()) Spacer(modifier = Modifier.height(8.dp))
                day.dayAiHighlights.forEach { item ->
                    Text(
                        text = "· $item",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            if (day.dayAiTip.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "提示：${day.dayAiTip}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** One scene (or one segment when the server sent no scenes) plus its visible lines. */
private data class TimelineGroup(
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val lines: List<YuyinLine>,
    val hiddenCount: Int
)

private fun buildTimelineGroups(day: YuyinDay): List<TimelineGroup> {
    val scenes = day.scenes.sortedBy { it.a }
    if (scenes.isNotEmpty()) {
        return scenes.map { scene ->
            val lines = day.segments
                .filter { it.startMs >= scene.a && it.startMs < scene.b }
                .flatMap { it.lines }
            TimelineGroup(
                title = scene.judgeDoing.ifBlank { scene.title.ifBlank { scene.scene } },
                startMs = scene.a,
                endMs = scene.b,
                lines = lines.filter { !it.hide },
                hiddenCount = lines.count { it.hide }
            )
        }
    }
    return day.segments.sortedBy { it.startMs }.map { segment ->
        TimelineGroup(
            title = "",
            startMs = segment.startMs,
            endMs = segment.endMs,
            lines = segment.lines.filter { !it.hide },
            hiddenCount = segment.lines.count { it.hide }
        )
    }
}

@Composable
private fun TimelineGroupCard(group: TimelineGroup) {
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (group.title.isNotBlank()) {
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(10.dp))
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            Text(
                text = "${yuyinClock(group.startMs)}–${yuyinClock(group.endMs)}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.height(8.dp))

        if (group.lines.isEmpty() && group.hiddenCount == 0) {
            Text(
                text = "这一段没有可显示的句子",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        group.lines.forEach { line ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = yuyinClock(line.t),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(40.dp).padding(top = 3.dp)
                )
                WhoTag(line.who)
                Text(
                    text = line.text.trim(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (line.low) {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (group.hiddenCount > 0) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${group.hiddenCount} 句听不清",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 40.dp)
            )
        }
    }
}

/**
 * Speaker tag: "我" for `who == "me"`, "别人" for `who == "other"`, nothing for anything else.
 */
@Composable
private fun WhoTag(who: String) {
    val label: String
    val color: Color
    when (who) {
        "me" -> {
            label = "我"
            color = MaterialTheme.colorScheme.primary
        }
        "other" -> {
            label = "别人"
            color = OmiColors.warning
        }
        else -> return
    }
    Box(
        modifier = Modifier
            .padding(top = 2.dp)
            .padding(end = 6.dp)
            .clip(OmiChipShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1
        )
    }
}

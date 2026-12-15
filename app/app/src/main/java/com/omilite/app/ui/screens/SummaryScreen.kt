package com.omilite.app.ui.screens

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.omilite.app.core.SettingsStore
import com.omilite.app.network.YuyinClient
import com.omilite.app.network.YuyinSummary
import com.omilite.app.network.YuyinSummaryScene
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.DateSwitcher
import com.omilite.app.ui.components.EmptyHint
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SecondaryButton
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatusBanner
import com.omilite.app.ui.components.yuyinClock
import com.omilite.app.ui.components.yuyinDateKey
import com.omilite.app.ui.theme.OmiColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * "总结" tab: the AI summary of one day's scenes.
 *
 * Data comes from `YuyinClient.summary(date)` (`GET /v1/summary`). When the server is still writing
 * (`busy == true`) the page re-fetches every 3 seconds inside the same `LaunchedEffect`, so the
 * loop is cancelled automatically when the user leaves the tab or switches the day. Each scene card
 * shows the AI title (falling back to the scene title), time range, sentence count and the
 * gist / points / todos from `YuyinSceneSummaryBody`.
 */
@Composable
fun SummaryScreen() {
    val today = LocalDate.now()
    var selectedEpochDay by rememberSaveable { mutableStateOf(today.toEpochDay()) }
    val date = remember(selectedEpochDay) {
        try {
            LocalDate.ofEpochDay(selectedEpochDay)
        } catch (e: Exception) {
            today
        }
    }
    val dateKey = remember(date) { yuyinDateKey(date) }

    var summary by remember { mutableStateOf<YuyinSummary?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorText by remember { mutableStateOf("") }
    var reloadKey by remember { mutableStateOf(0) }

    val configured = SettingsStore.isConfigured

    LaunchedEffect(dateKey, reloadKey) {
        if (!SettingsStore.isConfigured) {
            summary = null
            errorText = ""
            loading = false
            return@LaunchedEffect
        }
        loading = true
        errorText = ""
        summary = null
        val client = YuyinClient(SettingsStore.normalizedServerUrl(), SettingsStore.token)
        try {
            var current = withContext(Dispatchers.IO) { client.summary(dateKey) }
            summary = current
            loading = false
            // The server writes scene summaries asynchronously; keep polling until it is done.
            while (current.busy) {
                delay(3_000L)
                current = withContext(Dispatchers.IO) { client.summary(dateKey) }
                summary = current
            }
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
        ScreenHeader("总结", "AI 场景总结")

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
                        "还没有配置 Yuyin 服务器：请先到「设置」页填写服务器地址和 TOKEN，再回来查看 AI 总结。",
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
            } else if (configured) {
                val current = summary
                if (current != null) {
                    SummaryContent(current)
                }
            }
        }
    }
}

@Composable
private fun SummaryContent(summary: YuyinSummary) {
    if (summary.model.isNotBlank()) {
        Text(
            text = "AI 模型：${summary.model}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
        )
    }
    if (summary.busy) {
        StatusBanner("AI 正在写总结，每 3 秒自动刷新；可以先去做别的，稍后回来再看。", BannerTone.INFO)
    }

    if (summary.scenes.isEmpty()) {
        EmptyHint("这一天还没有可总结的场景", "📝")
    } else {
        summary.scenes.forEach { scene ->
            SummarySceneCard(scene = scene, busy = summary.busy)
        }
    }

    val missingAi = summary.scenes.isEmpty() || summary.scenes.any { scene ->
        val sum = scene.sum
        sum == null || (sum.gist.isBlank() && sum.points.isEmpty() && sum.todos.isEmpty())
    }
    if (missingAi) {
        Text(
            text = "AI 总结需在服务端配置 YUYIN_LLM_PROVIDER（Claude/OpenAI/Ollama）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
        )
    }
}

@Composable
private fun SummarySceneCard(scene: YuyinSummaryScene, busy: Boolean) {
    val sum = scene.sum
    val hasSumBody = sum != null &&
        (sum.gist.isNotBlank() || sum.points.isNotEmpty() || sum.todos.isNotEmpty())
    val cardTitle = sum?.title?.takeIf { it.isNotBlank() }
        ?: scene.title.takeIf { it.isNotBlank() }
        ?: scene.scene.ifBlank { "未命名场景" }

    SectionCard(
        title = cardTitle,
        trailing = {
            Text(
                text = "${yuyinClock(scene.a)}–${yuyinClock(scene.b)}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${scene.n} 句",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (scene.mine > 0) {
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "我 ${scene.mine} 句",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))

        when {
            hasSumBody && sum != null -> {
                if (sum.gist.isNotBlank()) {
                    Text(
                        text = sum.gist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (sum.points.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "要点",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    sum.points.forEach { point ->
                        Text(
                            text = "· $point",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                if (sum.todos.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "待办",
                        style = MaterialTheme.typography.labelSmall,
                        color = OmiColors.warning
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    sum.todos.forEach { todo ->
                        Text(
                            text = "□ $todo",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            busy -> {
                Text(
                    text = "AI 正在写…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            else -> {
                Text(
                    text = "暂无 AI 总结（服务端未配置或还没生成）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

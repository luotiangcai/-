package com.omilite.app.ui.screens

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omilite.app.core.Format
import com.omilite.app.network.BackendClient
import com.omilite.app.network.DayStat
import com.omilite.app.network.TodoItem
import com.omilite.app.network.WeeklySummary
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.EmptyHint
import com.omilite.app.ui.components.InfoRow
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatusBanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * "总结" tab: this week's recording statistics plus the todo list.
 *
 * Data comes from `GET /api/v1/summary/weekly?days=7&offset_minutes=<local offset>` and
 * `GET /api/v1/todos?status=all`. Todo toggles/deletes/adds are applied optimistically and rolled
 * back with an error banner when the backend call fails. The 7-day bar chart is drawn with a plain
 * Compose [Canvas], so no charting dependency is needed.
 */
@Composable
fun SummaryScreen(onOpenConversation: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    // The backend slices the week by this offset, so hand it the device's current offset (480 = UTC+8).
    val offsetMinutes = remember {
        ZoneId.systemDefault().rules.getOffset(Instant.now()).totalSeconds / 60
    }

    var summary by remember { mutableStateOf<WeeklySummary?>(null) }
    var todos by remember { mutableStateOf<List<TodoItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var messageTone by remember { mutableStateOf(BannerTone.INFO) }
    var newTodoText by remember { mutableStateOf("") }
    var actionInFlight by remember { mutableStateOf(false) }
    var extracting by remember { mutableStateOf(false) }

    fun reload(showSpinner: Boolean) {
        if (refreshing) return
        refreshing = true
        if (showSpinner) loading = true
        scope.launch {
            val client = BackendClient.fromSettings()
            if (client == null) {
                errorText = "请先在「设置」页填写服务器地址和 TOKEN"
                loading = false
                refreshing = false
                return@launch
            }
            try {
                val weekly = withContext(Dispatchers.IO) { client.summaryWeekly(7, offsetMinutes) }
                val todoItems = withContext(Dispatchers.IO) { client.listTodos("all") }
                summary = weekly
                todos = todoItems
                errorText = ""
            } catch (e: Exception) {
                errorText = e.message ?: "加载总结失败"
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    LaunchedEffect(Unit) {
        reload(true)
    }

    fun addTodo() {
        val text = newTodoText.trim()
        if (text.isBlank() || actionInFlight) return
        actionInFlight = true
        message = ""
        scope.launch {
            val client = BackendClient.fromSettings()
            if (client == null) {
                message = "请先在「设置」页填写服务器地址和 TOKEN"
                messageTone = BannerTone.ERROR
                actionInFlight = false
                return@launch
            }
            try {
                val created = withContext(Dispatchers.IO) { client.createTodo(text) }
                newTodoText = ""
                message = "已添加待办"
                messageTone = BannerTone.SUCCESS
                // Refresh from the server so the row order matches what the backend returns.
                try {
                    todos = withContext(Dispatchers.IO) { client.listTodos("all") }
                } catch (refreshError: Exception) {
                    // The new todo was created; show it locally even if the re-list failed.
                    todos = todos + created
                }
            } catch (e: Exception) {
                message = e.message ?: "添加待办失败"
                messageTone = BannerTone.ERROR
            } finally {
                actionInFlight = false
            }
        }
    }

    fun toggleTodo(todo: TodoItem) {
        if (actionInFlight) return
        val targetDone = !todo.done
        val previous = todos
        // Optimistic update: the checkbox reacts immediately, the server result reconciles below.
        todos = todos.map { if (it.id == todo.id) it.copy(done = targetDone) else it }
        actionInFlight = true
        message = ""
        scope.launch {
            val client = BackendClient.fromSettings()
            if (client == null) {
                todos = previous
                message = "请先在「设置」页填写服务器地址和 TOKEN"
                messageTone = BannerTone.ERROR
                actionInFlight = false
                return@launch
            }
            try {
                val updated = withContext(Dispatchers.IO) {
                    client.setTodoDone(todo.id, targetDone)
                }
                todos = todos.map { if (it.id == todo.id) updated else it }
            } catch (e: Exception) {
                todos = previous
                message = e.message ?: "更新待办失败"
                messageTone = BannerTone.ERROR
            } finally {
                actionInFlight = false
            }
        }
    }

    fun removeTodo(todo: TodoItem) {
        if (actionInFlight) return
        val previous = todos
        todos = todos.filterNot { it.id == todo.id }
        actionInFlight = true
        message = ""
        scope.launch {
            val client = BackendClient.fromSettings()
            if (client == null) {
                todos = previous
                message = "请先在「设置」页填写服务器地址和 TOKEN"
                messageTone = BannerTone.ERROR
                actionInFlight = false
                return@launch
            }
            try {
                withContext(Dispatchers.IO) { client.deleteTodo(todo.id) }
                message = "已删除待办"
                messageTone = BannerTone.SUCCESS
            } catch (e: Exception) {
                todos = previous
                message = e.message ?: "删除待办失败"
                messageTone = BannerTone.ERROR
            } finally {
                actionInFlight = false
            }
        }
    }

    fun extractTodos() {
        if (actionInFlight) return
        actionInFlight = true
        extracting = true
        message = ""
        scope.launch {
            val client = BackendClient.fromSettings()
            if (client == null) {
                message = "请先在「设置」页填写服务器地址和 TOKEN"
                messageTone = BannerTone.ERROR
                actionInFlight = false
                extracting = false
                return@launch
            }
            try {
                val result = withContext(Dispatchers.IO) { client.extractTodos(7) }
                message = if (result.created > 0) {
                    "新增 ${result.created} 条待办"
                } else {
                    "最近 7 天没有提取到新待办"
                }
                messageTone = if (result.created > 0) BannerTone.SUCCESS else BannerTone.INFO
                // The extract already succeeded; refresh the lists without showing the spinner.
                try {
                    todos = withContext(Dispatchers.IO) { client.listTodos("all") }
                    summary = withContext(Dispatchers.IO) {
                        client.summaryWeekly(7, offsetMinutes)
                    }
                    errorText = ""
                } catch (refreshError: Exception) {
                    // Keep the local list; the user can press 刷新 to retry.
                }
            } catch (e: Exception) {
                message = e.message ?: "提取待办失败"
                messageTone = BannerTone.ERROR
            } finally {
                actionInFlight = false
                extracting = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp)
    ) {
        ScreenHeader("总结", "本周录音统计与待办事项")

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { reload(true) }, enabled = !refreshing) {
                Text(if (refreshing) "刷新中…" else "刷新")
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (message.isNotBlank()) {
                StatusBanner(message, messageTone)
            }
            if (errorText.isNotBlank()) {
                Column {
                    StatusBanner(errorText, BannerTone.ERROR)
                    TextButton(onClick = { reload(true) }, enabled = !refreshing) {
                        Text("重新加载")
                    }
                }
            }

            val current = summary
            if (current == null) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (loading) {
                        CircularProgressIndicator()
                    } else {
                        Text(
                            text = "还没有统计数据，点「重新加载」再试一次。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                SectionCard("本周概览") {
                    InfoRow("录音次数", "${current.sessions} 次")
                    InfoRow("总时长", Format.duration(current.durationMs))
                    InfoRow("待办未完成", "${current.todos.open} 条")
                    Spacer(modifier = Modifier.height(12.dp))
                    WeeklyBarChart(perDay = current.perDay)
                    if (current.longestTitle.isNotBlank() && current.longestDurationMs > 0L) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "最长一段：${current.longestTitle} · " +
                                Format.duration(current.longestDurationMs),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                SectionCard("待办事项") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = newTodoText,
                            onValueChange = { newTodoText = it },
                            placeholder = { Text("添加待办，例如：买牛奶") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Button(
                            onClick = { addTodo() },
                            enabled = newTodoText.isNotBlank() && !actionInFlight
                        ) {
                            Text("添加")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (todos.isEmpty()) {
                        EmptyHint("还没有待办。\n在上方输入一条，或点下面的按钮从录音里提取。")
                    } else {
                        todos.forEach { todo ->
                            TodoRow(
                                todo = todo,
                                actionsEnabled = !actionInFlight,
                                onToggle = { toggleTodo(todo) },
                                onDelete = { removeTodo(todo) },
                                onOpenConversation = onOpenConversation
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = { extractTodos() },
                    enabled = !actionInFlight,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (extracting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("提取中…")
                    } else {
                        Text("从最近 7 天录音提取待办")
                    }
                }

                Text(
                    text = "配置大模型后可自动提取更准的待办",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/** One todo row: checkbox, text (strikethrough when done) and a delete button. */
@Composable
private fun TodoRow(
    todo: TodoItem,
    actionsEnabled: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
    onOpenConversation: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = todo.done,
            onCheckedChange = { onToggle() },
            enabled = actionsEnabled
        )
        Text(
            text = todo.text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (todo.done) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            textDecoration = if (todo.done) TextDecoration.LineThrough else TextDecoration.None,
            modifier = Modifier
                .weight(1f)
                .clickable(enabled = todo.conversationId.isNotBlank()) {
                    onOpenConversation(todo.conversationId)
                }
        )
        IconButton(onClick = onDelete, enabled = actionsEnabled) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = "删除待办",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Seven-day bar chart of recorded duration drawn with a plain [Canvas].
 *
 * Every bar is normalised against the largest day; labels under the bars are the weekday
 * characters 一…日, and today's bar/label use the warm accent colour.
 */
@Composable
private fun WeeklyBarChart(perDay: List<DayStat>) {
    val today = LocalDate.now()
    val barColor = MaterialTheme.colorScheme.primary
    val todayBarColor = MaterialTheme.colorScheme.tertiary
    val emptyBarColor = MaterialTheme.colorScheme.surfaceVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val todayLabelColor = MaterialTheme.colorScheme.onSurface

    // The backend sends exactly 7 ascending entries; the chart stays robust if that ever changes.
    val days: List<DayStat?> = if (perDay.isEmpty()) {
        List(summaryChartDays) { null }
    } else {
        perDay
    }
    val durationValues = days.map { (it?.durationMs ?: 0L).toFloat() }
    val maxValue = durationValues.maxOrNull()?.coerceAtLeast(1f) ?: 1f
    val dates = days.map { day -> day?.date?.let(::parseSummaryDate) }
    val todayIndex = dates.indexOfFirst { it == today }

    val labelPaint = remember {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
        }
    }

    Canvas(modifier = Modifier.fillMaxWidth().height(150.dp)) {
        val labelAreaPx = 20.dp.toPx()
        val chartHeight = (size.height - labelAreaPx).coerceAtLeast(1f)
        val slotWidth = size.width / days.size.toFloat()
        val barWidth = (slotWidth * 0.42f).coerceAtLeast(2.dp.toPx())
        val corner = CornerRadius(barWidth / 3f, barWidth / 3f)
        labelPaint.textSize = 11.sp.toPx()

        durationValues.forEachIndexed { index, value ->
            val centerX = slotWidth * index + slotWidth / 2f
            val ratio = (value / maxValue).coerceIn(0f, 1f)
            val barHeight = chartHeight * ratio
            if (barHeight >= 2.dp.toPx()) {
                drawRoundRect(
                    color = if (index == todayIndex) todayBarColor else barColor,
                    topLeft = Offset(centerX - barWidth / 2f, chartHeight - barHeight),
                    size = Size(barWidth, barHeight),
                    cornerRadius = corner
                )
            } else {
                // Zero-duration day: keep a thin baseline so the axis still reads as a chart.
                drawRoundRect(
                    color = emptyBarColor,
                    topLeft = Offset(centerX - barWidth / 2f, chartHeight - 2.dp.toPx()),
                    size = Size(barWidth, 2.dp.toPx()),
                    cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
                )
            }

            val label = dates.getOrNull(index)?.dayOfWeek?.let(::summaryWeekdayShort)
            if (!label.isNullOrBlank()) {
                labelPaint.color = (
                    if (index == todayIndex) todayLabelColor else labelColor
                    ).toArgb()
                drawContext.canvas.nativeCanvas.drawText(
                    label,
                    centerX,
                    size.height - 3.dp.toPx(),
                    labelPaint
                )
            }
        }
    }
}

private const val summaryChartDays = 7

private val summaryWeekdayLabels = listOf("一", "二", "三", "四", "五", "六", "日")

private fun summaryWeekdayShort(day: DayOfWeek): String = summaryWeekdayLabels[day.value - 1]

private fun parseSummaryDate(raw: String): LocalDate? = try {
    LocalDate.parse(raw)
} catch (e: Exception) {
    null
}

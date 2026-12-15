package com.omilite.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.omilite.app.core.Format
import com.omilite.app.network.BackendClient
import com.omilite.app.network.ConversationDetail
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.InfoRow
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatusBanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Conversation detail: summary, action items and the timestamped transcript. A failed conversation
 * can be re-queued with the backend `retry` endpoint; deletion asks for confirmation first.
 */
@Composable
fun ConversationDetailScreen(conversationId: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var detail by remember { mutableStateOf<ConversationDetail?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorText by remember { mutableStateOf("") }
    var actionMessage by remember { mutableStateOf("") }
    var actionInFlight by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    fun reload() {
        loading = true
        errorText = ""
        scope.launch {
            val client = BackendClient.fromSettings()
            if (client == null) {
                errorText = "请先在「设置」页填写服务器地址和 TOKEN"
                loading = false
                return@launch
            }
            try {
                detail = withContext(Dispatchers.IO) { client.getConversation(conversationId) }
                errorText = ""
            } catch (e: Exception) {
                errorText = e.message ?: "加载会话详情失败"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(conversationId) {
        reload()
    }

    val processing = detail?.isProcessing == true
    LaunchedEffect(processing) {
        while (processing) {
            delay(3_000L)
            reload()
        }
    }

    fun retryConversation() {
        if (actionInFlight) return
        val client = BackendClient.fromSettings()
        if (client == null) {
            errorText = "请先在「设置」页填写服务器地址和 TOKEN"
            return
        }
        actionInFlight = true
        actionMessage = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) { client.retryConversation(conversationId) }
                actionMessage = "已提交重新转写，稍后页面会自动刷新"
                reload()
            } catch (e: Exception) {
                errorText = e.message ?: "重试失败"
            } finally {
                actionInFlight = false
            }
        }
    }

    fun deleteCurrent() {
        if (actionInFlight) return
        val client = BackendClient.fromSettings()
        if (client == null) {
            errorText = "请先在「设置」页填写服务器地址和 TOKEN"
            return
        }
        actionInFlight = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { client.deleteConversation(conversationId) }
                onBack()
            } catch (e: Exception) {
                errorText = e.message ?: "删除失败"
                actionInFlight = false
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) {
                Text("← 返回")
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(onClick = { reload() }, enabled = !loading) {
                Text("刷新")
            }
            val current = detail
            if (current != null && current.hasFailed) {
                TextButton(onClick = { retryConversation() }, enabled = !actionInFlight) {
                    Text("重试")
                }
            }
            TextButton(
                onClick = { showDeleteDialog = true },
                enabled = current != null && !actionInFlight
            ) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        }

        val currentDetail = detail
        when {
            currentDetail == null && loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            currentDetail == null -> {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    StatusBanner(errorText.ifBlank { "加载失败" }, BannerTone.ERROR)
                    Button(onClick = { reload() }) {
                        Text("重新加载")
                    }
                }
            }
            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    if (errorText.isNotBlank()) {
                        StatusBanner(errorText, BannerTone.ERROR)
                        Spacer(modifier = Modifier.size(12.dp))
                    }
                    if (actionMessage.isNotBlank()) {
                        StatusBanner(actionMessage, BannerTone.SUCCESS)
                        Spacer(modifier = Modifier.size(12.dp))
                    }

                    Text(
                        text = currentDetail.title.ifBlank { "未命名会话" },
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    NoteActions(currentDetail)
                    if (currentDetail.isProcessing) {
                        Spacer(modifier = Modifier.size(6.dp))
                        StatusBanner("服务端仍在转写，页面每 3 秒自动刷新。", BannerTone.INFO)
                    }
                    Spacer(modifier = Modifier.size(12.dp))

                    SectionCard("概览") {
                        InfoRow("状态", statusText(currentDetail.status))
                        InfoRow(
                            "开始时间",
                            Format.time(currentDetail.startedAt.ifBlank { currentDetail.createdAt })
                        )
                        InfoRow("时长", Format.duration(currentDetail.durationMs))
                        InfoRow("会话 ID", shortenId(currentDetail.id))
                    }
                    Spacer(modifier = Modifier.size(12.dp))

                    if (currentDetail.hasFailed) {
                        StatusBanner(
                            "转写失败：${currentDetail.error.ifBlank { "未知原因，可在右上角刷新后重试" }}",
                            BannerTone.ERROR
                        )
                        Spacer(modifier = Modifier.size(12.dp))
                    }

                    SectionCard("摘要") {
                        Text(
                            text = currentDetail.summary.ifBlank { "（暂无摘要）" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.size(12.dp))

                    SectionCard("待办事项") {
                        if (currentDetail.actionItems.isEmpty()) {
                            Text(
                                text = "（无待办）",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            currentDetail.actionItems.forEach { action ->
                                Text(
                                    text = "• $action",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.size(12.dp))

                    SectionCard("分段转写") {
                        if (currentDetail.segments.isEmpty()) {
                            Text(
                                text = "（暂无分段）",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            currentDetail.segments.forEachIndexed { index, segment ->
                                if (index > 0) {
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                                }
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = "[" + Format.duration(segment.startMs) + "]",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.size(8.dp))
                                    Text(
                                        text = segment.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.size(16.dp))
                }
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("删除会话") },
            text = { Text("确定删除这条会话记录吗？删除后无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    deleteCurrent()
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

private fun statusText(status: String): String = when (status) {
    "done" -> "已完成"
    "processing" -> "转写中"
    "pending" -> "排队中"
    "failed", "error" -> "失败"
    "" -> "未知"
    else -> status
}

private fun shortenId(id: String): String =
    if (id.length <= 13) id else id.substring(0, 8) + "…" + id.substring(id.length - 4)

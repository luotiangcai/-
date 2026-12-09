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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Conversations tab: list of transcribed conversations.
 *
 * - initial load on first composition,
 * - pull-to-refresh implemented with a plain stable [NestedScrollConnection] (no experimental
 *   Material3 pull-refresh API, so the project compiles against the pinned Compose BOM without
 *   opt-ins),
 * - while any conversation is still processing, the list is polled every 3 seconds.
 */
@Composable
fun ConversationsScreen(onOpenConversation: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val thresholdPx = with(density) { 64.dp.toPx() }

    var items by remember { mutableStateOf<List<ConversationSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var loadedOnce by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf("") }
    var needsPolling by remember { mutableStateOf(false) }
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
                needsPolling = false
                loading = false
                refreshing = false
                loadedOnce = true
                return@launch
            }
            try {
                val page = withContext(Dispatchers.IO) { client.listConversations(50) }
                items = page.items
                errorText = ""
                needsPolling = page.items.any { it.isProcessing }
            } catch (e: Exception) {
                errorText = e.message ?: "加载会话失败"
                needsPolling = false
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

    // Poll while the backend is still transcribing something.
    LaunchedEffect(needsPolling) {
        while (needsPolling) {
            delay(3_000L)
            reload(false)
        }
    }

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
        ScreenHeader("会话", "后端转写结果；处理中的会话每 3 秒自动刷新")

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (loadedOnce) "共 ${items.size} 条" else "加载中…",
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
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                StatusBanner(errorText, BannerTone.ERROR)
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
            items.isEmpty() -> {
                EmptyHint("还没有会话记录。\n先到「录音」页录一段，上传并转写后会出现在这里。")
            }
            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(items) { item ->
                        ConversationCard(item = item, onClick = { onOpenConversation(item.id) })
                    }
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationCard(item: ConversationSummary, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.title.ifBlank { "未命名会话" },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = statusLabel(item.status),
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor(item)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = Format.time(item.startedAt.ifBlank { item.createdAt }),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (item.durationMs > 0L) {
                    Text(
                        text = Format.duration(item.durationMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (item.summary.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = item.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (item.hasFailed && item.error.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "错误：${item.error}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun statusLabel(status: String): String = when (status) {
    "done" -> "已完成"
    "processing" -> "转写中"
    "pending" -> "排队中"
    "failed", "error" -> "失败"
    "" -> "未知"
    else -> status
}

@Composable
private fun statusColor(item: ConversationSummary) = when {
    item.hasFailed -> MaterialTheme.colorScheme.error
    item.isProcessing -> MaterialTheme.colorScheme.tertiary
    item.status == "done" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

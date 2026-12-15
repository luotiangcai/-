package com.omilite.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.omilite.app.core.Format
import com.omilite.app.network.*
import com.omilite.app.ui.components.*
import com.omilite.app.ui.theme.OmiCardShape
import kotlinx.coroutines.*

internal class RecallState {
    var query by mutableStateOf("")
    var submitted by mutableStateOf("")
    var hits by mutableStateOf<List<SearchHit>>(emptyList())
    var answer by mutableStateOf<ChatAnswer?>(null)
    fun reset() {
        submitted = ""
        hits = emptyList()
        answer = null
    }
}

@Composable
internal fun RecallPanel(state: RecallState, ask: Boolean, open: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun submit() {
        val query = state.query.trim()
        if (query.isEmpty() || busy) return
        focus.clearFocus()
        state.reset()
        error = ""
        busy = true
        scope.launch {
            try {
                val client = BackendClient.fromSettings() ?: kotlin.error("请在设置中连接后端")
                if (ask) state.answer = withContext(Dispatchers.IO) { client.ask(query) }
                else state.hits = withContext(Dispatchers.IO) { client.search(query) }
                state.submitted = query
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "连接失败，请检查后端后重试"
            } finally {
                busy = false
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = state.query,
            onValueChange = { state.query = it.take(200); state.reset(); error = "" },
            enabled = !busy, singleLine = true, shape = OmiCardShape,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(if (ask) "想回顾什么？" else "搜索所有日期的转写原文") },
            trailingIcon = {
                TextButton(enabled = !busy && state.query.isNotBlank(), onClick = { submit() }) {
                    Text(if (ask) "提问" else "搜索")
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() })
        )
        Spacer(Modifier.height(12.dp))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotEmpty()) StatusBanner(error, BannerTone.ERROR)
        if (!busy && error.isEmpty() && state.submitted.isEmpty()) {
            Text(if (ask) "问题和录音内容将由后端配置的模型处理。请核对原文。" else
                "输入关键词，最多显示 20 个匹配片段。点击片段查看整条记录。",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (ask) listOf("最近的会议决定了什么？", "有哪些事项需要我跟进？").forEach {
                OutlinedButton(onClick = { state.query = it }) { Text(it) }
            }
        }
        key(state.submitted) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                state.answer?.let { reply ->
                    item {
                        SectionCard("回答") {
                            SelectionContainer { Text(reply.answer.ifBlank { "模型未返回内容" }) }
                        }
                    }
                    if (reply.sources.isNotEmpty()) item {
                        SectionCard("后端参考记录") {
                            reply.sources.distinct().forEach { Text("• $it") }
                        }
                    }
                }
                if (!ask && state.submitted.isNotEmpty()) {
                    item { Text(if (state.hits.isEmpty()) "没有匹配片段，试试更短的关键词" else
                        "找到 ${state.hits.size} 个片段", style = MaterialTheme.typography.labelLarge) }
                    items(state.hits) { hit ->
                        Card(onClick = { open(hit.conversationId) }, shape = OmiCardShape,
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(Format.duration(hit.startMs) + "   " + hit.title.ifBlank { "未命名录音" },
                                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                                Text(hit.snippet, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

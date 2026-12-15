package com.omilite.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import com.omilite.app.core.Format
import com.omilite.app.network.ConversationDetail
import kotlinx.coroutines.*

internal fun ConversationDetail.asNote(): String = buildString {
    appendLine(title.ifBlank { "未命名录音" })
    appendLine(Format.time(startedAt.ifBlank { createdAt }) + "  ·  " + Format.duration(durationMs))
    if (summary.isNotBlank()) appendLine("\n摘要\n$summary")
    if (actionItems.isNotEmpty()) {
        appendLine("\n待办事项")
        actionItems.forEach { appendLine("□ $it") }
    }
    if (segments.isNotEmpty()) {
        appendLine("\n转写原文")
        segments.forEach { appendLine("[${Format.duration(it.startMs)}] ${it.text}") }
    }
}

@Composable
internal fun NoteActions(detail: ConversationDetail) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            saving = true
            try {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法打开文件")
                    stream.bufferedWriter(Charsets.UTF_8).use { it.write(detail.asNote()) }
                }
                Toast.makeText(context, "录音笔记已保存", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, "保存失败，请换一个位置重试", Toast.LENGTH_LONG).show()
            } finally {
                saving = false
            }
        }
    }
    Row {
        TextButton(enabled = detail.summary.isNotBlank(), onClick = {
            clipboard.setText(AnnotatedString(detail.summary))
            Toast.makeText(context, "已复制摘要", Toast.LENGTH_SHORT).show()
        }) { Text("复制摘要") }
        TextButton(enabled = !saving && !detail.isProcessing, onClick = {
            export.launch("Omi_${System.currentTimeMillis()}.txt")
        }) { Text(if (saving) "保存中…" else "导出 TXT") }
    }
}

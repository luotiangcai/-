package com.omilite.app.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.omilite.app.core.SettingsStore
import com.omilite.app.network.BackendClient
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.InfoRow
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatusBanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings tab: server URL, bearer token, pendant label and the upload switch. Everything is stored
 * in [SettingsStore]; "测试连接" calls `GET /api/v1/health` with the values currently in the fields
 * (without saving them first) and shows the backend version when it answers.
 */
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var serverUrl by remember { mutableStateOf(SettingsStore.serverUrl) }
    var token by remember { mutableStateOf(SettingsStore.token) }
    var deviceLabel by remember { mutableStateOf(SettingsStore.deviceLabel) }
    var uploadEnabled by remember { mutableStateOf(SettingsStore.uploadEnabled) }

    var message by remember { mutableStateOf("") }
    var messageTone by remember { mutableStateOf(BannerTone.INFO) }
    var testing by remember { mutableStateOf(false) }
    var backendStatus by remember { mutableStateOf("") }
    var backendVersion by remember { mutableStateOf("") }
    val appVersion = remember { appVersionName(context) }

    fun save() {
        if (token.isBlank()) {
            message = "TOKEN 不能为空：后端要求所有请求携带 Bearer TOKEN"
            messageTone = BannerTone.ERROR
            return
        }
        SettingsStore.save(
            serverUrlInput = serverUrl,
            tokenInput = token,
            deviceLabelInput = deviceLabel,
            uploadEnabledInput = uploadEnabled
        )
        // Reflect the normalised values back into the fields so the user sees exactly what is stored.
        serverUrl = SettingsStore.serverUrl
        token = SettingsStore.token
        deviceLabel = SettingsStore.deviceLabel
        uploadEnabled = SettingsStore.uploadEnabled
        message = "设置已保存"
        messageTone = BannerTone.SUCCESS
    }

    fun testConnection() {
        if (testing) return
        testing = true
        message = ""
        backendStatus = ""
        backendVersion = ""
        val client = BackendClient(SettingsStore.normalizeServerUrl(serverUrl), token)
        scope.launch {
            try {
                val health = withContext(Dispatchers.IO) { client.health() }
                backendStatus = health.status
                backendVersion = health.version.ifBlank { "未提供" }
                if (health.isOk) {
                    message = "连接成功：后端状态 ${health.status}"
                    messageTone = BannerTone.SUCCESS
                } else {
                    message = "已连接，但后端状态为 ${health.status}"
                    messageTone = BannerTone.ERROR
                }
            } catch (e: Exception) {
                message = "连接失败：${e.message ?: e.javaClass.simpleName}"
                messageTone = BannerTone.ERROR
            } finally {
                testing = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp)
    ) {
        ScreenHeader("设置", "服务器地址、TOKEN 与设备备注")

        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionCard("服务器") {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("服务器地址") },
                    placeholder = { Text(SettingsStore.DEFAULT_SERVER_URL) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("TOKEN") },
                    placeholder = { Text("Bearer 之后的令牌") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "地址会自动补全 http:// 和末尾的 /；手机上的 127.0.0.1 指手机自身，" +
                        "后端跑在电脑上时请填电脑的局域网 IP（例如 http://192.168.1.10:8787/）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            SectionCard("设备与上传") {
                OutlinedTextField(
                    value = deviceLabel,
                    onValueChange = { deviceLabel = it },
                    label = { Text("设备备注") },
                    placeholder = { Text(SettingsStore.DEFAULT_DEVICE_LABEL) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "录音结束后上传到服务器",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "关闭后只保存在本地队列，不会上传",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = uploadEnabled, onCheckedChange = { uploadEnabled = it })
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { save() }, modifier = Modifier.weight(1f)) {
                    Text("保存")
                }
                OutlinedButton(
                    onClick = { testConnection() },
                    enabled = !testing,
                    modifier = Modifier.weight(1f)
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("测试连接")
                    }
                }
            }

            if (message.isNotBlank()) {
                StatusBanner(message, messageTone)
            }

            SectionCard("版本") {
                InfoRow("App 版本", appVersion)
                InfoRow("服务器", SettingsStore.normalizedServerUrl())
                InfoRow("后端状态", backendStatus.ifBlank { "—" })
                InfoRow("后端版本", backendVersion.ifBlank { "—" })
            }

            SectionCard("说明") {
                Text(
                    text = "· TOKEN 与服务器的 Authorization: Bearer 头保持一致；401 表示令牌错误。\n" +
                        "· 录音上传使用 WebSocket（2 字节小端序号 + Opus 帧），断线后从已确认帧续传。\n" +
                        "· 本地队列不会自动删除：上传完成并收到服务端确认后才会清理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun appVersionName(context: Context): String = try {
    @Suppress("DEPRECATION")
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    info.versionName ?: "未知"
} catch (e: Exception) {
    "未知"
}

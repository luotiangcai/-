package com.omilite.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import com.omilite.app.ui.components.PrimaryButton
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SecondaryButton
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatusBanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings tab: server URL, bearer token, pendant label and the upload switch. One primary action
 * saves the form and immediately tests the connection (`GET /api/v1/health`), so the saved values and
 * the reachability result are always in sync with what the user sees.
 */
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var serverUrl by remember { mutableStateOf(SettingsStore.serverUrl) }
    var token by remember { mutableStateOf(SettingsStore.token) }
    var revealToken by remember { mutableStateOf(false) }
    var deviceLabel by remember { mutableStateOf(SettingsStore.deviceLabel) }
    var uploadEnabled by remember { mutableStateOf(SettingsStore.uploadEnabled) }

    var message by remember { mutableStateOf("") }
    var messageTone by remember { mutableStateOf(BannerTone.INFO) }
    var testing by remember { mutableStateOf(false) }
    var backendStatus by remember { mutableStateOf("") }
    var backendVersion by remember { mutableStateOf("") }
    val appVersion = remember { appVersionName(context) }

    /** Persists the form. Returns false (and shows an error banner) when the token is missing. */
    fun save(): Boolean {
        if (token.isBlank()) {
            message = "TOKEN 不能为空：后端要求所有请求携带 Bearer TOKEN"
            messageTone = BannerTone.ERROR
            return false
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
        return true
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
            .padding(bottom = 20.dp)
    ) {
        ScreenHeader("设置", "后端连接与上传偏好")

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
                    supportingText = {
                        Text(
                            "会自动补 http:// 和末尾 /；手机上的 127.0.0.1 指手机自己",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("TOKEN") },
                    visualTransformation = if (revealToken) androidx.compose.ui.text.input.VisualTransformation.None
                        else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Password
                    ),
                    trailingIcon = {
                        androidx.compose.material3.TextButton(onClick = { revealToken = !revealToken }) {
                            Text(if (revealToken) "隐藏" else "显示")
                        }
                    },
                    placeholder = { Text("Bearer 之后的令牌") },
                    singleLine = true,
                    supportingText = {
                        Text(
                            "与后端 Authorization: Bearer 的令牌保持一致",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            SectionCard("录音与上传") {
                OutlinedTextField(
                    value = deviceLabel,
                    onValueChange = { deviceLabel = it },
                    label = { Text("设备备注") },
                    placeholder = { Text(SettingsStore.DEFAULT_DEVICE_LABEL) },
                    singleLine = true,
                    supportingText = {
                        Text(
                            "会随 POST /api/v1/sessions 的 device_name 发给后端",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(10.dp))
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

            SectionCard("后台录音保护") {
                Text(
                    text = "从最近任务划掉 App 后，录音会尽量继续（前台服务 + 系统重启后自动补传本地队列）。" +
                        "部分国产系统仍会强制清理后台：建议允许后台运行，并在最近任务里给本应用加锁。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton(
                        onClick = { openBatterySettings(context) },
                        modifier = Modifier.weight(1f)
                    ) { Text("允许后台运行") }
                    SecondaryButton(
                        onClick = { openAppDetails(context) },
                        modifier = Modifier.weight(1f)
                    ) { Text("应用信息") }
                }
            }

            PrimaryButton(
                onClick = { if (save()) testConnection() },
                enabled = !testing,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (testing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("测试中…")
                } else {
                    Text("保存并测试连接")
                }
            }

            if (message.isNotBlank()) {
                StatusBanner(message, messageTone)
            }

            SectionCard("关于") {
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

/** 打开“忽略电池优化”的确认框；已允许或打不开时退到应用信息页。 */
private fun openBatterySettings(context: Context) {
    try {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoring = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
        if (!ignoring) {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + context.packageName)
            )
            context.startActivity(intent)
            return
        }
    } catch (e: Exception) {
        // 落到应用信息页
    }
    openAppDetails(context)
}

private fun openAppDetails(context: Context) {
    try {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:" + context.packageName)
        )
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (e: Exception) {
        // 没有可用设置页时忽略
    }
}

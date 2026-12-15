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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.omilite.app.core.SettingsStore
import com.omilite.app.network.YuyinClient
import com.omilite.app.network.YuyinConfig
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.InfoRow
import com.omilite.app.ui.components.PrimaryButton
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SecondaryButton
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatusBanner
import com.omilite.app.ui.theme.OmiColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings tab: Yuyin server address, TOKEN, pairing code, device label and upload toggle.
 *
 * Two ways to get connected:
 *  1. "用配对码配对" -> `YuyinClient.pair(address, code, "Android")` -> saves token + device id;
 *  2. fill the TOKEN manually.
 * The primary action saves the form (token required) and immediately calls `config()` so the server
 * version, ASR engine, AI model and voice-enrolment state shown below (and in "关于") are the ones
 * just verified. The background-recording protection shortcuts from the old settings page are kept.
 */
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val defaultBaseUrl = remember { YuyinClient.normalizeBaseUrl("") }

    var serverUrl by remember { mutableStateOf(SettingsStore.serverUrl) }
    var token by remember { mutableStateOf(SettingsStore.token) }
    var pairingCode by remember { mutableStateOf("") }
    var revealToken by remember { mutableStateOf(false) }
    var deviceLabel by remember { mutableStateOf(SettingsStore.deviceLabel) }
    var uploadEnabled by remember { mutableStateOf(SettingsStore.uploadEnabled) }

    var message by remember { mutableStateOf("") }
    var messageTone by remember { mutableStateOf(BannerTone.INFO) }
    var testing by remember { mutableStateOf(false) }

    var pairMessage by remember { mutableStateOf("") }
    var pairMessageTone by remember { mutableStateOf(BannerTone.INFO) }
    var pairing by remember { mutableStateOf(false) }

    var config by remember { mutableStateOf<YuyinConfig?>(null) }
    val appVersion = remember { appVersionName(context) }

    // Populate "服务器信息"/"关于" on first open when a connection is already configured. Errors stay
    // silent here: the explicit "保存并测试连接" button is where failures are reported.
    LaunchedEffect(Unit) {
        if (!SettingsStore.isConfigured) return@LaunchedEffect
        try {
            val fetched = withContext(Dispatchers.IO) {
                YuyinClient(SettingsStore.normalizedServerUrl(), SettingsStore.token).config()
            }
            if (config == null) config = fetched
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 静默失败：用户点「保存并测试连接」时会看到具体错误。
        }
    }

    /** Persists the form. Returns false (and shows an error banner) when the token is missing. */
    fun save(): Boolean {
        if (token.isBlank()) {
            message = "TOKEN 不能为空：可以点「用配对码配对」自动获取，或手动填写服务端 TOKEN"
            messageTone = BannerTone.ERROR
            return false
        }
        SettingsStore.saveYuyinConnection(
            serverUrl,
            token,
            SettingsStore.yuyinDeviceId,
            deviceLabel,
            uploadEnabled
        )
        // Reflect the normalised values back into the fields so the user sees exactly what is stored.
        serverUrl = SettingsStore.normalizedServerUrl()
        token = SettingsStore.token
        deviceLabel = SettingsStore.deviceLabel
        uploadEnabled = SettingsStore.uploadEnabled
        message = "设置已保存"
        messageTone = BannerTone.SUCCESS
        return true
    }

    /** Calls `/v1/config` with the just-saved values and publishes the result to the info cards. */
    fun testConnection() {
        if (testing) return
        testing = true
        config = null
        message = "正在测试连接…"
        messageTone = BannerTone.INFO
        val client = YuyinClient(SettingsStore.normalizedServerUrl(), SettingsStore.token)
        scope.launch {
            try {
                val fetched = withContext(Dispatchers.IO) { client.config() }
                config = fetched
                val version = fetched.version.takeIf { it.isNotBlank() } ?: "未知版本"
                message = "设置已保存，连接成功：服务器版本 $version"
                messageTone = BannerTone.SUCCESS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "设置已保存，但连接失败：${e.message ?: e.javaClass.simpleName}"
                messageTone = BannerTone.ERROR
            } finally {
                testing = false
            }
        }
    }

    /** Exchanges a one-time pairing code for a token and stores the paired device id. */
    fun pairWithCode() {
        if (pairing) return
        val code = pairingCode.trim()
        if (code.isBlank()) {
            pairMessage = "配对码不能为空：请填入 Yuyin 服务端生成的配对码"
            pairMessageTone = BannerTone.ERROR
            return
        }
        pairing = true
        pairMessage = "正在配对…"
        pairMessageTone = BannerTone.INFO
        val baseUrl = YuyinClient.normalizeBaseUrl(serverUrl)
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    YuyinClient.pair(baseUrl, code, "Android")
                }
                SettingsStore.saveYuyinConnection(
                    serverUrl,
                    result.token,
                    result.deviceId,
                    deviceLabel,
                    uploadEnabled
                )
                // Reflect the paired values in the form; the token field now holds the device token.
                serverUrl = SettingsStore.normalizedServerUrl()
                token = SettingsStore.token
                deviceLabel = SettingsStore.deviceLabel
                pairingCode = ""
                config = null
                val deviceIdText = result.deviceId.ifBlank { "—" }
                pairMessage = "配对成功：已保存 TOKEN 与设备 ID $deviceIdText"
                pairMessageTone = BannerTone.SUCCESS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pairMessage = "配对失败：${e.message ?: e.javaClass.simpleName}"
                pairMessageTone = BannerTone.ERROR
            } finally {
                pairing = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 20.dp)
    ) {
        ScreenHeader("设置", "Yuyin 服务器、配对与录音保护")

        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionCard("服务器") {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("服务器地址") },
                    placeholder = { Text(defaultBaseUrl) },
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
                    visualTransformation = if (revealToken) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        TextButton(onClick = { revealToken = !revealToken }) {
                            Text(if (revealToken) "隐藏" else "显示")
                        }
                    },
                    placeholder = { Text("配对后自动填入，或手动填服务端 TOKEN") },
                    singleLine = true,
                    supportingText = {
                        Text(
                            "与服务端 Authorization: Bearer 的令牌保持一致；401 表示令牌错误",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            SectionCard("配对码") {
                OutlinedTextField(
                    value = pairingCode,
                    onValueChange = {
                        pairingCode = it
                        if (pairMessage.isNotBlank()) pairMessage = ""
                    },
                    label = { Text("配对码") },
                    placeholder = { Text("服务端生成的配对码") },
                    singleLine = true,
                    supportingText = {
                        Text(
                            "在 Yuyin 服务端生成一次性配对码；配对成功会自动填入并保存 TOKEN 与设备 ID",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(10.dp))
                SecondaryButton(
                    onClick = { pairWithCode() },
                    enabled = !pairing && !testing,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (pairing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("配对中…")
                    } else {
                        Text("用配对码配对")
                    }
                }
                if (pairMessage.isNotBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    StatusBanner(pairMessage, pairMessageTone)
                }
            }

            SectionCard("设备与上传") {
                OutlinedTextField(
                    value = deviceLabel,
                    onValueChange = { deviceLabel = it },
                    label = { Text("设备备注") },
                    placeholder = { Text("Omi") },
                    singleLine = true,
                    supportingText = {
                        Text(
                            "用于标识这台手机；配对和上传时作为设备名称发给服务端",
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

            PrimaryButton(
                onClick = { if (save()) testConnection() },
                enabled = !testing && !pairing,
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

            val currentConfig = config
            if (currentConfig != null) {
                SectionCard("服务器信息") {
                    InfoRow("服务器版本", currentConfig.version.takeIf { it.isNotBlank() } ?: "—")
                    InfoRow("引擎", currentConfig.engine.takeIf { it.isNotBlank() } ?: "—")
                    InfoRow("AI 模型", currentConfig.aiModel.takeIf { it.isNotBlank() } ?: "—")
                    InfoRow(
                        label = "声音已注册",
                        value = voiceLabel(currentConfig),
                        valueColor = voiceColor(currentConfig)
                    )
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

            SectionCard("关于") {
                InfoRow("App 版本", appVersion)
                InfoRow("设备 ID", SettingsStore.yuyinDeviceId.ifBlank { "—" })
                InfoRow("服务器", SettingsStore.normalizedServerUrl())
                InfoRow("服务器版本", currentConfig?.version?.takeIf { it.isNotBlank() } ?: "—")
                InfoRow("引擎", currentConfig?.engine?.takeIf { it.isNotBlank() } ?: "—")
                InfoRow("AI 模型", currentConfig?.aiModel?.takeIf { it.isNotBlank() } ?: "—")
                InfoRow(
                    label = "声音注册",
                    value = voiceLabel(currentConfig),
                    valueColor = voiceColor(currentConfig)
                )
            }

            SectionCard("说明") {
                Text(
                    text = "· 在服务端生成配对码后填入，即可自动获取并保存本机 TOKEN 与设备 ID。\n" +
                        "· 手动填写时，TOKEN 需与服务端认证令牌保持一致；401 表示令牌错误。\n" +
                        "· 录音帧先写入本地队列，网络恢复后自动补传；服务端确认后才清理。\n" +
                        "· AI 总结需在服务端配置 YUYIN_LLM_PROVIDER（Claude/OpenAI/Ollama）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** "已注册" / "未注册" / "—" for the voice-enrolment row. */
private fun voiceLabel(config: YuyinConfig?): String = when (config?.voiceEnrolled) {
    true -> "已注册"
    false -> "未注册"
    null -> "—"
}

@Composable
private fun voiceColor(config: YuyinConfig?): androidx.compose.ui.graphics.Color = when (config?.voiceEnrolled) {
    true -> OmiColors.success
    false -> OmiColors.warning
    null -> MaterialTheme.colorScheme.onSurface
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

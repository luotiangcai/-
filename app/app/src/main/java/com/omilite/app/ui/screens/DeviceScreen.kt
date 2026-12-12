package com.omilite.app.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omilite.app.ble.BleManager
import com.omilite.app.ble.BleState
import com.omilite.app.core.AppPermissions
import com.omilite.app.core.SettingsStore
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.InfoRow
import com.omilite.app.ui.components.PrimaryButton
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SecondaryButton
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatChip
import com.omilite.app.ui.components.StatusBanner
import com.omilite.app.ui.theme.OmiCardShape
import com.omilite.app.ui.theme.OmiColors

/**
 * Device tab: a status hero card (connection dot + device identity + battery gauge), then the
 * device info, permission and BLE log cards. All original controls (connect/disconnect, authorize,
 * clear logs) are preserved; the log card is collapsed by default.
 */
@Composable
fun DeviceScreen() {
    val context = LocalContext.current
    val bleState by BleManager.state.collectAsState()
    val deviceInfo by BleManager.deviceInfo.collectAsState()
    val battery by BleManager.battery.collectAsState()
    val codec by BleManager.codec.collectAsState()
    val logs by BleManager.logs.collectAsState()

    var permissionVersion by remember { mutableStateOf(0) }
    var logsExpanded by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        permissionVersion += 1
    }

    val missingPermissions = remember(permissionVersion) { AppPermissions.missing(context) }
    val blePermissionGranted = remember(permissionVersion) { AppPermissions.hasBlePermissions(context) }
    val statusColor = connectionColor(bleState)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 20.dp)
    ) {
        ScreenHeader("设备", "扫描并连接 Omi 吊坠，查看固件、电量与音频编码")

        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Connection hero card.
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = OmiCardShape,
                colors = CardDefaults.cardColors(containerColor = OmiColors.cardBg),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f))
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ConnectionDot(color = statusColor)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = connectionText(bleState),
                                style = MaterialTheme.typography.titleLarge,
                                color = statusColor
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = connectionName(bleState),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BatteryGauge(battery = battery)
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatChip(
                            label = "型号",
                            value = deviceInfo.model.ifBlank { "—" },
                            modifier = Modifier.weight(1f)
                        )
                        StatChip(
                            label = "固件",
                            value = deviceInfo.firmware.ifBlank { "—" },
                            modifier = Modifier.weight(1f)
                        )
                        StatChip(
                            label = "编码",
                            value = codecShortText(codec),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(
                            onClick = { BleManager.ensureConnected() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("扫描并连接")
                        }
                        SecondaryButton(
                            onClick = { BleManager.disconnect() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("断开")
                        }
                    }
                    val currentState = bleState
                    if (currentState is BleState.Error) {
                        Spacer(modifier = Modifier.height(10.dp))
                        StatusBanner(currentState.message, BannerTone.ERROR)
                    }
                    if (currentState is BleState.Scanning) {
                        Spacer(modifier = Modifier.height(10.dp))
                        StatusBanner("正在扫描附近广播名称或服务 UUID 匹配 Omi 的设备…", BannerTone.INFO)
                    }
                }
            }

            SectionCard("设备信息") {
                InfoRow("硬件版本", deviceInfo.hardware.ifBlank { "—" })
                InfoRow("厂商", deviceInfo.manufacturer.ifBlank { "—" })
                InfoRow("音频编码", codecText(codec))
                InfoRow("设备备注", SettingsStore.deviceLabel.ifBlank { "—" })
            }

            SectionCard("权限") {
                if (missingPermissions.isEmpty()) {
                    StatusBanner("权限齐全：蓝牙扫描、连接和通知均已授权", BannerTone.SUCCESS)
                } else {
                    Text(
                        text = "缺少以下权限，点击下方按钮授权：",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    missingPermissions.forEach { permission ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Spacer(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(OmiColors.warning)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = permissionLabel(permission),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    PrimaryButton(
                        onClick = {
                            val requested = AppPermissions.allPermissions().toTypedArray()
                            if (requested.isNotEmpty()) permissionLauncher.launch(requested)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("去授权")
                    }
                }
                if (!blePermissionGranted) {
                    Spacer(modifier = Modifier.height(10.dp))
                    StatusBanner(
                        "Android 12+ 需要「附近的设备」权限才能扫描 BLE；Android 11 及以下需要位置权限。",
                        BannerTone.INFO
                    )
                }
            }

            SectionCard("使用提示") {
                Text(
                    text = "1. 打开吊坠的滑动开关，让它开始广播；\n" +
                        "2. 保持手机蓝牙开启，点击「扫描并连接」；\n" +
                        "3. 连接成功后固件/电量会显示出来，随后即可到「录音」页开始记录。\n" +
                        "配对不是必须的：App 直接通过 BLE 连接，不需要在系统设置里绑定。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (logs.isNotEmpty()) {
                SectionCard(
                    title = "调试日志",
                    trailing = {
                        TextButton(onClick = { logsExpanded = !logsExpanded }) {
                            Text(if (logsExpanded) "收起" else "展开")
                        }
                    }
                ) {
                    if (!logsExpanded) {
                        Text(
                            text = "默认折叠。扫描/连接/MTU/CCCD 等调试信息都在这里，排查问题时展开查看。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        logs.takeLast(12).forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        TextButton(onClick = { BleManager.clearLogs() }) {
                            Text("清空日志")
                        }
                    }
                }
            }
        }
    }
}

/** Pulsing status dot used in the device hero card. */
@Composable
private fun ConnectionDot(color: Color) {
    val transition = rememberInfiniteTransition()
    val pulse by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_400),
            repeatMode = RepeatMode.Reverse
        )
    )
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center
    ) {
        Spacer(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = pulse))
        )
    }
}

/** Battery percentage plus a thin rounded gauge. */
@Composable
private fun BatteryGauge(battery: Int?) {
    val percent = battery?.coerceIn(0, 100)
    val gaugeColor = when {
        percent == null -> MaterialTheme.colorScheme.onSurfaceVariant
        percent >= 50 -> OmiColors.success
        percent >= 20 -> OmiColors.warning
        else -> MaterialTheme.colorScheme.error
    }
    Column(horizontalAlignment = Alignment.End) {
        Text(
            text = percent?.let { "$it%" } ?: "—",
            style = MaterialTheme.typography.titleMedium,
            color = gaugeColor
        )
        Spacer(modifier = Modifier.height(5.dp))
        Box(
            modifier = Modifier
                .width(58.dp)
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(OmiColors.cardBorder)
        ) {
            if (percent != null && percent > 0) {
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth(percent / 100f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(gaugeColor)
                )
            }
        }
    }
}

private fun connectionColor(state: BleState): Color = when (state) {
    is BleState.Connected -> OmiColors.success
    is BleState.Scanning -> OmiColors.warning
    is BleState.Connecting -> OmiColors.accent
    is BleState.Error -> Color(0xFFFF7B7B)
    is BleState.Disconnected -> Color(0xFF8FA3BF)
}

private fun connectionText(state: BleState): String = when (state) {
    is BleState.Disconnected -> "未连接"
    is BleState.Scanning -> "扫描中…"
    is BleState.Connecting -> "正在连接…"
    is BleState.Connected -> "已连接"
    is BleState.Error -> "连接异常"
}

private fun connectionName(state: BleState): String = when (state) {
    is BleState.Connected -> state.deviceName.ifBlank { SettingsStore.deviceLabel }
    is BleState.Connecting -> state.deviceName.ifBlank { SettingsStore.deviceLabel }
    is BleState.Scanning -> SettingsStore.deviceLabel
    else -> SettingsStore.deviceLabel
}

private fun codecShortText(codec: Int?): String = when (codec) {
    null -> "—"
    20 -> "Opus 16k"
    else -> "编码 $codec"
}

private fun codecText(codec: Int?): String = when (codec) {
    null -> "—"
    20 -> "Opus 16 kHz 单声道（20）"
    else -> "非预期编码（$codec，期望 20）"
}

private fun permissionLabel(permission: String): String = when (permission) {
    Manifest.permission.BLUETOOTH_SCAN -> "附近的设备（BLE 扫描）"
    Manifest.permission.BLUETOOTH_CONNECT -> "附近的设备（BLE 连接）"
    Manifest.permission.ACCESS_FINE_LOCATION -> "精确位置（旧系统 BLE 扫描所需）"
    Manifest.permission.POST_NOTIFICATIONS -> "通知（前台录音通知与停止按钮）"
    else -> permission
}

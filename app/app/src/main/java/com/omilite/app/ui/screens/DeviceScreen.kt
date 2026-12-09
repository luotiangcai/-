package com.omilite.app.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.omilite.app.ble.BleManager
import com.omilite.app.ble.BleState
import com.omilite.app.core.AppPermissions
import com.omilite.app.core.SettingsStore
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.InfoRow
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatusBanner

/**
 * Device tab: scan/connect the Omi pendant, show the values read from the BLE services and explain
 * which runtime permissions are still missing.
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
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        permissionVersion += 1
    }

    val missingPermissions = remember(permissionVersion) { AppPermissions.missing(context) }
    val blePermissionGranted = remember(permissionVersion) { AppPermissions.hasBlePermissions(context) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp)
    ) {
        ScreenHeader("设备", "扫描并连接 Omi 吊坠，查看固件、电量与音频编码")

        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionCard("连接状态") {
                InfoRow("状态", connectionText(bleState))
                InfoRow("设备名称", connectionName(bleState))
                InfoRow("固件版本", deviceInfo.firmware.ifBlank { "—" })
                InfoRow("型号", deviceInfo.model.ifBlank { "—" })
                InfoRow("硬件版本", deviceInfo.hardware.ifBlank { "—" })
                InfoRow("厂商", deviceInfo.manufacturer.ifBlank { "—" })
                InfoRow("电量", battery?.let { "$it%" } ?: "—")
                InfoRow("音频编码", codecText(codec))
                Spacer(modifier = Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { BleManager.ensureConnected() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("扫描并连接")
                    }
                    OutlinedButton(
                        onClick = { BleManager.disconnect() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("断开")
                    }
                }
                val currentState = bleState
                if (currentState is BleState.Error) {
                    Spacer(modifier = Modifier.height(8.dp))
                    StatusBanner(currentState.message, BannerTone.ERROR)
                }
                if (currentState is BleState.Scanning) {
                    Spacer(modifier = Modifier.height(8.dp))
                    StatusBanner("正在扫描附近广播名称或服务 UUID 匹配 Omi 的设备…", BannerTone.INFO)
                }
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
                        Text(
                            text = "· " + permissionLabel(permission),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(onClick = {
                        val requested = AppPermissions.allPermissions().toTypedArray()
                        if (requested.isNotEmpty()) permissionLauncher.launch(requested)
                    }) {
                        Text("去授权")
                    }
                }
                if (!blePermissionGranted) {
                    Spacer(modifier = Modifier.height(8.dp))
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
                SectionCard("调试日志") {
                    logs.takeLast(8).forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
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

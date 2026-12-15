package com.omilite.app.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omilite.app.ble.BleManager
import com.omilite.app.ble.BleState
import com.omilite.app.core.AppPermissions
import com.omilite.app.core.Format
import com.omilite.app.core.SettingsStore
import com.omilite.app.repo.RecordingRepository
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
import kotlinx.coroutines.delay

/**
 * "设备" tab: Omi pendant connection + the recording controls that used to live on their own
 * "录音" tab.
 *
 * Layout: connection hero card (status dot, device identity, battery gauge, connect/disconnect),
 * then the big circular record/stop button with timer, frame/lost/pending chips and upload state,
 * then the original device info / permission / usage / debug-log cards. Every original BLE control
 * and notice is preserved; the frame-stats and local-queue sections are moved over from the old
 * RecordScreen. "今日" and "总结" are read-only pages fed by the Yuyin server.
 */
@Composable
fun DeviceScreen() {
    val context = LocalContext.current
    val bleState by BleManager.state.collectAsState()
    val deviceInfo by BleManager.deviceInfo.collectAsState()
    val battery by BleManager.battery.collectAsState()
    val codec by BleManager.codec.collectAsState()
    val logs by BleManager.logs.collectAsState()
    val repositoryState by RecordingRepository.state.collectAsState()
    val pendingStats by RecordingRepository.pending.collectAsState()

    var permissionVersion by remember { mutableStateOf(0) }
    var logsExpanded by remember { mutableStateOf(false) }
    var statsExpanded by remember { mutableStateOf(false) }
    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    var stalled by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        permissionVersion += 1
    }

    val missingPermissions = remember(permissionVersion) { AppPermissions.missing(context) }
    val blePermissionGranted = remember(permissionVersion) { AppPermissions.hasBlePermissions(context) }
    val notificationPermissionGranted = remember(permissionVersion) {
        AppPermissions.hasNotificationPermission(context)
    }
    val statusColor = connectionColor(bleState)

    // Recording state derived from the shared repository, same rules as the old RecordScreen.
    val connected = bleState is BleState.Connected
    val isRecording = repositoryState.recording
    val elapsedMs = if (isRecording && repositoryState.startedAtMillis > 0L) {
        (nowMillis - repositoryState.startedAtMillis).coerceAtLeast(0L)
    } else {
        0L
    }
    val canStart = connected && blePermissionGranted && !isRecording && !repositoryState.serviceRunning

    // One second ticker for the recording duration; cancelled automatically when recording ends.
    LaunchedEffect(repositoryState.recording) {
        if (repositoryState.recording) {
            while (true) {
                nowMillis = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }

    // "No audio for 5 seconds while recording and connected" watchdog (restarts on every frame).
    LaunchedEffect(isRecording, connected, repositoryState.framesReceived) {
        stalled = false
        if (isRecording && connected) {
            delay(5000L)
            stalled = true
        }
    }

    // Recompute the on-disk queue counters whenever this tab is opened.
    LaunchedEffect(Unit) {
        RecordingRepository.refreshPendingInfo(context)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 20.dp)
    ) {
        ScreenHeader("设备", "Omi 吊坠、蓝牙连接与录音控制")

        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ---------------------------------------------------------------- connection hero card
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

            // ---------------------------------------------------------------- recording controls
            Text(
                text = "录音控制",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp)
            )

            if (isRecording && (!connected || stalled)) {
                StatusBanner(
                    if (!connected) {
                        "蓝牙已断开，无法接收新音频。请检查吊坠连接。"
                    } else {
                        "已连续 5 秒未收到音频帧，请检查吊坠和蓝牙。"
                    },
                    BannerTone.ERROR
                )
            }

            DeviceRecordHeroCard(
                stalled = stalled,
                isRecording = isRecording,
                startEnabled = canStart,
                elapsedMs = elapsedMs,
                connected = connected,
                uploadState = repositoryState.uploadState,
                uploadDetail = repositoryState.uploadDetail,
                onToggle = {
                    if (isRecording) {
                        RecordingRepository.stopRecording(context)
                    } else {
                        RecordingRepository.startRecording(context)
                    }
                }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatChip(
                    label = "已收帧数",
                    value = Format.count(repositoryState.framesReceived),
                    modifier = Modifier.weight(1f)
                )
                StatChip(
                    label = "丢包",
                    value = Format.count(repositoryState.packetsLost),
                    modifier = Modifier.weight(1f),
                    valueColor = if (repositoryState.packetsLost > 0L) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatChip(
                    label = "待上传",
                    value = Format.count(repositoryState.pendingFrames),
                    modifier = Modifier.weight(1f),
                    valueColor = if (repositoryState.pendingFrames > 0L) {
                        OmiColors.warning
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
                StatChip(
                    label = "上传状态",
                    value = deviceUploadStateLabel(repositoryState.uploadState),
                    modifier = Modifier.weight(1f),
                    valueColor = deviceUploadStateColor(repositoryState.uploadState)
                )
            }

            if (!blePermissionGranted || !notificationPermissionGranted) {
                StatusBanner(
                    "蓝牙或通知权限未授权，录音可能无法启动或看不到前台通知。请在下方「权限」卡片授权。",
                    BannerTone.ERROR
                )
            }
            if (repositoryState.error.isNotBlank()) {
                StatusBanner(repositoryState.error, BannerTone.ERROR)
            }
            if (!SettingsStore.isConfigured) {
                StatusBanner(
                    "还没有配置 Yuyin 服务器：录音只保存在手机本地，可在「设置」页配置后补传。",
                    BannerTone.INFO
                )
            }

            TextButton(onClick = { statsExpanded = !statsExpanded }) {
                Text(if (statsExpanded) "收起技术详情" else "查看帧统计与会话信息")
            }
            if (statsExpanded) {
                SectionCard("实时统计") {
                    InfoRow("录音时长", Format.duration(elapsedMs))
                    InfoRow("已收帧数", Format.count(repositoryState.framesReceived))
                    InfoRow("坏分片", Format.count(repositoryState.malformedFragments))
                    InfoRow("丢弃帧", Format.count(repositoryState.droppedFrames))
                    InfoRow("已落盘帧", Format.count(repositoryState.totalFrames))
                    InfoRow("已确认帧", Format.count(repositoryState.ackedFrames))
                    if (repositoryState.serverSessionId.isNotBlank()) {
                        InfoRow("服务端会话", deviceShortId(repositoryState.serverSessionId))
                    }
                }
            }

            SectionCard("上传状态") {
                InfoRow(
                    label = "状态",
                    value = deviceUploadStateLabel(repositoryState.uploadState),
                    valueColor = deviceUploadStateColor(repositoryState.uploadState)
                )
                if (repositoryState.uploadDetail.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    StatusBanner(
                        repositoryState.uploadDetail,
                        deviceUploadStateTone(repositoryState.uploadState)
                    )
                }
                if (repositoryState.uploadState == RecordingRepository.UploadState.RETRYING) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "网络恢复后会自动重试；本地队列不会丢失。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            SectionCard("本地待上传队列") {
                InfoRow("未完成录音", "${pendingStats.sessions} 段")
                InfoRow("待上传帧", Format.count(pendingStats.frames))
                Spacer(modifier = Modifier.height(10.dp))
                SecondaryButton(
                    onClick = { RecordingRepository.uploadPending(context) },
                    enabled = pendingStats.frames > 0L && !isRecording && !repositoryState.serviceRunning,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("重试上传待处理队列")
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "服务端不可达时帧会保留在本地；恢复网络后点上面的按钮即可续传，" +
                        "上传完成的帧会从本地队列清理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // ---------------------------------------------------------------- device / permissions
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
                        "3. 连接成功后，在本页「录音控制」里点大圆按钮开始记录，再点一次停止；\n" +
                        "4. 没传完的录音会留在本地队列，可在「本地待上传队列」里重试上传。\n" +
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

/**
 * Recording hero card: big circular record/stop button (pulsing red rings while recording), large
 * monospace timer and a status line. Idle state uses the mint accent gradient, recording uses the
 * warm red one. Moved from the old RecordScreen; names are prefixed to keep the (still compiled but
 * unused) RecordScreen free of duplicate top-level declarations.
 */
@Composable
private fun DeviceRecordHeroCard(
    stalled: Boolean,
    isRecording: Boolean,
    startEnabled: Boolean,
    elapsedMs: Long,
    connected: Boolean,
    uploadState: RecordingRepository.UploadState,
    uploadDetail: String,
    onToggle: () -> Unit
) {
    val accentBrush = Brush.linearGradient(
        colors = listOf(OmiColors.accentSoft, MaterialTheme.colorScheme.primary)
    )
    val recordBrush = Brush.linearGradient(
        colors = listOf(OmiColors.recordRedSoft, OmiColors.recordRed)
    )
    val pulseTransition = rememberInfiniteTransition()
    val pulseA by pulseTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val pulseB by pulseTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_800, delayMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    val statusText = when {
        isRecording && !connected -> "连接中断 · 点按结束"
        isRecording && stalled -> "未收到新音频 · 点按结束"
        isRecording -> "录音中 · 点按停止"
        !connected -> "未连接吊坠 · 请先扫描并连接"
        !startEnabled -> "暂不可录音 · 请检查权限或等待上传结束"
        uploadState != RecordingRepository.UploadState.IDLE &&
            uploadState != RecordingRepository.UploadState.COMPLETE -> {
            "已连接 · " + deviceUploadStateLabel(uploadState)
        }
        else -> "已连接 · 轻点按钮开始记录"
    }
    val statusColor = when {
        isRecording -> OmiColors.recordRed
        connected -> OmiColors.success
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val timerColor = if (isRecording) OmiColors.recordRedSoft else MaterialTheme.colorScheme.onSurface
    val buttonEnabled = isRecording || startEnabled

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = OmiCardShape,
        colors = CardDefaults.cardColors(containerColor = OmiColors.cardBg),
        border = BorderStroke(1.dp, OmiColors.cardBorder)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(modifier = Modifier.size(166.dp), contentAlignment = Alignment.Center) {
                if (isRecording) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val ringBase = size.minDimension / 2f - 16.dp.toPx()
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val radiusA = ringBase + 20.dp.toPx() * pulseA
                        val radiusB = ringBase + 20.dp.toPx() * pulseB
                        drawCircle(
                            color = OmiColors.recordRed.copy(alpha = (1f - pulseA) * 0.42f),
                            radius = radiusA,
                            center = center,
                            style = Stroke(width = 2.dp.toPx())
                        )
                        drawCircle(
                            color = OmiColors.recordRed.copy(alpha = (1f - pulseB) * 0.42f),
                            radius = radiusB,
                            center = center,
                            style = Stroke(width = 2.dp.toPx())
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(112.dp)
                        .shadow(if (isRecording) 22.dp else 14.dp, CircleShape)
                        .clip(CircleShape)
                        .background(
                            brush = if (isRecording) {
                                recordBrush
                            } else if (startEnabled) {
                                accentBrush
                            } else {
                                Brush.linearGradient(listOf(OmiColors.cardBorder, OmiColors.chipBg))
                            }
                        )
                        .semantics { contentDescription = if (isRecording) "停止录音" else "开始录音" }
                        .clickable(enabled = buttonEnabled, onClick = onToggle),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(44.dp)) {
                        if (isRecording) {
                            drawRoundRect(
                                color = Color.White,
                                cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx())
                            )
                        } else {
                            val heights = listOf(.25f, .62f, 1f, .54f, .3f)
                            heights.forEachIndexed { i, height ->
                                val x = size.width * (i + .5f) / 5f
                                val y = size.height * height * .42f
                                drawLine(
                                    color = if (startEnabled) Color(0xFF08292A) else OmiColors.textSecondary,
                                    start = Offset(x, center.y - y),
                                    end = Offset(x, center.y + y),
                                    strokeWidth = 4.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = Format.duration(elapsedMs),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 38.sp,
                    lineHeight = 46.sp
                ),
                color = timerColor
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor,
                textAlign = TextAlign.Center
            )
            if (uploadDetail.isNotBlank() && isRecording) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = uploadDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            if (isRecording) DeviceFrameHistory()
            if (!isRecording && !buttonEnabled) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "录音期间请保持手机与吊坠连接",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/** Counts of received frames, never an estimate of microphone volume. */
@Composable
private fun DeviceFrameHistory() {
    var rates by remember { mutableStateOf(emptyList<Long>()) }
    LaunchedEffect(Unit) {
        var last = RecordingRepository.state.value.framesReceived
        while (true) {
            delay(1000)
            val now = RecordingRepository.state.value.framesReceived
            rates = (rates + (now - last).coerceAtLeast(0L)).takeLast(30)
            last = now
        }
    }
    Spacer(Modifier.height(16.dp))
    Canvas(Modifier.fillMaxWidth().height(32.dp)) {
        val step = size.width / 30
        val peak = (rates.maxOrNull() ?: 1L).coerceAtLeast(1L)
        repeat(30) { i ->
            val n = rates.getOrNull(i + rates.size - 30)
            val barHeight = (n ?: 0L).toFloat() / peak * (size.height - 4.dp.toPx())
            val x = (i + .5f) * step
            drawLine(
                color = when (n) {
                    null -> OmiColors.cardBorder
                    0L -> OmiColors.warning
                    else -> OmiColors.accent
                },
                start = Offset(x, size.height - 2.dp.toPx()),
                end = Offset(x, size.height - barHeight - 2.dp.toPx()),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        text = "接收速率  ·  ${rates.lastOrNull() ?: "—"} 帧/秒",
        style = MaterialTheme.typography.labelMedium,
        color = OmiColors.textSecondary
    )
}

private fun deviceUploadStateLabel(state: RecordingRepository.UploadState): String = when (state) {
    RecordingRepository.UploadState.IDLE -> "空闲"
    RecordingRepository.UploadState.LOCAL_ONLY -> "仅本地保存"
    RecordingRepository.UploadState.CREATING_SESSION -> "准备上传"
    RecordingRepository.UploadState.STREAMING -> "上传中"
    RecordingRepository.UploadState.FINISHING -> "等待服务端处理"
    RecordingRepository.UploadState.RETRYING -> "重试中"
    RecordingRepository.UploadState.COMPLETE -> "已完成"
    RecordingRepository.UploadState.FAILED -> "失败"
}

private fun deviceUploadStateTone(state: RecordingRepository.UploadState): BannerTone = when (state) {
    RecordingRepository.UploadState.COMPLETE -> BannerTone.SUCCESS
    RecordingRepository.UploadState.FAILED -> BannerTone.ERROR
    RecordingRepository.UploadState.RETRYING -> BannerTone.ERROR
    RecordingRepository.UploadState.LOCAL_ONLY -> BannerTone.INFO
    else -> BannerTone.INFO
}

@Composable
private fun deviceUploadStateColor(state: RecordingRepository.UploadState): Color = when (state) {
    RecordingRepository.UploadState.COMPLETE -> OmiColors.success
    RecordingRepository.UploadState.FAILED -> MaterialTheme.colorScheme.error
    RecordingRepository.UploadState.RETRYING -> OmiColors.warning
    RecordingRepository.UploadState.STREAMING,
    RecordingRepository.UploadState.CREATING_SESSION,
    RecordingRepository.UploadState.FINISHING -> OmiColors.accent
    else -> MaterialTheme.colorScheme.onSurface
}

private fun deviceShortId(id: String): String =
    if (id.length <= 13) id else id.substring(0, 8) + "…" + id.substring(id.length - 4)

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

package com.omilite.app.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SecondaryButton
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatChip
import com.omilite.app.ui.components.StatusBanner
import com.omilite.app.ui.theme.OmiCardShape
import com.omilite.app.ui.theme.OmiColors
import kotlinx.coroutines.delay

/**
 * Record tab: one big circular record/stop button, a large monospace timer, pulsing rings while
 * recording and the live frame/upload counters as compact chips. All the original controls and
 * notices (connection hint, permission warning, error banner, upload detail, local queue retry)
 * are still here, only re-laid-out.
 */
@Composable
fun RecordScreen(onConnect: () -> Unit) {
    val context = LocalContext.current
    val bleState by BleManager.state.collectAsState()
    val repositoryState by RecordingRepository.state.collectAsState()
    val pendingStats by RecordingRepository.pending.collectAsState()

    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }

    // One second ticker used for the recording duration; cancelled automatically when recording ends.
    LaunchedEffect(repositoryState.recording) {
        if (repositoryState.recording) {
            while (true) {
                nowMillis = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }

    val connected = bleState is BleState.Connected
    val blePermissionGranted = AppPermissions.hasBlePermissions(context)
    val isRecording = repositoryState.recording
    val elapsedMs = if (isRecording && repositoryState.startedAtMillis > 0L) {
        (nowMillis - repositoryState.startedAtMillis).coerceAtLeast(0L)
    } else {
        0L
    }
    val canStart = connected && blePermissionGranted && !isRecording && !repositoryState.serviceRunning
    var stalled by remember { mutableStateOf(false) }
    LaunchedEffect(isRecording, connected, repositoryState.framesReceived) {
        stalled = false
        if (isRecording && connected) {
            delay(5000L)
            stalled = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 20.dp)
    ) {
        ScreenHeader("录音", if (connected) "蓝牙已连接" else "吊坠未连接") {
            if (!connected || !blePermissionGranted) TextButton(onClick = onConnect) { Text("去连接") }
        }

        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isRecording && (!connected || stalled)) {
                StatusBanner(if (!connected) "蓝牙已断开，无法接收新音频。请检查吊坠连接。"
                    else "已连续 5 秒未收到音频帧，请检查吊坠和蓝牙。", BannerTone.ERROR)
            }
            RecordHeroCard(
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
                    value = uploadStateLabel(repositoryState.uploadState),
                    modifier = Modifier.weight(1f),
                    valueColor = uploadStateColor(repositoryState.uploadState)
                )
            }

            if (!blePermissionGranted || !AppPermissions.hasNotificationPermission(context)) {
                StatusBanner(
                    "蓝牙或通知权限未授权，录音可能无法启动或看不到前台通知。请到「设备」页授权。",
                    BannerTone.ERROR
                )
            }
            if (repositoryState.error.isNotBlank()) {
                StatusBanner(repositoryState.error, BannerTone.ERROR)
            }
            if (!SettingsStore.isConfigured) {
                StatusBanner(
                    "还没有配置后端服务器和 TOKEN：录音只保存在手机本地，可在「设置」页配置后补传。",
                    BannerTone.INFO
                )
            }

            var expanded by remember { mutableStateOf(false) }
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "收起技术详情" else "查看帧统计与会话信息")
            }
            if (expanded) SectionCard("实时统计") {
                InfoRow("录音时长", Format.duration(elapsedMs))
                InfoRow("已收帧数", Format.count(repositoryState.framesReceived))
                InfoRow("坏分片", Format.count(repositoryState.malformedFragments))
                InfoRow("丢弃帧", Format.count(repositoryState.droppedFrames))
                InfoRow("已落盘帧", Format.count(repositoryState.totalFrames))
                InfoRow("已确认帧", Format.count(repositoryState.ackedFrames))
                if (repositoryState.serverSessionId.isNotBlank()) {
                    InfoRow("服务端会话", shortId(repositoryState.serverSessionId))
                }
            }

            SectionCard("上传状态") {
                InfoRow(
                    label = "状态",
                    value = uploadStateLabel(repositoryState.uploadState),
                    valueColor = uploadStateColor(repositoryState.uploadState)
                )
                if (repositoryState.uploadDetail.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    StatusBanner(
                        repositoryState.uploadDetail,
                        uploadStateTone(repositoryState.uploadState)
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
                    text = "服务端不可达时帧会保留在本地；恢复网络后点上面的按钮即可续传" +
                        "（同一 session 从已确认帧继续）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Hero card: big circular record button (pulsing red rings while recording), large monospace timer
 * and a status line. Idle state uses the blue accent gradient, recording uses the warm red one.
 */
@Composable
private fun RecordHeroCard(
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
        !connected -> "未连接吊坠 · 请先到「设备」页连接"
        !startEnabled -> "暂不可录音 · 请检查权限或等待上传结束"
        uploadState != RecordingRepository.UploadState.IDLE &&
            uploadState != RecordingRepository.UploadState.COMPLETE -> {
            "已连接 · " + uploadStateLabel(uploadState)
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
                        drawRecordRing(pulseA, ringBase)
                        drawRecordRing(pulseB, ringBase)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(112.dp)
                        .shadow(if (isRecording) 22.dp else 14.dp, CircleShape)
                        .clip(CircleShape)
                        .background(brush = if (isRecording) recordBrush else if (startEnabled) accentBrush else Brush.linearGradient(listOf(OmiColors.cardBorder, OmiColors.chipBg)))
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
                                drawLine(if (startEnabled) Color(0xFF08292A) else OmiColors.textSecondary,
                                    Offset(x, center.y - y), Offset(x, center.y + y), 4.dp.toPx(),
                                    cap = androidx.compose.ui.graphics.StrokeCap.Round)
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
                    fontSize = 38.sp, lineHeight = 46.sp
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
            if (isRecording) FrameHistory()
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

/** One breathing ring behind the recording button. */
private fun DrawScope.drawRecordRing(progress: Float, baseRadius: Float) {
    val radius = baseRadius + 20.dp.toPx() * progress
    drawCircle(
        color = OmiColors.recordRed.copy(alpha = (1f - progress) * 0.42f),
        radius = radius,
        center = Offset(size.width / 2f, size.height / 2f),
        style = Stroke(width = 2.dp.toPx())
    )
}

private fun uploadStateLabel(state: RecordingRepository.UploadState): String = when (state) {
    RecordingRepository.UploadState.IDLE -> "空闲"
    RecordingRepository.UploadState.LOCAL_ONLY -> "仅本地保存"
    RecordingRepository.UploadState.CREATING_SESSION -> "创建服务端会话"
    RecordingRepository.UploadState.STREAMING -> "上传中"
    RecordingRepository.UploadState.FINISHING -> "等待服务端转写"
    RecordingRepository.UploadState.RETRYING -> "重试中"
    RecordingRepository.UploadState.COMPLETE -> "已完成"
    RecordingRepository.UploadState.FAILED -> "失败"
}

private fun uploadStateTone(state: RecordingRepository.UploadState): BannerTone = when (state) {
    RecordingRepository.UploadState.COMPLETE -> BannerTone.SUCCESS
    RecordingRepository.UploadState.FAILED -> BannerTone.ERROR
    RecordingRepository.UploadState.RETRYING -> BannerTone.ERROR
    RecordingRepository.UploadState.LOCAL_ONLY -> BannerTone.INFO
    else -> BannerTone.INFO
}

@Composable
private fun uploadStateColor(state: RecordingRepository.UploadState): Color = when (state) {
    RecordingRepository.UploadState.COMPLETE -> OmiColors.success
    RecordingRepository.UploadState.FAILED -> MaterialTheme.colorScheme.error
    RecordingRepository.UploadState.RETRYING -> OmiColors.warning
    RecordingRepository.UploadState.STREAMING,
    RecordingRepository.UploadState.CREATING_SESSION,
    RecordingRepository.UploadState.FINISHING -> OmiColors.accent
    else -> MaterialTheme.colorScheme.onSurface
}

private fun shortId(id: String): String =
    if (id.length <= 13) id else id.substring(0, 8) + "…" + id.substring(id.length - 4)

/** Counts of received frames, never an estimate of microphone volume. */
@Composable
private fun FrameHistory() {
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
            val height = (n ?: 0L).toFloat() / peak * (size.height - 4.dp.toPx())
            val x = (i + .5f) * step
            drawLine(when (n) {
                null -> OmiColors.cardBorder
                0L -> OmiColors.warning
                else -> OmiColors.accent
            }, Offset(x, size.height - 2.dp.toPx()), Offset(x, size.height - height - 2.dp.toPx()),
                strokeWidth = 3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
    Spacer(Modifier.height(6.dp))
    Text("接收速率  ·  ${rates.lastOrNull() ?: "—"} 帧/秒", style = MaterialTheme.typography.labelMedium,
        color = OmiColors.textSecondary)
}

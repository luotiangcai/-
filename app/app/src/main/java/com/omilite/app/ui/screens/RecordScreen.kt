package com.omilite.app.ui.screens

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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.omilite.app.core.Format
import com.omilite.app.core.SettingsStore
import com.omilite.app.repo.RecordingRepository
import com.omilite.app.ui.components.BannerTone
import com.omilite.app.ui.components.InfoRow
import com.omilite.app.ui.components.ScreenHeader
import com.omilite.app.ui.components.SectionCard
import com.omilite.app.ui.components.StatusBanner
import kotlinx.coroutines.delay

/**
 * Record tab: start/stop the foreground recording service and show live counters plus the current
 * upload state. A local queue left behind by an earlier failed upload can be retried from here.
 */
@Composable
fun RecordScreen() {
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
    val blePermissionGranted = remember { AppPermissions.hasBlePermissions(context) }
    val isRecording = repositoryState.recording
    val elapsedMs = if (isRecording && repositoryState.startedAtMillis > 0L) {
        (nowMillis - repositoryState.startedAtMillis).coerceAtLeast(0L)
    } else {
        0L
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp)
    ) {
        ScreenHeader("录音", "从 Omi 吊坠接收 Opus 帧，本地落盘并上传到自建后端")

        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!connected) {
                StatusBanner(
                    "尚未连接吊坠：请先到「设备」页扫描并连接，开始录音按钮才会可用。",
                    BannerTone.INFO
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

            SectionCard("录音控制") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { RecordingRepository.startRecording(context) },
                        enabled = !isRecording && connected && blePermissionGranted,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("开始录音")
                    }
                    OutlinedButton(
                        onClick = { RecordingRepository.stopRecording(context) },
                        enabled = isRecording,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("停止录音")
                    }
                }
                if (isRecording) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(
                            text = "正在记录，退出 App 不会中断录音。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            SectionCard("实时统计") {
                InfoRow("录音时长", Format.duration(elapsedMs))
                InfoRow("已收帧数", Format.count(repositoryState.framesReceived))
                InfoRow("丢包数", Format.count(repositoryState.packetsLost))
                InfoRow("丢弃帧", Format.count(repositoryState.droppedFrames))
                InfoRow("坏分片", Format.count(repositoryState.malformedFragments))
                InfoRow("已落盘帧", Format.count(repositoryState.totalFrames))
                InfoRow("待上传帧", Format.count(repositoryState.pendingFrames))
                if (repositoryState.serverSessionId.isNotBlank()) {
                    InfoRow("服务端会话", shortId(repositoryState.serverSessionId))
                }
            }

            SectionCard("上传状态") {
                InfoRow("状态", uploadStateLabel(repositoryState.uploadState))
                if (repositoryState.uploadDetail.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    StatusBanner(repositoryState.uploadDetail, uploadStateTone(repositoryState.uploadState))
                }
                if (repositoryState.uploadState == RecordingRepository.UploadState.RETRYING) {
                    Spacer(modifier = Modifier.height(6.dp))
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
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { RecordingRepository.uploadPending(context) },
                    enabled = pendingStats.frames > 0L && !isRecording && !repositoryState.serviceRunning,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("重试上传待处理队列")
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "服务端不可达时帧会保留在本地；恢复网络后点上面的按钮即可续传（同一 session 从已确认帧继续）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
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

private fun shortId(id: String): String =
    if (id.length <= 13) id else id.substring(0, 8) + "…" + id.substring(id.length - 4)

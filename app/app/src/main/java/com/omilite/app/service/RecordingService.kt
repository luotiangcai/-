package com.omilite.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.omilite.app.MainActivity
import com.omilite.app.R
import com.omilite.app.audio.FrameAssembler
import com.omilite.app.ble.BleManager
import com.omilite.app.ble.BleState
import com.omilite.app.core.AppPermissions
import com.omilite.app.core.Format
import com.omilite.app.core.NotificationHelper
import com.omilite.app.core.SettingsStore
import com.omilite.app.network.BackendClient
import com.omilite.app.network.BackendException
import com.omilite.app.repo.RecordingRepository
import com.omilite.app.repo.RecordingRepository.UploadState
import com.omilite.app.storage.FrameStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Foreground service that owns one recording.
 *
 * Responsibilities:
 *  - collect BLE audio notifications (delivered by [BleManager]) and feed them into a
 *    [FrameAssembler] on a background coroutine,
 *  - append completed Opus frames to a [FrameStore] append-only queue on disk,
 *  - stream those frames to the backend WebSocket (`2B LE seq + frame`) with exponential backoff,
 *    keep the session id across reconnects so the upload continues where it stopped,
 *  - after the user stops recording, send `{"type":"end"}`, use the server ack's `last_seq` as the
 *    exact "frames really persisted" watermark, then call `/sessions/{id}/end` so the server
 *    transcribes the audio,
 *  - show an ongoing notification and hold a partial wake lock while recording.
 *
 * The UI talks to the service only through [RecordingRepository] (state flow + start/stop commands)
 * and the service talks to it through the same singleton, which keeps both sides loosely coupled.
 */
class RecordingService : Service() {

    companion object {
        const val ACTION_START = "com.omilite.app.action.START_RECORDING"
        const val ACTION_STOP = "com.omilite.app.action.STOP_RECORDING"
        const val ACTION_UPLOAD_PENDING = "com.omilite.app.action.UPLOAD_PENDING"

        private const val NOTIFICATION_ID = 0x0A11
        private const val FRAME_POLL_MS = 150L
        private const val STATS_TICK_MS = 500L
        private const val MIN_STATS_INTERVAL_MS = 250L
        private const val ACK_TIMEOUT_MS = 15_000L
        private const val SOCKET_CLOSE_TIMEOUT_MS = 3_000L
        private const val LIVE_STOP_DEADLINE_MS = 300_000L
        private const val PENDING_STORE_DEADLINE_MS = 300_000L
        private const val INITIAL_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val WAKE_LOCK_TAG = "omi-lite:recording"
        private const val MAX_WAKE_LOCK_MS = 6L * 60L * 60L * 1000L
        // PendingIntent flag constants are not compile-time constants for `const val`, so use a
        // plain val in the companion object.
        private val PENDING_INTENT_FLAGS =
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var store: FrameStore? = null
    private var assembler: FrameAssembler? = null
    private var collectorJob: Job? = null
    private var statsJob: Job? = null
    private var uploadJob: Job? = null
    private var pendingJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var recording = false

    @Volatile
    private var stopRequested = false

    @Volatile
    private var foregroundStarted = false

    @Volatile
    private var finalizing = false

    private var startedAtMillis = 0L
    private var lastStatsAtMillis = 0L

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannel(this)
        RecordingRepository.onServiceRunning(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val connectType = AppPermissions.hasBlePermissions(this)
                ensureForeground(connectDeviceType = connectType)
                startRecording()
            }
            ACTION_UPLOAD_PENDING -> {
                ensureForeground(connectDeviceType = false)
                startPendingUpload()
            }
            ACTION_STOP -> stopRecordingAndFinalize()
            else -> {
                // 系统重启服务（START_STICKY，intent 为 null）或未知 action：
                // 如果有被中断/未上传的本地录音，先把它补传完，别让录音“消失”。
                ensureForeground(connectDeviceType = false)
                val pendingFrames = try {
                    FrameStore.pendingStats(this).frames
                } catch (e: Exception) {
                    0L
                }
                if (pendingFrames > 0L) {
                    startPendingUpload()
                } else {
                    finishAndStop()
                }
            }
        }
        // 进程被杀后由系统尽量重启服务；配合 onTaskRemoved 让录音不因划掉最近任务而中断。
        return Service.START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 从最近任务划掉应用时：不要停止录音/上传；服务保持前台运行。
        // 若系统仍把它杀掉，START_STICKY 会在进程/服务重启后走 else 分支自动补传本地队列。
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        recording = false
        stopRequested = true
        collectorJob?.cancel()
        statsJob?.cancel()
        uploadJob?.cancel()
        pendingJob?.cancel()
        collectorJob = null
        statsJob = null
        uploadJob = null
        pendingJob = null
        try {
            assembler?.flush()
        } catch (e: Exception) {
            // Ignore: the store may already be closed.
        }
        try {
            BleManager.stopRecordingSession()
        } catch (e: Exception) {
            // Ignore.
        }
        releaseWakeLock()
        commitAndClose()
        RecordingRepository.onServiceRunning(false)
        scope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- recording loop

    private fun startRecording() {
        if (!foregroundStarted) return
        if (recording) {
            updateNotification()
            return
        }
        if (!AppPermissions.hasBlePermissions(this)) {
            RecordingRepository.setError("缺少蓝牙权限，无法录音。请到「设备」页授权。")
            finishAndStop()
            return
        }

        // A previous upload may still be finishing; cancel it and keep its queue on disk for a retry.
        cancelOtherJobs()

        val frameStore = try {
            FrameStore.create(
                context = this,
                deviceName = SettingsStore.deviceLabel,
                firmware = BleManager.deviceInfo.value.firmware,
                uploadWanted = SettingsStore.uploadEnabled
            )
        } catch (e: Exception) {
            null
        }
        if (frameStore == null) {
            RecordingRepository.setError("无法创建本地录音队列（存储空间不足？）")
            finishAndStop()
            return
        }

        store = frameStore
        recording = true
        stopRequested = false
        finalizing = false
        lastStatsAtMillis = 0L
        startedAtMillis = System.currentTimeMillis()
        acquireWakeLock()

        RecordingRepository.onRecordingStarted(startedAtMillis)
        RecordingRepository.onServerSession("")

        val frameAssembler = FrameAssembler { frame ->
            val target = store
            if (target != null && target.append(frame)) {
                publishStats(force = false)
            }
        }
        assembler = frameAssembler

        collectorJob = scope.launch {
            try {
                BleManager.audioFlow.collect { payload ->
                    assembler?.feed(payload)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RecordingRepository.setError("音频接收异常：${e.message ?: e.javaClass.simpleName}")
            }
        }

        BleManager.clearAudioQueue()
        BleManager.startRecordingSession()

        statsJob = scope.launch {
            while (isActive) {
                delay(STATS_TICK_MS)
                publishStats(force = true)
                updateNotification()
            }
        }

        uploadJob = scope.launch { runLiveUpload(frameStore) }

        publishStats(force = true)
        updateNotification()
    }

    private fun stopRecordingAndFinalize() {
        if (recording) {
            // Flush before clearing the flag so the uploader sees the very last frame.
            try {
                assembler?.flush()
            } catch (e: Exception) {
                // Ignore.
            }
            recording = false
            stopRequested = true
            collectorJob?.cancel()
            collectorJob = null
            statsJob?.cancel()
            statsJob = null
            try {
                BleManager.stopRecordingSession()
            } catch (e: Exception) {
                // Ignore.
            }
            try {
                store?.markActive(false)
            } catch (e: Exception) {
                // Ignore.
            }
            publishStats(force = true)
            RecordingRepository.onRecordingStopped()
            updateNotification("正在收尾上传…")
            if (uploadJob == null) {
                finishAndStop()
            }
            return
        }
        // Not recording any more: stop after the uploader has finished (if one is running).
        if (uploadJob == null && pendingJob == null) {
            finishAndStop()
        } else {
            updateNotification()
        }
    }

    // ---------------------------------------------------------------- uploader

    /**
     * Live upload loop. Streams frames while the recording is running, then finalises the session and
     * stops the service. Network errors are retried with exponential backoff; after the user stops
     * recording there is an overall deadline, after which the on-disk queue is kept for [retry][ACTION_UPLOAD_PENDING].
     */
    private suspend fun runLiveUpload(frameStore: FrameStore) = withContext(Dispatchers.IO) {
        val configured = SettingsStore.isConfigured
        if (!SettingsStore.uploadEnabled || !configured) {
            val reason = if (!SettingsStore.uploadEnabled) {
                "上传已关闭，本次录音只保存在本地"
            } else {
                "未配置服务器或 TOKEN，本次录音只保存在本地"
            }
            RecordingRepository.onUploadState(UploadState.LOCAL_ONLY, reason)
            updateNotification(reason)
            waitForRecordingStop()
            commitAndClose()
            RecordingRepository.refreshPendingInfo(this@RecordingService)
            finishAndStop()
            return@withContext
        }

        val backend = BackendClient(SettingsStore.normalizedServerUrl(), SettingsStore.token)
        var sessionId: String? = frameStore.serverSessionId
        var backoffMs = INITIAL_BACKOFF_MS
        var stopDeadline = Long.MAX_VALUE

        while (isActive) {
            if (!recording && stopDeadline == Long.MAX_VALUE) {
                stopDeadline = System.currentTimeMillis() + LIVE_STOP_DEADLINE_MS
            }
            try {
                var currentSession = sessionId
                if (currentSession == null) {
                    RecordingRepository.onUploadState(UploadState.CREATING_SESSION, "创建服务端会话…")
                    updateNotification()
                    val created = backend.createSession(SettingsStore.deviceLabel, frameStore.firmware)
                    frameStore.markServerSession(created.sessionId)
                    RecordingRepository.onServerSession(created.sessionId)
                    sessionId = created.sessionId
                    currentSession = created.sessionId
                }
                val sessionForSocket = currentSession ?: throw IOException("服务端会话创建失败")

                RecordingRepository.onUploadState(UploadState.STREAMING, "上传音频帧…")
                val ackedAll = streamFrames(backend, frameStore, sessionForSocket, live = true)
                if (!ackedAll) {
                    throw IOException(
                        "服务端未确认全部帧（${frameStore.ackedFrames}/${frameStore.totalFrames}）"
                    )
                }

                RecordingRepository.onUploadState(UploadState.FINISHING, "已上传，等待服务端转写…")
                updateNotification()
                val ended = try {
                    backend.endSession(sessionForSocket)
                } catch (e: Exception) {
                    null
                }
                val detail = if (ended != null && ended.status == "failed") {
                    "上传完成，但服务端转写失败，可在「记录」页打开详情重试"
                } else {
                    "录音已上传，可在「记录」页查看"
                }
                RecordingRepository.onUploadState(UploadState.COMPLETE, detail)
                try {
                    frameStore.markActive(false)
                    frameStore.delete()
                } catch (e: Exception) {
                    // Ignore: the queue will simply be shown as pending again.
                }
                RecordingRepository.refreshPendingInfo(this@RecordingService)
                finishAndStop()
                return@withContext
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = friendlyError(e)
                RecordingRepository.onUploadState(UploadState.RETRYING, message)
                updateNotification(message)
                if (!recording && System.currentTimeMillis() > stopDeadline) {
                    RecordingRepository.onUploadState(
                        UploadState.FAILED,
                        "上传未完成，本地队列已保留，可在录音页重试"
                    )
                    commitAndClose()
                    RecordingRepository.refreshPendingInfo(this@RecordingService)
                    finishAndStop()
                    return@withContext
                }
                delay(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
    }

    /**
     * Streams every not yet acknowledged frame through one WebSocket connection.
     *
     * [live] = true keeps the socket open while the recording continues and returns only after the
     * user stopped recording and the server acknowledged the end marker. [live] = false (resuming a
     * finished queue) streams the remaining frames and returns immediately.
     *
     * The frame sequence is the app-side frame index, which starts at 0 for every recording. When the
     * socket drops mid-upload the next connection simply resends from the last acknowledged frame.
     */
    private suspend fun streamFrames(
        backend: BackendClient,
        frameStore: FrameStore,
        sessionId: String,
        live: Boolean
    ): Boolean {
        val socket = backend.openAudioSocket(sessionId)
        var ackedAll = false
        try {
            var sent = frameStore.ackedFrames
            while (true) {
                val total = frameStore.totalFrames
                while (sent < total) {
                    val frame = frameStore.readFrame(sent)
                    if (frame == null) throw IOException("读取本地第 $sent 帧失败")
                    if (!socket.sendFrame(sent, frame)) throw IOException("WebSocket 发送失败（第 $sent 帧）")
                    sent++
                    if (sent % 200L == 0L) yield()
                }
                if (!live || (!recording && sent >= frameStore.totalFrames)) break
                delay(FRAME_POLL_MS)
            }

            if (!socket.sendEnd()) throw IOException("发送结束标记失败")
            val ack = socket.awaitAck(ACK_TIMEOUT_MS) ?: throw IOException("等待服务端确认超时")
            if (ack.lastSeq >= 0L) {
                frameStore.updateAcked(ack.lastSeq + 1L)
            }
            socket.awaitClosed(SOCKET_CLOSE_TIMEOUT_MS)
            ackedAll = frameStore.ackedFrames >= frameStore.totalFrames
            publishStats(force = true)
        } finally {
            socket.close()
        }
        return ackedAll
    }

    /**
     * Uploads the on-disk queues left behind by earlier failed/crashed uploads, oldest first.
     * Each queue gets its own deadline; queues that still fail stay on disk for the next attempt.
     */
    private fun startPendingUpload() {
        if (!foregroundStarted) return
        if (recording || uploadJob != null || pendingJob != null) {
            updateNotification()
            return
        }
        if (!SettingsStore.isConfigured) {
            RecordingRepository.onUploadState(UploadState.FAILED, "未配置服务器或 TOKEN，无法上传")
            finishAndStop()
            return
        }
        updateNotification("正在补传本地队列…")
        pendingJob = scope.launch { runPendingUpload() }
    }

    private suspend fun runPendingUpload() = withContext(Dispatchers.IO) {
        val backend = BackendClient(SettingsStore.normalizedServerUrl(), SettingsStore.token)
        val stores = try {
            FrameStore.listPending(this@RecordingService)
        } catch (e: Exception) {
            emptyList()
        }
        if (stores.isEmpty()) {
            RecordingRepository.onUploadState(UploadState.COMPLETE, "没有待上传的录音")
            RecordingRepository.refreshPendingInfo(this@RecordingService)
            finishAndStop()
            return@withContext
        }

        var succeeded = 0
        var failed = 0
        for (item in stores) {
            var finished = false
            try {
                val sessionId = item.serverSessionId ?: backend
                    .createSession(item.deviceName, item.firmware)
                    .sessionId
                    .also { created -> item.markServerSession(created) }
                RecordingRepository.onUploadState(
                    UploadState.STREAMING,
                    "补传 ${succeeded + failed + 1}/${stores.size}…"
                )
                updateNotification()
                val ackedAll = withTimeoutOrNull(PENDING_STORE_DEADLINE_MS) {
                    streamFrames(backend, item, sessionId, live = false)
                } ?: false
                if (ackedAll) {
                    try {
                        backend.endSession(sessionId)
                    } catch (e: Exception) {
                        // The end marker already triggered transcription server side; ignore.
                    }
                    item.markActive(false)
                    item.delete()
                    succeeded++
                    finished = true
                }
            } catch (e: CancellationException) {
                try {
                    item.markActive(false)
                    item.close()
                } catch (ignored: Exception) {
                    // Ignore.
                }
                throw e
            } catch (e: Exception) {
                // Fall through: the queue stays on disk for the next retry.
            }
            if (!finished) {
                failed++
                try {
                    item.markActive(false)
                    item.close()
                } catch (e: Exception) {
                    // Ignore.
                }
            }
            RecordingRepository.refreshPendingInfo(this@RecordingService)
            updateNotification("补传：成功 $succeeded，失败 $failed")
        }

        val detail = buildString {
            append("补传完成：成功 ").append(succeeded).append(" 段")
            if (failed > 0) append("，失败 ").append(failed).append(" 段（本地保留）")
        }
        RecordingRepository.onUploadState(
            if (failed == 0) UploadState.COMPLETE else UploadState.FAILED,
            detail
        )
        finishAndStop()
    }

    // ---------------------------------------------------------------- helpers

    private suspend fun waitForRecordingStop() {
        while (recording) {
            delay(250L)
        }
    }

    private fun publishStats(force: Boolean) {
        val frameStore = store ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastStatsAtMillis < MIN_STATS_INTERVAL_MS) return
        lastStatsAtMillis = now
        val frameAssembler = assembler
        RecordingRepository.onStats(
            framesReceived = frameAssembler?.framesCompleted ?: 0L,
            packetsLost = frameAssembler?.packetsLost ?: 0L,
            malformedFragments = frameAssembler?.malformedFragments ?: 0L,
            droppedFrames = frameAssembler?.droppedFrames ?: 0L,
            totalFrames = frameStore.totalFrames,
            ackedFrames = frameStore.ackedFrames
        )
    }

    private fun cancelOtherJobs() {
        uploadJob?.cancel()
        uploadJob = null
        pendingJob?.cancel()
        pendingJob = null
        commitAndClose()
    }

    private fun commitAndClose() {
        val oldStore = store
        store = null
        assembler = null
        if (oldStore != null) {
            try {
                oldStore.markActive(false)
            } catch (e: Exception) {
                // Ignore.
            }
            try {
                oldStore.close()
            } catch (e: Exception) {
                // Ignore.
            }
        }
    }

    private fun finishAndStop() {
        synchronized(this) {
            if (finalizing) return
            finalizing = true
        }
        statsJob?.cancel()
        statsJob = null
        collectorJob?.cancel()
        collectorJob = null
        try {
            BleManager.stopRecordingSession()
        } catch (e: Exception) {
            // Ignore.
        }
        releaseWakeLock()
        commitAndClose()
        RecordingRepository.onServiceRunning(false)
        try {
            if (foregroundStarted) stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            // Ignore.
        }
        foregroundStarted = false
        stopSelf()
    }

    private fun ensureForeground(connectDeviceType: Boolean) {
        if (foregroundStarted) return
        val notification = buildNotification(notificationText())
        try {
            // Android 14+ enforces the foreground service types declared in the manifest, and the
            // type bitmask overload is available from API 29; older versions use the simple overload.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                if (connectDeviceType) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                }
                startForeground(NOTIFICATION_ID, notification, types)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foregroundStarted = true
        } catch (e: Exception) {
            RecordingRepository.setError("无法启动前台服务：${e.message ?: e.javaClass.simpleName}")
            finishAndStop()
        }
    }

    private fun updateNotification(text: String? = null) {
        if (!foregroundStarted) return
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            manager.notify(NOTIFICATION_ID, buildNotification(text ?: notificationText()))
        } catch (e: Exception) {
            // A notification failure must never interrupt a recording.
        }
    }

    private fun notificationText(): String {
        val frameStore = store
        if (recording) {
            val frames = assembler?.framesCompleted ?: 0L
            val pending = frameStore?.pendingFrames() ?: 0L
            val connected = BleManager.state.value is BleState.Connected
            val elapsed = if (startedAtMillis > 0L) {
                Format.duration(System.currentTimeMillis() - startedAtMillis)
            } else {
                "00:00"
            }
            val base = "记录中 $elapsed · 已收 ${Format.count(frames)} 帧 · 待上传 ${Format.count(pending)} 帧"
            return if (connected) base else "$base · 未连接"
        }
        return when (RecordingRepository.state.value.uploadState) {
            UploadState.CREATING_SESSION -> "创建上传会话…"
            UploadState.STREAMING -> {
                val pending = frameStore?.pendingFrames() ?: 0L
                "上传中 · 待上传 ${Format.count(pending)} 帧"
            }
            UploadState.FINISHING -> "服务端转写中…"
            UploadState.RETRYING -> "上传重试中：${RecordingRepository.state.value.uploadDetail}"
            UploadState.COMPLETE -> RecordingRepository.state.value.uploadDetail.ifBlank { "处理完成" }
            UploadState.LOCAL_ONLY -> "仅本地保存"
            UploadState.FAILED -> "上传未完成，本地队列已保留"
            UploadState.IDLE -> "Omi 录音服务运行中"
        }
    }

    private fun buildNotification(text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PENDING_INTENT_FLAGS
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PENDING_INTENT_FLAGS
        )
        val stopAction = Notification.Action.Builder(
            R.drawable.ic_notification,
            getString(R.string.notification_stop),
            stopIntent
        ).build()
        return Notification.Builder(this, NotificationHelper.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(stopAction)
            .build()
    }

    private fun friendlyError(error: Throwable): String = when (error) {
        is BackendException -> error.message ?: "后端错误"
        is UnknownHostException -> "无法解析服务器地址"
        is ConnectException -> "无法连接服务器（请检查地址和端口）"
        is SocketTimeoutException -> "连接服务器超时"
        else -> error.message ?: error.javaClass.simpleName
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        try {
            val manager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(MAX_WAKE_LOCK_MS)
            }
        } catch (e: Exception) {
            wakeLock = null
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        wakeLock = null
        try {
            if (lock.isHeld) lock.release()
        } catch (e: Exception) {
            // Ignore.
        }
    }
}

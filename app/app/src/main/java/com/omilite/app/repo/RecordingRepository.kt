package com.omilite.app.repo

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.omilite.app.service.RecordingService
import com.omilite.app.storage.FrameStore
import com.omilite.app.storage.PendingStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Process-wide bridge between [RecordingService] and the Compose UI.
 *
 * The service writes its live counters and upload state here; screens observe the flows. The same
 * object also starts/stops the service so screens never need to know the intent protocol.
 *
 * State survives Activity recreation because it is a singleton in the application process. If the
 * whole process is killed the foreground service dies with it and [FrameStore] recover-on-start
 * leaves the already recorded frames on disk for a later "重试上传".
 */
object RecordingRepository {

    /** What the uploader is doing right now. Shown on the recording screen and in the notification. */
    enum class UploadState {
        IDLE,
        LOCAL_ONLY,
        CREATING_SESSION,
        STREAMING,
        FINISHING,
        RETRYING,
        COMPLETE,
        FAILED
    }

    data class State(
        val recording: Boolean = false,
        val serviceRunning: Boolean = false,
        val startedAtMillis: Long = 0L,
        val framesReceived: Long = 0L,
        val packetsLost: Long = 0L,
        val malformedFragments: Long = 0L,
        val droppedFrames: Long = 0L,
        val totalFrames: Long = 0L,
        val ackedFrames: Long = 0L,
        val uploadState: UploadState = UploadState.IDLE,
        val uploadDetail: String = "",
        val serverSessionId: String = "",
        val error: String = ""
    ) {
        val pendingFrames: Long get() = (totalFrames - ackedFrames).coerceAtLeast(0L)
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _pending = MutableStateFlow(PendingStats(0, 0))

    /** Frames left on disk from finished (or failed) recordings, across all queue directories. */
    val pending: StateFlow<PendingStats> = _pending.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(context: Context) {
        refreshPendingInfo(context)
    }

    /** Recomputes the on-disk queue counters (cheap: reads meta.json files only). */
    fun refreshPendingInfo(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            val stats = try {
                FrameStore.pendingStats(appContext)
            } catch (e: Exception) {
                PendingStats(0, 0)
            }
            _pending.value = stats
        }
    }

    // ---------------------------------------------------------------- service callbacks

    fun onServiceRunning(running: Boolean) {
        _state.update { it.copy(serviceRunning = running) }
    }

    fun onRecordingStarted(startedAtMillis: Long) {
        _state.update {
            it.copy(
                recording = true,
                serviceRunning = true,
                startedAtMillis = startedAtMillis,
                framesReceived = 0L,
                packetsLost = 0L,
                malformedFragments = 0L,
                droppedFrames = 0L,
                totalFrames = 0L,
                ackedFrames = 0L,
                uploadState = UploadState.IDLE,
                uploadDetail = "",
                serverSessionId = "",
                error = ""
            )
        }
    }

    fun onRecordingStopped() {
        _state.update { it.copy(recording = false) }
    }

    fun onStats(
        framesReceived: Long,
        packetsLost: Long,
        malformedFragments: Long,
        droppedFrames: Long,
        totalFrames: Long,
        ackedFrames: Long
    ) {
        _state.update {
            it.copy(
                framesReceived = framesReceived,
                packetsLost = packetsLost,
                malformedFragments = malformedFragments,
                droppedFrames = droppedFrames,
                totalFrames = totalFrames,
                ackedFrames = ackedFrames
            )
        }
    }

    fun onUploadState(uploadState: UploadState, detail: String = "") {
        _state.update { it.copy(uploadState = uploadState, uploadDetail = detail) }
    }

    fun onServerSession(sessionId: String) {
        _state.update { it.copy(serverSessionId = sessionId) }
    }

    fun setError(message: String?) {
        _state.update { it.copy(error = message ?: "") }
    }

    fun clearError() {
        _state.update { it.copy(error = "") }
    }

    // ---------------------------------------------------------------- commands used by screens

    /** Starts the foreground recording service. Returns false when the system rejected the start. */
    fun startRecording(context: Context): Boolean {
        val intent = Intent(context, RecordingService::class.java)
            .setAction(RecordingService.ACTION_START)
        return try {
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: Exception) {
            setError("无法启动录音服务：${e.message ?: e.javaClass.simpleName}")
            false
        }
    }

    /** Asks the running service to stop recording and finalise the upload in the background. */
    fun stopRecording(context: Context): Boolean {
        val intent = Intent(context, RecordingService::class.java)
            .setAction(RecordingService.ACTION_STOP)
        return try {
            context.startService(intent)
            true
        } catch (e: Exception) {
            // startService can be refused when the app is in the background on Android 12+; the UI
            // only calls this while visible, but fall back to stopService to never leave a stuck state.
            val stopped = try {
                context.stopService(Intent(context, RecordingService::class.java))
            } catch (ignored: Exception) {
                false
            }
            _state.update { it.copy(recording = false) }
            if (!stopped) setError("无法停止录音服务：${e.message ?: e.javaClass.simpleName}")
            stopped
        }
    }

    /** Retries the on-disk queues left behind by earlier failed uploads. */
    fun uploadPending(context: Context): Boolean {
        val intent = Intent(context, RecordingService::class.java)
            .setAction(RecordingService.ACTION_UPLOAD_PENDING)
        return try {
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: Exception) {
            setError("无法启动补传服务：${e.message ?: e.javaClass.simpleName}")
            false
        }
    }
}

package com.omilite.app

import android.app.Application
import com.omilite.app.ble.BleManager
import com.omilite.app.core.NotificationHelper
import com.omilite.app.core.SettingsStore
import com.omilite.app.repo.RecordingRepository
import com.omilite.app.storage.FrameStore

/**
 * Application entry point. Initialises the process-wide singletons (settings, BLE,
 * repository) and recovers frame queues that were interrupted by a crash or a process kill.
 */
class OmiLiteApp : Application() {

    override fun onCreate() {
        super.onCreate()
        SettingsStore.init(this)
        RecordingRepository.init(this)
        BleManager.init(this)
        NotificationHelper.ensureChannel(this)
        try {
            // A recording that was interrupted by a crash leaves {"active": true} behind.
            FrameStore.recoverStale(this)
            RecordingRepository.refreshPendingInfo(this)
        } catch (e: Exception) {
            // Never crash the app because of a damaged local queue.
        }
        try {
            // 上次录音没传完（被划掉/崩溃/断网）：打开 App 时自动补传到服务器，
            // 否则这些录音只躺在本地队列里，界面上看起来就像“不见了”。
            if (SettingsStore.isConfigured && FrameStore.pendingStats(this).frames > 0L) {
                RecordingRepository.uploadPending(this)
            }
        } catch (e: Exception) {
            // 后台启动限制等失败不致命：录音页里仍有手动“重试上传待处理队列”入口。
        }
    }
}

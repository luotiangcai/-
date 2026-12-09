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
    }
}

package com.omilite.app.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import com.omilite.app.core.AppPermissions
import com.omilite.app.core.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Process-wide BLE entry point used by both the Device screen and [com.omilite.app.service.RecordingService].
 *
 * It owns the single [OmiBleClient] instance, mirrors its state into StateFlows for Compose, keeps a
 * bounded audio channel for the recorder, and implements the exponential-backoff reconnect loop that
 * runs while a recording session is active.
 */
object BleManager {

    private const val MIN_BACKOFF_MS = 1_000L
    private const val MAX_BACKOFF_MS = 30_000L
    private const val AUDIO_BUFFER = 4096

    private lateinit var appContext: Context
    private var client: OmiBleClient? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow<BleState>(BleState.Disconnected)
    val state: StateFlow<BleState> get() = _state

    private val _deviceInfo = MutableStateFlow(DeviceInfo())
    val deviceInfo: StateFlow<DeviceInfo> get() = _deviceInfo

    private val _battery = MutableStateFlow<Int?>(null)
    val battery: StateFlow<Int?> get() = _battery

    private val _codec = MutableStateFlow<Int?>(null)
    val codec: StateFlow<Int?> get() = _codec

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> get() = _logs

    private val audioChannel = Channel<ByteArray>(capacity = AUDIO_BUFFER)
    val audioFlow: Flow<ByteArray> = audioChannel.receiveAsFlow()

    private var recordingMode = false
    private var reconnectJob: Job? = null
    private var backoffMs = MIN_BACKOFF_MS
    private var lastDevice: BluetoothDevice? = null
    private var notifiedMissingPermission = false

    fun init(context: Context) {
        if (client != null) return
        appContext = context.applicationContext
        client = OmiBleClient(appContext, listener)
    }

    // ---------------------------------------------------------------- operations used by the UI

    /** Triggered by the Device screen "扫描并连接" button. */
    fun ensureConnected() {
        val bluetoothClient = client ?: return
        if (!AppPermissions.hasBlePermissions(appContext)) {
            _state.value = BleState.Error("缺少蓝牙权限，请先授予「附近的设备」权限")
            return
        }
        val adapter = bluetoothAdapter()
        if (adapter == null) {
            _state.value = BleState.Error("此设备不支持蓝牙")
            return
        }
        if (!adapter.isEnabled) {
            _state.value = BleState.Error("手机蓝牙未开启，请先打开蓝牙")
            return
        }
        val current = _state.value
        if (current is BleState.Connected || current is BleState.Connecting || current is BleState.Scanning) return
        val savedAddress = SettingsStore.lastDeviceAddress
        val savedDevice = lastDevice ?: runCatching { adapter.getRemoteDevice(savedAddress) }.getOrNull()
        if (savedDevice != null && savedAddress.isNotBlank()) {
            lastDevice = savedDevice
            bluetoothClient.connect(savedDevice)
        } else {
            bluetoothClient.startScan()
        }
    }

    fun disconnect() {
        recordingMode = false
        reconnectJob?.cancel()
        reconnectJob = null
        client?.disconnect()
        _state.value = BleState.Disconnected
    }

    fun connect(device: BluetoothDevice) {
        lastDevice = device
        runCatching { SettingsStore.lastDeviceAddress = device.address }
        client?.connect(device)
    }

    // ---------------------------------------------------------------- operations used by the recording service

    /** Called when a recording starts: keeps the link alive and enables the audio notification stream. */
    fun startRecordingSession() {
        recordingMode = true
        notifiedMissingPermission = false
        backoffMs = MIN_BACKOFF_MS
        drainAudioQueue()
        if (!AppPermissions.hasBlePermissions(appContext)) {
            _state.value = BleState.Error("缺少蓝牙权限，无法录音")
            return
        }
        val current = _state.value
        if (current is BleState.Connected) {
            client?.setAudioStreamEnabled(true)
        } else {
            ensureConnected()
        }
    }

    /** Called when a recording stops: disables the audio stream and the reconnect loop (link is kept). */
    fun stopRecordingSession() {
        recordingMode = false
        reconnectJob?.cancel()
        reconnectJob = null
        client?.setAudioStreamEnabled(false)
    }

    /** Drops fragments that were buffered before the recorder started collecting. */
    fun clearAudioQueue() {
        drainAudioQueue()
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    /** Drops anything buffered in the audio channel (Channel has no clear(); drain it instead). */
    private fun drainAudioQueue() {
        while (!audioChannel.tryReceive().isFailure) {
            // Drop the fragment.
        }
    }

    // ---------------------------------------------------------------- internals

    private fun bluetoothAdapter(): BluetoothAdapter? {
        val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    private fun handleStateChanged(newState: BleState) {
        _state.value = newState
        if (!recordingMode) return
        when (newState) {
            is BleState.Connected -> {
                backoffMs = MIN_BACKOFF_MS
                client?.setAudioStreamEnabled(true)
            }
            is BleState.Disconnected, is BleState.Error -> scheduleReconnect()
            else -> {
                // Connecting / Scanning: nothing to do.
            }
        }
    }

    private fun scheduleReconnect() {
        if (!recordingMode) return
        if (reconnectJob?.isActive == true) return
        val delayMs = backoffMs
        backoffMs = (backoffMs * 2L).coerceAtMost(MAX_BACKOFF_MS)
        reconnectJob = scope.launch {
            delay(delayMs)
            if (!recordingMode) return@launch
            if (_state.value is BleState.Connected) return@launch
            log("自动重连中…")
            ensureConnected()
        }
    }

    private fun log(message: String) {
        _logs.value = (_logs.value + message).takeLast(40)
    }

    private val listener = object : OmiBleClient.Listener {

        override fun onStateChanged(state: BleState) {
            handleStateChanged(state)
        }

        override fun onDeviceFound(device: BluetoothDevice) {
            log("已发现设备，正在连接…")
            connect(device)
        }

        override fun onDeviceInfo(info: DeviceInfo) {
            _deviceInfo.value = info
        }

        override fun onCodec(code: Int?) {
            _codec.value = code
        }

        override fun onBattery(percent: Int) {
            _battery.value = percent
        }

        override fun onLog(message: String) {
            log(message)
        }

        override fun onAudioNotification(data: ByteArray) {
            val result = audioChannel.trySend(data)
            if (result.isFailure && !notifiedMissingPermission) {
                // Channel full: fragments are dropped. The reassembler counts the gap by packet number.
                log("音频缓冲已满，部分分片被丢弃")
            }
        }
    }
}

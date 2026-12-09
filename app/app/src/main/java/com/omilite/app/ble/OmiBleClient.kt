package com.omilite.app.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.omilite.app.core.OmiProtocol

/**
 * Thin wrapper around the platform BLE stack (no third-party library).
 *
 * Responsibilities:
 *  - scan for a device whose name is "Omi" (or that advertises the Omi audio service),
 *  - connect, request MTU 517 (falling back to the default MTU), discover services,
 *  - read the codec (expects 20 = Opus 16 kHz mono), battery and device information,
 *  - subscribe/disable the audio notification characteristic on demand,
 *  - forward raw audio notification payloads (3 byte header + Opus fragment) to the listener.
 *
 * All GATT operations are serialised on the main thread; audio notifications are forwarded directly
 * from the binder thread because they are high rate (about 100 per second).
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class OmiBleClient(private val context: Context, private val listener: Listener) {

    interface Listener {
        fun onStateChanged(state: BleState)
        fun onDeviceFound(device: BluetoothDevice)
        fun onDeviceInfo(info: DeviceInfo)
        fun onCodec(code: Int?)
        fun onBattery(percent: Int)
        fun onLog(message: String)
        fun onAudioNotification(data: ByteArray)
    }

    private companion object {
        const val SCAN_TIMEOUT_MS = 15_000L
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val DESCRIPTOR_RETRY_MS = 100L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private var scanning = false
    private var scanCallback: ScanCallback? = null
    private var scanTimeout: Runnable? = null
    private var connectTimeout: Runnable? = null

    private var gatt: BluetoothGatt? = null
    private var deviceName: String = OmiProtocol.DEVICE_NAME
    private var currentState: BleState = BleState.Disconnected
    private var intentionalDisconnect = false
    private var servicesReady = false

    private var audioStreamEnabled = false
    private var connectionMtu = 23

    private val readQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private val descriptorQueue = ArrayDeque<BluetoothGattDescriptor>()
    private var descriptorWriteInFlight = false

    private var audioCharacteristic: BluetoothGattCharacteristic? = null
    private var batteryCharacteristic: BluetoothGattCharacteristic? = null
    private var buttonCharacteristic: BluetoothGattCharacteristic? = null

    private var info = DeviceInfo()

    // ---------------------------------------------------------------- public API

    fun startScan() {
        mainHandler.post {
            if (scanning) return@post
            val bluetoothAdapter = adapter
            if (bluetoothAdapter == null) {
                setState(BleState.Error("此设备不支持蓝牙"))
                return@post
            }
            if (!bluetoothAdapter.isEnabled) {
                setState(BleState.Error("手机蓝牙未开启，请先打开蓝牙"))
                return@post
            }
            val scanner = bluetoothAdapter.bluetoothLeScanner
            if (scanner == null) {
                setState(BleState.Error("无法使用 BLE 扫描"))
                return@post
            }
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val name = safeName(result.device)
                    val serviceMatch = result.scanRecord?.serviceUuids
                        ?.any { it.uuid == OmiProtocol.AUDIO_SERVICE } == true
                    val nameMatch = name.equals(OmiProtocol.DEVICE_NAME, ignoreCase = true) ||
                        name.startsWith(OmiProtocol.DEVICE_NAME, ignoreCase = true)
                    if (serviceMatch || nameMatch) {
                        stopScanInternal()
                        listener.onDeviceFound(result.device)
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    stopScanInternal()
                    setState(BleState.Error("BLE 扫描失败（错误码 $errorCode）"))
                }
            }
            scanCallback = callback
            scanning = true
            setState(BleState.Scanning)
            try {
                val settings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build()
                scanner.startScan(null, settings, callback)
            } catch (e: Exception) {
                scanning = false
                scanCallback = null
                setState(BleState.Error("无法开始扫描：${e.message ?: "蓝牙或权限异常"}"))
                return@post
            }
            val timeout = Runnable {
                if (scanning) {
                    stopScanInternal()
                    listener.onLog("15 秒内没有发现 Omi 吊坠")
                    setState(BleState.Error("未发现 Omi 吊坠：请打开吊坠的滑动开关，靠近手机后重试"))
                }
            }
            scanTimeout = timeout
            mainHandler.postDelayed(timeout, SCAN_TIMEOUT_MS)
        }
    }

    fun stopScan() {
        mainHandler.post { stopScanInternal() }
    }

    fun connect(device: BluetoothDevice) {
        mainHandler.post {
            stopScanInternal()
            closeGatt()
            intentionalDisconnect = false
            deviceName = safeName(device).ifBlank { OmiProtocol.DEVICE_NAME }
            setState(BleState.Connecting(deviceName))
            val newGatt = try {
                device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } catch (e: Exception) {
                null
            }
            if (newGatt == null) {
                setState(BleState.Error("无法建立 GATT 连接（请检查蓝牙权限）"))
                return@post
            }
            gatt = newGatt
            scheduleConnectTimeout()
        }
    }

    /** User-initiated disconnect: suppresses the auto-reconnect loop in [BleManager]. */
    fun disconnect() {
        mainHandler.post {
            intentionalDisconnect = true
            stopScanInternal()
            closeGatt()
            audioStreamEnabled = false
            setState(BleState.Disconnected)
        }
    }

    /**
     * Enables or disables the audio notification characteristic. Enabling while not yet connected
     * only records the intent: the notification is enabled once service discovery finishes.
     */
    fun setAudioStreamEnabled(enabled: Boolean) {
        mainHandler.post {
            audioStreamEnabled = enabled
            val characteristic = audioCharacteristic ?: return@post
            if (currentState is BleState.Connected) {
                if (enabled) {
                    enableNotification(characteristic)
                } else {
                    disableNotification(characteristic)
                }
            }
        }
    }

    /** True when this client has a live GATT connection (not necessarily fully set up yet). */
    fun isConnected(): Boolean = currentState is BleState.Connected

    // ---------------------------------------------------------------- scanning helpers

    private fun stopScanInternal() {
        scanTimeout?.let { mainHandler.removeCallbacks(it) }
        scanTimeout = null
        val callback = scanCallback
        if (scanning && callback != null) {
            try {
                adapter?.bluetoothLeScanner?.stopScan(callback)
            } catch (e: Exception) {
                // Ignored: scanning may already be stopped by the system.
            }
        }
        scanning = false
        scanCallback = null
    }

    // ---------------------------------------------------------------- GATT setup

    private fun scheduleConnectTimeout() {
        connectTimeout?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            if (!servicesReady && (currentState is BleState.Connecting || currentState is BleState.Connected)) {
                listener.onLog("连接超时")
                closeGatt()
                setState(BleState.Error("连接超时，请靠近吊坠后重试"))
            }
        }
        connectTimeout = runnable
        mainHandler.postDelayed(runnable, CONNECT_TIMEOUT_MS)
    }

    private fun closeGatt() {
        connectTimeout?.let { mainHandler.removeCallbacks(it) }
        connectTimeout = null
        servicesReady = false
        readQueue.clear()
        descriptorQueue.clear()
        descriptorWriteInFlight = false
        audioCharacteristic = null
        batteryCharacteristic = null
        buttonCharacteristic = null
        val oldGatt = gatt
        gatt = null
        if (oldGatt != null) {
            try {
                oldGatt.disconnect()
            } catch (e: Exception) {
                // Ignore.
            }
            try {
                oldGatt.close()
            } catch (e: Exception) {
                // Ignore.
            }
        }
    }

    private fun setState(state: BleState) {
        currentState = state
        listener.onStateChanged(state)
    }

    private fun handleServices(gatt: BluetoothGatt) {
        val audioService = findService(gatt, OmiProtocol.AUDIO_SERVICE)
        if (audioService == null) {
            listener.onLog("未找到 Omi 音频服务")
            closeGatt()
            setState(BleState.Error("该设备不是 Omi 吊坠（缺少音频服务）"))
            return
        }
        val audio = findCharacteristic(audioService, OmiProtocol.AUDIO_CHARACTERISTIC)
        if (audio == null) {
            listener.onLog("未找到音频数据特征")
            closeGatt()
            setState(BleState.Error("设备缺少音频数据特征"))
            return
        }
        audioCharacteristic = audio

        val codec = findCharacteristic(audioService, OmiProtocol.CODEC_CHARACTERISTIC)
        batteryCharacteristic = findCharacteristic(
            findService(gatt, OmiProtocol.BATTERY_SERVICE),
            OmiProtocol.BATTERY_CHARACTERISTIC
        )
        buttonCharacteristic = findCharacteristic(
            findService(gatt, OmiProtocol.BUTTON_SERVICE),
            OmiProtocol.BUTTON_CHARACTERISTIC
        )

        // Sequential reads: codec first (needed for the sanity check), then device information.
        readQueue.clear()
        if (codec != null && hasRead(codec)) readQueue.addLast(codec)
        val infoService = findService(gatt, OmiProtocol.DEVICE_INFO_SERVICE)
        addReadIfPresent(infoService, OmiProtocol.MANUFACTURER_CHARACTERISTIC)
        addReadIfPresent(infoService, OmiProtocol.MODEL_CHARACTERISTIC)
        addReadIfPresent(infoService, OmiProtocol.HARDWARE_CHARACTERISTIC)
        addReadIfPresent(infoService, OmiProtocol.FIRMWARE_CHARACTERISTIC)
        val battery = batteryCharacteristic
        if (battery != null && hasRead(battery)) readQueue.addLast(battery)

        if (readQueue.isNotEmpty()) {
            readNextCharacteristic()
        } else {
            finishSetup()
        }
    }

    private fun addReadIfPresent(service: android.bluetooth.BluetoothGattService?, uuid: java.util.UUID) {
        val characteristic = findCharacteristic(service, uuid) ?: return
        if (hasRead(characteristic)) readQueue.addLast(characteristic)
    }

    private fun findService(gatt: BluetoothGatt, uuid: java.util.UUID): android.bluetooth.BluetoothGattService? =
        try {
            gatt.getService(uuid)
        } catch (e: Exception) {
            null
        }

    private fun findCharacteristic(
        service: android.bluetooth.BluetoothGattService?,
        uuid: java.util.UUID
    ): BluetoothGattCharacteristic? =
        try {
            service?.getCharacteristic(uuid)
        } catch (e: Exception) {
            null
        }

    private fun hasRead(characteristic: BluetoothGattCharacteristic): Boolean =
        (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0

    private fun hasNotify(characteristic: BluetoothGattCharacteristic): Boolean =
        (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0

    private fun readNextCharacteristic() {
        val currentGatt = gatt ?: return
        val characteristic = readQueue.removeFirstOrNull() ?: run {
            finishSetup()
            return
        }
        val started = try {
            currentGatt.readCharacteristic(characteristic)
        } catch (e: Exception) {
            false
        }
        if (!started) {
            listener.onLog("读取特征失败：${characteristic.uuid}")
            mainHandler.postDelayed({ readNextCharacteristic() }, DESCRIPTOR_RETRY_MS)
        }
    }

    private fun finishSetup() {
        servicesReady = true
        connectTimeout?.let { mainHandler.removeCallbacks(it) }
        connectTimeout = null
        val battery = batteryCharacteristic
        if (battery != null && hasNotify(battery)) enableNotification(battery)
        val button = buttonCharacteristic
        if (button != null && hasNotify(button)) enableNotification(button)
        if (audioStreamEnabled) {
            audioCharacteristic?.let { enableNotification(it) }
        }
        setState(BleState.Connected(deviceName))
    }

    private fun enableNotification(characteristic: BluetoothGattCharacteristic) {
        val currentGatt = gatt ?: return
        if (!hasNotify(characteristic)) {
            listener.onLog("特征不支持 notify：${characteristic.uuid}")
            return
        }
        val enabled = try {
            currentGatt.setCharacteristicNotification(characteristic, true)
        } catch (e: Exception) {
            false
        }
        if (!enabled) {
            listener.onLog("开启通知失败：${characteristic.uuid}")
            return
        }
        val descriptor = try {
            characteristic.getDescriptor(OmiProtocol.CLIENT_CONFIG)
        } catch (e: Exception) {
            null
        }
        if (descriptor == null) {
            listener.onLog("缺少 CCCD：${characteristic.uuid}")
            return
        }
        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        descriptorQueue.addLast(descriptor)
        pumpDescriptorQueue()
    }

    private fun disableNotification(characteristic: BluetoothGattCharacteristic) {
        val currentGatt = gatt ?: return
        try {
            currentGatt.setCharacteristicNotification(characteristic, false)
        } catch (e: Exception) {
            // Ignore.
        }
        val descriptor = try {
            characteristic.getDescriptor(OmiProtocol.CLIENT_CONFIG)
        } catch (e: Exception) {
            null
        } ?: return
        descriptor.value = BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        descriptorQueue.addLast(descriptor)
        pumpDescriptorQueue()
    }

    private fun pumpDescriptorQueue() {
        if (descriptorWriteInFlight) return
        val currentGatt = gatt ?: return
        val descriptor = descriptorQueue.removeFirstOrNull() ?: return
        descriptorWriteInFlight = true
        val started = try {
            currentGatt.writeDescriptor(descriptor)
        } catch (e: Exception) {
            false
        }
        if (!started) {
            descriptorWriteInFlight = false
            mainHandler.postDelayed({ pumpDescriptorQueue() }, DESCRIPTOR_RETRY_MS)
        }
    }

    // ---------------------------------------------------------------- notification parsing

    private fun handleNotification(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        when (characteristic.uuid) {
            OmiProtocol.AUDIO_CHARACTERISTIC -> {
                if (value.isNotEmpty()) listener.onAudioNotification(value)
            }
            OmiProtocol.BATTERY_CHARACTERISTIC -> updateBattery(value)
            OmiProtocol.BUTTON_CHARACTERISTIC -> {
                if (value.isNotEmpty()) listener.onLog("按钮事件：${value[0].toInt() and 0xFF}")
            }
            else -> {
                // Ignore unknown notifications.
            }
        }
    }

    private fun handleCharacteristicRead(
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        status: Int
    ) {
        if (status == BluetoothGatt.GATT_SUCCESS && value.isNotEmpty()) {
            when (characteristic.uuid) {
                OmiProtocol.CODEC_CHARACTERISTIC -> {
                    val code = value[0].toInt() and 0xFF
                    listener.onCodec(code)
                    listener.onLog(
                        if (code == OmiProtocol.CODEC_OPUS_16K) {
                            "编码类型：Opus 16 kHz 单声道（20）"
                        } else {
                            "编码类型：$code（预期 20，仍尝试接收音频）"
                        }
                    )
                }
                OmiProtocol.MODEL_CHARACTERISTIC -> updateInfo(info.copy(model = decodeString(value)))
                OmiProtocol.FIRMWARE_CHARACTERISTIC -> updateInfo(info.copy(firmware = decodeString(value)))
                OmiProtocol.HARDWARE_CHARACTERISTIC -> updateInfo(info.copy(hardware = decodeString(value)))
                OmiProtocol.MANUFACTURER_CHARACTERISTIC -> updateInfo(info.copy(manufacturer = decodeString(value)))
                OmiProtocol.BATTERY_CHARACTERISTIC -> updateBattery(value)
                else -> {
                    // Ignore unknown reads.
                }
            }
        } else if (status != BluetoothGatt.GATT_SUCCESS) {
            listener.onLog("读取特征失败：${characteristic.uuid}（$status）")
        }
        readNextCharacteristic()
    }

    private fun updateInfo(newInfo: DeviceInfo) {
        info = newInfo
        listener.onDeviceInfo(newInfo)
    }

    private fun updateBattery(value: ByteArray) {
        if (value.isEmpty()) return
        val percent = value[0].toInt() and 0xFF
        if (percent in 0..100) listener.onBattery(percent)
    }

    private fun decodeString(value: ByteArray): String =
        try {
            String(value, Charsets.UTF_8).trimEnd('\u0000').trim()
        } catch (e: Exception) {
            ""
        }

    private fun safeName(device: BluetoothDevice): String =
        try {
            device.name ?: ""
        } catch (e: Exception) {
            ""
        }

    // ---------------------------------------------------------------- GATT callbacks

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            mainHandler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    listener.onLog("已连接 $deviceName，协商 MTU")
                    try {
                        gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    } catch (e: Exception) {
                        // Ignore.
                    }
                    val mtuRequested = try {
                        gatt.requestMtu(OmiProtocol.REQUEST_MTU)
                    } catch (e: Exception) {
                        false
                    }
                    if (!mtuRequested) {
                        listener.onLog("MTU 请求失败，使用默认 MTU")
                        discoverServices(gatt)
                    }
                    scheduleConnectTimeout()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    servicesReady = false
                    audioCharacteristic = null
                    batteryCharacteristic = null
                    buttonCharacteristic = null
                    closeGatt()
                    if (!intentionalDisconnect) {
                        listener.onLog("连接断开（status=$status）")
                    }
                    setState(BleState.Disconnected)
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            mainHandler.post {
                connectionMtu = mtu
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    listener.onLog("MTU = $mtu")
                } else {
                    listener.onLog("MTU 协商失败（$status），使用当前 MTU $mtu")
                }
                discoverServices(gatt)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            mainHandler.post {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    handleServices(gatt)
                } else {
                    listener.onLog("服务发现失败（$status）")
                    closeGatt()
                    setState(BleState.Error("服务发现失败（$status）"))
                }
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val value = characteristic.value ?: ByteArray(0)
            mainHandler.post { handleCharacteristicRead(characteristic, value, status) }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            mainHandler.post { handleCharacteristicRead(characteristic, value, status) }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val value = characteristic.value ?: return
            handleNotification(characteristic, value)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotification(characteristic, value)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            mainHandler.post {
                descriptorWriteInFlight = false
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    listener.onLog("写入 CCCD 失败（$status）")
                }
                pumpDescriptorQueue()
            }
        }
    }

    private fun discoverServices(gatt: BluetoothGatt) {
        val started = try {
            gatt.discoverServices()
        } catch (e: Exception) {
            false
        }
        if (!started) {
            listener.onLog("服务发现无法启动")
            closeGatt()
            setState(BleState.Error("服务发现无法启动，请重试"))
        }
    }
}

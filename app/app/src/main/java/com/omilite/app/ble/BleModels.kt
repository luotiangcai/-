package com.omilite.app.ble

/** Connection state shown on the Device screen and consumed by the recording service. */
sealed class BleState {
    object Disconnected : BleState()
    object Scanning : BleState()
    data class Connecting(val deviceName: String) : BleState()
    data class Connected(val deviceName: String) : BleState()
    data class Error(val message: String) : BleState()
}

/** Model / firmware / hardware / manufacturer read from the standard 0x180A service. */
data class DeviceInfo(
    val model: String = "",
    val firmware: String = "",
    val hardware: String = "",
    val manufacturer: String = ""
)

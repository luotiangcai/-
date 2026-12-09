package com.omilite.app.core

import java.util.UUID

/**
 * BLE protocol constants for the Omi legacy DevKit (XIAO nRF52840 Sense, "DevKit1" firmware).
 *
 * Audio notification layout: 2 bytes packet counter (little endian) + 1 byte fragment index +
 * Opus frame payload. Fragment index 0 starts a new Opus frame; subsequent fragments increment it.
 * The device sends a continuous stream as soon as notifications are enabled: no command is needed.
 */
object OmiProtocol {

    // Audio service (custom 128-bit UUIDs from the Omi firmware).
    val AUDIO_SERVICE: UUID = UUID.fromString("19B10000-E8F2-537E-4F6C-D104768A1214")
    val AUDIO_CHARACTERISTIC: UUID = UUID.fromString("19B10001-E8F2-537E-4F6C-D104768A1214")
    val CODEC_CHARACTERISTIC: UUID = UUID.fromString("19B10002-E8F2-537E-4F6C-D104768A1214")
    val SPEAKER_CHARACTERISTIC: UUID = UUID.fromString("19B10003-E8F2-537E-4F6C-D104768A1214")

    // Standard battery service (0x180F / 0x2A19).
    val BATTERY_SERVICE: UUID = UUID.fromString("0000180F-0000-1000-8000-00805F9B34FB")
    val BATTERY_CHARACTERISTIC: UUID = UUID.fromString("00002A19-0000-1000-8000-00805F9B34FB")

    // Standard device information service (0x180A).
    val DEVICE_INFO_SERVICE: UUID = UUID.fromString("0000180A-0000-1000-8000-00805F9B34FB")
    val MODEL_CHARACTERISTIC: UUID = UUID.fromString("00002A24-0000-1000-8000-00805F9B34FB")
    val FIRMWARE_CHARACTERISTIC: UUID = UUID.fromString("00002A26-0000-1000-8000-00805F9B34FB")
    val HARDWARE_CHARACTERISTIC: UUID = UUID.fromString("00002A27-0000-1000-8000-00805F9B34FB")
    val MANUFACTURER_CHARACTERISTIC: UUID = UUID.fromString("00002A29-0000-1000-8000-00805F9B34FB")

    // Button service (the button value is not required by the MVP but is useful for debugging).
    val BUTTON_SERVICE: UUID = UUID.fromString("23BA7924-0000-1000-7450-346EAC492E92")
    val BUTTON_CHARACTERISTIC: UUID = UUID.fromString("23BA7925-0000-1000-7450-346EAC492E92")

    // Standard Client Characteristic Configuration Descriptor.
    val CLIENT_CONFIG: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    /** CODEC_CHARACTERISTIC value for Opus, 16 kHz, mono. */
    const val CODEC_OPUS_16K: Int = 20

    /** Bytes in front of every audio notification payload. */
    const val NOTIFICATION_HEADER_BYTES: Int = 3

    /** Advertising name of the device. */
    const val DEVICE_NAME: String = "Omi"

    /** Requested ATT MTU. The device may negotiate something smaller; that is fine. */
    const val REQUEST_MTU: Int = 517

    /** Opus frame cadence; used for human readable estimates only. */
    const val FRAME_DURATION_MS: Int = 10
}

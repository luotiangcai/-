package com.omilite.app.core

import android.content.Context
import android.content.SharedPreferences

/**
 * Very small SharedPreferences wrapper. Plain properties keep the rest of the app free of
 * dependency-injection plumbing; the data set is tiny (server URL, token, device label, flags).
 */
object SettingsStore {

    private const val PREFS_NAME = "omi_lite_settings"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_TOKEN = "token"
    private const val KEY_DEVICE_LABEL = "device_label"
    private const val KEY_UPLOAD_ENABLED = "upload_enabled"
    private const val KEY_LAST_DEVICE = "last_device_address"
    private const val KEY_YUYIN_DEVICE_ID = "yuyin_device_id"

    const val DEFAULT_SERVER_URL = "http://127.0.0.1:4450/"
    const val DEFAULT_DEVICE_LABEL = "Omi"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
        set(value) {
            prefs.edit().putString(KEY_SERVER_URL, normalizeServerUrl(value)).apply()
        }

    var token: String
        get() = prefs.getString(KEY_TOKEN, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_TOKEN, value.trim()).apply()
        }

    var deviceLabel: String
        get() = prefs.getString(KEY_DEVICE_LABEL, DEFAULT_DEVICE_LABEL) ?: DEFAULT_DEVICE_LABEL
        set(value) {
            prefs.edit().putString(KEY_DEVICE_LABEL, value.trim().ifBlank { DEFAULT_DEVICE_LABEL }).apply()
        }

    var uploadEnabled: Boolean
        get() = prefs.getBoolean(KEY_UPLOAD_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_UPLOAD_ENABLED, value).apply()
        }

    var lastDeviceAddress: String
        get() = prefs.getString(KEY_LAST_DEVICE, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LAST_DEVICE, value).apply()
        }

    /**
     * The device id returned by `/v1/pair` (or empty for the server's master token). It is sent as
     * `?device=` when uploading chunks; the server uses it to group this phone's audio.
     */
    var yuyinDeviceId: String
        get() = prefs.getString(KEY_YUYIN_DEVICE_ID, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_YUYIN_DEVICE_ID, value.trim()).apply()
        }

    /** Adds a scheme when missing and always keeps a trailing slash, as the backend contract requires. */
    fun normalizeServerUrl(raw: String): String {
        var url = raw.trim()
        if (url.isEmpty()) return DEFAULT_SERVER_URL
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://$url"
        }
        if (!url.endsWith("/")) {
            url = "$url/"
        }
        return url
    }

    fun normalizedServerUrl(): String = normalizeServerUrl(serverUrl)

    /** A server URL and a token are required to talk to the backend. */
    val isConfigured: Boolean
        get() = token.isNotBlank() && normalizedServerUrl().isNotBlank()

    fun save(serverUrlInput: String, tokenInput: String, deviceLabelInput: String, uploadEnabledInput: Boolean) {
        prefs.edit()
            .putString(KEY_SERVER_URL, normalizeServerUrl(serverUrlInput))
            .putString(KEY_TOKEN, tokenInput.trim())
            .putString(KEY_DEVICE_LABEL, deviceLabelInput.trim().ifBlank { DEFAULT_DEVICE_LABEL })
            .putBoolean(KEY_UPLOAD_ENABLED, uploadEnabledInput)
            .apply()
    }

    /**
     * Saves a Yuyin connection: server URL + token (from pairing or the master token) and the
     * paired device id. Used by the Settings screen after "保存并测试连接" or "用配对码配对".
     */
    fun saveYuyinConnection(
        serverUrlInput: String,
        tokenInput: String,
        deviceIdInput: String,
        deviceLabelInput: String = deviceLabel,
        uploadEnabledInput: Boolean = uploadEnabled
    ) {
        prefs.edit()
            .putString(KEY_SERVER_URL, normalizeServerUrl(serverUrlInput))
            .putString(KEY_TOKEN, tokenInput.trim())
            .putString(KEY_YUYIN_DEVICE_ID, deviceIdInput.trim())
            .putString(KEY_DEVICE_LABEL, deviceLabelInput.trim().ifBlank { DEFAULT_DEVICE_LABEL })
            .putBoolean(KEY_UPLOAD_ENABLED, uploadEnabledInput)
            .apply()
    }
}

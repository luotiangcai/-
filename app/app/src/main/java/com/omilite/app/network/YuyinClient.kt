package com.omilite.app.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * HTTP client for the Yuyin (余音) home server.
 *
 * Every method blocks and must be called from a background thread (screens use `Dispatchers.IO`,
 * the recording service uses its worker coroutines). Throws [YuyinException] with a message that
 * can be shown to the user directly.
 *
 * The server API is documented at the top of yuyin_server.py. Paths used here:
 *   GET  /health
 *   POST /v1/pair          {"code","name"}          (no auth)
 *   GET  /v1/config                                 (auth)
 *   GET  /v1/day?date=YYYY-MM-DD                    (auth)
 *   GET  /v1/summary?date=YYYY-MM-DD                (auth)
 *   POST /v1/chunks?device=&start_ms=&final=0|1     (auth; body = [2B LE len][Opus frame]...)
 *   POST /v1/settings      {"engine","retain_days"} (auth)
 */
class YuyinClient(baseUrl: String, private val token: String) {

    companion object {
        const val DEFAULT_BASE_URL = "http://127.0.0.1:4450/"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_MEDIA_TYPE = "application/octet-stream".toMediaType()

        private val SHARED_CLIENT: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        private val CHUNK_CLIENT: OkHttpClient = SHARED_CLIENT.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        /** Adds a scheme when missing and always keeps a trailing slash. */
        fun normalizeBaseUrl(input: String): String {
            var url = input.trim()
            if (url.isEmpty()) return DEFAULT_BASE_URL
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                url = "http://$url"
            }
            if (!url.endsWith("/")) {
                url = "$url/"
            }
            return url
        }

        /** Exchanges a one-time pairing code for this device's own token (no auth header needed). */
        fun pair(baseUrl: String, code: String, name: String): YuyinPairResult {
            val base = normalizeBaseUrl(baseUrl)
            val body = JSONObject()
                .put("code", code.trim())
                .put("name", name.ifBlank { "Android" })
            val json = executeRaw(
                base = base,
                method = "POST",
                path = "v1/pair",
                body = body.toString().toRequestBody(JSON_MEDIA_TYPE),
                token = null,
                client = SHARED_CLIENT
            )
            val result = YuyinJson.parsePair(json)
            if (result.token.isBlank()) throw YuyinException("配对失败：服务端没有返回 token")
            return result
        }

        /** Quick reachability check; never throws. */
        fun health(baseUrl: String): Boolean {
            return try {
                val base = normalizeBaseUrl(baseUrl)
                val json = executeRaw(
                    base = base,
                    method = "GET",
                    path = "health",
                    body = null,
                    token = null,
                    client = SHARED_CLIENT
                )
                json.optBoolean("ok", false)
            } catch (e: Exception) {
                false
            }
        }

        private fun executeRaw(
            base: String,
            method: String,
            path: String,
            body: okhttp3.RequestBody?,
            token: String?,
            client: OkHttpClient
        ): JSONObject {
            val builder = Request.Builder().url(base + path)
            if (token != null && token.isNotBlank()) {
                builder.header("Authorization", "Bearer $token")
            }
            when (method) {
                "POST" -> builder.post(body ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
                else -> builder.get()
            }
            val request = builder.build()
            try {
                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw YuyinException(errorMessage(response.code, text), response.code)
                    }
                    if (text.isBlank()) return JSONObject()
                    return try {
                        JSONObject(text)
                    } catch (e: Exception) {
                        throw YuyinException("服务器返回的不是 JSON（HTTP ${response.code}）", response.code)
                    }
                }
            } catch (e: YuyinException) {
                throw e
            } catch (e: IOException) {
                throw YuyinException("连接服务器失败：${e.message ?: e.javaClass.simpleName}")
            }
        }

        private fun errorMessage(code: Int, text: String): String {
            val detail = try {
                val json = JSONObject(text)
                when {
                    json.has("error") && !json.isNull("error") -> json.optString("error")
                    json.has("detail") && !json.isNull("detail") -> json.optString("detail")
                    else -> ""
                }
            } catch (e: Exception) {
                ""
            }
            return if (detail.isNotBlank()) detail else "服务器返回 HTTP $code"
        }

        private fun encode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private val baseUrl: String = normalizeBaseUrl(baseUrl)

    // ------------------------------------------------------------------ metadata

    /** Server version, ASR engine, voice enrolment and AI model — used by the Settings test button. */
    fun config(): YuyinConfig {
        val json = execute("GET", "v1/config", null)
        return YuyinJson.parseConfig(json)
    }

    fun day(date: String): YuyinDay {
        val json = execute("GET", "v1/day?date=${encode(date)}", null)
        return YuyinJson.parseDay(json)
    }

    fun summary(date: String): YuyinSummary {
        val json = execute("GET", "v1/summary?date=${encode(date)}", null)
        return YuyinJson.parseSummary(json)
    }

    /**
     * Updates the server's engine / raw-audio retention. Both arguments are optional; only the
     * provided ones are sent. Returns true on success.
     */
    fun setSettings(engine: String? = null, retainDays: Int? = null): Boolean {
        val json = JSONObject()
        if (engine != null) json.put("engine", engine)
        if (retainDays != null) json.put("retain_days", retainDays)
        if (json.length() == 0) return true
        execute("POST", "v1/settings", json.toString().toRequestBody(JSON_MEDIA_TYPE))
        return true
    }

    // ------------------------------------------------------------------ chunks

    /**
     * Uploads one chunk of Opus frames.
     *
     * Body format expected by the server: repeated `[2-byte little-endian length][Opus frame]`.
     * [startMs] is the wall-clock time of the first frame; every frame is 10 ms. `final = true`
     * tells the server this recording has ended (it flushes and triggers the day's summaries).
     * Re-uploading the same `(device, startMs)` is safe: the server answers with `duplicate = true`.
     */
    fun postChunks(device: String, startMs: Long, frames: List<ByteArray>, final: Boolean): YuyinChunkResult {
        if (frames.isEmpty()) throw YuyinException("内部错误：空的上传块")
        val out = java.io.ByteArrayOutputStream()
        for (frame in frames) {
            val n = frame.size
            out.write(n and 0xFF)
            out.write((n ushr 8) and 0xFF)
            out.write(frame)
        }
        val path = "v1/chunks?device=${encode(device)}&start_ms=$startMs&final=${if (final) 1 else 0}"
        val json = execute(
            "POST",
            path,
            out.toByteArray().toRequestBody(OCTET_MEDIA_TYPE),
            client = CHUNK_CLIENT
        )
        return YuyinJson.parseChunk(json)
    }

    // ------------------------------------------------------------------ internals

    private fun execute(
        method: String,
        path: String,
        body: okhttp3.RequestBody?,
        client: OkHttpClient = SHARED_CLIENT
    ): JSONObject = executeRaw(baseUrl, method, path, body, token, client)
}

/** Error from the Yuyin server or the network; [message] is user-presentable. */
class YuyinException(message: String, val statusCode: Int? = null) : Exception(message)

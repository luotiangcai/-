package com.omilite.app.network

import com.omilite.app.core.SettingsStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * REST + WebSocket client for the omi-lite backend.
 *
 * Every method blocks and must be called from a background thread (the UI uses `LaunchedEffect` /
 * `rememberCoroutineScope` on `Dispatchers.IO`; the recording service calls it from its own worker
 * coroutines). No Gson/Moshi: org.json keeps the dependency list tiny.
 *
 * The REST methods throw [BackendException] on any problem, with a message that is meant to be shown
 * to the user directly.
 */
class BackendClient(baseUrl: String, private val token: String) {

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val READ_TIMEOUT_SECONDS = 30L
        private const val END_READ_TIMEOUT_SECONDS = 120L
        private const val SOCKET_OPEN_TIMEOUT_MS = 15_000L
        private const val MAX_DETAIL_CHARS = 300

        /**
         * One shared OkHttpClient for the whole app: screens poll the conversation list every few
         * seconds, so a fresh client (and its connection pool / dispatcher) per request would churn
         * resources. Timeouts are global, so sharing is safe.
         */
        private val SHARED_CLIENT: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        /** Returns null when the user has not configured a server URL / token yet. */
        fun fromSettings(): BackendClient? {
            if (!SettingsStore.isConfigured) return null
            return BackendClient(SettingsStore.normalizedServerUrl(), SettingsStore.token)
        }
    }

    /**
     * Normalised with a trailing slash so appending a relative path keeps any URL prefix the user
     * configured (the backend may sit behind `/omi/` on a reverse proxy).
     */
    val baseUrl: String = SettingsStore.normalizeServerUrl(baseUrl)

    private val client: OkHttpClient = SHARED_CLIENT

    /** `/sessions/{id}/end` can block for tens of seconds while transcription runs. */
    private val endClient: OkHttpClient = SHARED_CLIENT.newBuilder()
        .readTimeout(END_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** WebSockets have no read timeout of their own; pings detect dead connections instead. */
    private val socketClient: OkHttpClient = SHARED_CLIENT.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    // ------------------------------------------------------------------ REST

    fun health(): HealthResult {
        val json = execute("GET", "api/v1/health", null)
        return HealthResult(
            status = json.optString("status", "unknown"),
            version = json.optString("version", "")
        )
    }

    fun createSession(deviceName: String, firmware: String): CreatedSession {
        val body = JSONObject()
            .put("device_name", deviceName)
            .put("firmware", firmware)
        val json = execute("POST", "api/v1/sessions", body)
        val sessionId = json.optString("session_id", "")
        if (sessionId.isBlank()) throw BackendException("服务器未返回 session_id")
        return CreatedSession(sessionId, json.optString("started_at", ""))
    }

    /** Ends the session; the server answers after the conversation has been transcribed (long call). */
    fun endSession(sessionId: String): EndedSession {
        val json = execute("POST", "api/v1/sessions/${encodePath(sessionId)}/end", JSONObject(), endClient)
        return EndedSession(
            conversationId = json.optString("conversation_id", ""),
            status = json.optString("status", "unknown")
        )
    }

    fun listConversations(limit: Int = 50): ConversationsPage {
        val json = execute("GET", "api/v1/conversations?limit=$limit", null)
        val items = ArrayList<ConversationSummary>()
        val array = json.optJSONArray("items")
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                items.add(parseSummary(item))
            }
        }
        val cursor: String? = if (json.isNull("next_cursor")) null
        else json.optString("next_cursor", "").ifBlank { null }
        return ConversationsPage(items, cursor)
    }

    fun getConversation(id: String): ConversationDetail {
        val json = execute("GET", "api/v1/conversations/${encodePath(id)}", null)
        val summary = parseSummary(json)

        val actionItems = ArrayList<String>()
        val actionArray = json.optJSONArray("action_items")
        if (actionArray != null) {
            for (index in 0 until actionArray.length()) {
                val value = actionArray.optString(index, "")
                if (value.isNotBlank()) actionItems.add(value)
            }
        }

        val segments = ArrayList<ConversationSegment>()
        val segmentArray = json.optJSONArray("segments")
        if (segmentArray != null) {
            for (index in 0 until segmentArray.length()) {
                val segment = segmentArray.optJSONObject(index) ?: continue
                segments.add(
                    ConversationSegment(
                        seq = segment.optInt("seq", index),
                        startMs = segment.optLong("start_ms", 0L),
                        endMs = segment.optLong("end_ms", 0L),
                        text = segment.optString("text", "")
                    )
                )
            }
        }

        return ConversationDetail(
            id = summary.id,
            sessionId = summary.sessionId,
            title = summary.title,
            summary = summary.summary,
            startedAt = summary.startedAt,
            durationMs = summary.durationMs,
            status = summary.status,
            error = summary.error,
            createdAt = summary.createdAt,
            actionItems = actionItems,
            segments = segments
        )
    }

    fun deleteConversation(id: String): Boolean {
        val json = execute("DELETE", "api/v1/conversations/${encodePath(id)}", null)
        return json.optBoolean("deleted", true)
    }

    fun retryConversation(id: String): String {
        val json = execute("POST", "api/v1/conversations/${encodePath(id)}/retry", JSONObject())
        return json.optString("status", "processing")
    }

    fun search(query: String): List<SearchHit> {
        val json = execute("GET", "api/v1/search?q=${encodeQuery(query)}", null)
        val hits = ArrayList<SearchHit>()
        val array = json.optJSONArray("items")
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                hits.add(
                    SearchHit(
                        conversationId = item.optString("conversation_id", ""),
                        title = item.optString("title", ""),
                        snippet = item.optString("snippet", ""),
                        startMs = item.optLong("start_ms", 0L)
                    )
                )
            }
        }
        return hits
    }

    fun ask(question: String): ChatAnswer {
        val json = execute("POST", "api/v1/chat", JSONObject().put("question", question))
        val sources = ArrayList<String>()
        val array = json.optJSONArray("sources")
        if (array != null) {
            for (index in 0 until array.length()) {
                val source = array.optJSONObject(index)
                if (source != null) {
                    val label = source.optString("title", "")
                        .ifBlank { source.optString("conversation_id", "") }
                        .ifBlank { source.optString("id", "") }
                    if (label.isNotBlank()) sources.add(label)
                } else {
                    val value = array.optString(index, "")
                    if (value.isNotBlank()) sources.add(value)
                }
            }
        }
        return ChatAnswer(json.optString("answer", ""), sources)
    }

    // ------------------------------------------------------------------ weekly summary & todos

    /**
     * Weekly roll-up for the "总结" tab.
     *
     * [offsetMinutes] is the local timezone offset in minutes (e.g. 480 for UTC+8); the backend
     * uses it to decide which calendar days the window covers.
     */
    fun summaryWeekly(days: Int = 7, offsetMinutes: Int): WeeklySummary {
        val json = execute(
            "GET",
            "api/v1/summary/weekly?days=$days&offset_minutes=$offsetMinutes",
            null
        )
        return parseWeeklySummary(json)
    }

    /** Lists todos; [status] is `all`, `open` or `done`. */
    fun listTodos(status: String = "all"): List<TodoItem> {
        val json = execute("GET", "api/v1/todos?status=${encodeQuery(status)}", null)
        return parseTodoItems(json.optJSONArray("items"))
    }

    fun createTodo(text: String): TodoItem {
        val json = execute("POST", "api/v1/todos", JSONObject().put("text", text))
        return parseTodoItem(json)
    }

    fun setTodoDone(id: String, done: Boolean): TodoItem {
        val json = execute(
            "PATCH",
            "api/v1/todos/${encodePath(id)}",
            JSONObject().put("done", done)
        )
        return parseTodoItem(json)
    }

    fun deleteTodo(id: String) {
        // The backend answers {"deleted":true}; execute() already throws on any error.
        execute("DELETE", "api/v1/todos/${encodePath(id)}", null)
    }

    /** Asks the backend rule extractor to create todos from the last [days] days of transcripts. */
    fun extractTodos(days: Int = 7): ExtractResult {
        val json = execute("POST", "api/v1/todos/extract?days=$days", JSONObject())
        val items = parseTodoItems(json.optJSONArray("items"))
        return ExtractResult(created = json.optInt("created", items.size), items = items)
    }

    // ------------------------------------------------------------------ WebSocket audio upload

    /**
     * Opens the audio upload socket and blocks until it is open (or fails).
     * The caller owns the returned socket and must call [AudioUploadSocket.close] in a `finally`.
     */
    fun openAudioSocket(sessionId: String): AudioUploadSocket {
        val wsBase = if (baseUrl.startsWith("https://")) {
            "wss://" + baseUrl.removePrefix("https://")
        } else {
            "ws://" + baseUrl.removePrefix("http://")
        }
        val url = wsBase + "ws/audio?session_id=" + encodeQuery(sessionId) +
            "&token=" + encodeQuery(token)

        val socketWrapper = AudioUploadSocket()
        try {
            val webSocket = socketClient.newWebSocket(
                Request.Builder().url(url).build(),
                socketWrapper.listener
            )
            socketWrapper.attach(webSocket)
        } catch (e: Exception) {
            throw BackendException("WebSocket 地址无效：${e.message ?: url}")
        }

        if (!socketWrapper.awaitOpen(SOCKET_OPEN_TIMEOUT_MS)) {
            val reason = socketWrapper.failureMessage
            socketWrapper.close()
            throw BackendException(
                if (reason.isNullOrBlank()) "WebSocket 连接超时" else "WebSocket 连接失败：$reason"
            )
        }
        return socketWrapper
    }

    // ------------------------------------------------------------------ internals

    /** Android org.json turns JSON null into the string "null"; treat it as empty. */
    private fun JSONObject.optTextOrEmpty(key: String): String {
        if (!has(key) || isNull(key)) return ""
        val value = optString(key, "")
        return if (value == "null") "" else value
    }

    private fun parseSummary(json: JSONObject): ConversationSummary = ConversationSummary(
        id = json.optString("id", ""),
        sessionId = json.optString("session_id", ""),
        title = json.optString("title", ""),
        summary = json.optString("summary", ""),
        startedAt = json.optString("started_at", ""),
        durationMs = json.optLong("duration_ms", 0L),
        status = json.optString("status", ""),
        error = json.optTextOrEmpty("error"),
        createdAt = json.optString("created_at", "")
    )

    private fun parseWeeklySummary(json: JSONObject): WeeklySummary {
        val perDay = ArrayList<DayStat>()
        val perDayArray = json.optJSONArray("per_day")
        if (perDayArray != null) {
            for (index in 0 until perDayArray.length()) {
                val day = perDayArray.optJSONObject(index) ?: continue
                perDay.add(
                    DayStat(
                        date = day.optString("date", ""),
                        sessions = day.optInt("sessions", 0),
                        durationMs = day.optLong("duration_ms", 0L)
                    )
                )
            }
        }
        val todoCounters = json.optJSONObject("todos")
        val todos = TodoStats(
            open = todoCounters?.optInt("open", 0) ?: 0,
            done = todoCounters?.optInt("done", 0) ?: 0,
            total = todoCounters?.optInt("total", 0) ?: 0
        )
        val longest = json.optJSONObject("longest")
        return WeeklySummary(
            start = json.optString("start", ""),
            end = json.optString("end", ""),
            sessions = json.optInt("sessions", 0),
            durationMs = json.optLong("duration_ms", 0L),
            perDay = perDay,
            todos = todos,
            longestTitle = longest?.optTextOrEmpty("title") ?: "",
            longestDurationMs = longest?.optLong("duration_ms", 0L) ?: 0L
        )
    }

    private fun parseTodoItem(json: JSONObject): TodoItem = TodoItem(
        id = json.optString("id", ""),
        text = json.optString("text", ""),
        done = json.optBoolean("done", false),
        dueAt = json.optTextOrEmpty("due_at"),
        createdAt = json.optString("created_at", ""),
        doneAt = json.optTextOrEmpty("done_at"),
        source = json.optString("source", ""),
        conversationId = json.optTextOrEmpty("conversation_id")
    )

    private fun parseTodoItems(array: JSONArray?): List<TodoItem> {
        val items = ArrayList<TodoItem>()
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                items.add(parseTodoItem(item))
            }
        }
        return items
    }

    private fun execute(
        method: String,
        path: String,
        body: JSONObject?,
        httpClient: OkHttpClient? = null
    ): JSONObject {
        val http = httpClient ?: client
        val url = baseUrl + path.removePrefix("/")
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")

        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> {
                val payload = (body ?: JSONObject()).toString()
                builder.method(method, payload.toRequestBody(JSON_MEDIA_TYPE))
            }
        }

        try {
            http.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw BackendException(errorMessage(response.code, text), response.code)
                }
                if (text.isBlank()) return JSONObject()
                return try {
                    JSONObject(text)
                } catch (e: Exception) {
                    throw BackendException("服务器响应不是合法 JSON（HTTP ${response.code}）", response.code)
                }
            }
        } catch (e: BackendException) {
            throw e
        } catch (e: IOException) {
            throw BackendException("网络错误：${e.message ?: "无法连接服务器"}")
        } catch (e: Exception) {
            throw BackendException("请求失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun errorMessage(code: Int, body: String): String {
        val detail = try {
            JSONObject(body).optString("detail", "")
        } catch (e: Exception) {
            ""
        }
        val base = when (code) {
            401, 403 -> "鉴权失败（HTTP $code）：请检查 TOKEN"
            404 -> "资源不存在（HTTP 404）"
            409 -> "服务器状态冲突（HTTP 409）"
            in 500..599 -> "服务器内部错误（HTTP $code）"
            else -> "服务器返回 HTTP $code"
        }
        return if (detail.isBlank()) base else "$base：${detail.take(MAX_DETAIL_CHARS)}"
    }

    /** URL-encodes one path segment; unlike [URLEncoder] it keeps spaces as %20, not '+'. */
    private fun encodePath(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun encodeQuery(value: String): String = URLEncoder.encode(value, "UTF-8")
}

/**
 * Blocking facade around an OkHttp [WebSocket] used for audio upload.
 *
 * Wire format (client -> server): 2 bytes little endian sequence number followed by the raw Opus
 * frame, sent as binary messages. When the upload is finished the client sends the text message
 * `{"type":"end"}` and the server answers `{"type":"ack",...,"last_seq":K}` before disconnecting.
 *
 * All `send*`/`await*` methods block; call them from a background thread only.
 */
class AudioUploadSocket internal constructor() {

    private companion object {
        const val ACK_POLL_SLICE_MS = 500L
    }

    private val openLatch = CountDownLatch(1)
    private val closeLatch = CountDownLatch(1)
    private val messages = LinkedBlockingQueue<String>()
    private val socketRef = AtomicReference<WebSocket?>(null)

    @Volatile
    var failureMessage: String? = null
        private set

    @Volatile
    private var opened = false

    internal val listener: WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened = true
            openLatch.countDown()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            messages.offer(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            // The audio endpoint answers with text only; unexpected binary frames are ignored.
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            try {
                webSocket.close(1000, null)
            } catch (e: Exception) {
                // Ignore: the socket is going away anyway.
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            closeLatch.countDown()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            failureMessage = t.message ?: "连接中断"
            opened = false
            openLatch.countDown()
            closeLatch.countDown()
        }
    }

    internal fun attach(webSocket: WebSocket) {
        socketRef.set(webSocket)
    }

    internal fun awaitOpen(timeoutMs: Long): Boolean {
        val signalled = try {
            openLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        return signalled && opened && failureMessage == null
    }

    /** Sends one audio frame prefixed with its 2 byte little endian sequence number. */
    fun sendFrame(sequence: Long, frame: ByteArray): Boolean {
        if (!opened) return false
        val socket = socketRef.get() ?: return false
        val payload = ByteArray(frame.size + 2)
        payload[0] = (sequence and 0xFF).toByte()
        payload[1] = ((sequence shr 8) and 0xFF).toByte()
        System.arraycopy(frame, 0, payload, 2, frame.size)
        return try {
            socket.send(payload.toByteString())
        } catch (e: Exception) {
            false
        }
    }

    /** Tells the server that the last frame was sent; it will answer with an ack and close. */
    fun sendEnd(): Boolean {
        if (!opened) return false
        val socket = socketRef.get() ?: return false
        return try {
            socket.send("{\"type\":\"end\"}")
        } catch (e: Exception) {
            false
        }
    }

    /** Waits for the first `{"type":"ack"}` message. Returns null on timeout or socket close. */
    fun awaitAck(timeoutMs: Long): AckInfo? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) return null
            val slice = minOf(remaining, ACK_POLL_SLICE_MS)
            val text = try {
                messages.poll(slice, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
            if (text != null) {
                val ack = parseAck(text)
                if (ack != null) return ack
                continue
            }
            // No text arrived: stop waiting as soon as the socket is known to be gone.
            if (closeLatch.count == 0L || failureMessage != null) return null
        }
    }

    /** Blocks until the server closes the socket, or the timeout elapses. */
    fun awaitClosed(timeoutMs: Long) {
        try {
            closeLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    fun close() {
        opened = false
        val socket = socketRef.getAndSet(null)
        if (socket != null) {
            try {
                socket.close(1000, "client done")
            } catch (e: Exception) {
                // Ignore.
            }
        }
        openLatch.countDown()
        closeLatch.countDown()
    }

    private fun parseAck(text: String): AckInfo? = try {
        val json = JSONObject(text)
        if (json.optString("type", "") == "ack") {
            AckInfo(
                frames = json.optLong("frames", 0L),
                frameCount = json.optLong("frame_count", 0L),
                lastSeq = json.optLong("last_seq", -1L)
            )
        } else {
            null
        }
    } catch (e: Exception) {
        null
    }
}

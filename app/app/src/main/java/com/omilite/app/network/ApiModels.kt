package com.omilite.app.network

/**
 * Plain data classes mirroring the backend JSON contract.
 *
 * The app intentionally avoids Gson/Moshi/kotlinx-serialization: the payloads are small and the
 * org.json parser that ships with Android is good enough. Parsing happens in [BackendClient].
 */

data class HealthResult(
    val status: String,
    val version: String
) {
    val isOk: Boolean get() = status.equals("ok", ignoreCase = true)
}

data class CreatedSession(
    val sessionId: String,
    val startedAt: String
)

data class EndedSession(
    val conversationId: String,
    val status: String
)

/** Acknowledgement sent by the audio WebSocket after the client sends `{"type":"end"}`. */
data class AckInfo(
    val frames: Long,
    val frameCount: Long,
    val lastSeq: Long
)

data class ConversationSummary(
    val id: String,
    val sessionId: String,
    val title: String,
    val summary: String,
    val startedAt: String,
    val durationMs: Long,
    val status: String,
    val error: String,
    val createdAt: String
) {
    val isProcessing: Boolean
        get() = status == "processing" || status == "pending" || status == "transcribing"

    val hasFailed: Boolean
        get() = status == "failed" || status == "error"
}

data class ConversationSegment(
    val seq: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class ConversationDetail(
    val id: String,
    val sessionId: String,
    val title: String,
    val summary: String,
    val startedAt: String,
    val durationMs: Long,
    val status: String,
    val error: String,
    val createdAt: String,
    val actionItems: List<String>,
    val segments: List<ConversationSegment>
) {
    val isProcessing: Boolean
        get() = status == "processing" || status == "pending" || status == "transcribing"

    val hasFailed: Boolean
        get() = status == "failed" || status == "error"
}

data class SearchHit(
    val conversationId: String,
    val title: String,
    val snippet: String,
    val startMs: Long
)

data class ChatAnswer(
    val answer: String,
    val sources: List<String>
)

data class ConversationsPage(
    val items: List<ConversationSummary>,
    val nextCursor: String?
)

/** One day of `GET /api/v1/summary/weekly`: how many recordings and how long. */
data class DayStat(
    val date: String,
    val sessions: Int,
    val durationMs: Long
)

/** Todo counters embedded in [WeeklySummary] (all todos, not only this week's). */
data class TodoStats(
    val open: Int,
    val done: Int,
    val total: Int
)

/** `GET /api/v1/summary/weekly?days=7&offset_minutes=...` response. */
data class WeeklySummary(
    val start: String,
    val end: String,
    val sessions: Int,
    val durationMs: Long,
    val perDay: List<DayStat>,
    val todos: TodoStats,
    val longestTitle: String,
    val longestDurationMs: Long
)

/**
 * One todo item from the `/api/v1/todos` endpoints.
 *
 * The backend sends `due_at` / `done_at` / `conversation_id` as JSON null when unset; the parser
 * turns those into empty strings so the UI never has to handle null.
 */
data class TodoItem(
    val id: String,
    val text: String,
    val done: Boolean,
    val dueAt: String,
    val createdAt: String,
    val doneAt: String,
    val source: String,
    val conversationId: String
)

/** `POST /api/v1/todos/extract?days=7` result: how many new todos the backend created. */
data class ExtractResult(
    val created: Int,
    val items: List<TodoItem>
)

/**
 * Thrown for every backend problem: network failures, non-2xx replies and malformed bodies.
 * [statusCode] is 0 when the request never reached the server.
 */
class BackendException(message: String, val statusCode: Int = 0) : Exception(message)

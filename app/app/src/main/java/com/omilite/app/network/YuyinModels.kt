package com.omilite.app.network

import org.json.JSONArray
import org.json.JSONObject

/**
 * Data models for the Yuyin (余音) home server.
 *
 * The server is a plain HTTP + JSON API (see yuyin_server.py); these classes are the small subset
 * the Android client needs for pairing, uploading chunks, and showing the Today / Summary tabs.
 * Field names follow the server JSON; they were checked against the official iPhone client.
 */

data class YuyinConfig(
    val version: String,
    val engine: String,
    val retainDays: Int?,
    val voiceEnrolled: Boolean,
    val aiModel: String,
    val endpoints: List<String>
)

data class YuyinPairResult(
    val token: String,
    val deviceId: String,
    val endpoints: List<String>
)

data class YuyinChunkResult(
    val ok: Boolean,
    val frames: Int,
    val lost: Int,
    val duplicate: Boolean
)

data class YuyinLine(
    val id: Int,
    val t: Long,
    val text: String,
    /** "me" = the enrolled voice, "other" = someone else, "" = unknown. */
    val who: String,
    val spk: Int,
    val dur: Long,
    /** Low confidence: shown dimmer. */
    val low: Boolean,
    /** Unintelligible according to the server; hidden by default. */
    val hide: Boolean
)

data class YuyinSegment(
    val startMs: Long,
    val endMs: Long,
    val lines: List<YuyinLine>,
    val n: Int,
    val nClear: Int,
    val nMine: Int,
    val nOthers: Int
)

data class YuyinSceneSummaryBody(
    val title: String,
    val gist: String,
    val points: List<String>,
    val todos: List<String>
)

data class YuyinScene(
    val a: Long,
    val b: Long,
    val scene: String,
    val title: String,
    val ai: String,
    val source: String,
    val mode: String,
    val trust: String,
    val why: String,
    /** AI's "what was happening" (judge.doing); empty when the server has no AI judgement. */
    val judgeDoing: String,
    val summ: YuyinSceneSummaryBody?
)

data class YuyinDay(
    val date: String,
    /** day_ai.headline: one sentence about the day (only when the server has AI configured). */
    val headline: String,
    /** One line "different from usual", or empty. */
    val vsUsual: String,
    val sentences: Int,
    val recordedMs: Long,
    val speechMs: Long,
    val unclear: Int,
    val scenes: List<YuyinScene>,
    val segments: List<YuyinSegment>,
    val dayAiBody: String,
    val dayAiHighlights: List<String>,
    val dayAiTip: String
)

data class YuyinSummaryScene(
    val a: Long,
    val b: Long,
    val scene: String,
    val title: String,
    val source: String,
    val mode: String,
    val state: String,
    val n: Int,
    val clear: Int,
    val mine: Int,
    val sum: YuyinSceneSummaryBody?
)

data class YuyinSummary(
    val date: String,
    val busy: Boolean,
    val model: String,
    val scenes: List<YuyinSummaryScene>
)

/** JSON → model helpers. Kept tolerant: missing/mistyped fields fall back to empty values. */
internal object YuyinJson {

    fun str(o: JSONObject?, key: String): String {
        if (o == null || !o.has(key) || o.isNull(key)) return ""
        val value = o.opt(key) ?: return ""
        return value.toString()
    }

    fun list(o: JSONObject?, key: String): List<String> = stringList(if (o == null || !o.has(key)) null else o.opt(key))

    /** `endpoints` is a list of `{"url","name"}` objects in the real server; accept plain strings too. */
    fun urlList(o: JSONObject?, key: String): List<String> {
        val value = if (o == null || !o.has(key)) null else o.opt(key)
        if (value !is JSONArray) return stringList(value)
        return (0 until value.length()).mapNotNull { i ->
            when (val item = value.opt(i)) {
                null, JSONObject.NULL -> null
                is JSONObject -> item.optString("url", "").takeIf { it.isNotBlank() }
                else -> item.toString().takeIf { it.isNotBlank() }
            }
        }
    }

    fun stringList(value: Any?): List<String> = when (value) {
        null, JSONObject.NULL -> emptyList()
        is JSONArray -> (0 until value.length()).mapNotNull { i ->
            val item = value.opt(i)
            if (item == null || item == JSONObject.NULL) null else item.toString().takeIf { it.isNotBlank() }
        }
        is String -> if (value.isBlank()) emptyList() else listOf(value)
        else -> emptyList()
    }

    fun parseSummaryBody(o: JSONObject?): YuyinSceneSummaryBody? {
        if (o == null) return null
        return YuyinSceneSummaryBody(
            title = str(o, "title"),
            gist = str(o, "gist"),
            points = list(o, "points"),
            todos = list(o, "todos")
        )
    }

    fun parseLine(o: JSONObject): YuyinLine = YuyinLine(
        id = o.optInt("id", 0),
        t = o.optLong("t", 0L),
        text = str(o, "text"),
        who = str(o, "who"),
        spk = o.optInt("spk", -1),
        dur = o.optLong("dur", 0L),
        low = o.optBoolean("low", false),
        hide = o.optBoolean("hide", false)
    )

    fun parseSegment(o: JSONObject): YuyinSegment {
        val lines = o.optJSONArray("lines")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parseLine) }
        } ?: emptyList()
        return YuyinSegment(
            startMs = o.optLong("start_ms", 0L),
            endMs = o.optLong("end_ms", 0L),
            lines = lines,
            n = o.optInt("n", lines.size),
            nClear = o.optInt("n_clear", lines.count { !it.hide }),
            nMine = o.optInt("n_mine", lines.count { it.who == "me" && !it.hide }),
            nOthers = o.optInt("n_others", 0)
        )
    }

    fun parseScene(o: JSONObject): YuyinScene {
        val judge = o.optJSONObject("judge")
        val summ = o.optJSONObject("summ") ?: o.optJSONObject("sum")
        return YuyinScene(
            a = o.optLong("a", 0L),
            b = o.optLong("b", 0L),
            scene = str(o, "scene"),
            title = str(o, "title"),
            ai = str(o, "ai"),
            source = str(o, "source"),
            mode = str(o, "mode"),
            trust = str(o, "trust"),
            why = str(o, "why"),
            judgeDoing = str(judge, "doing"),
            summ = parseSummaryBody(summ)
        )
    }

    fun parseConfig(o: JSONObject): YuyinConfig {
        val voice = o.optJSONObject("voice")
        val retain = if (o.has("retain_days") && !o.isNull("retain_days")) o.optInt("retain_days") else null
        return YuyinConfig(
            version = str(o, "version"),
            engine = str(o, "engine"),
            retainDays = retain,
            voiceEnrolled = voice?.optBoolean("enrolled", false) ?: false,
            aiModel = str(o, "model"),
            endpoints = urlList(o, "endpoints")
        )
    }

    fun parsePair(o: JSONObject): YuyinPairResult = YuyinPairResult(
        token = str(o, "token"),
        deviceId = if (o.has("device_id") && !o.isNull("device_id")) o.opt("device_id").toString() else "",
        endpoints = urlList(o, "endpoints")
    )

    fun parseChunk(o: JSONObject): YuyinChunkResult = YuyinChunkResult(
        ok = o.optBoolean("ok", true),
        frames = o.optInt("frames", 0),
        lost = o.optInt("lost", 0),
        duplicate = o.optBoolean("duplicate", false)
    )

    fun parseDay(o: JSONObject): YuyinDay {
        val dayAi = o.optJSONObject("day_ai")
        val scenes = o.optJSONArray("scenes")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parseScene) }
        } ?: emptyList()
        val segments = o.optJSONArray("segments")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parseSegment) }
        } ?: emptyList()
        return YuyinDay(
            date = str(o, "date"),
            headline = str(dayAi, "headline"),
            vsUsual = str(o, "vs_usual"),
            sentences = o.optInt("sentences", 0),
            recordedMs = o.optLong("recorded_ms", 0L),
            speechMs = o.optLong("speech_ms", 0L),
            unclear = o.optInt("unclear", 0),
            scenes = scenes,
            segments = segments,
            dayAiBody = str(dayAi, "body"),
            dayAiHighlights = list(dayAi, "highlights"),
            dayAiTip = str(dayAi, "tip")
        )
    }

    fun parseSummaryScene(o: JSONObject): YuyinSummaryScene {
        val sum = o.optJSONObject("sum") ?: o.optJSONObject("summ")
        return YuyinSummaryScene(
            a = o.optLong("a", 0L),
            b = o.optLong("b", 0L),
            scene = str(o, "scene"),
            title = str(o, "title"),
            source = str(o, "source"),
            mode = str(o, "mode"),
            state = str(o, "state"),
            n = o.optInt("n", 0),
            clear = o.optInt("clear", 0),
            mine = o.optInt("mine", 0),
            sum = parseSummaryBody(sum)
        )
    }

    fun parseSummary(o: JSONObject): YuyinSummary {
        val scenes = o.optJSONArray("scenes")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parseSummaryScene) }
        } ?: emptyList()
        return YuyinSummary(
            date = str(o, "date"),
            busy = o.optBoolean("busy", false),
            model = str(o, "model"),
            scenes = scenes
        )
    }
}

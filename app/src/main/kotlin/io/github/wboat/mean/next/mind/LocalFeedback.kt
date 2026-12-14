package io.github.wboat.mean.next.mind

import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal enum class Event(val preference: String? = null, val response: Response? = null) {
    WAKE, ACCEPT, DISMISS, SAMPLE,
    SHORT("回答短一些"), QUESTION("多用提问，引我一起想", Response.ASK),
    LISTEN("多倾听，少给建议", Response.LISTEN), CONTINUE("写故事时，顺着我的笔调接一句", Response.CONTINUE),
}

/** A non-learning dismissal still has to survive process death and aging out of the sample window. */
internal data class Quiet(
    val dismissedAt: Long = -1L,
    val strikes: Map<Scene, Int> = emptyMap(),
) {
    fun blocks(scene: Scene, now: Long): Boolean =
        dismissedAt >= 0 && now - dismissedAt < 90_000L || strikes[scene] == 2

    fun after(scene: Scene, event: Event, now: Long): Quiet {
        val count = strikes[scene] ?: 0
        return when (event) {
            Event.DISMISS -> Quiet(now, strikes + (scene to minOf(2, count + 1)))
            Event.WAKE -> copy(strikes = strikes - scene)
            Event.ACCEPT -> if (count == 1) copy(strikes = strikes - scene) else this
            else -> this
        }
    }

    fun json(): JSONObject = JSONObject().apply {
        put("at", dismissedAt)
        for ((scene, count) in strikes) put(scene.name, count)
    }

    companion object {
        fun read(json: JSONObject): Quiet = Quiet(
            json.optLong("at", -1L),
            Scene.entries.associateWith { json.optInt(it.name, 0) }.filterValues { it in 1..2 },
        )
    }
}

/** Closed vocabulary, no document id, text, hash, command, response, or model output. */
internal data class Feedback(
    val event: Event,
    val at: Long,
    val scene: Scene? = null,
    val rhythm: Rhythm? = null,
    val before: Quiet? = null,
    val day: Long = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay(),
) {
    fun json(): JSONObject = JSONObject().apply {
        put("event", event.name.lowercase())
        put("at", at)
        put("day", day)
        scene?.let { put("scene", it.name) }
        rhythm?.let { put("rhythm", it.name) }
        before?.let { put("before", it.json()) }
    }

    companion object {
        fun read(json: JSONObject): Feedback? {
            val event = Event.entries.firstOrNull { it.name.lowercase() == json.optString("event") } ?: return null
            val at = json.optLong("at", -1L).takeIf { it >= 0 } ?: return null
            val rhythm = Rhythm.entries.firstOrNull { it.name == json.optString("rhythm") }
            return when {
                event.preference != null -> Feedback(event, at)
                event == Event.SAMPLE -> Feedback(event, at, rhythm = rhythm ?: return null)
                else -> Feedback(
                    event, at,
                    Scene.entries.firstOrNull { it.name == json.optString("scene") } ?: return null,
                    if (event == Event.DISMISS) null else rhythm,
                    Quiet.read(json.optJSONObject("before") ?: return null),
                    json.optLong("day", Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()),
                )
            }
        }
    }
}

internal fun JSONArray.objects(limit: Int): List<JSONObject> =
    (maxOf(0, length() - limit) until length()).mapNotNull { optJSONObject(it) }

/** Train on the older four fifths. Keep the newest labels out of the threshold candidates' scores. */
internal class Timing(log: List<Feedback>) {
    private val examples = log.filter { it.scene != null }.sortedBy { it.at }
    private val days = examples.map { it.day }.distinct().size
    private val ready = examples.size >= 20 && days >= 3 && examples.any { it.event == Event.DISMISS } &&
        examples.any { it.event != Event.DISMISS }

    val status: String get() = "时机反馈 ${examples.size} 次 · $days 个写作日 · " +
        if (ready) "可启用个性化时机" else "满 20 次、跨 3 天且有正负反馈后可个性化"

    // Null keeps the conservative default for sparse scenes. False reduces interruptions.
    fun predicts(scene: Scene): Boolean? {
        if (!ready || examples.count { it.scene == scene } < 4) return null
        val split = examples.size - examples.size / 5
        val train = examples.take(split)
        val scores = examples.drop(split).mapNotNull { row ->
            val kind = row.scene ?: return@mapNotNull null
            if (train.count { it.scene == kind } < 4) return@mapNotNull null
            score(train, kind) to (row.event != Event.DISMISS)
        }
        // Prefer fewer interruptions before optimizing recall. Break ties at the conservative prior.
        val threshold = listOf(0.75, 0.85, 0.65).minWith(
            compareBy<Double> { cut -> scores.count { !it.second && it.first >= cut } }
                .thenBy { cut -> scores.count { it.second && it.first < cut } },
        )
        return score(examples, scene) >= threshold
    }

    private fun score(rows: List<Feedback>, scene: Scene): Double {
        var total = 0.0
        var positive = 0.0
        var local = 0.0
        var localPositive = 0.0
        rows.forEachIndexed { index, row ->
            val weight = (1.0 + 0.5 * index / rows.size) * when (row.event) {
                Event.WAKE -> 1.0
                Event.ACCEPT -> 0.7
                else -> 1.5
            }
            total += weight
            if (row.event != Event.DISMISS) positive += weight
            if (row.scene == scene) {
                local += weight
                if (row.event != Event.DISMISS) localPositive += weight
            }
        }
        val prior = (positive + 1.0) / (total + 2.0)
        return (localPositive + 2 * prior) / (local + 2.0)
    }
}

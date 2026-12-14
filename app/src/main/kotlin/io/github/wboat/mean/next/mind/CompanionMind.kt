package io.github.wboat.mean.next.mind

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class Memo(val id: String, val text: String, val source: String, val time: Long)

private const val LOG_LIMIT = 256
private const val MEMO_LIMIT = 32
private const val TEXT_LIMIT = 240
private const val VERSION = 1

/**
 * Local, single-owner policy. The editor owns permission checks, pause scheduling and deduplication.
 * Supply only the author's pre-invocation paragraph tail, never a generated completion or selection edit.
 * Time values are epoch milliseconds. Reading a cue neither logs a sample nor sends a request.
 */
internal class CompanionMind(json: String? = null) {
    private var quiet = Quiet()
    private val log = mutableListOf<Feedback>()
    private val manual = linkedMapOf<String, Memo>()

    init {
        val root = json?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (root != null && root.optInt("version") == VERSION) {
            root.optJSONObject("quiet")?.let { quiet = Quiet.read(it) }
            root.optJSONArray("feedback")?.objects(LOG_LIMIT)?.mapNotNullTo(log) { Feedback.read(it) }
            root.optJSONArray("manual")?.objects(MEMO_LIMIT)?.forEach { item ->
                val id = item.optString("id")
                val text = (item.opt("text") as? String)?.let(::memoText).orEmpty()
                if (id.length in 1..64 && text.isNotEmpty()) {
                    manual[id] = Memo(id, text, "手动", item.optLong("time", 0))
                }
            }
        }
    }

    fun encode(): String = JSONObject().apply {
        put("version", VERSION)
        put("quiet", quiet.json())
        put("feedback", JSONArray().also { rows -> log.forEach { rows.put(it.json()) } })
        put("manual", JSONArray().also { rows ->
            manual.values.forEach { rows.put(JSONObject().put("id", it.id).put("text", it.text).put("time", it.time)) }
        })
    }.toString()

    fun symbols(line: String): List<String> = suggestSymbols(line)

    fun decide(line: String, now: Long, description: String, personalized: Boolean): Cue? {
        val context = contextFor(line) ?: return null
        if (quiet.blocks(context.scene, now)) return null
        val prediction = if (personalized) Timing(log).predicts(context.scene) else null
        if (prediction == false || context.scene == Scene.THOUGHT && prediction != true) return null
        val preference = if (personalized) preferences().firstNotNullOfOrNull { it.event.response } else null
        return context.cue(description, preference, learned = prediction == true)
    }

    /** Apply only interruption controls when learning is disabled. No new feedback is collected. */
    fun guard(line: String, event: String, now: Long) {
        val action = when (event) {
            "dismiss" -> Event.DISMISS
            "wake" -> Event.WAKE
            "accept" -> Event.ACCEPT
            else -> return
        }
        val scene = contextFor(line.substringBefore('@'))?.scene ?: return
        quiet = quiet.after(scene, action, now)
        // Undoing an older sample must not undo a subsequent non-learning dismissal.
        for (index in log.indices) {
            val row = log[index]
            val before = row.before ?: continue
            log[index] = row.copy(before = before.after(scene, action, now))
        }
    }

    fun observe(line: String, event: String, now: Long) {
        val action = Event.entries.firstOrNull { it.name.lowercase() == event } ?: return
        when {
            action == Event.SAMPLE -> sample(line, now)
            action.preference != null -> append(Feedback(action, now))
            else -> {
                val tail = line.substringBefore('@')
                val scene = contextFor(tail)?.scene ?: return
                val rhythm = if (action == Event.DISMISS) null else rhythmFor(tail)
                append(Feedback(action, now, scene, rhythm, quiet))
                quiet = quiet.after(scene, action, now)
            }
        }
    }

    /** Optional separate handwriting sample for passages without an invocation, never a timing label. */
    fun sample(line: String, now: Long) {
        val rhythm = rhythmFor(line) ?: return
        append(Feedback(Event.SAMPLE, now, rhythm = rhythm))
    }

    private fun append(row: Feedback) {
        if (log.size == LOG_LIMIT) log.removeAt(0)
        log.add(row)
    }

    fun undo(): Boolean {
        val row = log.removeLastOrNull() ?: return false
        row.before?.let { quiet = it }
        return true
    }

    fun reset() {
        log.clear()
        quiet = Quiet()
    }

    fun clear() {
        reset()
        manual.clear()
    }

    val canUndo: Boolean get() = log.isNotEmpty()
    val hasLearning: Boolean get() = canUndo || quiet != Quiet()
    val status: String get() = Timing(log).status

    val style: String get() {
        val rhythms = log.mapNotNull { it.rhythm }
        if (rhythms.isEmpty()) return ""
        return "${rhythms.size} 个手写样本 · ${styleSummary(rhythms)}"
    }

    private fun styleSummary(rhythms: List<Rhythm>): String {
        if (rhythms.size < 3) return "再写几句，看看你的节奏"
        val common = rhythms.groupingBy { it }.eachCount().maxBy { it.value }
        return if (common.value * 2 > rhythms.size) common.key.label else "长短句交替"
    }

    /** Only repeated, compatible preferences become summaries. A manual edit owns its slot. */
    private fun preferences(): List<Feedback> {
        val choices = log.filter { it.event.preference != null }
        val repeated = choices.groupingBy { it.event }.eachCount()
        return choices.asReversed().filter { repeated.getValue(it.event) >= 2 }
            .distinctBy { preferenceId(it.event) }
            .filterNot { manual.containsKey(preferenceId(it.event)) }
            .take(MEMO_LIMIT - manual.size)
    }

    private fun preferenceId(event: Event) = if (event == Event.SHORT) "length" else "response"

    val memories: List<Memo> get() = manual.values.sortedByDescending { it.time } + preferences().map {
        Memo(preferenceId(it.event), requireNotNull(it.event.preference), "反馈", it.at)
    }

    fun remember(text: String) {
        val value = memoText(text)
        if (value.isBlank() || memories.size >= MEMO_LIMIT) return
        val id = UUID.randomUUID().toString()
        manual[id] = Memo(id, value, "手动", System.currentTimeMillis())
    }

    fun edit(id: String, text: String) {
        val value = memoText(text)
        if (value.isBlank() || memories.none { it.id == id }) return
        forget(id)
        manual[id] = Memo(id, value, "手动", System.currentTimeMillis())
    }

    fun forget(id: String) {
        manual.remove(id)
        // Remove the contributing rows as well, so undo or a restart cannot resurrect a deleted summary.
        log.removeAll { it.event.preference != null && preferenceId(it.event) == id }
    }

    /** Explicitly authored memories have a separate authorization boundary at the call site. */
    fun guidance(): String = buildList {
        addAll(preferences().mapNotNull { it.event.preference })
        val rhythms = log.mapNotNull { it.rhythm }
        if (rhythms.size >= 3) add("作者${styleSummary(rhythms)}")
    }.joinToString("。")
}

private fun memoText(text: String): String = text.trim().take(TEXT_LIMIT).dropLastWhile { it.isHighSurrogate() }.trimEnd()

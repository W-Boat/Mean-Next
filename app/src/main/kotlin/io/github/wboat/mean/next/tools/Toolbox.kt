package io.github.wboat.mean.next.tools

import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.ui.Mark
import org.json.JSONArray
import org.json.JSONObject

internal enum class Command(val title: Int) {
    LEFT(R.string.tool_left), RIGHT(R.string.tool_right), EXTEND_LEFT(R.string.tool_extend_left), EXTEND_RIGHT(R.string.tool_extend_right),
    LINE_START(R.string.tool_start), LINE_END(R.string.tool_end), PARAGRAPH(R.string.tool_paragraph), ALL(R.string.tool_all),
    FIRST(R.string.tool_first), LAST(R.string.tool_last), COLLAPSE(R.string.tool_collapse), FIND(R.string.tool_find),
    COPY(R.string.tool_copy), PASTE(R.string.tool_paste), UNDO(R.string.tool_undo), REDO(R.string.tool_redo),
    RAISE(R.string.tool_raise), LOWER(R.string.tool_lower), INDENT(R.string.tool_indent), OUTDENT(R.string.tool_outdent),
    FORMAT(R.string.tool_format), DELETE(R.string.tool_delete), DRAG(R.string.tool_drag), KEYBOARD(R.string.tool_keyboard),
}

/** IDs, rather than executable strings, identify commands. A template can only insert text. */
internal data class ToolKey(
    val id: String, val label: String, val title: Int? = null,
    val left: String = "", val right: String = "", val linePrefix: Boolean = false,
    val command: Command? = null, val mark: Mark? = null, val wrap: Boolean = true,
) {
    val template get() = id.startsWith("t:")
    val symbol get() = id.startsWith("s:")

    companion object {
        fun template(name: String, left: String, right: String, wrap: Boolean = true) =
            ToolKey("t:$name", name, left = left, right = right, wrap = wrap)
    }
}

internal val editing = Command.entries.map { ToolKey("c:$it", it.name, it.title, command = it, mark = Mark.valueOf(it.name)) }

internal val punctuation = buildList<ToolKey> {
    fun symbol(text: String, title: Int, pair: Boolean = false) {
        add(ToolKey("s:$text", text, title, if (pair) text.take(1) else text, if (pair) text.drop(1) else ""))
    }
    symbol("“”", R.string.tool_quotes, true)
    symbol("《》", R.string.tool_book, true)
    symbol("——", R.string.tool_dash)
    symbol("……", R.string.tool_ellipsis)
    symbol("「」", R.string.tool_corner, true)
    symbol("（）", R.string.tool_round, true)
    symbol("‘’", R.string.tool_single, true)
    symbol("『』", R.string.tool_double_corner, true)
    symbol("【】", R.string.tool_square, true)
    symbol("〈〉", R.string.tool_angle, true)
    symbol("，", R.string.tool_comma)
    symbol("。", R.string.tool_period)
    symbol("、", R.string.tool_pause)
    symbol("？", R.string.tool_question)
    symbol("！", R.string.tool_exclamation)
    symbol("：", R.string.tool_colon)
    symbol("；", R.string.tool_semicolon)
    symbol("·", R.string.tool_dot)
    symbol("#", R.string.tool_hash)
    symbol("@", R.string.tool_at)
    symbol("()", R.string.tool_parens, true)
    symbol("[]", R.string.tool_brackets, true)
    symbol("{}", R.string.tool_braces, true)
    symbol("　", R.string.tool_space)
    symbol("\n", R.string.tool_break)
}

// Plain default strips only use editing and punctuation. Build the remaining catalogue
// on the first Markdown panel or saved configuration that actually needs it.
internal val markdown by lazy { markdownKeys() }

private fun markdownKeys() = buildList<ToolKey> {
    fun prefix(title: Int, mark: Mark?, value: String) = add(ToolKey("p:$value", value, title, left = value, linePrefix = true, mark = mark))
    fun wrap(title: Int, mark: Mark, left: String, right: String = left) = add(ToolKey("m:$left", left, title, left = left, right = right, mark = mark))
    listOf(R.string.tool_h1, R.string.tool_h2, R.string.tool_h3, R.string.tool_h4, R.string.tool_h5, R.string.tool_h6)
        .forEachIndexed { index, title -> prefix(title, null, "#".repeat(index + 1) + " ") }
    prefix(R.string.tool_quote, Mark.QUOTE, "> ")
    wrap(R.string.tool_bold, Mark.BOLD, "**")
    wrap(R.string.tool_italic, Mark.ITALIC, "*")
    wrap(R.string.tool_strike, Mark.STRIKE, "~~")
    wrap(R.string.tool_link, Mark.LINK, "[", "]()")
    prefix(R.string.tool_list, Mark.LIST, "- ")
    prefix(R.string.tool_number, Mark.NUMBERED, "1. ")
    prefix(R.string.tool_todo, Mark.TODO, "- [ ] ")
    prefix(R.string.tool_done, Mark.DONE, "- [x] ")
    wrap(R.string.tool_code, Mark.CODE, "`")
    wrap(R.string.tool_block, Mark.CODE_BLOCK, "```\n", "\n```")
    wrap(R.string.tool_formula, Mark.FORMULA, "$")
    wrap(R.string.tool_footnote, Mark.FOOTNOTE, "[^", "]")
}

private val builtIns by lazy { (editing + punctuation + markdown).associateBy { it.id } }
private val symbols by lazy { punctuation.associateBy { it.label } }
private val defaultPins = punctuation.take(6) + listOf(Command.REDO, Command.LEFT, Command.RIGHT, Command.DRAG, Command.PASTE).map { editing[it.ordinal] }

internal const val MAX_KEYS = 64
internal const val MAX_TEMPLATE = 4096
internal const val MAX_TITLE = 16

internal fun validTemplate(name: String, left: String, right: String): Boolean =
    name.isNotBlank() && name.length <= MAX_TITLE && name.none { it.isISOControl() || it == '\u2028' || it == '\u2029' } &&
        left.length + right.length in 1..MAX_TEMPLATE && listOf(name, left, right).all { value ->
            value.indices.none { i ->
                val c = value[i]
                c.isHighSurrogate() && value.getOrNull(i + 1)?.isLowSurrogate() != true ||
                    c.isLowSurrogate() && value.getOrNull(i - 1)?.isHighSurrogate() != true
            }
        }

internal data class Toolbox(
    val pins: List<ToolKey> = defaultPins, val templates: List<ToolKey> = emptyList(),
    // Legacy configurations have no split. Balance those once, then keep row membership on edits.
    val split: Int? = null,
) {
    val boundary get() = split ?: (pins.size + 1) / 2
    fun row(second: Boolean) = if (second) pins.drop(boundary) else pins.take(boundary)

    fun strip(suggestions: List<String>) = (suggestions.mapNotNull { symbols[it] } + pins).distinctBy { it.id }

    fun displayRows(rows: Int, suggestions: List<String>): Pair<List<ToolKey>, List<ToolKey>> {
        if (rows == 0) return emptyList<ToolKey>() to emptyList()
        val first = if (rows == 2) row(false) else pins
        val second = if (rows == 2) row(true) else emptyList()
        val withoutUndo = if (pins.any { it.command == Command.UNDO }) {
            first.filterNot { it.command == Command.UNDO } to second.filterNot { it.command == Command.UNDO }
        } else first to second
        return withSuggestions(withoutUndo, suggestions)
    }

    fun withSuggestions(base: Pair<List<ToolKey>, List<ToolKey>>, suggestions: List<String>): Pair<List<ToolKey>, List<ToolKey>> {
        if (suggestions.isEmpty()) return base
        val extra = suggestions.mapNotNull { symbols[it] }.distinct().filterNot { it in pins }
        return if (extra.isEmpty()) base else (base.first + extra) to base.second
    }

    fun toggle(key: ToolKey): Toolbox {
        val old = pins.indexOf(key)
        return when {
            old >= 0 -> copy(pins = pins - key, split = split?.let { if (old < it) it - 1 else it })
            split == null -> copy(pins = pins + key)
            else -> copy(pins = pins.toMutableList().apply { add(boundary, key) }, split = boundary + 1)
        }
    }

    fun place(key: ToolKey, second: Boolean, index: Int): Toolbox {
        if (key !in pins) return this
        val firstRow = (row(false) - key).toMutableList()
        val secondRow = (row(true) - key).toMutableList()
        val dest = if (second) secondRow else firstRow
        dest.add(index.coerceIn(0, dest.size), key)
        return copy(pins = firstRow + secondRow, split = firstRow.size)
    }

    fun move(key: ToolKey, step: Int, inTemplates: Boolean = false): Toolbox {
        val keys = if (inTemplates) templates else pins
        val from = keys.indexOf(key)
        val to = from + step
        if (from < 0 || to !in keys.indices) return this
        val moved = keys.toMutableList().apply { add(to, removeAt(from)) }
        return if (inTemplates) copy(templates = moved) else copy(pins = moved)
    }

    fun update(old: ToolKey?, key: ToolKey): Toolbox {
        if (old == null) return (if (pins.size < MAX_KEYS) toggle(key) else this).copy(templates = templates + key)
        return copy(templates = templates.map { if (it == old) key else it }, pins = pins.map { if (it == old) key else it })
    }

    fun remove(key: ToolKey) = (if (key in pins) toggle(key) else this).copy(templates = templates - key)

    fun encode(): String? {
        if (pins.size > MAX_KEYS || templates.size > MAX_KEYS || boundary !in 0..pins.size) return null
        val items = JSONArray()
        val known = builtIns.toMutableMap()
        for (key in templates) {
            if (!validTemplate(key.label, key.left, key.right) || key != ToolKey.template(key.label, key.left, key.right, key.wrap) ||
                known.put(key.id, key) != null) return null
            items.put(JSONArray().put(key.label).put(key.left).put(key.right).also { if (!key.wrap) it.put(false) })
        }
        if (pins.any { known[it.id] != it } || pins.distinct().size != pins.size) return null
        return JSONObject().put("templates", items).put("pins", JSONArray(pins.map { it.id }))
            .also { if (split != null) it.put("split", split) }
            .toString().takeIf { it.length <= 64_000 }
    }

    companion object {
        fun decode(value: String): Toolbox {
            if (value.isBlank() || value.length > 64_000) return Toolbox()
            return runCatching {
                val root = JSONObject(value)
                val items = root.getJSONArray("templates")
                val pinned = root.getJSONArray("pins")
                require(items.length() <= MAX_KEYS && pinned.length() <= MAX_KEYS)
                val known = builtIns.toMutableMap()
                val templates = List(items.length()) { i ->
                    val row = items.getJSONArray(i)
                    val key = ToolKey.template(row.get(0) as String, row.get(1) as String, row.get(2) as String, row.optBoolean(3, true))
                    require(validTemplate(key.label, key.left, key.right) && known.put(key.id, key) == null)
                    key
                }
                val entries = List(pinned.length()) { known[pinned.get(it) as String] }
                val first = root.optInt("split", -1).takeIf { it in 0..entries.size }
                Toolbox(entries.filterNotNull().distinct(), templates, first?.let { entries.take(it).filterNotNull().distinct().size })
            }.getOrDefault(Toolbox())
        }
    }
}

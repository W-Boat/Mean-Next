package io.github.wboat.mean.next.ai

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject

internal data class SurfaceNode(val kind: String, val children: List<SurfaceNode> = emptyList(),
                               val index: Int = -1, val tabs: List<String> = emptyList())
internal data class SurfaceItem(val kind: String, val text: String, val checked: Boolean = false,
                                val choices: List<String> = emptyList(), val limit: Int = 1,
                                val min: Float = 0f, val max: Float = 100f, val number: Float = 0f)

internal data class AnswerSurface(val items: List<SurfaceItem>, val root: SurfaceNode? = null) {
    // Local fields, form answers and tab state are deliberately absent from the model context.
    val plainText: String = buildList<String> {
        fun visit(node: SurfaceNode) {
            if (node.index >= 0) {
                val item = items[node.index]
                when (item.kind) {
                    "divider", "icon" -> Unit
                    "check" -> add("- [${if (item.checked) 'x' else ' '}] ${item.text}")
                    "choice" -> { add(item.text); addAll(item.choices) }
                    else -> add(item.text)
                }
            }
            if (!node.kind.startsWith("Button:")) node.children.forEachIndexed { i, child -> node.tabs.getOrNull(i)?.let { add(it) }; visit(child) }
        }
        if (root == null) items.indices.forEach { visit(SurfaceNode("leaf", index = it)) } else visit(root)
    }.joinToString("\n")
}

private const val MAX_COMPONENTS = 64

// Read only the value types in this subset. Reject duplicate names before a DOM can overwrite them.
private fun JsonReader.value(depth: Int): Any {
    require(depth <= 12)
    return when (peek()) {
        JsonToken.BEGIN_OBJECT -> JSONObject().also { obj ->
            beginObject()
            while (hasNext()) {
                val name = nextName()
                require(obj.length() < 8 && !obj.has(name))
                obj.put(name, value(depth + 1))
            }
            endObject()
        }
        JsonToken.BEGIN_ARRAY -> JSONArray().also { array ->
            beginArray()
            while (hasNext()) {
                require(array.length() < MAX_COMPONENTS)
                array.put(value(depth + 1))
            }
            endArray()
        }
        JsonToken.STRING -> nextString()
        JsonToken.BOOLEAN -> nextBoolean()
        JsonToken.NUMBER -> nextDouble().also { require(it.isFinite()) }
        else -> throw IllegalArgumentException()
    }
}

private fun readSurfaceJson(source: String) = JsonReader(source.reader()).use { reader ->
    reader.value(0).also { require(reader.peek() == JsonToken.END_DOCUMENT) }
}

private fun JSONObject.only(vararg names: String) = apply {
    require(length() == names.size && names.all { has(it) })
}

private fun JSONObject.allow(vararg fields: String) = apply { require(keys().asSequence().all { it in fields }) }
private fun JSONObject.number(name: String, fallback: Float): Float {
    if (!has(name)) return fallback
    val value = get(name)
    val raw = if (value is JSONObject) value.only("literalNumber").get("literalNumber") else value
    return (raw as Number).toFloat().also { require(it.isFinite() && it in -1000000f..1000000f) }
}

private fun identifier(value: Any?): String {
    require(value is String && value.length in 1..128 && value.isNotBlank())
    return value
}

private fun JSONObject.literal(name: String): String {
    val text = getJSONObject(name).only("literalString").get("literalString")
    require(text is String && text.length in 1..8192)
    require(text.any { !it.isWhitespace() && it.category != CharCategory.FORMAT })
    require(text.none { it.isISOControl() && it !in "\n\r\t" } && Charsets.UTF_8.newEncoder().canEncode(text))
    return text
}

// A single complete v0.8 snapshot. Never discard prose, unknown messages or unreachable nodes.
internal fun parseAnswerSurface(raw: String): AnswerSurface? {
    if (raw.length > MAX_REPLY) return null
    var source = raw.trim()
    if (source.startsWith("```")) {
        if (source.substringBefore('\n').trimEnd().lowercase() !in setOf("```a2ui", "```json", "```jsonl") ||
            source.substringAfterLast('\n').trim() != "```"
        ) return null
        source = source.substringAfter('\n').substringBeforeLast('\n').trim()
    }
    if (!source.startsWith('[') && !source.startsWith('{')) return null
    return try {
        val messages = if (source.startsWith('[')) {
            readSurfaceJson(source) as JSONArray
        } else {
            // Models also pretty-print JSONL. Keep strict parsing of the two independent objects.
            var depth = 0
            var quoted = false
            var escaped = false
            var split = -1
            for ((index, c) in source.withIndex()) {
                if (escaped) { escaped = false; continue }
                if (quoted && c == '\\') { escaped = true; continue }
                if (c == '"') quoted = !quoted
                if (quoted) continue
                if (c == '{') depth++
                if (c == '}' && --depth == 0) { split = index + 1; break }
            }
            require(split in 1 until source.length && source[split].isWhitespace())
            JSONArray().put(readSurfaceJson(source.substring(0, split))).put(readSurfaceJson(source.substring(split).trim()))
        }
        require(messages.length() == 2)
        val update = messages.getJSONObject(0).only("surfaceUpdate").getJSONObject("surfaceUpdate")
        val begin = messages.getJSONObject(1).only("beginRendering").getJSONObject("beginRendering")
        update.only("surfaceId", "components")
        begin.only("surfaceId", "root")
        require(identifier(update.get("surfaceId")) == begin.get("surfaceId"))
        val components = update.getJSONArray("components")
        val pending = mutableMapOf<String, JSONObject>()
        for (i in 0 until components.length()) {
            val node = components.getJSONObject(i).only("id", "component")
            require(pending.put(identifier(node.get("id")), node.getJSONObject("component")) == null)
        }
        val items = mutableListOf<SurfaceItem>()
        fun visit(id: Any?, depth: Int, inTabs: Boolean = false, trigger: Boolean = false): SurfaceNode {
            require(depth <= 12)
            // Consume each node once. A cycle, shared child or missing reference fails identically.
            val component = requireNotNull(pending.remove(identifier(id)))
            require(component.length() == 1)
            val type = component.keys().next()
            val props = component.getJSONObject(type)
            when (type) {
                "Column", "Row", "List" -> {
                    val children = props.only("children").getJSONObject("children")
                        .only("explicitList").getJSONArray("explicitList")
                    require(children.length() > 0)
                    return SurfaceNode(type, List(children.length()) { visit(children.get(it), depth + 1, inTabs) })
                }
                "Card" -> return SurfaceNode(type, listOf(visit(props.only("child").get("child"), depth + 1, inTabs)))
                "Button" -> {
                    props.allow("child", "action", "primary")
                    val action = props.getJSONObject("action").only("name").get("name")
                    require(action == "reset" || inTabs && (action == "next" || action == "previous") || trigger && action == "reveal")
                    val child = visit(props.get("child"), depth + 1)
                    require(child.kind == "Text")
                    return SurfaceNode("Button:$action", listOf(child))
                }
                "Icon" -> {
                    val name = props.only("name").literal("name")
                    require(name in setOf("check", "star", "favorite", "info", "warning", "schedule", "bookmark", "edit", "search", "add", "close"))
                    items += SurfaceItem("icon", name)
                }
                "Tabs" -> {
                    val entries = props.only("tabItems").getJSONArray("tabItems")
                    require(entries.length() in 1..12)
                    val tabs = List(entries.length()) { entries.getJSONObject(it).only("title", "child") }
                    return SurfaceNode(type, tabs.map { visit(it.get("child"), depth + 1, true) }, tabs = tabs.map { it.literal("title") })
                }
                "Modal" -> {
                    props.only("entryPointChild", "contentChild")
                    val entry = visit(props.get("entryPointChild"), depth + 1, trigger = true)
                    require(entry.kind == "Text" || entry.kind == "Button:reveal")
                    return SurfaceNode(type, listOf(entry, visit(props.get("contentChild"), depth + 1, inTabs)))
                }
                "MultipleChoice" -> {
                    props.allow("label", "options", "maxAllowedSelections", "selections")
                    if (props.has("selections")) require(props.getJSONObject("selections").only("literalArray").getJSONArray("literalArray").length() == 0)
                    val options = props.getJSONArray("options")
                    require(options.length() in 1..24)
                    val ids = mutableSetOf<String>()
                    val labels = List(options.length()) { i ->
                        val option = options.getJSONObject(i).only("label", "value")
                        require(ids.add(identifier(option.get("value"))))
                        option.literal("label")
                    }
                    val limit = props.number("maxAllowedSelections", 1f)
                    require(limit % 1f == 0f && limit.toInt() in 1..labels.size)
                    items += SurfaceItem("choice", if (props.has("label")) props.literal("label") else "选择", choices = labels, limit = limit.toInt())
                }
                "Slider", "Progress" -> {
                    props.allow("label", "minValue", "maxValue", "value")
                    val min = props.number("minValue", 0f)
                    val max = props.number("maxValue", 100f)
                    val current = props.number("value", min)
                    require(min < max && current in min..max)
                    items += SurfaceItem(if (type == "Slider") "slider" else "progress", props.literal("label"), min = min, max = max, number = current)
                }
                "TextField" -> {
                    props.allow("label", "textFieldType", "text")
                    require(props.opt("textFieldType") in listOf(null, "shortText", "longText", "number"))
                    if (props.has("text")) require(props.getJSONObject("text").only("literalString").get("literalString") == "")
                    items += SurfaceItem("field", props.literal("label"))
                }
                "DateTimeInput" -> {
                    props.allow("label", "enableDate", "enableTime")
                    val date = if (props.has("enableDate")) props.get("enableDate") as Boolean else true
                    val time = if (props.has("enableTime")) props.get("enableTime") as Boolean else false
                    require(date || time)
                    items += SurfaceItem(if (!date) "time" else if (!time) "date" else "datetime", props.literal("label"))
                }
                "Text" -> {
                    if (props.has("usageHint")) props.only("text", "usageHint") else props.only("text")
                    val kind = when (props.opt("usageHint")) {
                        "h1" -> "title"
                        "h2" -> "heading"
                        null, "body" -> "body"
                        else -> throw IllegalArgumentException()
                    }
                    items += SurfaceItem(kind, props.literal("text"))
                }
                "Divider" -> {
                    if (props.length() > 0) require(props.only("axis").get("axis") == "horizontal")
                    items += SurfaceItem("divider", "")
                }
                "CheckBox" -> {
                    val value = props.only("label", "value").getJSONObject("value").only("literalBoolean")
                    items += SurfaceItem("check", props.literal("label"), value.get("literalBoolean") as Boolean)
                }
                else -> throw IllegalArgumentException()
            }
            return SurfaceNode(type, index = items.lastIndex)
        }
        val root = visit(begin.get("root"), 1)
        require(pending.isEmpty() && items.any { it.kind != "divider" })
        AnswerSurface(items, root).also { require(it.plainText.length <= MAX_REPLY) }
    } catch (_: Exception) {
        null
    }
}

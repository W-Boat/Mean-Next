package io.github.wboat.mean.next.ai

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject

internal data class SurfaceItem(val kind: String, val text: String, val checked: Boolean = false)

internal data class AnswerSurface(val items: List<SurfaceItem>) {
    val plainText: String = items.filterNot { it.kind == "divider" }.joinToString("\n") {
        if (it.kind == "check") "- [${if (it.checked) 'x' else ' '}] ${it.text}" else it.text
    }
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
                require(obj.length() < 4 && !obj.has(name))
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
        else -> throw IllegalArgumentException()
    }
}

private fun readSurfaceJson(source: String) = JsonReader(source.reader()).use { reader ->
    reader.value(0).also { require(reader.peek() == JsonToken.END_DOCUMENT) }
}

private fun JSONObject.only(vararg names: String) = apply {
    require(length() == names.size && names.all { has(it) })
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
        if (!source.substringBefore('\n').trimEnd().equals("```a2ui", ignoreCase = true) ||
            source.substringAfterLast('\n').trim() != "```"
        ) return null
        source = source.substringAfter('\n').substringBeforeLast('\n').trim()
    }
    if (!source.startsWith('[') && !source.startsWith('{')) return null
    return try {
        val messages = if (source.startsWith('[')) {
            readSurfaceJson(source) as JSONArray
        } else {
            val lines = source.lineSequence().filterNot { it.isBlank() }.take(3).toList()
            require(lines.size == 2)
            JSONArray().put(readSurfaceJson(lines[0])).put(readSurfaceJson(lines[1]))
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
        fun visit(id: Any?, depth: Int) {
            require(depth <= 12)
            // Consume each node once. A cycle, shared child or missing reference fails identically.
            val component = requireNotNull(pending.remove(identifier(id)))
            require(component.length() == 1)
            val type = component.keys().next()
            val props = component.getJSONObject(type)
            when (type) {
                "Column", "Row" -> {
                    val children = props.only("children").getJSONObject("children")
                        .only("explicitList").getJSONArray("explicitList")
                    require(children.length() > 0)
                    for (i in 0 until children.length()) visit(children.get(i), depth + 1)
                }
                "Card" -> visit(props.only("child").get("child"), depth + 1)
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
        }
        visit(begin.get("root"), 1)
        require(pending.isEmpty() && items.any { it.kind != "divider" })
        AnswerSurface(items)
    } catch (_: Exception) {
        null
    }
}

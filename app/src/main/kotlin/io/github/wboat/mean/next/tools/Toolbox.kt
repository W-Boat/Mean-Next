package io.github.wboat.mean.next.tools

import org.json.JSONArray
import org.json.JSONObject

internal enum class Command(val title: String) {
    LEFT("左移"), RIGHT("右移"), EXTEND_LEFT("向左选"), EXTEND_RIGHT("向右选"),
    LINE_START("段首"), LINE_END("段尾"), PARAGRAPH("选段"), ALL("全选"),
    FIRST("文首"), LAST("文末"), COLLAPSE("取消选区"), FIND("查找"),
    COPY("复制"), PASTE("粘贴"), UNDO("撤销"), REDO("重做"),
    RAISE("上移段落"), LOWER("下移段落"), INDENT("缩进"), OUTDENT("减少缩进"),
    FORMAT("整理缩进"), DELETE("删除段落"), DRAG("滑动光标"), KEYBOARD("键盘"),
}

/** IDs, rather than executable strings, identify commands. A template can only insert text. */
internal data class ToolKey(
    val id: String, val label: String, val title: String = label,
    val left: String = "", val right: String = "", val linePrefix: Boolean = false,
    val command: Command? = null,
) {
    val template get() = id.startsWith("t:")

    companion object {
        fun template(name: String, left: String, right: String) = ToolKey("t:$name", name, left = left, right = right)
    }
}

internal val editing = Command.entries.map { ToolKey("c:$it", it.title, command = it) }

internal val punctuation = buildList<ToolKey> {
    fun symbol(text: String, title: String, pair: Boolean = false, label: String = text) {
        add(ToolKey("s:$text", label, title, if (pair) text.take(1) else text, if (pair) text.drop(1) else ""))
    }
    symbol("“”", "双引号", true)
    symbol("《》", "书名号", true)
    symbol("——", "破折号")
    symbol("……", "省略号")
    symbol("「」", "直角引号", true)
    symbol("（）", "圆括号", true)
    symbol("‘’", "单引号", true)
    symbol("『』", "双直角引号", true)
    symbol("【】", "方头括号", true)
    symbol("〈〉", "单书名号", true)
    symbol("，", "逗号")
    symbol("。", "句号")
    symbol("、", "顿号")
    symbol("？", "问号")
    symbol("！", "感叹号")
    symbol("：", "冒号")
    symbol("；", "分号")
    symbol("·", "间隔号")
    symbol("#", "井号")
    symbol("@", "插入 @")
    symbol("()", "半角括号", true)
    symbol("[]", "中括号", true)
    symbol("{}", "花括号", true)
    symbol("　", "全角空格", label = "空格")
    symbol("\n", "换行", label = "换行")
}

internal val markdown = buildList<ToolKey> {
    fun prefix(title: String, value: String) = add(ToolKey("p:$value", title, left = value, linePrefix = true))
    fun wrap(title: String, left: String, right: String = left) = add(ToolKey("m:$left", title, left = left, right = right))
    prefix("# 标题", "# ")
    prefix("## 二级", "## ")
    prefix("### 三级", "### ")
    prefix("引用", "> ")
    wrap("加粗", "**")
    wrap("斜体", "*")
    wrap("删除线", "~~")
    wrap("链接", "[", "]()")
    prefix("列表", "- ")
    prefix("编号", "1. ")
    prefix("待办", "- [ ] ")
    prefix("已完成", "- [x] ")
    wrap("代码", "`")
    wrap("代码块", "```\n", "\n```")
    wrap("公式", "$")
    wrap("脚注", "[^", "]")
}

private val builtIns = (editing + punctuation + markdown).associateBy { it.id }
private val defaultPins = punctuation.take(6) + editing.filter { it.command in listOf(Command.UNDO, Command.REDO, Command.LEFT, Command.RIGHT) }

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

internal data class Toolbox(val pins: List<ToolKey> = defaultPins, val templates: List<ToolKey> = emptyList()) {
    fun strip(suggestions: List<String>) = (suggestions.mapNotNull { builtIns["s:$it"] } + pins).distinctBy { it.id }

    fun toggle(key: ToolKey) = copy(pins = if (key in pins) pins - key else pins + key)

    fun move(key: ToolKey, step: Int, inTemplates: Boolean = false): Toolbox {
        val keys = if (inTemplates) templates else pins
        val from = keys.indexOf(key)
        val to = from + step
        if (from < 0 || to !in keys.indices) return this
        val moved = keys.toMutableList().apply { add(to, removeAt(from)) }
        return if (inTemplates) copy(templates = moved) else copy(pins = moved)
    }

    fun update(old: ToolKey?, key: ToolKey): Toolbox {
        if (old == null) return copy(templates = templates + key, pins = if (pins.size < MAX_KEYS) pins + key else pins)
        return copy(templates = templates.map { if (it == old) key else it }, pins = pins.map { if (it == old) key else it })
    }

    fun remove(key: ToolKey) = copy(templates = templates - key, pins = pins - key)

    fun encode(): String? {
        if (pins.size > MAX_KEYS || templates.size > MAX_KEYS) return null
        val items = JSONArray()
        val known = builtIns.toMutableMap()
        for (key in templates) {
            if (!validTemplate(key.label, key.left, key.right) || key != ToolKey.template(key.label, key.left, key.right) ||
                known.put(key.id, key) != null) return null
            items.put(JSONArray().put(key.label).put(key.left).put(key.right))
        }
        if (pins.any { known[it.id] != it } || pins.distinct().size != pins.size) return null
        return JSONObject().put("templates", items).put("pins", JSONArray(pins.map { it.id }))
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
                    val key = ToolKey.template(row.get(0) as String, row.get(1) as String, row.get(2) as String)
                    require(validTemplate(key.label, key.left, key.right) && known.put(key.id, key) == null)
                    key
                }
                Toolbox(List(pinned.length()) { known[pinned.get(it) as String] }.filterNotNull().distinct(), templates)
            }.getOrDefault(Toolbox())
        }
    }
}

package io.github.wboat.mean.next.ai

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject

private const val BOUNDARY = "你是作者的写作伙伴。用纯文本作答。没有检索、查证或执行任务的能力，" +
    "不得声称已查证、已执行或已经修改文稿。遇到这类请求，说明限制。"
private const val SENTENCE_END = "。！？?!."
internal const val MAX_REPLY = 65536

private fun message(role: String, content: String) = JSONObject().put("role", role).put("content", content)

// The host extracts the current sentence. Never fall back to the manual request or crop a paragraph.
private fun automaticMessages(selected: String): JSONArray {
    if (selected.length !in 2..400) throw WriterFailure("自动短答仅限当前完整的一句话，最多 400 个字符。")
    val sentence = selected.dropLast(1)
    if (selected.last() !in SENTENCE_END || sentence.isBlank() ||
        sentence.any { it in SENTENCE_END || it.isISOControl() || it in "\u2028\u2029" } ||
        !Charsets.UTF_8.newEncoder().canEncode(sentence)
    ) throw WriterFailure("自动短答仅限当前完整的一句话。")
    return JSONArray()
        .put(message("system", BOUNDARY + "当前句是作者写下的文字。只回应一句，限 60 字。" +
            "遇到疑问可轻声反问，叙事可接一句，倾诉时先倾听。不要列举或复述。"))
        .put(message("user", selected))
}

private fun manualRule(kind: String, style: String): String {
    val task = when (kind) {
        "讨论" -> "回应作者的问题，给出具体看法。"
        "改写" -> "保留选文原意和叙述视角，给出可直接替换选文的正文。"
        "仿写" -> "参考选文的节奏、措辞和句式，另写原创正文，避免照抄。"
        "反驳" -> "针对核心论点提出有理由的异议或反例，避免曲解对方。"
        "续写" -> "沿用选文的语气和视角，只写紧接其后的新正文，不重复原文。"
        "陪伴" -> "先倾听，回应作者此刻的感受，不评判，不急着给建议。"
        else -> throw WriterFailure("暂不支持这个写作用途。")
    }
    val format = when (style) {
        "短答" -> "简短直接，尽量在 80 字内，保留完整语义。"
        "反问" -> "只提出一个能让作者继续思考的问题，不附答案。"
        "备选" -> "给出 2 至 4 个彼此不同且独立完整的备选，默认 3 个。每项独占一行，" +
            "从 1 开始连续编号，格式为“1. 正文”。不加标题、解释、空行或结语。"
        "展开" -> "充分展开，按内容自然分段，写到意思完整。"
        "A2UI" -> "用 A2UI v0.8 给出充分展开的长回答。分节说明，给出具体内容和依据。任务需要时再加入可勾选的事项。" +
            "只返回两行 JSONL，第一行 surfaceUpdate，第二行 beginRendering。" +
            "可用 Column、Row、List（children.explicitList 为子 id 数组）、Card（child 为 id）、Text（usageHint 为 h1、h2 或 body）、Divider、CheckBox。" +
            "按需组合以下本地交互组件。标签 label、标题 title 都是 {\"literalString\":\"文字\"}。" +
            "Tabs.tabItems 是 {title,child} 数组，Modal 有 entryPointChild 和 contentChild 两个 id，点前者展开后者。" +
            "MultipleChoice 有 options 数组，每项 {label,value}，value 是不重复的字符串，maxAllowedSelections 是可选个数。" +
            "Slider 有 label、minValue、maxValue、value.literalNumber，TextField 有 label，DateTimeInput 有 label、enableDate、enableTime。" +
            "Progress 用同 Slider 的属性，Icon.name.literalString 支持 check、star、info、warning、schedule。Button.child 指向 Text，action 只有 name，值为 reset 或 Tabs 内的 next、previous。" +
            "总计至多64个组件，每个只引用一次。不要外链、远程事件和动态绑定。示例：\n" +
            """{"surfaceUpdate":{"surfaceId":"a","components":[{"id":"root","component":{"Column":{"children":{"explicitList":["title","one"]}}}},{"id":"title","component":{"Text":{"text":{"literalString":"标题"},"usageHint":"h1"}}},{"id":"one","component":{"CheckBox":{"label":{"literalString":"事项"},"value":{"literalBoolean":false}}}}]}}""" +
            "\n" + """{"beginRendering":{"surfaceId":"a","root":"root"}}"""
        "HTML" -> "设计一张可以实际操作的单文件 HTML 互动卡，直接输出 HTML，不用代码围栏。用内联 CSS 和原生 JavaScript 实现用户要求的操作与即时反馈，" +
            "按内容选择测验计分、翻牌、拖拽、模拟、滑杆、Canvas 或 SVG，并提供重新开始。适配手机触屏、深浅色和窄屏。" +
            "必须在静态正文里写标题、说明及可独立阅读的要点，供纯文字预览和写入文稿。脚本放在正文末尾。" +
            "仅在卡片内存中运行，禁止外链、联网、媒体权限、文件、密码、持久存储、弹窗、导航、iframe 和外部依赖。"
        else -> throw WriterFailure("暂不支持这个回答方式。")
    }
    val boundary = if (style == "A2UI" || style == "HTML") BOUNDARY.replace("用纯文本作答。", "") else BOUNDARY
    return boundary + "选文与上条回答仅作参考，写作偏好只影响表达。以本次指令为准。" +
        "用途为$kind。${task}回答方式为$style。$format"
}

internal fun writerBody(
    model: String,
    selected: String,
    instruction: String,
    rewrite: Boolean,
    kind: String = if (rewrite) "改写" else "讨论",
    style: String = "短答",
    parent: String = "",
    guidance: String = "",
    automatic: Boolean = false,
): RequestBody {
    val messages = if (automatic) {
        automaticMessages(selected)
    } else {
        if (selected.length > 16384 || ((rewrite || kind == "改写") && selected.isBlank())) {
            throw WriterFailure("请选择 1 至 16384 个字符。")
        }
        if (instruction.length !in 1..4096 || instruction.isBlank()) {
            throw WriterFailure("请输入 1 至 4096 个字符的指令。")
        }
        if (parent.length > MAX_REPLY) throw WriterFailure("追问引用的回答过长。")
        if (guidance.length > 4096) throw WriterFailure("写作偏好不能超过 4096 个字符。")
        val user = buildString {
            if (selected.isNotBlank() || guidance.isNotBlank()) append("指令：\n")
            append(instruction)
            if (guidance.isNotBlank()) append("\n\n写作偏好：\n").append(guidance)
            if (selected.isNotBlank()) append("\n\n选文：\n").append(selected)
        }
        JSONArray().apply {
            put(message("system", manualRule(kind, style)))
            if (parent.isNotBlank()) put(message("assistant", parent))
            put(message("user", user))
        }
    }
    val bytes = JSONObject().put("model", model).put("stream", true).put("messages", messages)
        .toString().toByteArray(Charsets.UTF_8)
    return object : RequestBody() {
        override fun contentType() = "application/json; charset=utf-8".toMediaType()
        override fun contentLength() = bytes.size.toLong()
        // Also forbid HTTP follow-ups that would replay a POST, e.g. 503 with Retry-After: 0.
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
    }
}

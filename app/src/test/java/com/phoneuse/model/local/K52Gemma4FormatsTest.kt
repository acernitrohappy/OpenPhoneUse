package com.phoneuse.model.local

import com.phoneuse.model.InputItem
import com.phoneuse.model.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K52: the shapes in which Gemma 4 (and small models in general) write a tool call as text, on samples of the
 * format (Google's Gemma 4 function-calling page: `<|tool_call>call:name{key:<|"|>v<|"|>}<tool_call|>`, the thinking
 * channel `<|channel>thought …<channel|>`, vLLM's Gemma 4 parser notes: a stray ')' after the call, a call that ends
 * the thinking). The loose shapes are read only for the tools the step offered, so prose stays prose.
 */
class K52Gemma4FormatsTest {
    private fun json(s: String) = Json.parseToJsonElement(s)
    private val known = setOf("tap", "open_app", "get_screen", "finish", "type_text", "press_key")

    private fun one(text: String): LocalCall {
        val (calls, rest) = Gemma4ToolCalls.extract(text, known)
        assertEquals(text, 1, calls.size)
        assertEquals(text, "", rest)
        return calls.single()
    }

    @Test fun theNativeSyntaxWithItsSpecialTokensLost() {
        // The detokenizer dropped <|tool_call>, <tool_call|> and <|"|>.
        val c = one("call:open_app{name:Настройки}")
        assertEquals("open_app", c.name)
        assertEquals(json("""{"name":"Настройки"}"""), json(c.argumentsJson))
        assertEquals(json("""{"index":6}"""), json(one("call:tap{index:6}").argumentsJson))
        // A stray ')' after the call.
        assertEquals(json("""{"index":6}"""), json(one("<|tool_call>call:tap{index:6})<tool_call|>").argumentsJson))
        assertEquals(json("""{"index":6}"""), json(one("call:tap{index:6})").argumentsJson))
        // «recall:» in prose is not a call, nor a call of a tool this step does not offer.
        assertTrue(Gemma4ToolCalls.extract("Recall:{x} is a word", known).first.isEmpty())
        assertTrue(Gemma4ToolCalls.extract("call:delete_all{}", known).first.isEmpty())
    }

    @Test fun fencedToolCodeJsonAndPythonBlocks() {
        assertEquals("tap", one("```tool_code\nprint(default_api.tap(index=6))\n```").name)
        assertEquals(json("""{"index":6}"""), json(one("```tool_code\ntap(index=6)\n```").argumentsJson))
        assertEquals(
            json("""{"index":3,"text":"привет","submit":true}"""),
            json(one("```python\ntype_text(index=3, text='привет', submit=True)\n```").argumentsJson),
        )
        assertEquals(json("""{"name":"Настройки"}"""), json(one("```json\n{\"name\": \"open_app\", \"arguments\": {\"name\": \"Настройки\"}}\n```").argumentsJson))
        assertEquals("get_screen", one("```tool_call\ncall:get_screen{}\n```").name)
        // A block of words is not a call and stays.
        val (none, rest) = Gemma4ToolCalls.extract("```\nВерсия Android: 14\n```", known)
        assertTrue(none.isEmpty())
        assertEquals("```\nВерсия Android: 14\n```", rest)
    }

    @Test fun bareJsonShapes() {
        assertEquals(json("""{"index":6}"""), json(one("""{"name":"tap","parameters":{"index":6}}""").argumentsJson))
        assertEquals(json("""{"index":6}"""), json(one("""{"type":"function","function":{"name":"tap","arguments":"{\"index\":6}"}}""").argumentsJson))
        assertEquals(json("""{"index":6}"""), json(one("""{"tap":{"index":6}}""").argumentsJson))
        val (two, rest) = Gemma4ToolCalls.extract("""Нажимаю. {"tool_calls":[{"name":"tap","arguments":{"index":6}},{"name":"get_screen"}]}""", known)
        assertEquals(listOf("tap", "get_screen"), two.map { it.name })
        assertEquals("Нажимаю.", rest)
        // JSON that is not a call stays text.
        assertTrue(Gemma4ToolCalls.extract("""Ответ: {"version": 14}""", known).first.isEmpty())
    }

    @Test fun aPythonCallAloneOnItsLine() {
        val (calls, rest) = Gemma4ToolCalls.extract("Открываю «О телефоне».\ntap(index=7)", known)
        assertEquals("tap", calls.single().name)
        assertEquals(json("""{"index":7}"""), json(calls.single().argumentsJson))
        assertEquals("Открываю «О телефоне».", rest)
        // Inside a sentence, positional, or an unknown function: not a call.
        assertTrue(Gemma4ToolCalls.extract("Я бы вызвал tap(index=7), но не буду", known).first.isEmpty())
        assertTrue(Gemma4ToolCalls.extract("tap(7)", known).first.isEmpty())
        assertTrue(Gemma4ToolCalls.extract("print(version=14)", known).first.isEmpty())
        assertEquals("""{"key":"back"}""", Gemma4ToolCalls.pythonCall("press_key(key=\"back\")", known)!!.argumentsJson)
        assertNull(Gemma4ToolCalls.pythonArgs("7"))
    }

    @Test fun withoutTheOfferedNamesOnlyTheStrictShapesAreRead() {
        // Older callers (the diagnostics' tool check) keep the strict reading.
        assertTrue(Gemma4ToolCalls.extract("call:tap{index:6}").first.isEmpty())
        assertEquals("tap", Gemma4ToolCalls.extract("<|tool_call>call:tap{index:6}<tool_call|>").first.single().name)
    }

    @Test fun thinkingThatReachedTheTextIsSplitOff() {
        val (text, thought) = Gemma4ToolCalls.splitThinking("<|channel>thought\nНужно открыть «О телефоне».<channel|>Сейчас посмотрю.")
        assertEquals("Сейчас посмотрю.", text)
        assertEquals("Нужно открыть «О телефоне».", thought)
        // A call ends an open thinking block (vLLM: the tool call is an implicit end of the reasoning).
        val reply = LocalReply("<|channel>thought\nЭкран — настройки, жму пункт 6.<|tool_call>call:tap{index:6}<tool_call|>", emptyList())
        val (calls, rest) = Gemma4ToolCalls.read(reply, known)
        assertEquals("tap", calls.single().name)
        assertEquals("", rest)
        // Only thinking with a call in it: the call is the step (K48), in any shape.
        val inThought = Gemma4ToolCalls.read(LocalReply("", emptyList(), thought = "Нажму пункт: tap(index=6)\ncall:tap{index:6}"), known)
        assertEquals("tap", inThought.first.first().name)
        // Words beside a thought keep the K48 rule: the words are the reply.
        val words = Gemma4ToolCalls.read(LocalReply("Android 14", emptyList(), thought = "call:tap{index:6}"), known)
        assertTrue(words.first.isEmpty())
        assertEquals("Android 14", words.second)
    }

    @Test fun shapesForTheReport() {
        assertEquals("gemma4", Gemma4ToolCalls.shape("<|tool_call>call:tap{index:}<tool_call|>"))
        assertEquals("gemma4-bare", Gemma4ToolCalls.shape("call:tap{index:6}"))
        assertEquals("tool_code", Gemma4ToolCalls.shape("```tool_code\ntap(6)\n```"))
        assertEquals("json", Gemma4ToolCalls.shape("""{"name": "tap"}"""))
        assertEquals("python", Gemma4ToolCalls.shape("tap(index=6)"))
        assertEquals("markdown", Gemma4ToolCalls.shape("```\nx\n```"))
        assertEquals("thinking", Gemma4ToolCalls.shape("<|channel>thought"))
        assertEquals("prose", Gemma4ToolCalls.shape("Версия Android — 14."))
    }

    @Test fun theClientTakesALooseCallForAnOfferedTool() = runBlocking {
        val engine = object : LocalEngine {
            override val supportsImages = false
            override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession = object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply {
                    val text = "Открою раздел.\n```tool_code\nprint(default_api.tap(index=6))\n```"
                    onText(text)
                    return LocalReply(text, emptyList(), "stop")
                }

                override fun close() = Unit
            }

            override fun close() = Unit
        }
        val streamed = StringBuilder()
        val tap = ToolSpec("tap", "Tap element [index].", JsonObject(emptyMap()))
        val turn = LocalModelClient(LocalRuntime(kotlinx.coroutines.sync.Mutex()) { engine })
            .next("system", listOf(InputItem.UserText("Открой «О телефоне»")), listOf(tap)) { streamed.append(it) }
        assertEquals("tap", turn.calls.single().name)
        assertEquals(json("""{"index":6}"""), json(turn.calls.single().argumentsJson))
        assertEquals("Открою раздел.", turn.text)
        // The block itself is never shown while it streams.
        assertEquals("Открою раздел.\n", streamed.toString())
    }
}

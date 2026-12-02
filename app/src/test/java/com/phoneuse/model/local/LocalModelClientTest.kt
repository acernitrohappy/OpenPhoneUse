package com.phoneuse.model.local

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelException
import com.phoneuse.model.ToolSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

/** The local provider against a fake engine: no model file, no native code. */
class LocalModelClientTest {

    /** Answers each send with the next of [replies]; records what it was asked. */
    private class FakeEngine(
        override val supportsImages: Boolean = true,
        val replies: ArrayDeque<LocalReply> = ArrayDeque(),
        val streamed: List<String>? = null,
        val fail: Throwable? = null,
    ) : LocalEngine {
        data class Opened(val system: String, val tools: List<LocalToolSpec>, val history: List<LocalMessage>)

        val opened = ArrayList<Opened>()
        val sent = ArrayList<LocalMessage>()

        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
            opened += Opened(system, tools, history)
            return object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply {
                    fail?.let { throw it }
                    sent += message
                    val reply = replies.removeFirst()
                    (streamed ?: listOf(reply.text)).forEach(onText)
                    return reply
                }

                override fun close() = Unit
            }
        }

        override fun close() = Unit
    }

    private val tap = ToolSpec(
        "tap",
        "Tap a point on the screen.",
        buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("x") { put("type", "integer"); put("description", "x in pixels") }
                putJsonObject("y") { put("type", "integer"); put("description", "y in pixels") }
            }
            putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("x")); add(kotlinx.serialization.json.JsonPrimitive("y")) }
        },
    )

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test fun aRequestWithToolsComesBackAsAProjectToolCall() = runTest {
        val engine = FakeEngine(replies = ArrayDeque(listOf(LocalReply("", listOf(LocalCall("tap", """{"x":120,"y":300}"""))))))
        val runtime = LocalRuntime { engine }
        val client = LocalModelClient(runtime)

        val turn = client.next("You control the phone.", listOf(InputItem.UserText("Open settings")), listOf(tap))

        // The engine got the system prompt, the tool as an OpenAPI description, and the user's message.
        val opened = engine.opened.single()
        assertEquals("You control the phone.", opened.system)
        val declared = args(opened.tools.single().descriptionJson)
        assertEquals("tap", declared["name"]!!.jsonPrimitive.content)
        assertFalse("additionalProperties" in declared["parameters"]!!.jsonObject)
        assertEquals(LocalMessage.User("Open settings"), engine.sent.single())
        // ... and the reply is a call the agent can run.
        val call = turn.calls.single()
        assertEquals("tap", call.name)
        assertEquals(args("""{"x":120,"y":300}"""), args(call.argumentsJson))
        assertTrue(call.callId.startsWith("local_"))
        assertNull(turn.text)
    }

    @Test fun theToolOutputGoesBackByNameAndTheOpenConversationIsReused() = runTest {
        val engine = FakeEngine(
            replies = ArrayDeque(
                listOf(
                    LocalReply("", listOf(LocalCall("tap", """{"x":1,"y":2}"""))),
                    LocalReply("Done.", emptyList()),
                ),
            ),
        )
        val runtime = LocalRuntime { engine }
        val client = LocalModelClient(runtime, images = false)
        val input = arrayListOf<InputItem>(InputItem.UserText("Open settings"))
        val first = client.next("sys", input, listOf(tap))
        input += first.calls
        input += InputItem.FunctionOutput(first.calls.single().callId, "OK: tapped")

        val second = client.next("sys", input, listOf(tap))

        assertEquals("Done.", second.text)
        assertEquals(LocalMessage.Tool(listOf(LocalToolResponse("tap", "OK: tapped"))), engine.sent.last())
        // The history was what the open conversation already held: no second prefill.
        assertEquals(1, runtime.opened)
    }

    @Test fun aChangedHistoryOpensTheConversationAnew() = runTest {
        val engine = FakeEngine(replies = ArrayDeque(listOf(LocalReply("A", emptyList()), LocalReply("B", emptyList()))))
        val runtime = LocalRuntime { engine }
        val client = LocalModelClient(runtime)
        client.next("sys", listOf(InputItem.UserText("one")), emptyList())
        client.next("sys", listOf(InputItem.UserText("other"), InputItem.AssistantText("A"), InputItem.UserText("two")), emptyList())
        assertEquals(2, runtime.opened)
        assertEquals(listOf(LocalMessage.User("other"), LocalMessage.Model("A")), engine.opened.last().history)
    }

    @Test fun aCallWrittenAsGemmaTextIsParsedAndNotShown() = runTest {
        val raw = "Sure. <|tool_call>call:finish{summary:<|\"|>Done, {ok}<|\"|>,success:true,steps:[1,2]}<tool_call|>"
        val engine = FakeEngine(
            replies = ArrayDeque(listOf(LocalReply(raw, emptyList()))),
            streamed = listOf("Sure. <", "|tool_", "call>call:finish{summary:<|\"|>Done, {ok}<|\"|>,success:true,steps:[1,2]}<tool_call|>"),
        )
        val shown = StringBuilder()
        val turn = LocalModelClient(LocalRuntime { engine }).next("sys", listOf(InputItem.UserText("hi")), emptyList(), { shown.append(it) })
        val call = turn.calls.single()
        assertEquals("finish", call.name)
        assertEquals(args("""{"summary":"Done, {ok}","success":true,"steps":[1,2]}"""), args(call.argumentsJson))
        assertEquals("Sure.", turn.text)
        assertEquals("Sure. ", shown.toString())
    }

    @Test fun onlyTheNewestScreenshotIsSentAndNoneInTextOnlyMode() = runTest {
        val jpeg = byteArrayOf(-1, -40, -1, 1)
        val b64 = Base64.getEncoder().encodeToString(jpeg)
        val input = listOf(
            InputItem.UserText("look"),
            InputItem.UserImage(b64),
            InputItem.AssistantText("ok"),
            InputItem.UserText("again"),
            InputItem.UserImage(b64),
        )
        val withImages = FakeEngine(replies = ArrayDeque(listOf(LocalReply("x", emptyList()))))
        LocalModelClient(LocalRuntime { withImages }).next("sys", input, emptyList())
        val last = withImages.sent.single() as LocalMessage.User
        assertEquals(1, last.images.size)
        assertTrue(last.images.single().contentEquals(jpeg))
        val older = withImages.opened.single().history.first() as LocalMessage.User
        assertTrue(older.images.isEmpty())
        assertTrue(older.text.contains(LocalPrompt.IMAGE_DROPPED))

        val textOnly = FakeEngine(replies = ArrayDeque(listOf(LocalReply("x", emptyList()))))
        LocalModelClient(LocalRuntime { textOnly }, images = false).next("sys", input, emptyList())
        assertTrue((textOnly.sent.single() as LocalMessage.User).images.isEmpty())

        val noVision = FakeEngine(supportsImages = false, replies = ArrayDeque(listOf(LocalReply("x", emptyList()))))
        LocalModelClient(LocalRuntime { noVision }).next("sys", input, emptyList())
        assertTrue((noVision.sent.single() as LocalMessage.User).images.isEmpty())
    }

    @Test fun aLongRunIsCutToTheWindowFromTheOldestEnd() = runTest {
        val config = LocalModelConfig(contextTokens = 2_000, replyTokens = 200, maxToolOutputChars = 500)
        val input = ArrayList<InputItem>()
        repeat(40) { i ->
            input += InputItem.UserText("step $i " + "x".repeat(300))
            input += InputItem.AssistantText("reply $i")
        }
        input += InputItem.UserText("now")
        val engine = FakeEngine(replies = ArrayDeque(listOf(LocalReply("x", emptyList()))))
        LocalModelClient(LocalRuntime { engine }, config).next("sys", input, emptyList())
        val history = engine.opened.single().history
        assertTrue(history.size in 2 until 80)
        assertTrue(history.first() is LocalMessage.User)
        assertEquals("reply 39", (history.last() as LocalMessage.Model).text)
        assertEquals(LocalMessage.User("now"), engine.sent.single())
        assertTrue(history.sumOf { LocalPrompt.cost(it, config) } <= config.contextTokens)
    }

    @Test fun aLongToolOutputIsCut() {
        val config = LocalModelConfig(maxToolOutputChars = 100)
        val req = LocalPrompt.build(
            "sys",
            listOf(InputItem.UserText("go"), InputItem.FunctionCall("local_1_0", "read", "{}"), InputItem.FunctionOutput("local_1_0", "y".repeat(5_000))),
            emptyList(), config, images = true, turnOf = { it.split('_').getOrNull(1) },
        )
        val out = (req.last as LocalMessage.Tool).responses.single()
        assertEquals("read", out.name)
        assertTrue(out.response.length < 200 && out.response.endsWith(LocalPrompt.CUT))
    }

    @Test fun anEngineFailureIsAModelException() = runTest {
        val engine = FakeEngine(fail = LocalEngineException("context full", contextFull = true, retryable = true))
        try {
            LocalModelClient(LocalRuntime { engine }).next("sys", listOf(InputItem.UserText("hi")), emptyList())
            fail("expected a ModelException")
        } catch (e: ModelException) {
            assertNull(e.status)
            assertEquals("context_length_exceeded", e.code)
        }
    }

    @Test fun aModelThatCannotLoadIsNotRetried() = runTest {
        val runtime = LocalRuntime { throw LocalEngineException("No local model file.") }
        try {
            LocalModelClient(runtime).next("sys", listOf(InputItem.UserText("hi")), emptyList())
            fail("expected a ModelException")
        } catch (e: ModelException) {
            assertFalse(e.retryable)
        }
    }
}

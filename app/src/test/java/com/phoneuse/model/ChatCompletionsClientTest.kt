package com.phoneuse.model

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ChatCompletionsClientTest {
    private lateinit var server: MockWebServer
    private val http = OkHttpClient()

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private fun endpoint() = ChatCompletionsClient.Endpoint(server.url("/v1/").toString(), "check the key")
    private fun client(model: String = "grok-test") =
        ChatCompletionsClient(endpoint(), "test-key", ModelOptions(model, fast = false, effort = "low"), http)

    private val tool = ToolSpec("tap", "Tap a node", buildJsonObject { put("type", "object") })

    private fun sse(vararg chunks: String) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(chunks.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n")

    private fun bodyOf(req: okhttp3.mockwebserver.RecordedRequest) = Json.parseToJsonElement(req.body.readUtf8()).jsonObject

    @Test fun sendsChatCompletionsShapeWithKeyInHeaderOnly() = runBlocking {
        server.enqueue(sse("""{"choices":[{"delta":{"content":"hi"},"finish_reason":"stop"}]}"""))
        client().next("be helpful", listOf(InputItem.UserText("hello")), listOf(tool)) {}
        val req = server.takeRequest()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer test-key", req.getHeader("Authorization"))
        assertFalse(req.requestUrl.toString().contains("test-key"))
        val body = bodyOf(req)
        assertEquals("grok-test", body["model"]!!.jsonPrimitive.content)
        assertEquals("true", body["stream"]!!.jsonPrimitive.content)
        assertEquals("low", body["reasoning_effort"]!!.jsonPrimitive.content)
        val messages = body["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("be helpful", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        val fn = body["tools"]!!.jsonArray[0].jsonObject
        assertEquals("function", fn["type"]!!.jsonPrimitive.content)
        assertEquals("tap", fn["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test fun nvidiaSuperUsesDocumentedEffortAndSerialToolCalls() {
        val c = ChatCompletionsClient(
            com.phoneuse.app.ModelProviders.compatibleEndpoint(com.phoneuse.app.CompatibleEndpoints.NVIDIA_BASE_URL),
            "test-key", ModelOptions("nvidia/nemotron-3.5-super-vl-120b-a12b", false, "medium"), http,
        )
        val body = Json.parseToJsonElement(c.body("i", listOf(InputItem.UserText("go")), listOf(tool), "medium")).jsonObject
        assertEquals("low", body["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals("false", body["parallel_tool_calls"]!!.jsonPrimitive.content)
        assertEquals("tap", body["tools"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        val other = Json.parseToJsonElement(client().body("i", emptyList(), listOf(tool), "medium")).jsonObject
        assertEquals("medium", other["reasoning_effort"]!!.jsonPrimitive.content)
        assertFalse(other.containsKey("parallel_tool_calls"))
    }

    @Test fun streamsTextAndAccumulatesToolCallsByIndexWithUsage() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"content":"Hel"}}]}""",
                """{"choices":[{"delta":{"content":"lo"}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"tap","arguments":"{\"in"}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"dex\":3}"}}]}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":100,"completion_tokens":20,"prompt_tokens_details":{"cached_tokens":64}}}""",
            ),
        )
        val deltas = ArrayList<String>()
        val turn = client().next("i", listOf(InputItem.UserText("go")), listOf(tool)) { deltas += it }
        assertEquals(listOf("Hel", "lo"), deltas)
        assertEquals("Hello", turn.text)
        assertEquals(InputItem.FunctionCall("c1", "tap", """{"index":3}"""), turn.calls.single())
        assertEquals(Usage(100, 20, 64), turn.usage)
    }

    @Test fun aTurnGoesBackAsOneAssistantMessageThenToolMessagesThenTheScreenshot() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"tap","arguments":"{}"}},{"index":1,"id":"b","function":{"name":"tap","arguments":"{}"}}]}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
            ),
        )
        val c = client()
        val first = c.next("i", listOf(InputItem.UserText("go")), listOf(tool)) {}
        server.takeRequest()
        server.enqueue(sse("""{"choices":[{"delta":{"content":"done"},"finish_reason":"stop"}]}"""))
        // The agent loop's order: call, output, image, call, output.
        val input = listOf(
            InputItem.UserText("go"),
            first.calls[0], InputItem.FunctionOutput("a", "OK 1"), InputItem.UserImage("SU1H", "image/jpeg"),
            first.calls[1], InputItem.FunctionOutput("b", "OK 2"),
        )
        c.next("i", input, listOf(tool)) {}
        val messages = bodyOf(server.takeRequest())["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user", "assistant", "tool", "tool", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
        assertEquals(2, messages[2]["tool_calls"]!!.jsonArray.size)
        val image = messages[5]["content"]!!.jsonArray[0].jsonObject
        assertEquals("image_url", image["type"]!!.jsonPrimitive.content)
        assertTrue(image["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content.startsWith("data:image/jpeg;base64,SU1H"))
    }

    @Test fun geminiThoughtSignaturesComeBackWithTheirCall() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"id":"g1","type":"function","function":{"name":"tap","arguments":"{}"},"extra_content":{"google":{"thought_signature":"SIG"}}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )
        val c = client("gemini-test")
        val call = c.next("i", listOf(InputItem.UserText("go")), listOf(tool)) {}.calls.single()
        assertEquals("SIG", call.extra!!["google"]!!.jsonObject["thought_signature"]!!.jsonPrimitive.content)
        server.takeRequest()
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        c.next("i", listOf(InputItem.UserText("go"), call, InputItem.FunctionOutput("g1", "OK")), listOf(tool)) {}
        val sent = bodyOf(server.takeRequest())["messages"]!!.jsonArray[2].jsonObject["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("SIG", sent["extra_content"]!!.jsonObject["google"]!!.jsonObject["thought_signature"]!!.jsonPrimitive.content)
    }

    @Test fun aModelThatRejectsReasoningEffortIsAskedAgainWithoutIt() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Unknown parameter: reasoning_effort"}}"""))
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        val turn = client("no-effort-model").next("i", listOf(InputItem.UserText("go")), emptyList()) {}
        assertEquals("ok", turn.text)
        assertTrue(bodyOf(server.takeRequest()).containsKey("reasoning_effort"))
        assertFalse(bodyOf(server.takeRequest()).containsKey("reasoning_effort"))
    }

    // GOLOS K24 F4 (K22 level B): Ollama answers 400 "<model> does not support thinking" to reasoning_effort, in either
    // error shape; the client asks once more without it, and does not send it to that model again.
    @Test fun ollamaSayingTheModelDoesNotSupportThinkingIsAskedAgainWithoutReasoningEffort() = runBlocking {
        for ((model, error) in listOf(
            "qwen2.5:3b-k24a" to """{"error":"\"qwen2.5:3b\" does not support thinking"}""",
            "qwen2.5:3b-k24b" to """{"error":{"message":"\"qwen2.5:3b\" does not support thinking","type":"api_error","param":null,"code":null}}""",
        )) {
            server.enqueue(MockResponse().setResponseCode(400).setBody(error))
            server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
            server.enqueue(sse("""{"choices":[{"delta":{"content":"again"},"finish_reason":"stop"}]}"""))
            val c = client(model)
            assertEquals("ok", c.next("i", listOf(InputItem.UserText("go")), listOf(tool)) {}.text)
            assertTrue(bodyOf(server.takeRequest()).containsKey("reasoning_effort"))
            assertFalse(bodyOf(server.takeRequest()).containsKey("reasoning_effort"))
            // The next step of the same model goes without it right away: one request, no 400.
            assertEquals("again", c.next("i", listOf(InputItem.UserText("go")), listOf(tool)) {}.text)
            assertFalse(bodyOf(server.takeRequest()).containsKey("reasoning_effort"))
        }
    }

    @Test fun anotherBadRequestIsNotRetriedWithoutReasoningEffort() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid tool schema"}"""))
        try {
            client("k24-other-400").next("i", listOf(InputItem.UserText("go")), listOf(tool)) {}
            fail("expected ModelException")
        } catch (e: ModelException) {
            assertEquals(400, e.status)
        }
        assertEquals(1, server.requestCount)
        // The wording the client recognizes.
        val c = client("k24-words")
        // GOLOS K31 (bench run 3): qwen3 in Ollama 0.12.11 answers reasoning_effort "low" with this.
        for (m in listOf("\"x\" does not support thinking", "thinking is not supported for this model", "model doesn't support reasoning", "think value \"low\" is not supported for this model")) {
            assertTrue(m, c.rejectsEffort(m))
        }
        assertFalse(c.rejectsEffort("invalid tool schema"))
    }

    @Test fun aBadKeyIsReportedAsTheProvidersKeyMessage() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"bad key"}"""))
        try {
            client().next("i", listOf(InputItem.UserText("go")), emptyList()) {}
            fail("expected ModelException")
        } catch (e: ModelException) {
            assertEquals(401, e.status)
            assertEquals("check the key", e.message)
        }
    }

    @Test fun aStreamThatEndsUnfinishedIsMarkedAsEndedEarly() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("""data: {"choices":[{"delta":{"content":"x"}}]}""" + "\n\n"))
        try {
            client().next("i", listOf(InputItem.UserText("go")), emptyList()) {}
            fail("expected ModelException")
        } catch (e: ModelException) {
            assertEquals(ModelFailure.STREAM_ENDED, e.failure)
        }
    }

    @Test fun listsModelsWithoutThePrefix() {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"models/gemini-x"},{"id":"grok-y"}]}"""))
        assertEquals(listOf("gemini-x", "grok-y"), ChatCompletionsClient.listModels(endpoint(), "test-key", http))
        assertEquals("/v1/models", server.takeRequest().path)
    }

    @Test fun otherProvidersReasoningIsNotSent() = runBlocking {
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        val openAi = InputItem.Reasoning(buildJsonObject { put("type", "reasoning"); put("encrypted_content", "x") })
        client().next("i", listOf(InputItem.UserText("go"), openAi), emptyList()) {}
        val text = server.takeRequest().body.readUtf8()
        assertFalse(text, text.contains("encrypted_content"))
        assertNull((Json.parseToJsonElement(text) as JsonObject)["reasoning"])
    }
}

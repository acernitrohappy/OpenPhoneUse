package com.phoneuse.model.local

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** GOLOS K48: what the phone's model leaves in an "empty" reply, read honestly. */
class K48LocalEmptyReplyTest {
    private class OneReply(private val reply: LocalReply) : LocalEngine {
        override val supportsImages: Boolean = false
        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession =
            object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply = reply
                override fun close() = Unit
            }

        override fun close() = Unit
    }

    private fun client(reply: LocalReply) = LocalModelClient(LocalRuntime { OneReply(reply) })

    private val hi = listOf(InputItem.UserText("hi"))

    @Test fun anEmptyReplyAtTheWindowsEndIsAContextOverflow() = runBlocking {
        try {
            client(LocalReply("", emptyList(), finishReason = "max_tokens")).next("sys", hi, emptyList())
            fail("expected a ModelException")
        } catch (e: ModelException) {
            assertEquals("context_length_exceeded", e.code)
            assertTrue(!e.retryable)
        }
    }

    @Test fun anEmptyReplyThatStoppedIsAnEmptyTurn() = runBlocking {
        val turn = client(LocalReply("", emptyList(), finishReason = "stop")).next("sys", hi, emptyList())
        assertNull(turn.text)
        assertTrue(turn.calls.isEmpty())
    }

    @Test fun aCallWrittenInTheThinkingChannelIsTheStep() = runBlocking {
        val thought = "I should tap it. <|tool_call>call:tap{index:12}<tool_call|>"
        val turn = client(LocalReply("", emptyList(), finishReason = "stop", thought = thought)).next("sys", hi, emptyList())
        assertNull(turn.text)
        assertEquals("tap", turn.calls.single().name)
        assertEquals("""{"index":12}""", turn.calls.single().argumentsJson)
    }

    @Test fun aThoughtWithoutACallIsStillEmpty() = runBlocking {
        val turn = client(LocalReply("", emptyList(), thought = "Let me think about the settings screen")).next("sys", hi, emptyList())
        assertNull(turn.text)
        assertTrue(turn.calls.isEmpty())
    }

    @Test fun theWindowIsReportedForTheAgentsBudget() {
        val c: ModelClient = LocalModelClient(LocalRuntime { OneReply(LocalReply("x", emptyList())) }, LocalModelConfig(contextTokens = 8_192))
        assertEquals(8_192, c.contextTokens)
    }

    @Test fun theEnginesParseErrorGivesTheReplyWithoutItsErrorText() {
        val msg = "Status Code: 3. Message: Failed to parse tool calls from code block: call:tap{index:}\n" +
            "full response: <|tool_call>call:tap{index:}<tool_call|>\nerror: unexpected token"
        assertEquals("<|tool_call>call:tap{index:}<tool_call|>", Gemma4ToolCalls.rawReply(msg))
        assertEquals("raw", Gemma4ToolCalls.rawReply("Failed to parse tool calls: response: raw"))
    }
}

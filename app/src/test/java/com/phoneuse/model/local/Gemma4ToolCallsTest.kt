package com.phoneuse.model.local

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Gemma4ToolCallsTest {
    private fun json(s: String) = Json.parseToJsonElement(s)

    @Test fun readsNestedObjectsArraysAndNumbers() {
        val (calls, rest) = Gemma4ToolCalls.extract(
            "<|tool_call>call:show_card{card:{kind:<|\"|>stat<|\"|>,items:[{v:-1.5},{v:2}]},flag:false,none:null}<tool_call|>",
        )
        assertEquals("", rest)
        assertEquals("show_card", calls.single().name)
        assertEquals(json("""{"card":{"kind":"stat","items":[{"v":-1.5},{"v":2}]},"flag":false,"none":null}"""), json(calls.single().argumentsJson))
    }

    @Test fun readsSeveralCallsAndKeepsTheText() {
        val (calls, rest) = Gemma4ToolCalls.extract("a <|tool_call>call:t{x:1}<tool_call|> b <|tool_call>call:t{x:2}<tool_call|>")
        assertEquals(listOf("""{"x":1}""", """{"x":2}"""), calls.map { it.argumentsJson })
        assertEquals("a  b", rest)
    }

    @Test fun readsAJsonCallInToolCallTags() {
        val (calls, _) = Gemma4ToolCalls.extract("""<tool_call>{"name":"tap","arguments":{"x":3}}</tool_call>""")
        assertEquals("tap", calls.single().name)
        assertEquals(json("""{"x":3}"""), json(calls.single().argumentsJson))
    }

    @Test fun aBrokenCallStaysInTheText() {
        val text = "<|tool_call>call:tap{x:<|\"|>unterminated}<tool_call|>"
        val (calls, rest) = Gemma4ToolCalls.extract(text)
        assertTrue(calls.isEmpty())
        assertEquals(text, rest)
        assertNull(Gemma4ToolCalls.parseNative("call:{x:1}"))
    }

    @Test fun aBareWordValueBecomesAString() {
        assertEquals(json("""{"app":"settings","n":7}"""), json(Gemma4ToolCalls.parseNative("call:open{app:settings,n:7}")!!.argumentsJson))
    }
}

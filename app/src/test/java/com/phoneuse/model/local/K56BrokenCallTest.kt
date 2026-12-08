package com.phoneuse.model.local

import com.phoneuse.model.CallMarkers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K56 (D10), from the phone: «Помощник сообщил: <|call>call:tap{index:tap{index:3,x:…78}<tool_call|>». A broken
 * (nested) call is read from its innermost arguments when that is unambiguous; anything with a call's service marks is
 * never an answer, and no text for the user shows them.
 */
class K56BrokenCallTest {
    private val known = setOf("tap", "scroll", "type_text", "finish", "get_screen")

    @Test fun theNestedCallFromThePhoneIsReadAsTapIndexThree() {
        for (text in listOf(
            "<|call>call:tap{index:tap{index:3,x:178}<tool_call|>",
            "<|call>call:tap{index:tap{index:3,x:…78}<tool_call|>",
            "call:tap{index:tap{index:3}}",
            "<|tool_call>call:tap{index:tap{index:3,x:178}<tool_call|>",
        )) {
            val (calls, left) = Gemma4ToolCalls.extract(text, known)
            assertEquals(text, listOf(LocalCall("tap", """{"index":3}""")), calls)
            assertFalse(text, CallMarkers.has(left))
            assertEquals(text, "", left)
        }
        // Words before it stay; the call goes.
        val (calls, left) = Gemma4ToolCalls.extract("Нажимаю. <|call>call:tap{index:tap{index:5}<tool_call|>", known)
        assertEquals(listOf(LocalCall("tap", """{"index":5}""")), calls)
        assertEquals("Нажимаю.", left)
        // A whole point inside is kept with the index.
        assertEquals(
            listOf(LocalCall("tap", """{"index":3,"x":10,"y":20}""")),
            Gemma4ToolCalls.extract("call:tap{index:tap{index:3,x:10,y:20}", known).first,
        )
    }

    @Test fun anAmbiguousOrUnknownNestedCallIsNotGuessed() {
        for (text in listOf(
            // Another tool inside: which one was meant?
            "call:tap{index:scroll{direction:down}",
            // Arguments after the inner block.
            "call:tap{index:tap{index:3},x:5",
            // A tool this run does not offer.
            "call:explode{index:explode{index:3}",
            // Nothing left after the cut-off values.
            "call:tap{index:tap{x:…78}",
        )) {
            val (calls, left) = Gemma4ToolCalls.extract(text, known)
            assertTrue(text, calls.isEmpty())
            assertTrue(text, CallMarkers.has(left))
        }
        assertNull(Gemma4ToolCalls.nested("call:tap{index:scroll{direction:down}", 0, "tap", known))
    }

    @Test fun aWellFormedCallIsReadAsBefore() {
        assertEquals(listOf(LocalCall("tap", """{"index":6}""")), Gemma4ToolCalls.extract("<|tool_call>call:tap{index:6}<tool_call|>").first)
        assertEquals(listOf(LocalCall("tap", """{"index":6}""")), Gemma4ToolCalls.extract("call:tap{index:6}", known).first)
    }

    @Test fun serviceMarksAreFoundAndScrubbed() {
        val phone = "<|call>call:tap{index:tap{index:3,x:…78}<tool_call|>"
        assertTrue(CallMarkers.has(phone))
        assertEquals("", CallMarkers.scrub(phone))
        assertEquals("Готово.", CallMarkers.scrub("Готово. <|tool_call>call:finish{summary:<|\"|>ok<|\"|>}<tool_call|>"))
        assertEquals("Открыл настройки.", CallMarkers.scrub("Открыл настройки.\n```tool_code\nprint(default_api.tap(index=3))\n```"))
        assertEquals("Смотрю экран", CallMarkers.scrub("Смотрю экран <tool_call>{\"name\":\"get_screen\"}</tool_call>").trim())
        assertTrue(CallMarkers.has("```tool_code\ntap(index=3)\n```"))
        assertTrue(CallMarkers.has("<|channel>thought ..."))
        // Ordinary words are not marks: «recall:», braces, code-like prose.
        for (plain in listOf("Напомню: recall: {завтра}", "Открыл «Настройки».", "Версия {16}", "Call: Мама", "")) {
            assertFalse(plain, CallMarkers.has(plain))
            assertEquals(plain, CallMarkers.scrub(plain))
        }
    }

    @Test fun theHintShowsTheFormatAndNeverTheWholeReply() {
        val hint = CallMarkers.hint("<|call>call:tap{index:tap{index:3,x:178}<tool_call|>" + "x".repeat(500))
        assertTrue(hint, hint.contains("<|tool_call>call:tap{index:3}<tool_call|>"))
        assertTrue(hint, hint.contains("finish"))
        assertTrue(hint, hint.length < 900)
    }
}

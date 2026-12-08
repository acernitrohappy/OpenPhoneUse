package com.phoneuse.model.local

import com.phoneuse.model.InputItem
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K62 «Ускорение: повторное использование контекста»: the agent shortens every older screen to its digest
 * (AgentLoop's elideScreen), so the history the phone's model gets never equals what its open conversation holds
 * and each step was a full prefill. With the setting on, a history that differs only by such shortened outputs goes
 * on in the open conversation. The «before/after» is measured here on a fake engine: conversations opened and the
 * characters prefilled.
 */
class K62ContextReuseTest {
    /** Counts the prefill (history sent when a conversation is opened) and answers each turn with one tap. */
    private class CountingEngine(private val room: Int? = null) : LocalEngine {
        override val supportsImages = false
        var opened = 0
        var prefilled = 0L
        val sent = ArrayList<LocalMessage>()

        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
            opened++
            prefilled += system.length + tools.sumOf { it.descriptionJson.length } + history.sumOf { LocalRuntime.chars(it) }
            return object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply {
                    sent += message
                    return LocalReply("", listOf(LocalCall("tap", """{"index":${sent.size}}""")))
                }

                override fun room(): Int? = room
                override fun close() = Unit
            }
        }

        override fun close() = Unit
    }

    /** About the size of the compact prompt with its tools (several thousand characters), re-read at every reopening. */
    private val SYSTEM = "Ты управляешь телефоном. ".repeat(250)

    private fun screen(n: Int): String = "# Screen\n" + (1..60).joinToString("\n") { "[$it] TextView \"Строка $it экрана $n\" clickable (540,${it * 30})" }
    private fun digest(n: Int): String = "# Screen\n[screen $n: 60 elements]"

    /**
     * Runs [steps] agent steps the way AgentLoop builds the input: each tool output carries a screen, and when the next
     * one comes the previous output is cut to its digest. Returns the engine's counts.
     */
    private fun run(reuse: Boolean, steps: Int, room: Int? = null): Pair<CountingEngine, LocalRuntime> = runBlocking {
        val engine = CountingEngine(room)
        val runtime = LocalRuntime(Mutex(), reuseShrunk = { reuse }) { engine }
        val client = LocalModelClient(runtime, images = false)
        val input = arrayListOf<InputItem>(InputItem.UserText("Открой настройки и найди версию Android"))
        var shownAt = -1
        for (i in 1..steps) {
            val turn = client.next(SYSTEM, input, emptyList())
            input += turn.calls
            if (shownAt >= 0) {
                val old = input[shownAt] as InputItem.FunctionOutput
                input[shownAt] = old.copy(output = "OK: tapped\n\n" + digest(i - 1))
            }
            shownAt = input.size
            input += InputItem.FunctionOutput(turn.calls.single().callId, "OK: tapped\n\n" + screen(i))
        }
        engine to runtime
    }

    @Test fun withoutTheSettingEveryStepAfterAShortenedScreenIsAFullPrefill() {
        val (engine, runtime) = run(reuse = false, steps = 6)
        // Step 1 opens; step 2 still matches (nothing shortened yet); from step 3 on each step reopens.
        assertEquals(5, engine.opened)
        assertEquals(engine.opened, runtime.opened)
        assertEquals(0, runtime.reusedShrunk)
    }

    @Test fun withTheSettingTheOpenConversationGoesOn() {
        val (off, _) = run(reuse = false, steps = 6)
        val (on, runtime) = run(reuse = true, steps = 6)
        assertEquals(1, on.opened)
        assertEquals(4, runtime.reusedShrunk)
        // Before/after: the characters prefilled.
        assertTrue("before ${off.prefilled}, after ${on.prefilled}", on.prefilled * 4 < off.prefilled)
        assertEquals(runtime.prefilledChars, SYSTEM.length.toLong())
        assertEquals(on.prefilled, SYSTEM.length.toLong())
        // Only the new message went each step, as with an exact match.
        assertTrue(on.sent.all { it is LocalMessage.Tool || it is LocalMessage.User })
        println("K62 reuse: prefills ${off.opened} -> ${on.opened}, prefilled chars ${off.prefilled} -> ${on.prefilled}")
    }

    @Test fun aWindowWithoutRoomOpensAnewEvenWithTheSetting() {
        val (engine, runtime) = run(reuse = true, steps = 4, room = 500)
        // K72: step 2's exact match does not go on past the window either (before K72: 3 openings, step 2 went on).
        assertEquals(4, engine.opened)
        assertEquals(0, runtime.reusedShrunk)
        assertEquals(1, runtime.noRoomReopens)
    }

    @Test fun onlyAShorteningCounts() {
        val held = listOf(
            LocalMessage.User("task"),
            LocalMessage.Model("", listOf(LocalCall("tap", "{}"))),
            LocalMessage.Tool(listOf(LocalToolResponse("tap", "OK: tapped\n\n" + screen(1)))),
        )
        val shortened = held.toMutableList().also { it[2] = LocalMessage.Tool(listOf(LocalToolResponse("tap", "OK: tapped\n\n" + digest(1)))) }
        assertTrue(LocalRuntime.shrunkOnly(held, shortened))
        // Equal is an exact match, not a shortening.
        assertFalse(LocalRuntime.shrunkOnly(held, held))
        // Another call, another tool name, a longer text, a different start, another length: never.
        assertFalse(LocalRuntime.shrunkOnly(held, held.toMutableList().also { it[1] = LocalMessage.Model("", listOf(LocalCall("back", "{}"))) }))
        assertFalse(LocalRuntime.shrunkOnly(held, held.toMutableList().also { it[2] = LocalMessage.Tool(listOf(LocalToolResponse("open_app", "OK: tapped"))) }))
        assertFalse(LocalRuntime.shrunkOnly(held, held.toMutableList().also { it[0] = LocalMessage.User("task and more") }))
        assertFalse(LocalRuntime.shrunkOnly(held, held.toMutableList().also { it[2] = LocalMessage.Tool(listOf(LocalToolResponse("tap", "Failed: no element"))) }))
        assertFalse(LocalRuntime.shrunkOnly(held, held.dropLast(1)))
        // A picture changed: never (the vision part's input is not compared).
        assertFalse(LocalRuntime.shrunkOnly(listOf(LocalMessage.User("screen here", listOf(byteArrayOf(1)))), listOf(LocalMessage.User("screen"))))
    }
}

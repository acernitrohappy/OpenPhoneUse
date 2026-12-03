package com.phoneuse.diagnostics

import com.phoneuse.model.local.LocalCall
import com.phoneuse.model.local.LocalEngine
import com.phoneuse.model.local.LocalMessage
import com.phoneuse.model.local.LocalReply
import com.phoneuse.model.local.LocalSession
import com.phoneuse.model.local.LocalToolSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K35: «Проверяю выбор инструментов на GPU» took ~5 minutes on a realme GT 6. The step now uses the compact
 * prompt a local run gets, and its limit is the whole step's: a model that does not answer is written down as slow
 * and the check goes on, even when the native call itself cannot be stopped.
 */
class K35ToolStepTest {
    /** [hangFirstMs]: the first answer blocks its thread (a native call that ignores cancellation). */
    private class Engine(private val hangFirstMs: Long = 0) : LocalEngine {
        override val supportsImages = false
        val opened = ArrayList<Pair<String, List<LocalToolSpec>>>()
        var sends = 0
        var closedSessions = 0

        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
            opened += system to tools
            return object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply {
                    if (sends++ == 0 && hangFirstMs > 0) Thread.sleep(hangFirstMs)
                    return LocalReply("", listOf(LocalCall("open_app", "{}")))
                }

                override fun close() {
                    closedSessions++
                }
            }
        }

        override fun close() {}
    }

    @Test fun theToolChoiceUsesTheCompactPromptAndIsMuchSmaller() = runBlocking {
        val compact = Engine()
        ModelDiagnostics({ compact }, DiagnosticLimits()).chooseTools(compact, 60_000)
        val full = Engine()
        ModelDiagnostics({ full }, DiagnosticLimits(), compact = false).chooseTools(full, 60_000)
        val compactChars = compact.opened[0].first.length + compact.opened[0].second.sumOf { it.toString().length }
        val fullChars = full.opened[0].first.length + full.opened[0].second.sumOf { it.toString().length }
        assertTrue("compact $compactChars vs full $fullChars", compactChars * 3 < fullChars)
        assertTrue(compact.opened.all { it.second.size < full.opened[0].second.size })
    }

    @Test fun aStepThatTakesTooLongIsWrittenDownAsSlowAndTheCheckGoesOn() = runBlocking {
        val engine = Engine(hangFirstMs = 3_000)
        val started = System.currentTimeMillis()
        val cases = ModelDiagnostics({ engine }, DiagnosticLimits()).chooseTools(engine, 300)
        val took = System.currentTimeMillis() - started
        // Not the 3 s of the blocked call: the limit, and the check goes on.
        assertTrue("took $took ms", took < 2_000)
        assertEquals(DiagnosticInputs.TOOL_CASES.size, cases.size)
        assertTrue(cases.all { it.status == CheckStatus.TIMEOUT && it.chosen == null })
        assertTrue(cases[0].error!!, cases[0].error!!.startsWith("slow: "))
        assertTrue(cases[1].error!!, cases[1].error!!.startsWith("not asked: the step took"))
        // The others are not asked while the engine is still busy.
        assertEquals(1, engine.opened.size)
        // The session of the late answer is closed when the call ends.
        val deadline = System.currentTimeMillis() + 6_000
        while (engine.closedSessions < 1 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(1, engine.closedSessions)
    }

    @Test fun theDefaultLimitOfTheGpuStepIsNinetySeconds() {
        assertEquals(90_000L, DiagnosticLimits().toolGpuMs)
    }
}

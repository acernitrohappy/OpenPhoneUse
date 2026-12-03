package com.phoneuse.diagnostics

import com.phoneuse.model.local.LocalCall
import com.phoneuse.model.local.LocalEngine
import com.phoneuse.model.local.LocalEngineException
import com.phoneuse.model.local.LocalMessage
import com.phoneuse.model.local.LocalReply
import com.phoneuse.model.local.LocalSession
import com.phoneuse.model.local.LocalStats
import com.phoneuse.model.local.LocalToolSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/** K23-1: the model part of the check on fake engines: speeds, tool choice, time limits, GPU failure → CPU. */
class ModelDiagnosticsTest {
    /** A clock the fake engine moves on: prefill and each decoded piece take fixed times. */
    private val now = AtomicLong(0)
    private val clock = { now.get() }

    /** What one fake turn does. */
    private data class Turn(val text: String = "", val calls: List<LocalCall> = emptyList())

    private inner class FakeEngine(
        val backend: String,
        private val stats: LocalStats? = null,
        private val prefillMs: Long = 500,
        private val pieces: Int = 11,
        private val pieceMs: Long = 100,
        private val hangMs: Long = 0,
        private val answer: (String) -> Turn = { Turn("Ответ.") },
    ) : LocalEngine {
        override val supportsImages = false
        var closed = false
        val opened = ArrayList<Pair<String, List<LocalToolSpec>>>()

        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
            opened += system to tools
            return object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply {
                    if (hangMs > 0) delay(hangMs)
                    val user = (message as LocalMessage.User).text
                    val turn = answer(user)
                    now.addAndGet(prefillMs)
                    repeat(pieces) {
                        if (it > 0) now.addAndGet(pieceMs)
                        onText("т")
                    }
                    return LocalReply(turn.text, turn.calls)
                }

                override fun stats(): LocalStats? = stats

                override fun close() {}
            }
        }

        override fun close() {
            closed = true
        }
    }

    // K35: the tool limit is the whole step's; five commands on the fake clock take 7.5 s.
    private fun limits(load: Long = 5_000, prompt: Long = 5_000, tool: Long = 60_000) =
        DiagnosticLimits(loadMs = load, promptGpuMs = prompt, promptCpuMs = prompt, toolGpuMs = tool, toolCpuMs = tool)

    /** The right tool for each fixed command, written the way Gemma 4 or the engine return it. */
    private val rightTools: (String) -> Turn = { text ->
        when {
            "будильник" in text -> Turn(calls = listOf(LocalCall("set_alarm", """{"hour":7}""")))
            "Анне" in text -> Turn(calls = listOf(LocalCall("call", """{"name":"Анна"}""")))
            "сегодня" in text -> Turn(calls = listOf(LocalCall("daily_digest", "{}")))
            // Gemma 4's own call markup in the text, which the engine did not parse.
            "Telegram" in text -> Turn(text = "<|tool_call>call:open_app{app:<|\"|>Telegram<|\"|>}<tool_call|>")
            // A wrong choice: a text answer instead of a tool.
            else -> Turn(text = "Сегодня солнечно.")
        }
    }

    @Test fun speedsComeFromTheEngineWhenItMeasures() = runBlocking {
        val stats = LocalStats(prefillTokens = 1_100, prefillTokensPerSecond = 950.04, decodeTokens = 40, decodeTokensPerSecond = 22.27, timeToFirstTokenSeconds = 1.2)
        val engine = FakeEngine("GPU", stats = stats)
        val d = ModelDiagnostics({ engine }, limits(), clock)
        val r = d.measurePrompt(engine, 1_000, 5_000)
        assertEquals(CheckStatus.OK, r.status)
        assertTrue(r.measuredByEngine)
        assertEquals(1_100, r.promptTokens)
        assertEquals(950.0, r.prefillTokensPerSecond!!, 0.0)
        assertEquals(40, r.decodeTokens)
        assertEquals(22.3, r.decodeTokensPerSecond!!, 0.0)
        // Time to first token is the wall time to the first piece of text.
        assertEquals(500L, r.timeToFirstTokenMs)
    }

    @Test fun withoutEngineFiguresSpeedsAreMeasuredFromTheText() = runBlocking {
        val engine = FakeEngine("CPU", stats = null, prefillMs = 2_000, pieces = 21, pieceMs = 50)
        val d = ModelDiagnostics({ engine }, limits(), clock)
        val r = d.measurePrompt(engine, 4_000, 5_000)
        assertEquals(CheckStatus.OK, r.status)
        assertFalse(r.measuredByEngine)
        val estimate = r.promptTokens!!
        assertTrue("about 4000 tokens: $estimate", estimate in 3_900..4_200)
        assertEquals(2_000L, r.timeToFirstTokenMs)
        // Prefill: the estimated tokens over the time to the first piece.
        assertEquals(estimate / 2.0, r.prefillTokensPerSecond!!, 0.1)
        // Decode: 20 pieces after the first in 20 × 50 ms = 20 per second.
        assertEquals(20.0, r.decodeTokensPerSecond!!, 0.0)
        assertEquals(21, r.decodeTokens)
        assertEquals(3_000L, r.totalMs)
    }

    @Test fun theFixedTextsHaveTheSizesAsked() {
        for (size in DiagnosticInputs.PROMPT_SIZES) {
            val text = DiagnosticInputs.promptText(size)
            assertTrue(text.length in size * 3 - 10..size * 3)
            assertTrue(text.startsWith("Часть 1."))
        }
        assertEquals(DiagnosticInputs.promptText(1_000), DiagnosticInputs.promptText(1_000))
    }

    @Test fun eachCommandGetsItsToolAndTheChoiceIsCompared() = runBlocking {
        val engine = FakeEngine("GPU", stats = LocalStats(9_500, 3_000.0, 12, 30.0, 0.3), answer = rightTools)
        val d = ModelDiagnostics({ engine }, limits(), clock)
        val cases = d.chooseTools(engine, 60_000)
        assertEquals(DiagnosticInputs.TOOL_CASES.map { it.id }, cases.map { it.id })
        assertEquals(listOf("set_alarm", "call", "daily_digest", "open_app", null), cases.map { it.chosen })
        assertEquals(listOf(true, true, true, true, false), cases.map { it.matched })
        assertTrue(cases.all { it.status == CheckStatus.OK })
        // The whole prompt the model read: instructions + tools + command.
        assertEquals(9_500, cases[0].promptTokens)
        // Every command in a new conversation with the compact instructions and the compact tool list a local run
        // gets for it (K35): the command's own tool, or more_tools to ask for it.
        assertEquals(5, engine.opened.size)
        for ((i, case) in DiagnosticInputs.TOOL_CASES.withIndex()) {
            val (system, tools) = engine.opened[i]
            assertTrue(system.contains("more_tools"))
            val names = tools.map { it.name }
            assertTrue("${case.id}: $names", case.expected.any { it in names } || "more_tools" in names)
            assertTrue("open_app" in names && "finish" in names)
            assertEquals(names.size, names.toSet().size)
        }
    }

    @Test fun aGpuThatFailsIsWrittenDownAndTheCpuGoesOn() = runBlocking {
        val cpu = FakeEngine("CPU", answer = rightTools)
        val loads = ArrayList<Boolean>()
        val d = ModelDiagnostics(
            { gpu ->
                loads += gpu
                if (gpu) throw LocalEngineException("OpenCL not found") else cpu
            },
            limits(), clock,
        )
        val phases = ArrayList<ModelDiagnostics.Phase>()
        val out = d.run { phases += it }
        assertEquals(listOf(true, false), loads)
        assertEquals(CheckStatus.FAILED, out.gpu.status)
        assertTrue(out.gpu.error!!.contains("OpenCL not found"))
        assertTrue(out.gpu.prompts.isEmpty())
        assertEquals(CheckStatus.OK, out.cpu.status)
        assertEquals(2, out.cpu.prompts.size)
        assertEquals("CPU", out.toolBackend)
        assertEquals(5, out.tools.size)
        assertTrue(cpu.closed)
        assertEquals(
            listOf(ModelDiagnostics.Phase.LOAD_GPU, ModelDiagnostics.Phase.LOAD_CPU, ModelDiagnostics.Phase.PROMPTS_CPU, ModelDiagnostics.Phase.TOOLS_CPU),
            phases,
        )
    }

    @Test fun bothBackendsAreMeasuredAndToolsAreChosenOnTheGpu() = runBlocking {
        val gpu = FakeEngine("GPU", answer = rightTools)
        val cpu = FakeEngine("CPU", answer = rightTools)
        val out = ModelDiagnostics({ if (it) gpu else cpu }, limits(), clock).run()
        assertEquals(CheckStatus.OK, out.gpu.status)
        assertEquals(CheckStatus.OK, out.cpu.status)
        assertEquals("GPU", out.toolBackend)
        // Tools only once: 2 reading tests on each, 5 commands on the GPU.
        assertEquals(7, gpu.opened.size)
        assertEquals(2, cpu.opened.size)
        assertTrue(gpu.closed && cpu.closed)
        assertNotNull(out.gpu.loadMs)
    }

    @Test fun aLoadThatTakesTooLongIsATimeoutAndItsEngineIsClosedWhenItComes() = runBlocking {
        val late = FakeEngine("GPU")
        val cpu = FakeEngine("CPU", answer = rightTools)
        val d = ModelDiagnostics(
            { gpu ->
                if (gpu) {
                    Thread.sleep(600)
                    late
                } else {
                    cpu
                }
            },
            limits(load = 100),
        )
        val out = d.run()
        assertEquals(CheckStatus.TIMEOUT, out.gpu.status)
        assertEquals(CheckStatus.OK, out.cpu.status)
        // The late engine is closed once it arrives; nothing keeps its memory.
        val deadline = System.currentTimeMillis() + 5_000
        while (!late.closed && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(late.closed)
    }

    @Test fun anAnswerThatTakesTooLongIsATimeoutAndTheCheckGoesOn() = runBlocking {
        val slow = FakeEngine("GPU", hangMs = 10_000, answer = rightTools)
        val out = ModelDiagnostics({ slow }, limits(prompt = 100, tool = 100), clock).run()
        assertEquals(CheckStatus.OK, out.gpu.status)
        assertTrue(out.gpu.prompts.all { it.status == CheckStatus.TIMEOUT })
        assertEquals(5, out.tools.size)
        assertTrue(out.tools.all { it.status == CheckStatus.TIMEOUT && !it.matched && it.chosen == null })
        assertNull(out.tools[0].promptTokens)
    }

    @Test fun anEngineErrorFailsOnlyThatPart() = runBlocking {
        val engine = object : LocalEngine {
            override val supportsImages = false
            override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession = object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply =
                    if (tools.isEmpty()) throw LocalEngineException("context full") else LocalReply("", listOf(LocalCall("set_alarm", "{}")))

                override fun close() {}
            }
            override fun close() {}
        }
        val out = ModelDiagnostics({ engine }, limits(), clock).run()
        assertTrue(out.gpu.prompts.all { it.status == CheckStatus.FAILED && it.error!!.contains("context full") })
        assertEquals(CheckStatus.OK, out.tools[0].status)
        assertEquals("set_alarm", out.tools[0].chosen)
    }

    @Test fun theModelVariantIsReadFromItsName() {
        assertEquals("E2B", Diagnostics.variantOf("gemma-4-E2B-it.litertlm"))
        assertEquals("E4B", Diagnostics.variantOf("Gemma 4 E4B"))
        assertEquals("other", Diagnostics.variantOf("my-model.litertlm"))
    }

    @Test fun processMemoryIsReadFromProcStatus() {
        val status = "Name:\tcom.phoneuse\nVmHWM:\t 3500000 kB\nVmRSS:\t 3145728 kB\nThreads:\t40\n"
        assertEquals(3_072L, Diagnostics.rssMb(status))
        assertNull(Diagnostics.rssMb("Name:\tx\n"))
    }
}

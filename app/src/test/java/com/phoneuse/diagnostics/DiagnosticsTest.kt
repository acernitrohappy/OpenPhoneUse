package com.phoneuse.diagnostics

import com.phoneuse.model.local.LocalCall
import com.phoneuse.model.local.LocalEngine
import com.phoneuse.model.local.LocalEngineException
import com.phoneuse.model.local.LocalMessage
import com.phoneuse.model.local.LocalReply
import com.phoneuse.model.local.LocalSession
import com.phoneuse.model.local.LocalToolSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** K23-1: the whole check on fakes: every part runs in order, a failing part does not stop the others. */
class DiagnosticsTest {
    private val device = DeviceSection("realme", "RMX3851", "QTI SM8635", "15", 35, listOf("arm64-v8a"), 15_500, 9_000, false, 200_000, listOf("/vendor/lib64/libOpenCL.so"), true)

    private fun engine(): LocalEngine = object : LocalEngine {
        override val supportsImages = false
        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession = object : LocalSession {
            override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply {
                onText("ок")
                return LocalReply("", if (tools.isEmpty()) emptyList() else listOf(LocalCall("set_alarm", "{}")))
            }
            override fun close() {}
        }
        override fun close() {}
    }

    private fun diagnostics(
        installed: InstalledModel?,
        load: (Boolean) -> LocalEngine,
        memory: () -> Long?,
        freed: AtomicInteger,
    ) = Diagnostics(
        appVersion = "0.0.8",
        device = { device },
        installed = { installed },
        model = ModelDiagnostics(load),
        voice = VoiceDiagnostics(),
        speechProbe = { null },
        voiceProbe = { null },
        recording = { null },
        onDevice = { OnDeviceSection(true, true, true, null) },
        memoryMb = memory,
        beforeModel = { freed.incrementAndGet() },
        wallClockMs = { 1_764_700_000_123L },
        sampleEveryMs = 5,
    )

    @Test fun everyPartRunsAndTheGpuFailureIsNoted() = runBlocking {
        val freed = AtomicInteger()
        val mem = AtomicLong(400)
        val d = diagnostics(
            InstalledModel("gemma-4-E2B-it.litertlm", "Gemma 4 E2B", 2_588_147_712, cacheWarm = false),
            { gpu ->
                if (gpu) throw LocalEngineException("no OpenCL")
                mem.set(3_100)
                engine()
            },
            { mem.get() },
            freed,
        )
        val steps = ArrayList<DiagnosticStep>()
        val r = d.run { steps += it }
        assertEquals(1, freed.get())
        assertEquals("E2B", r.model.variant)
        assertEquals(2_468L, r.model.fileMb)
        assertEquals(CheckStatus.OK, r.model.status)
        assertEquals(CheckStatus.FAILED, r.model.gpu!!.status)
        assertEquals("CPU", r.model.toolBackend)
        assertTrue(r.model.note!!.contains("GPU"))
        assertEquals(400L, r.model.memoryBeforeMb)
        assertEquals(3_100L, r.model.memoryPeakMb)
        assertEquals(1, r.model.toolsMatched)
        assertEquals(CheckStatus.SKIPPED, r.speech.status)
        assertEquals(CheckStatus.SKIPPED, r.voice.status)
        assertTrue(r.onDeviceRecognizer.available)
        // Rounded to the minute.
        assertEquals(1_764_700_000_123L / 60_000 * 60, r.createdAtMinute)
        assertEquals(DiagnosticStep.DEVICE, steps.first())
        assertEquals(DiagnosticStep.DONE, steps.last())
        assertTrue(DiagnosticStep.MODEL_LOAD_GPU in steps && DiagnosticStep.MODEL_TOOLS_CPU in steps)
        assertTrue(DiagnosticStep.MODEL_TOOLS_GPU !in steps)
    }

    @Test fun withoutAModelTheModelPartIsSkippedAndNothingIsFreed() = runBlocking {
        val freed = AtomicInteger()
        val r = diagnostics(null, { error("not loaded") }, { 100 }, freed).run()
        assertEquals(CheckStatus.SKIPPED, r.model.status)
        assertNull(r.model.gpu)
        assertEquals(0, freed.get())
        assertEquals(CheckStatus.SKIPPED, r.speech.status)
    }

    @Test fun whenNeitherBackendLoadsTheModelPartFails() = runBlocking {
        val r = diagnostics(InstalledModel("x.litertlm", null, 1, false), { throw LocalEngineException("bad file") }, { null }, AtomicInteger()).run()
        assertEquals(CheckStatus.FAILED, r.model.status)
        assertEquals("other", r.model.variant)
        assertTrue(r.model.tools.isEmpty())
        assertNull(r.model.memoryPeakMb)
    }

    @Test fun theUsersPhraseIsAddedToTheReport() = runBlocking {
        val r = diagnostics(null, { error("") }, { null }, AtomicInteger()).run()
        val heard = RecognitionResult(CheckStatus.OK, DiagnosticInputs.SPOKEN_PHRASE, "голос поставь будильник", 0.5, 2_000, 300, null, null)
        val withIt = Diagnostics.withSpoken(r, heard)
        assertEquals(heard, withIt.speech.spoken)
        assertEquals(r.model, withIt.model)
    }
}

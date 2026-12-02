package com.phoneuse.diagnostics

import com.phoneuse.model.local.LocalCall
import com.phoneuse.model.local.LocalEngine
import com.phoneuse.model.local.LocalMessage
import com.phoneuse.model.local.LocalReply
import com.phoneuse.model.local.LocalSession
import com.phoneuse.model.local.LocalToolSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * K23 follow-up: a check the app did not survive is known next time (the step is in the journal), the next report
 * says where it stopped, "Check without the GPU" never loads the GPU, and the journal is gone after a finished or
 * stopped check. On fake engines; the "crash" is a step that throws past the check, leaving the journal as a dead
 * process would.
 */
class StepJournalTest {
    private val dir: File = Files.createTempDirectory("journal").toFile().apply { deleteOnExit() }

    private class Crash : RuntimeException("the process died here")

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

    private fun diagnostics(journal: StepJournal, loads: MutableList<Boolean>, load: (Boolean) -> LocalEngine = { engine() }) = Diagnostics(
        appVersion = "0.0.8",
        device = { DeviceSection("realme", "RMX3851", null, "15", 35, listOf("arm64-v8a"), 15_500, 9_000, false, 200_000, emptyList(), true) },
        installed = { InstalledModel("gemma-4-E2B-it.litertlm", "Gemma 4 E2B", 2_588_147_712, false) },
        model = ModelDiagnostics({ gpu -> loads += gpu; load(gpu) }),
        voice = VoiceDiagnostics(),
        speechProbe = { null },
        voiceProbe = { null },
        recording = { null },
        onDevice = { OnDeviceSection(true, false, null, null) },
        journal = journal,
    )

    @Test fun theFileKeepsTheStepUntilCleared() {
        val j = FileStepJournal(dir)
        assertNull(j.last())
        j.begin(DiagnosticStep.MODEL_READ_GPU)
        assertEquals(DiagnosticStep.MODEL_READ_GPU, FileStepJournal(dir).last())
        assertEquals("MODEL_READ_GPU", File(dir, FileStepJournal.FILE_NAME).readText())
        j.clear()
        assertNull(j.last())
        assertFalse(File(dir, FileStepJournal.FILE_NAME).exists())
        // A damaged file is not a step.
        File(dir, FileStepJournal.FILE_NAME).writeText("nonsense")
        assertNull(j.last())
    }

    @Test fun aCheckThatDiedIsReportedNextTimeAndTheCpuOnlyCheckSkipsTheGpu() = runBlocking {
        val loads = ArrayList<Boolean>()
        // First check: the app "dies" while loading the model on the GPU.
        val died = runCatching {
            diagnostics(FileStepJournal(dir), loads).run { if (it == DiagnosticStep.MODEL_LOAD_GPU) throw Crash() }
        }
        assertTrue(died.exceptionOrNull() is Crash)
        // Next opening of the screen: the step is still written.
        assertEquals(DiagnosticStep.MODEL_LOAD_GPU, FileStepJournal(dir).last())

        // Second check, without the GPU as advised.
        loads.clear()
        val steps = ArrayList<DiagnosticStep>()
        val r = diagnostics(FileStepJournal(dir), loads).run(gpu = false) { steps += it }
        assertEquals(listOf(false), loads)
        assertFalse(r.gpuTried)
        assertEquals(2, r.previousStopStep)
        assertEquals("MODEL_LOAD_GPU", r.previousStopAt)
        assertEquals(CheckStatus.SKIPPED, r.model.gpu!!.status)
        assertEquals(CheckStatus.OK, r.model.cpu!!.status)
        assertEquals("CPU", r.model.toolBackend)
        assertTrue(r.model.note!!.contains("CPU-only"))
        assertTrue(DiagnosticStep.MODEL_LOAD_GPU !in steps && DiagnosticStep.MODEL_LOAD_CPU in steps)
        assertTrue(r.toJson().contains("\"previousStopAt\": \"MODEL_LOAD_GPU\""))
        assertTrue(DiagnosticText.summary(r).contains("2"))
        // Finished: nothing to warn about next time.
        assertNull(FileStepJournal(dir).last())
        assertNull(diagnostics(FileStepJournal(dir), ArrayList()).run().previousStopAt)
    }

    @Test fun eachStepIsWrittenBeforeItRuns() = runBlocking {
        val written = ArrayList<DiagnosticStep>()
        var cleared = 0
        val journal = object : StepJournal {
            override fun last(): DiagnosticStep? = null
            override fun begin(step: DiagnosticStep) { written += step }
            override fun clear() { cleared++ }
        }
        val seen = ArrayList<DiagnosticStep>()
        diagnostics(journal, ArrayList()).run { step ->
            // The journal already has the step when the screen hears of it.
            if (step != DiagnosticStep.DONE) assertEquals(step, written.last())
            seen += step
        }
        assertEquals(seen.dropLast(1), written)
        assertEquals(1, cleared)
    }

    @Test fun aCheckStoppedOnPurposeLeavesNoWarning() = runBlocking {
        val j = FileStepJournal(dir)
        val loading = CompletableDeferred<Unit>()
        val d = diagnostics(j, ArrayList(), load = {
            loading.complete(Unit)
            Thread.sleep(2_000)
            engine()
        })
        val run = async(Dispatchers.Default) { d.run() }
        loading.await()
        assertEquals(DiagnosticStep.MODEL_LOAD_GPU, j.last())
        // The user leaves the screen: the check is cancelled.
        run.cancel()
        runCatching { run.await() }
        assertNull(j.last())
    }
}

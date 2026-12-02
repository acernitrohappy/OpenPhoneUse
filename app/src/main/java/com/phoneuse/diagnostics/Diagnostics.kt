package com.phoneuse.diagnostics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** The steps of the check, in order, as the screen announces them. */
enum class DiagnosticStep { DEVICE, MODEL_LOAD_GPU, MODEL_READ_GPU, MODEL_TOOLS_GPU, MODEL_LOAD_CPU, MODEL_READ_CPU, MODEL_TOOLS_CPU, SPEECH, VOICE, ON_DEVICE, DONE }

/** The installed local model as the check sees it: its file name, size and whether its compiled GPU cache exists. */
data class InstalledModel(val name: String, val title: String?, val bytes: Long, val cacheWarm: Boolean)

/**
 * Runs the whole check (GOLOS K23), one part after another, and puts the report together. Each part has its own
 * time limit and failure: a part that fails is written down and the next one runs. It changes no setting, removes
 * nothing and makes no network request; the parts come in as functions, the real ones in AndroidDiagnostics.
 *
 * [beforeModel] frees the app's own loaded model (it is loaded again on next use) so two copies do not share the
 * memory; [memoryMb] is the resident memory of this process (null when unknown).
 */
class Diagnostics(
    private val appVersion: String,
    private val device: () -> DeviceSection,
    private val installed: () -> InstalledModel?,
    private val model: ModelDiagnostics,
    private val voice: VoiceDiagnostics,
    private val speechProbe: () -> SpeechProbe?,
    private val voiceProbe: () -> VoiceProbe?,
    private val recording: () -> ByteArray?,
    private val onDevice: suspend () -> OnDeviceSection,
    private val memoryMb: () -> Long? = { null },
    private val beforeModel: suspend () -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    private val sampleEveryMs: Long = 250,
    /** Where each step is written before it runs, so a check the app did not survive is known next time. */
    private val journal: StepJournal = StepJournal.NONE,
) {
    /**
     * Runs the check; [gpu] false skips the GPU (CPU only). Each step is written to [journal] before it starts and the
     * journal is cleared when the check ends or is stopped (leaving the screen); a step still written at the start
     * means the last check died there (the app closed, e.g. in the GPU driver), and the report says which.
     */
    suspend fun run(gpu: Boolean = true, onStep: (DiagnosticStep) -> Unit = {}): DiagnosticReport {
        val previous = runCatching { journal.last() }.getOrNull()
        val step: (DiagnosticStep) -> Unit = { s ->
            if (s == DiagnosticStep.DONE) runCatching { journal.clear() } else runCatching { journal.begin(s) }
            onStep(s)
        }
        try {
            return run(gpu, previous, step)
        } catch (e: CancellationException) {
            // Stopped on purpose (the user left the screen): not a crash to warn about next time.
            runCatching { journal.clear() }
            throw e
        }
    }

    private suspend fun run(gpu: Boolean, previous: DiagnosticStep?, onStep: (DiagnosticStep) -> Unit): DiagnosticReport {
        val started = clock()
        onStep(DiagnosticStep.DEVICE)
        val deviceSection = runCatching { device() }.getOrElse { e ->
            if (e is CancellationException) throw e
            DeviceSection("?", "?", null, "?", 0, emptyList(), 0, 0, false, 0, emptyList(), false)
        }
        val modelSection = modelSection(gpu, onStep)
        onStep(DiagnosticStep.SPEECH)
        val speech = voice.speech(speechProbe(), recording())
        onStep(DiagnosticStep.VOICE)
        val spoken = voice.voice(voiceProbe())
        onStep(DiagnosticStep.ON_DEVICE)
        val od = try {
            onDevice()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            OnDeviceSection(false, false, null, errorText(t))
        }
        onStep(DiagnosticStep.DONE)
        return DiagnosticReport(
            appVersion = appVersion,
            createdAtMinute = wallClockMs() / 60_000 * 60,
            durationMs = clock() - started,
            device = deviceSection,
            model = modelSection,
            speech = speech,
            voice = spoken,
            onDeviceRecognizer = od,
            gpuTried = gpu,
            previousStopStep = previous?.let { it.ordinal + 1 },
            previousStopAt = previous?.name,
        )
    }

    private suspend fun modelSection(gpu: Boolean, onStep: (DiagnosticStep) -> Unit): ModelSection {
        val m = runCatching { installed() }.getOrNull()
            ?: return ModelSection(CheckStatus.SKIPPED, null, null, null, null, null, null, emptyList(), 0, null, null, "no local model installed")
        runCatching { beforeModel() }.onFailure { if (it is CancellationException) throw it }
        val before = memoryMb()
        val peak = AtomicLong(before ?: -1)
        val outcome = coroutineScope {
            val sampler = launch {
                while (isActive) {
                    memoryMb()?.let { now -> peak.accumulateAndGet(now) { a, b -> maxOf(a, b) } }
                    delay(sampleEveryMs)
                }
            }
            try {
                model.run(gpu) { phase -> onStep(stepOf(phase)) }
            } finally {
                sampler.cancel()
            }
        }
        memoryMb()?.let { now -> peak.accumulateAndGet(now) { a, b -> maxOf(a, b) } }
        val ok = outcome.gpu.status == CheckStatus.OK || outcome.cpu.status == CheckStatus.OK
        return ModelSection(
            status = if (ok) CheckStatus.OK else if (outcome.cpu.status == CheckStatus.TIMEOUT) CheckStatus.TIMEOUT else CheckStatus.FAILED,
            variant = variantOf(m.title ?: m.name),
            fileMb = m.bytes shr 20,
            cacheWarm = m.cacheWarm,
            gpu = outcome.gpu,
            cpu = outcome.cpu,
            toolBackend = outcome.toolBackend,
            tools = outcome.tools,
            toolsMatched = outcome.tools.count { it.matched },
            memoryBeforeMb = before,
            memoryPeakMb = peak.get().takeIf { it >= 0 },
            note = when {
                !gpu -> "CPU-only check; the GPU was not tried"
                outcome.gpu.status != CheckStatus.OK && outcome.cpu.status == CheckStatus.OK -> "the GPU did not work; measured on the CPU"
                else -> null
            },
        )
    }

    companion object {
        fun stepOf(phase: ModelDiagnostics.Phase): DiagnosticStep = when (phase) {
            ModelDiagnostics.Phase.LOAD_GPU -> DiagnosticStep.MODEL_LOAD_GPU
            ModelDiagnostics.Phase.PROMPTS_GPU -> DiagnosticStep.MODEL_READ_GPU
            ModelDiagnostics.Phase.TOOLS_GPU -> DiagnosticStep.MODEL_TOOLS_GPU
            ModelDiagnostics.Phase.LOAD_CPU -> DiagnosticStep.MODEL_LOAD_CPU
            ModelDiagnostics.Phase.PROMPTS_CPU -> DiagnosticStep.MODEL_READ_CPU
            ModelDiagnostics.Phase.TOOLS_CPU -> DiagnosticStep.MODEL_TOOLS_CPU
        }

        /** "E2B" or "E4B" from the model's title or file name, else "other". */
        fun variantOf(name: String): String {
            val n = name.uppercase(Locale.ROOT)
            return when {
                "E2B" in n -> "E2B"
                "E4B" in n -> "E4B"
                else -> "other"
            }
        }

        /** The resident memory (VmRSS) in /proc/self/status [text], in MB, or null. */
        fun rssMb(text: String): Long? =
            Regex("""^VmRSS:\s+(\d+)\s+kB""", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)?.toLongOrNull()?.let { it / 1024 }

        /** The report with the phrase the user said ("Say: …") added. */
        fun withSpoken(report: DiagnosticReport, spoken: RecognitionResult): DiagnosticReport =
            report.copy(speech = report.speech.copy(spoken = spoken))
    }
}

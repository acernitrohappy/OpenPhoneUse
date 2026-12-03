package com.phoneuse.diagnostics

import com.phoneuse.model.local.Gemma4ToolCalls
import com.phoneuse.model.local.LocalEngine
import com.phoneuse.model.local.LocalMessage
import com.phoneuse.model.local.LocalModelConfig
import com.phoneuse.model.local.LocalPrompt
import com.phoneuse.model.local.LocalSession
import com.phoneuse.model.local.LocalStats
import com.phoneuse.model.local.LocalToolSpec
import com.phoneuse.agent.CompactPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** How long each part of the check may take before it is written down as a timeout and the check goes on. */
data class DiagnosticLimits(
    val loadMs: Long = 180_000,
    val promptGpuMs: Long = 120_000,
    val promptCpuMs: Long = 300_000,
    val toolGpuMs: Long = 90_000,
    val toolCpuMs: Long = 240_000,
    val recognizeMs: Long = 60_000,
    val listenMs: Long = 20_000,
    val speakMs: Long = 60_000,
    val onDeviceMs: Long = 10_000,
)

/**
 * The local model part of the check (GOLOS K23): loads the model on the GPU and then on the CPU (a GPU that fails
 * is written down and the CPU goes on), reads the fixed ~1000 and ~4000 token texts on each, and lets the model
 * choose a tool for five fixed commands. Tools are only chosen, never run: the model gets their declarations and
 * its answer is read, nothing else. [load] gives an engine on one backend (LiteRtLmEngine.loadToMeasure on the
 * phone, a fake in tests); [clock] is elapsed milliseconds.
 */
class ModelDiagnostics(
    private val load: (gpu: Boolean) -> LocalEngine,
    private val limits: DiagnosticLimits = DiagnosticLimits(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val config: LocalModelConfig = LocalModelConfig(),
    private val instructions: () -> String = DiagnosticInputs::agentInstructions,
    private val tools: () -> List<com.phoneuse.model.ToolSpec> = DiagnosticInputs::agentTools,
    /** GOLOS K35: the tool choice is asked with the compact prompt, as a local run asks it. */
    private val compact: Boolean = true,
) {
    /** What [run] reports as it goes. */
    enum class Phase { LOAD_GPU, PROMPTS_GPU, TOOLS_GPU, LOAD_CPU, PROMPTS_CPU, TOOLS_CPU }

    data class Outcome(
        val gpu: BackendResult,
        val cpu: BackendResult,
        val toolBackend: String?,
        val tools: List<ToolCaseResult>,
    )

    /**
     * [gpu] false: the CPU only (the "Check without the GPU" button, for phones whose GPU driver closed the app in an
     * earlier check); the GPU is then written down as skipped and never loaded.
     */
    suspend fun run(gpu: Boolean = true, onPhase: (Phase) -> Unit = {}): Outcome {
        var cases: List<ToolCaseResult>? = null
        var toolBackend: String? = null
        val results = ArrayList<BackendResult>()
        if (!gpu) results += BackendResult("GPU", CheckStatus.SKIPPED, null, "skipped: CPU-only check", emptyList())
        for (gpu in if (gpu) listOf(true, false) else listOf(false)) {
            val name = if (gpu) "GPU" else "CPU"
            onPhase(if (gpu) Phase.LOAD_GPU else Phase.LOAD_CPU)
            val started = clock()
            val loaded = try {
                Blocking.closing(limits.loadMs) { load(gpu) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                results += BackendResult(name, CheckStatus.FAILED, clock() - started, errorText(t), emptyList())
                continue
            }
            if (loaded == null) {
                results += BackendResult(name, CheckStatus.TIMEOUT, clock() - started, "loading took longer than ${limits.loadMs / 1000} s", emptyList())
                continue
            }
            val loadMs = clock() - started
            try {
                onPhase(if (gpu) Phase.PROMPTS_GPU else Phase.PROMPTS_CPU)
                val prompts = DiagnosticInputs.PROMPT_SIZES.map { measurePrompt(loaded, it, if (gpu) limits.promptGpuMs else limits.promptCpuMs) }
                // The tools are chosen once, on the first backend that loaded (the GPU when it works).
                if (cases == null) {
                    onPhase(if (gpu) Phase.TOOLS_GPU else Phase.TOOLS_CPU)
                    cases = chooseTools(loaded, if (gpu) limits.toolGpuMs else limits.toolCpuMs)
                    toolBackend = name
                }
                results += BackendResult(name, CheckStatus.OK, loadMs, null, prompts)
            } finally {
                runCatching { loaded.close() }
            }
        }
        return Outcome(results[0], results[1], toolBackend, cases.orEmpty())
    }

    /** Reads the fixed text of about [target] tokens and answers in a few sentences: prefill, first token, decode. */
    internal suspend fun measurePrompt(engine: LocalEngine, target: Int, timeoutMs: Long): PromptResult {
        val text = DiagnosticInputs.promptText(target) + DiagnosticInputs.PROMPT_QUESTION
        val estimate = LocalPrompt.tokens(DiagnosticInputs.PROMPT_SYSTEM) + LocalPrompt.tokens(text)
        val timing = Timing(clock)
        val session = try {
            engine.open(DiagnosticInputs.PROMPT_SYSTEM, emptyList(), emptyList())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return PromptResult(target, CheckStatus.FAILED, null, null, null, null, null, null, false, errorText(t))
        }
        try {
            withTimeout(timeoutMs) { session.send(LocalMessage.User(text), timing::onText) }
            val total = clock() - timing.started
            return promptResult(target, estimate, timing, total, statsOf(session))
        } catch (e: TimeoutCancellationException) {
            return PromptResult(target, CheckStatus.TIMEOUT, estimate, null, null, null, timing.firstMs(), clock() - timing.started, false, "no answer within ${timeoutMs / 1000} s")
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return PromptResult(target, CheckStatus.FAILED, estimate, null, null, null, timing.firstMs(), clock() - timing.started, false, errorText(t))
        } finally {
            runCatching { session.close() }
        }
    }

    /**
     * Each fixed command in a new conversation with the agent's instructions and tools; the first call is the choice.
     * GOLOS K35: as a local run gets them, the compact instructions and the compact tool list for that command (the
     * full prompt took ~5 minutes on a realme GT 6's GPU), and [timeoutMs] is the whole step's limit, not each
     * command's: once it is used up, the command that was waiting is written down as slow ("slow: N s") and the rest
     * are not asked, so the check goes on to its next step instead of hanging.
     */
    internal suspend fun chooseTools(engine: LocalEngine, timeoutMs: Long): List<ToolCaseResult> {
        val system = if (compact) CompactPrompt.instructions(instructions()) else instructions()
        val all = tools()
        val names = all.map { it.name }
        val stepStarted = clock()
        var slow = false
        return DiagnosticInputs.TOOL_CASES.map { case ->
            val offered = if (!compact) all else {
                val chosen = CompactPrompt.select(case.command, names)
                all.filter { it.name in chosen && it.name != "delegate" }.map(CompactPrompt::spec) +
                    listOfNotNull(CompactPrompt.moreToolsSpec.takeIf { CompactPrompt.MORE_TOOLS in chosen })
            }
            val specs: List<LocalToolSpec> = offered.map { LocalPrompt.toolSpec(it, config) }
            val left = timeoutMs - (clock() - stepStarted)
            if (slow || left <= 0) {
                slow = true
                val spent = (clock() - stepStarted) / 1000
                ToolCaseResult(case.id, case.command, case.expected, null, false, CheckStatus.TIMEOUT, 0L, null, "not asked: the step took $spent s (limit ${timeoutMs / 1000} s)")
            } else {
                chooseTool(engine, case, system, specs, left).let { r ->
                    if (r.status == CheckStatus.TIMEOUT) slow = true
                    // In the compact list a tool not offered yet is asked for with more_tools: that is the right first call.
                    val notOffered = offered.none { it.name in case.expected }
                    if (compact && r.chosen == CompactPrompt.MORE_TOOLS && notOffered) r.copy(matched = true) else r
                }
            }
        }
    }

    private suspend fun chooseTool(
        engine: LocalEngine,
        case: DiagnosticInputs.ToolCase,
        system: String,
        specs: List<LocalToolSpec>,
        timeoutMs: Long,
    ): ToolCaseResult {
        val started = clock()
        fun result(status: CheckStatus, chosen: String?, tokens: Int?, error: String?) = ToolCaseResult(
            case.id, case.command, case.expected, chosen, chosen != null && chosen in case.expected, status, clock() - started, tokens, error,
        )
        val session = try {
            engine.open(system, specs, emptyList())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return result(CheckStatus.FAILED, null, null, errorText(t))
        }
        // K35: the answer is waited for apart from the native call, which a timeout cannot stop: past the limit the
        // check goes on and the session is closed when the call ends.
        val answer = CoroutineScope(Dispatchers.Default).async { session.send(LocalMessage.User(case.command)) {} }
        try {
            val reply = withTimeoutOrNull(timeoutMs) { answer.await() }
            if (reply == null) {
                answer.cancel()
                answer.invokeOnCompletion { runCatching { session.close() } }
                return result(CheckStatus.TIMEOUT, null, null, "slow: ${(clock() - started) / 1000} s, no answer within ${timeoutMs / 1000} s")
            }
            val (textCalls, _) = Gemma4ToolCalls.extract(reply.text)
            val chosen = (reply.calls + textCalls).firstOrNull()?.name
            runCatching { session.close() }
            return result(CheckStatus.OK, chosen, statsOf(session)?.prefillTokens?.takeIf { it > 0 }, null)
        } catch (e: CancellationException) {
            answer.cancel()
            answer.invokeOnCompletion { runCatching { session.close() } }
            throw e
        } catch (t: Throwable) {
            runCatching { session.close() }
            return result(CheckStatus.FAILED, null, null, errorText(t))
        }
    }

    private fun statsOf(session: LocalSession): LocalStats? = runCatching { session.stats() }.getOrNull()

    /** When the text came: the first piece (time to first token) and the last (end of decoding). */
    private class Timing(private val clock: () -> Long) {
        val started = clock()
        private val first = AtomicLong(-1)
        private val last = AtomicLong(-1)
        val pieces = AtomicInteger()

        fun onText(piece: String) {
            if (piece.isEmpty()) return
            val now = clock()
            first.compareAndSet(-1, now)
            last.set(now)
            pieces.incrementAndGet()
        }

        fun firstMs(): Long? = first.get().takeIf { it >= 0 }?.minus(started)

        /** From the first piece to the last. */
        fun decodeMs(): Long? = if (first.get() < 0) null else last.get() - first.get()
    }

    private fun promptResult(target: Int, estimate: Int, t: Timing, total: Long, stats: LocalStats?): PromptResult {
        val byEngine = stats != null && stats.prefillTokens > 0
        val tokens = if (byEngine) stats!!.prefillTokens else estimate
        val ttft = t.firstMs() ?: stats?.timeToFirstTokenSeconds?.takeIf { it > 0 }?.let { (it * 1000).toLong() }
        val prefillTps = stats?.prefillTokensPerSecond?.takeIf { it > 0 }
            ?: ttft?.takeIf { it > 0 }?.let { tokens * 1000.0 / it }
        val decodeTokens = stats?.decodeTokens?.takeIf { it > 0 } ?: t.pieces.get().takeIf { it > 0 }
        val decodeTps = stats?.decodeTokensPerSecond?.takeIf { it > 0 }
            ?: t.decodeMs()?.takeIf { it > 0 && t.pieces.get() > 1 }?.let { (t.pieces.get() - 1) * 1000.0 / it }
        return PromptResult(target, CheckStatus.OK, tokens, prefillTps?.round1(), decodeTokens, decodeTps?.round1(), ttft, total, byEngine, null)
    }
}

internal fun Double.round1(): Double = Math.round(this * 10) / 10.0

internal fun Double.round2(): Double = Math.round(this * 100) / 100.0

/** An error as one short line for the report (the class and message, no stack). */
internal fun errorText(t: Throwable): String =
    (t.javaClass.simpleName + (t.message?.let { ": $it" } ?: "")).replace('\n', ' ').take(300)

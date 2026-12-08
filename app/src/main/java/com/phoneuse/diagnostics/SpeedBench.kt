package com.phoneuse.diagnostics

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.AgentLoop
import com.phoneuse.agent.SteeringQueue
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.skills.Selector
import com.phoneuse.agent.skills.Skill
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.agent.skills.SkillEngine
import com.phoneuse.agent.skills.SkillStep
import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.TokenEstimate
import com.phoneuse.model.ToolSpec
import com.phoneuse.model.local.LocalRuntime
import com.phoneuse.model.local.Reopen
import com.phoneuse.model.local.LocalTurn
import com.phoneuse.speed.SpeedReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * GOLOS K62/K69, «S8 Скорость» in the self-check: S5's sandbox task ([ModelSandbox.GOAL], ten made-up screens, nothing
 * of the real phone) done every way GOLOS has, in the agent's own loop and on the same sandbox, and compared:
 *
 * - (а) the phone's model decides every step, as a task now goes; (а+) the same with K62's context reuse, switched on
 *   for S8's own engine only (the owner's setting is not touched); (а·к) the same with K69's short replies;
 * - (в1) a ready skill ([skill], run by [SkillEngine] with no model at all); (в2) run_plan: the model writes the whole
 *   way once and the executor goes through it ([com.phoneuse.agent.skills.RunPlan]); (в3) run_plan with the reuse;
 * - (б) code decides every step ([CodeModel], no neural network at all).
 *
 * For each: time, steps, model calls, full prefills, tokens in and out (estimates, or the engine's counts when S8's engine
 * measures) and the time in the model, split into prefill and generation ([Timing]); then «the fastest way that did the
 * task», the short-reply and reuse comparisons and the model on a short prompt ([Probe]).
 */
object SpeedBench {
    /** The short prompt of the first-token probe. */
    const val PROBE_SYSTEM = "Ты помощник. Отвечай коротко."
    const val PROBE_USER = "Скажи одно короткое предложение о погоде."

    /** K69: the ways of S8, in the report's order. */
    enum class Way(val code: String) {
        MODEL("а"), MODEL_REUSE("а+"), MODEL_SHORT("а·к"), SKILL("в1"), PLAN("в2"), PLAN_REUSE("в3"), CODE("б");

        val title: String
            get() = when (this) {
                MODEL -> tr("the model at every step", "단계마다 모델")
                MODEL_REUSE -> tr("the model at every step, context reuse", "단계마다 모델, 맥락 재사용")
                MODEL_SHORT -> tr("the model at every step, short replies", "단계마다 모델, 짧은 답")
                SKILL -> tr("a ready skill", "준비된 기술")
                PLAN -> tr("run_plan: the model plans the whole way once", "run_plan: 모델이 전체 경로를 한 번에 계획")
                PLAN_REUSE -> tr("run_plan with context reuse", "run_plan, 맥락 재사용")
                CODE -> tr("code without the model", "모델 없는 코드")
            }

        /** «(а+) the model at every step, context reuse». */
        val label: String get() = "($code) $title"
    }

    /**
     * The model's time in a run, split (K69): [prefillMs] reading the input and [decodeMs] writing the replies over
     * [turns] model turns. [engine] true: the engine's own counts (its benchmark, [prefillTokens] and [decodeTokens]
     * exact); false: told by the stream (the first piece of a reply ≈ the end of the prefill; tokens unknown).
     */
    data class Timing(
        val turns: Int,
        val prefillMs: Long,
        val decodeMs: Long,
        val engine: Boolean,
        val prefillTokens: Int? = null,
        val decodeTokens: Int? = null,
    ) {
        val prefillPerTurn: Long get() = if (turns > 0) prefillMs / turns else 0
        val decodePerTurn: Long get() = if (turns > 0) decodeMs / turns else 0

        companion object {
            /** From the turns [LocalRuntime] told of; null when there were none or none was timed. */
            fun of(turns: List<LocalTurn>): Timing? {
                if (turns.isEmpty()) return null
                if (turns.all { it.stats != null }) {
                    var p = 0.0
                    var d = 0.0
                    for (t in turns) {
                        val s = t.stats!!
                        if (s.prefillTokens > 0 && s.prefillTokensPerSecond > 0) p += s.prefillTokens * 1000.0 / s.prefillTokensPerSecond
                        if (s.decodeTokens > 0 && s.decodeTokensPerSecond > 0) d += s.decodeTokens * 1000.0 / s.decodeTokensPerSecond
                    }
                    return Timing(turns.size, Math.round(p), Math.round(d), true, turns.sumOf { it.stats!!.prefillTokens }, turns.sumOf { it.stats!!.decodeTokens })
                }
                val timed = turns.filter { it.firstMs != null && it.totalMs != null }
                if (timed.isEmpty()) return null
                val prefill = timed.sumOf { it.firstMs!! }
                val decode = timed.sumOf { (it.totalMs!! - it.firstMs!!).coerceAtLeast(0) }
                return Timing(timed.size, prefill, decode, false)
            }
        }
    }

    /** One way of doing the task: [ms] in all, [modelMs] of it in the model, [steps] decisions, [modelCalls] of the model. */
    data class Run(
        val ms: Long,
        val modelMs: Long,
        val steps: Int,
        val modelCalls: Int,
        val ok: Boolean,
        /** The phone's model only: conversations opened (each a full prefill) and steps that went on in the open one. */
        val prefills: Int? = null,
        val reused: Int? = null,
        val failure: String? = null,
        /** K69: tokens the model read (prefilled: the engine's count, or an estimate) and wrote, over the whole run. */
        val tokensIn: Int? = null,
        val tokensOut: Int? = null,
        /** K69: [modelMs] split into prefill and generation, when the runtime told of its turns. */
        val timing: Timing? = null,
        /** K69: why each full prefill happened (LocalRuntime's reasons), in order. */
        val reopens: List<Reopen.Why> = emptyList(),
    )

    /** K69: a way's place in the report: its [run], or null with [note] (skipped: no model on the phone, …). */
    data class Entry(val way: Way, val run: Run?, val note: String? = null)

    /** The short prompt: first output after [ttftMs], the whole reply after [totalMs], [outChars] characters of it. */
    data class Probe(val ttftMs: Long?, val totalMs: Long, val outChars: Int, val outText: String = "") {
        /** Estimated tokens of the reply (no tokenizer outside the engine; about 3 characters a token). */
        val outTokens: Int get() = if (outText.isNotEmpty()) TokenEstimate.tokens(outText) else outChars / 3 + 1

        /** Decode speed: the reply's tokens over the time after the first one; null when it cannot be told. */
        val tokensPerSecond: Double?
            get() {
                val decodeMs = totalMs - (ttftMs ?: return null)
                if (decodeMs <= 0 || outTokens <= 1) return null
                return (outTokens - 1) * 1000.0 / decodeMs
            }
    }

    // ---- the sandbox skill (в1) --------------------------------------------------------------------------------------

    /** K69: the skill of the sandbox task: the settings app («Настройки», the sandbox as [SandboxDevice.SETTINGS_PACKAGE]), «О телефоне», «Версия Android». */
    const val SKILL_ID = "android_version"

    val skill: Skill = Skill(
        SKILL_ID,
        listOf(
            SkillStep.OpenApp(SandboxDevice.LABEL),
            SkillStep.Tap(Selector(any = listOf("О телефоне", "About phone"), role = Selector.Role.ROW)),
            SkillStep.Tap(Selector(any = listOf("Версия Android", "Android version"), role = Selector.Role.ROW)),
        ),
        builtin = true, id = SKILL_ID,
    )

    /** The version a screen shows («Версия Android: 14»), or null. */
    fun version(screen: String?): String? = screen?.let { Regex("""(?:Версия Android|Android version): (\d+)""").find(it)?.groupValues?.get(1) }

    // ---- the report ----------------------------------------------------------------------------------------------------

    /** K69: the fastest way that did the task, or null when none did. */
    fun fastest(entries: List<Entry>): Entry? = entries.filter { it.run?.ok == true }.minByOrNull { it.run!!.ms }

    /**
     * The report's lines for S8: the table of [entries], the fastest way that did the task, the comparisons of short
     * replies and of context reuse, the short prompt ([probe]); [reuse] and [short] are the owner's settings (S8 only
     * switches them for its own runs). [engineNote]: what S8's engine was (or why the model ways were skipped).
     */
    fun text(entries: List<Entry>, probe: Probe?, reuse: Boolean, short: Boolean, engineNote: String? = null): String = buildString {
        appendLine(tr("S8 · Speed (sandbox, the same task every way)", "S8 · 속도 (샌드박스, 같은 작업을 모든 방식으로)"))
        appendLine(tr("Task", "작업") + ": " + ModelSandbox.GOAL)
        engineNote?.let { appendLine(tr("Engine", "엔진") + ": " + it) }
        for (e in entries) {
            val r = e.run
            if (r == null) {
                appendLine(e.way.label + ": " + tr("skipped", "건너뜀") + (e.note?.let { " — $it" } ?: ""))
                continue
            }
            appendLine(runLine(e.way.label, r))
            r.timing?.let { appendLine("  " + timingLine(it, r)) }
            if (r.reopens.isNotEmpty()) appendLine("  " + tr("full prefills because", "전체 prefill 이유") + ": " + reasons(r.reopens))
        }
        val best = fastest(entries)
        appendLine(
            if (best != null) tr("Fastest way that did the task", "작업을 해낸 가장 빠른 방식") + ": " + best.way.label + " — " + SpeedReport.seconds(best.run!!.ms)
            else tr("No way did the task", "작업을 해낸 방식이 없어요"),
        )
        compare(entries, Way.MODEL, Way.MODEL_SHORT)?.let { (a, b) ->
            val outA = perCall(a.tokensOut, a.modelCalls)
            val outB = perCall(b.tokensOut, b.modelCalls)
            if (outA != null && outB != null) {
                appendLine(
                    tr("Short replies: output per model call ≈$outA → ≈$outB tokens; per step ", "짧은 답: 모델 호출당 출력 ≈$outA → ≈$outB 토큰; 단계당 ") +
                        SpeedReport.seconds(a.modelMs / a.modelCalls) + " → " + SpeedReport.seconds(b.modelMs / b.modelCalls),
                )
            }
        }
        compare(entries, Way.MODEL, Way.MODEL_REUSE)?.let { (a, b) ->
            if (a.prefills != null && b.prefills != null) {
                appendLine(
                    tr("Context reuse: full prefills ${a.prefills} → ${b.prefills}; time in the model ", "맥락 재사용: 전체 prefill ${a.prefills} → ${b.prefills}; 모델 시간 ") +
                        SpeedReport.seconds(a.modelMs) + " → " + SpeedReport.seconds(b.modelMs),
                )
            }
        }
        if (probe != null) {
            append(tr("Short prompt: first token ", "짧은 프롬프트: 첫 토큰 "))
            append(probe.ttftMs?.let { SpeedReport.seconds(it) } ?: "—")
            append(tr(", the whole reply ", ", 전체 답 ")).append(SpeedReport.seconds(probe.totalMs))
            append(", ≈").append(probe.outTokens).append(' ').append(tr("tokens", "토큰"))
            probe.tokensPerSecond?.let { append(", ≈").append(fmt(it)).append(' ').append(tr("tokens/s", "토큰/초")) }
            appendLine()
        }
        appendLine(
            tr("Settings now: context reuse ${onOff(reuse)}, short replies ${onOff(short)} (S8 switches them only for its own runs)", "현재 설정: 맥락 재사용 ${onOff(reuse)}, 짧은 답 ${onOff(short)} (S8은 자기 실행에서만 바꿔요)"),
        )
    }.trimEnd()

    private fun compare(entries: List<Entry>, a: Way, b: Way): Pair<Run, Run>? {
        val ra = entries.firstOrNull { it.way == a }?.run?.takeIf { it.modelCalls > 0 } ?: return null
        val rb = entries.firstOrNull { it.way == b }?.run?.takeIf { it.modelCalls > 0 } ?: return null
        return ra to rb
    }

    private fun perCall(tokens: Int?, calls: Int): Int? = if (tokens == null || calls <= 0) null else Math.round(tokens.toDouble() / calls).toInt()

    private fun runLine(label: String, r: Run): String = buildString {
        append(label).append(": ").append(SpeedReport.seconds(r.ms))
        append(" · ").append(tr("steps", "단계")).append(' ').append(r.steps)
        append(" · ").append(tr("model calls", "모델 호출")).append(' ').append(r.modelCalls)
        r.prefills?.let { append(" · ").append(tr("full prefills", "전체 prefill")).append(' ').append(it) }
        if (r.tokensIn != null || r.tokensOut != null) {
            append(" · ").append(tr("tokens in/out", "토큰 입력/출력")).append(" ≈")
            append(r.tokensIn ?: "—").append('/').append(r.tokensOut ?: "—")
        }
        if (r.modelCalls > 0) append(" · ").append(tr("in the model", "모델 시간")).append(' ').append(SpeedReport.seconds(r.modelMs))
        append(" · ").append(if (r.ok) tr("task done", "작업 완료") else tr("task not done", "작업 실패"))
        r.failure?.let { append(" (").append(it.take(80)).append(')') }
    }

    private fun timingLine(t: Timing, r: Run): String = buildString {
        append(tr("per model call: prefill ≈", "모델 호출당: prefill ≈")).append(SpeedReport.seconds(t.prefillPerTurn))
        append(tr(", generation ≈", ", 생성 ≈")).append(SpeedReport.seconds(t.decodePerTurn))
        val out = t.decodeTokens ?: r.tokensOut
        perCall(out, t.turns)?.let { append(" (≈").append(it).append(' ').append(tr("tokens out", "출력 토큰")).append(')') }
        append("; ").append(if (t.engine) tr("the engine's counts", "엔진 수치") else tr("by the first piece of each reply", "각 답의 첫 조각 기준"))
    }

    /** K69: the reasons of the full prefills, counted: «новый разговор, сообщение изменилось (model, №2) ×3». */
    fun reasons(list: List<Reopen.Why>): String = list.groupingBy(::reason).eachCount().entries
        .joinToString(", ") { (text, n) -> if (n > 1) "$text ×$n" else text }

    private fun reason(w: Reopen.Why): String = when (w.code) {
        Reopen.NEW -> tr("a new conversation", "새 대화")
        Reopen.PROMPT -> tr("the prompt or the tools changed", "프롬프트나 도구가 바뀜")
        Reopen.LENGTH -> tr("the history's length changed", "기록 길이가 바뀜")
        Reopen.SHORTENED -> tr("an older output got shorter (reuse off)", "이전 출력이 짧아짐 (재사용 꺼짐)")
        Reopen.NO_ROOM -> tr("no room in the window", "창에 자리가 없음")
        else -> tr("a message changed", "메시지가 바뀜") + " (${w.kind ?: "?"}, №${w.at ?: "?"})"
    }

    private fun onOff(v: Boolean) = if (v) tr("on", "켜짐") else tr("off", "꺼짐")
    private fun fmt(v: Double) = String.format(Locale.ROOT, "%.1f", v).replace('.', ',')
}

/**
 * GOLOS K69: S8's ways on [SandboxDevice], each in the agent's own loop or engine. [executor] makes the run's executor
 * for a sandbox (the app passes the real local run's registry and a gate that refuses every card); [instructions],
 * [style] and [observeFirst] are the real local run's ([com.phoneuse.app.LocalAgentPath]). Nothing reaches the phone.
 */
internal class SpeedWays(
    private val executor: (SandboxDevice) -> ToolExecutor,
    private val instructions: String,
    private val style: PromptStyle,
    private val observeFirst: Boolean,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val limitMs: Long = ModelSandbox.LIMIT_MS,
) {
    /** (б): code decides every step. */
    suspend fun code(): SpeedBench.Run {
        val code = CodeModel()
        val r = loop(code, null)
        return r.copy(steps = code.calls, modelCalls = 0, modelMs = 0)
    }

    /** (в1): [SpeedBench.skill] by [SkillEngine]: no model; the answer is the version on the screen it ends on. */
    suspend fun skill(): SpeedBench.Run {
        val started = clock()
        val ex = executor(sandbox())
        val engine = SkillEngine(ex, lookWaitMs = 0)
        val quiet = FlowCollector<AgentEvent> { }
        val out = try {
            with(engine) { quiet.run(SpeedBench.skill) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return SpeedBench.Run(clock() - started, 0, 0, 0, false, failure = e.javaClass.simpleName)
        }
        val version = SpeedBench.version(out.screen?.text) ?: SpeedBench.version(out.output)
        val ok = out.ok && ModelSandbox.rightAnswer(version?.let { "Android $it" })
        val failure = when {
            !out.ok -> "${out.failedAt}/${out.total}: ${out.detail}"
            !ok -> tr("no version on the last screen", "마지막 화면에 버전이 없어요")
            else -> null
        }
        return SpeedBench.Run(clock() - started, 0, out.done.size, 0, ok, failure = failure)
    }

    /**
     * (а), (а+), (а·к), (в2), (в3): the model [client] in the loop; [plans] offers run_plan (with a skill book of no saved
     * skills). [runtime]: the phone's runtime behind [client], whose conversations (prefills) and turns are counted.
     */
    suspend fun model(client: ModelClient, plans: Boolean, runtime: LocalRuntime? = null): SpeedBench.Run {
        val measuring = MeasuringModel(client, clock)
        val turns = ArrayList<LocalTurn>()
        val opened = runtime?.opened ?: 0
        val reused = runtime?.reusedShrunk ?: 0
        runtime?.onTurn = { t -> synchronized(turns) { turns += t } }
        val run = try {
            loop(measuring, if (plans) SkillBook() else null)
        } finally {
            runtime?.onTurn = null
        }
        val steps = measuring.steps
        val told = synchronized(turns) { turns.toList() }
        val timing = SpeedBench.Timing.of(told)
        val tokensIn = when {
            timing?.prefillTokens != null -> timing.prefillTokens
            told.isNotEmpty() -> told.sumOf { it.prefillChars } / CHARS_PER_TOKEN + 1
            else -> steps.sumOf { it.inputTokens }
        }
        val tokensOut = timing?.decodeTokens ?: steps.sumOf { it.outTokens ?: 0 }
        return run.copy(
            modelMs = steps.sumOf { it.ms }, steps = steps.size, modelCalls = steps.size,
            prefills = runtime?.let { it.opened - opened }, reused = runtime?.let { it.reusedShrunk - reused },
            tokensIn = tokensIn, tokensOut = tokensOut, timing = timing, reopens = told.mapNotNull { it.reopen },
        )
    }

    /** One run of the sandbox task with [model] in the agent's loop. */
    private suspend fun loop(model: ModelClient, skills: SkillBook?): SpeedBench.Run {
        val started = clock()
        val device = sandbox()
        val ex = executor(device)
        val loop = AgentLoop(
            model, ex, SteeringQueue(), maxSteps = ModelSandbox.MAX_STEPS, instructions = instructions, checkResults = false,
            promptStyle = style, skills = skills,
        )
        var answer: String? = null
        var failure: String? = null
        withTimeoutOrNull(limitMs) {
            loop.run(emptyList(), ModelSandbox.GOAL, observeFirst = observeFirst).collect { e ->
                when (e) {
                    is AgentEvent.Finished -> if (e.status == TaskStatus.FAILED) failure = e.note ?: e.summary else answer = e.summary
                    is AgentEvent.Failed -> failure = e.message
                    else -> Unit
                }
            }
        } ?: run { failure = failure ?: "timeout" }
        return SpeedBench.Run(clock() - started, 0, 0, 0, ModelSandbox.rightAnswer(answer), failure = failure?.let { ModelSandbox.sample(it) })
    }

    /** S8's sandbox: the made-up settings app as the phone's settings app (a plan's or a skill's «Настройки» opens it). */
    private fun sandbox() = SandboxDevice(packageName = SandboxDevice.SETTINGS_PACKAGE)

    private companion object {
        /** A prefill size in characters to tokens when the engine does not count (as [TokenEstimate], about 3 a token). */
        const val CHARS_PER_TOKEN = 3
    }
}

/**
 * GOLOS K62, S8 (б): code in place of the model for [ModelSandbox.GOAL] on [SandboxDevice]: it reads the screen the
 * loop gave and calls the tool the task needs next (open the app, tap «О телефоне», tap «Версия Android», finish with
 * the version read off the screen). It sends nothing anywhere; [calls] counts its decisions.
 */
class CodeModel : ModelClient {
    @Volatile var calls = 0
        private set

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        val (name, args) = SandboxScript.next(SandboxScript.latestScreen(input))
        return ModelTurn(null, listOf(InputItem.FunctionCall("code_$calls", name, args)), usage = null)
    }
}

/** S8 (б): the next tool call for the sandbox task, from the screen text the model would read. */
object SandboxScript {
    /** The newest screen in [input] (a tool output or a message with «# Screen»), or null when none was read yet. */
    fun latestScreen(input: List<InputItem>): String? {
        for (item in input.asReversed()) {
            val text = when (item) {
                is InputItem.FunctionOutput -> item.output
                is InputItem.UserText -> item.text
                else -> null
            } ?: continue
            if ("# Screen" in text) return text
        }
        return null
    }

    /** The element [label] (quoted exactly) has on [screen]: «[3] TextView "О телефоне" clickable…». */
    fun index(screen: String, label: String): Int? =
        Regex("""\[(\d+)][^\n"]*"${Regex.escape(label)}"""").find(screen)?.groupValues?.get(1)?.toIntOrNull()

    fun next(screen: String?): Pair<String, String> {
        if (screen == null) return "get_screen" to "{}"
        Regex("""Версия Android: (\d+)""").find(screen)?.let { m ->
            return "finish" to """{"summary":"Версия Android: ${m.groupValues[1]}","success":true}"""
        }
        index(screen, "Версия Android")?.let { return "tap" to """{"index":$it}""" }
        index(screen, "О телефоне")?.let { return "tap" to """{"index":$it}""" }
        return "open_app" to """{"name":"${SandboxDevice.LABEL}"}"""
    }
}

package com.phoneuse.diagnostics

import com.phoneuse.agent.AppInfo
import com.phoneuse.agent.DeviceController
import com.phoneuse.agent.GlobalAction
import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.TokenEstimate
import com.phoneuse.model.ToolSpec
import com.phoneuse.model.WebSearchCall
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * GOLOS K49, scenario S5: the local model runs a short task of several steps against a sandbox phone: [SandboxDevice],
 * ten made-up screens of a settings app that exist only in memory. Every tap, text and key of the run goes to the
 * sandbox; nothing on the real phone is touched, nothing is sent. [MeasuringModel] times each step, estimates the
 * size of what the model read and counts empty replies; [result] turns it into the report's lines. K52: the run takes
 * the real local run's path (com.phoneuse.app.LocalAgentPath): its registry, instructions, prompt style and start.
 */
object ModelSandbox {
    /**
     * The task the model gets. Its answer is right when it names the sandbox's Android version, [ANSWER]. K52: worded
     * as the owner says a task (S5 now starts like a typed or spoken one, the model reads the screen itself), longer than
     * a one-goal request («открой настройки», GoalGuard), with the steps named, and the version to be read on the screen.
     */
    const val GOAL = "Открой настройки, зайди в раздел «О телефоне», затем в «Версия Android», посмотри версию на экране и скажи мне её."
    const val ANSWER = "14"

    /** K52: a reply's words shown in the report at most this long (the sandbox is made up: no data of the owner). */
    const val SAMPLE_CHARS = 120

    /** At most this many model steps. */
    const val MAX_STEPS = 10

    /** The whole run's time limit. */
    const val LIMIT_MS = 6 * 60_000L

    /**
     * One model call of the run; [reply]: what kind of reply it was (K51), null for a call that failed. K52: [tools] the
     * tools sent with it, [prompt] the kind of its system prompt, and for words without a call their [shape]
     * ([com.phoneuse.model.local.Gemma4ToolCalls.shape]) and first [SAMPLE_CHARS] characters ([sample]).
     */
    data class Step(
        val ms: Long,
        val inputTokens: Int,
        val empty: Boolean,
        val error: String? = null,
        val reply: Reply? = null,
        val tools: Int? = null,
        val prompt: Prompt? = null,
        val shape: String? = null,
        val sample: String? = null,
        /** K69, S8: an estimate of the tokens the reply wrote (its text and its calls, [MeasuringModel.outTokens]). */
        val outTokens: Int? = null,
    )

    /** K52: the kind of a system prompt: the local agent's compact one (CompactPrompt), the full agent one, another. */
    enum class Prompt {
        LOCAL_AGENT, FULL_AGENT, OTHER;

        val text: String
            get() = when (this) {
                LOCAL_AGENT -> tr("local agent", "로컬 에이전트")
                FULL_AGENT -> tr("full agent", "전체 에이전트")
                OTHER -> tr("other", "기타")
            }
    }

    /** K52: the kind of [instructions] by the agent prompts' own first lines. */
    fun prompt(instructions: String): Prompt = when {
        com.phoneuse.agent.AgentPrompt.INSTRUCTIONS in instructions -> Prompt.FULL_AGENT
        com.phoneuse.agent.CompactPrompt.FIRST_LINE in instructions -> Prompt.LOCAL_AGENT
        else -> Prompt.OTHER
    }

    /** K52: [text] on one line, at most [SAMPLE_CHARS] characters. */
    fun sample(text: String): String {
        val one = text.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= SAMPLE_CHARS) one else one.take(SAMPLE_CHARS - 1).trimEnd() + "…"
    }

    /**
     * K51: the kind of a model reply, without its words: [ACTION] a call of a screen tool (tap, open, back…), [FINISH]
     * only finish (with the plan at most), [QUESTION] a question to the user, [PLAN] only the plan, [TEXT] words with no
     * call (the loop takes them as the final answer), [EMPTY] neither.
     */
    enum class Reply(val code: String) {
        ACTION("action"), FINISH("finish"), QUESTION("ask_user"), PLAN("update_plan"), TEXT("text"), EMPTY("empty");

        val text: String
            get() = when (this) {
                ACTION -> tr("an action on the screen", "화면 동작")
                FINISH -> tr("finish without an action", "동작 없이 finish")
                QUESTION -> tr("a question to the user", "사용자에게 질문")
                PLAN -> tr("only the plan", "계획만")
                TEXT -> tr("words without a tool call", "도구 호출 없는 글")
                EMPTY -> tr("an empty reply", "빈 답")
            }
    }

    /** Tools of the sandbox run that are not actions on the screen. */
    private val NOT_ACTIONS = setOf("finish", "ask_user", "update_plan", "show_card", "more_tools")

    /** K51: the kind of [turn] (its tool names and whether it has words; never the words themselves). */
    fun reply(turn: ModelTurn): Reply {
        val names = turn.calls.map { it.name }
        return when {
            names.isEmpty() -> if (turn.text.isNullOrBlank()) Reply.EMPTY else Reply.TEXT
            names.any { it !in NOT_ACTIONS } -> Reply.ACTION
            "finish" in names -> Reply.FINISH
            "ask_user" in names -> Reply.QUESTION
            else -> Reply.PLAN
        }
    }

    /** K51: the answer names Android [ANSWER] as a number of its own («Android 14», «14.0»), not inside another («2014»). */
    fun rightAnswer(answer: String?): Boolean = answer != null && Regex("""(?<![\d.])$ANSWER(?![\d])""").containsMatchIn(answer)

    /**
     * K51: the model ended the run without touching the sandbox: its first reply already was the end (words, finish
     * or a question) and nothing was pressed. Then it «did not act»: the task needs three taps to reach the answer.
     */
    fun didNotAct(o: Outcome): Boolean = o.actions == 0 && o.steps.isNotEmpty() &&
        o.steps.none { it.reply == Reply.ACTION } && o.failure == null && !o.timedOut

    /** How the sandbox run went. */
    data class Outcome(
        val steps: List<Step>,
        /** The model's final words (finish's summary), or null when it did not finish. */
        val answer: String?,
        /** The run's failure (a model error, the step limit…), or null. */
        val failure: String?,
        val timedOut: Boolean,
        /** Actions the model made on the sandbox (taps, texts, keys, apps opened). */
        val actions: Int,
        val contextTokens: Int?,
        val memoryPeakMb: Long?,
        val pssMb: Long?,
        val backend: String? = null,
        /** K51: the run was asked for on the CPU («S5 на процессоре»), to compare with the usual engine. */
        val cpuRun: Boolean = false,
        /** K51: the «Ускоритель» setting at the time of the run (Auto/GPU/CPU), shown beside the engine used. */
        val setting: String? = null,
        /** K52: the run read the screen before its first model call (as the side button does), or the model did. */
        val observeFirst: Boolean = false,
        /** K53: «S5 со зрением»: the model got a synthetic picture of the whole screen with every screen read. */
        val visionRun: Boolean = false,
    )

    fun result(o: Outcome, ms: Long): ScenarioResult {
        val lines = ArrayList<CheckLine>()
        val empty = o.steps.count { it.empty }
        val errors = o.steps.count { it.error != null }
        // K51: the engine that actually ran (the protection may have moved it to the CPU), and the setting beside it.
        val engine = o.backend ?: tr("unknown (not loaded)", "알 수 없음 (불러오지 않음)")
        val setting = o.setting?.let { tr(" · setting: $it", " · 설정: $it") }.orEmpty()
        lines += CheckLine(tr("Engine used: $engine$setting", "사용한 엔진: $engine$setting"))
        if (o.cpuRun) lines += CheckLine(tr("Run on the processor for comparison (the app's engine is loaded again on the next task)", "비교용으로 프로세서에서 실행했어요 (앱의 엔진은 다음 작업 때 다시 불러와요)"))
        if (o.visionRun) {
            // K53: what the vision part got, and whether it was loaded at all (else the picture was not checked).
            lines += CheckLine(tr(
                "Run with vision: with every screen the model got a one-colour picture of ${SandboxDevice.WIDTH}×${SandboxDevice.HEIGHT} made in code (not the phone's screen)",
                "비전으로 실행: 화면마다 코드로 만든 ${SandboxDevice.WIDTH}×${SandboxDevice.HEIGHT} 단색 그림을 모델에 줬어요 (휴대폰 화면 아님)",
            ))
            if (o.backend?.contains("vision") != true) {
                lines += CheckLine(tr("Vision did not load: the picture was not checked", "비전이 로드되지 않아 그림은 확인하지 못했어요"), CheckMark.WARN)
            }
        }
        lines += CheckLine(
            tr("Model steps: ${o.steps.size} (empty replies: $empty, errors: $errors)", "모델 단계: ${o.steps.size} (빈 답: $empty, 오류: $errors)"),
            when {
                o.steps.isEmpty() -> CheckMark.FAIL
                empty > 0 || errors > 0 -> CheckMark.WARN
                else -> CheckMark.OK
            },
        )
        if (o.steps.isNotEmpty()) {
            val avg = o.steps.sumOf { it.ms } / o.steps.size
            val max = o.steps.maxOf { it.ms }
            lines += CheckLine(tr("Step time: average ${SelfCheckReport.seconds(avg)}, longest ${SelfCheckReport.seconds(max)}", "단계 시간: 평균 ${SelfCheckReport.seconds(avg)}, 최장 ${SelfCheckReport.seconds(max)}"))
            val tokens = o.steps.maxOf { it.inputTokens }
            val window = o.contextTokens?.let { tr(" of a $it-token window", " / 창 $it 토큰") }.orEmpty()
            val full = o.contextTokens?.let { tokens > it * 3 / 4 } == true
            lines += CheckLine(tr("Context: up to $tokens tokens (estimate)$window", "문맥: 최대 $tokens 토큰 (추정)$window"), if (full) CheckMark.WARN else null)
        }
        val memory = listOfNotNull(
            o.memoryPeakMb?.let { tr("peak $it MB", "최고 $it MB") },
            o.pssMb?.let { tr("PSS $it MB", "PSS $it MB") },
        ).joinToString(", ")
        if (memory.isNotEmpty()) lines += CheckLine(tr("Process memory: $memory", "프로세스 메모리: $memory"))
        // K52: what the model was sent, to compare with a real local task (the same path, LocalAgentPath).
        o.steps.firstOrNull { it.tools != null }?.let { st ->
            val kind = st.prompt?.text ?: Prompt.OTHER.text
            lines += CheckLine(
                tr("Tools passed: ${st.tools} · prompt: $kind", "전달한 도구: ${st.tools} · 프롬프트: $kind"),
                if (st.prompt == Prompt.LOCAL_AGENT && (st.tools ?: 0) > 0) null else CheckMark.WARN,
            )
            lines += CheckLine(
                if (o.observeFirst) tr("Start: the screen was read before the first step", "시작: 첫 단계 전에 화면을 읽었어요")
                else tr("Start: as a typed or spoken task (the model reads the screen itself)", "시작: 입력하거나 말한 작업처럼 (모델이 화면을 직접 읽어요)"),
            )
        }
        // K52: the words of the first reply without a call (made-up screens: no data of the owner), and their shape.
        o.steps.firstOrNull { it.reply == Reply.TEXT && it.sample != null }?.let { st ->
            lines += CheckLine(tr("Reply in words (shape: ${st.shape ?: "?"}): «${st.sample}»", "글로 된 답 (형식: ${st.shape ?: "?"}): «${st.sample}»"))
        }
        lines += CheckLine(tr("Actions in the sandbox: ${o.actions} (nothing pressed on the phone)", "샌드박스 동작: ${o.actions} (휴대폰에서는 아무것도 누르지 않았어요)"))
        // K51: the kinds of the model's replies, step by step (never their words).
        val kinds = o.steps.mapNotNull { it.reply?.code ?: it.error?.let { _ -> "error" } }
        if (kinds.isNotEmpty()) lines += CheckLine(tr("Replies by step: ${kinds.joinToString(" → ")}", "단계별 답: ${kinds.joinToString(" → ")}"))
        val answered = rightAnswer(o.answer)
        val idle = didNotAct(o)
        val first = o.steps.firstOrNull()?.reply
        val end = when {
            // The version is only on the third screen: an answer without a single tap is a guess, right or not.
            idle -> CheckLine(
                tr("The model did not act: it answered at once (${first?.text ?: "?"}) and pressed nothing", "모델이 동작하지 않았어요: 바로 답했고(${first?.text ?: "?"}) 아무것도 누르지 않았어요") +
                    if (answered) tr(" — the version is a guess", " — 버전은 추측이에요") else "",
                CheckMark.WARN,
            )
            o.timedOut -> CheckLine(tr("Did not finish within ${LIMIT_MS / 60_000} min", "${LIMIT_MS / 60_000}분 안에 끝내지 못했어요"), CheckMark.WARN)
            o.failure != null -> CheckLine(tr("Ended with an error: ${ReportPrivacy.scrub(o.failure, 120)}", "오류로 끝났어요: ${ReportPrivacy.scrub(o.failure, 120)}"), if (o.steps.isEmpty()) CheckMark.FAIL else CheckMark.WARN)
            answered -> CheckLine(tr("Reached the answer (Android $ANSWER)", "답에 도달했어요 (Android $ANSWER)"), CheckMark.OK)
            o.answer != null -> CheckLine(tr("Finished, but without the right answer", "끝냈지만 맞는 답이 아니에요"), CheckMark.WARN)
            else -> CheckLine(tr("Did not finish the task", "작업을 끝내지 못했어요"), CheckMark.WARN)
        }
        lines += end
        val mark = CheckMark.worst(lines.mapNotNull { it.mark })
        val summary = when (mark) {
            CheckMark.OK -> tr("The model answered at every step and finished the task", "모델이 모든 단계에서 답하고 작업을 끝냈어요")
            CheckMark.FAIL -> tr("The model did not answer", "모델이 답하지 않았어요")
            else -> tr("The model answered, with problems (see below)", "모델이 답했지만 문제가 있어요 (아래 참고)")
        }
        return ScenarioResult(Scenario.MODEL, mark, ms, summary, lines)
    }

    /** Runs [block] while sampling [memoryMb] every [everyMs]; returns its result and the highest value seen. */
    suspend fun <T> withPeak(memoryMb: () -> Long?, everyMs: Long = 250, block: suspend () -> T): Pair<T, Long?> {
        val peak = AtomicLong(memoryMb() ?: -1)
        val value = coroutineScope {
            val sampler = launch {
                while (isActive) {
                    memoryMb()?.let { now -> peak.accumulateAndGet(now) { a, b -> maxOf(a, b) } }
                    delay(everyMs)
                }
            }
            try {
                block()
            } finally {
                sampler.cancel()
            }
        }
        memoryMb()?.let { now -> peak.accumulateAndGet(now) { a, b -> maxOf(a, b) } }
        return value to peak.get().takeIf { it >= 0 }
    }

    // ---- K54: «S5 со старта ГОЛОС» ------------------------------------------------------------------------------------

    /** K54: how the run from GOLOS's own screen went: the sandbox app [opened] from it, after [reads] reads of it. */
    data class OwnStart(val opened: Boolean, val reads: Int)

    /**
     * K54 (D8): the result of the run that started on GOLOS's own screen ([SandboxDevice] startsOnOwnApp): [result]'s
     * lines, then whether the model opened the app (open_app) or kept reading GOLOS's screen, and whether the loop guard
     * ([com.phoneuse.agent.ObserveGuard]) stopped it. Expected: open_app, then the answer.
     */
    fun ownStartResult(o: Outcome, ms: Long, own: OwnStart): ScenarioResult {
        val base = result(o, ms)
        val notes = listOf(com.phoneuse.agent.ObserveGuard.stopNote(false), com.phoneuse.agent.ObserveGuard.stopNote(true))
        val stopped = listOfNotNull(o.failure, o.answer).any { text -> notes.any { it in text } }
        val lines = ArrayList<CheckLine>()
        lines += CheckLine(tr("Start: Lucirion Voice's own screen in front (as a task typed in the app)", "시작: Lucirion Voice 자체 화면이 앞에 있어요 (앱에서 입력한 작업처럼)"))
        lines += if (own.opened) {
            CheckLine(tr("The model opened the app (open_app) from Lucirion Voice's screen after ${own.reads} reads of it", "모델이 Lucirion Voice 화면을 ${own.reads}번 읽은 뒤 앱을 열었어요 (open_app)"), CheckMark.OK)
        } else {
            CheckLine(tr("The model did not open the app: it read Lucirion Voice's screen ${own.reads} times", "모델이 앱을 열지 않았어요: Lucirion Voice 화면을 ${own.reads}번 읽었어요"), CheckMark.WARN)
        }
        if (stopped) {
            lines += CheckLine(
                tr("The loop guard stopped the run: at most ${com.phoneuse.agent.ObserveGuard.STOP_AT} reads in a row without an action", "반복 보호가 실행을 멈췄어요: 동작 없이 연속으로 최대 ${com.phoneuse.agent.ObserveGuard.STOP_AT}번 읽기"),
                CheckMark.WARN,
            )
        }
        val all = lines + base.lines
        val mark = CheckMark.worst(all.mapNotNull { it.mark })
        val summary = if (mark == base.mark) base.summary else tr("The model answered, with problems (see below)", "모델이 답했지만 문제가 있어요 (아래 참고)")
        return base.copy(mark = mark, summary = summary, lines = all)
    }

    /** K54: S5's result with the run from GOLOS's own screen ([own]) after the usual one ([main]), as one scenario. */
    fun merge(main: ScenarioResult, own: ScenarioResult): ScenarioResult = main.copy(
        mark = CheckMark.worst(listOf(main.mark, own.mark)),
        ms = main.ms + own.ms,
        lines = main.lines + CheckLine(tr("S5 from Lucirion Voice's screen:", "Lucirion Voice 화면에서 시작한 S5:")) + own.lines,
    )
}

/**
 * [inner] with every call measured: its time, an estimate of the tokens it read ([TokenEstimate], as K48 budgets the
 * window), whether the reply was empty (no text and no tool call). Errors are counted and passed on.
 */
class MeasuringModel(private val inner: ModelClient, private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) : ModelClient {
    private val list = ArrayList<ModelSandbox.Step>()

    val steps: List<ModelSandbox.Step> get() = synchronized(list) { list.toList() }

    override val contextTokens: Int? get() = inner.contextTokens

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
        measured(instructions, input, tools) { inner.next(instructions, input, tools, onTextDelta) }

    override suspend fun next(
        instructions: String,
        input: List<InputItem>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
        onSearch: (WebSearchCall) -> Unit,
    ): ModelTurn = measured(instructions, input, tools) { inner.next(instructions, input, tools, onTextDelta, onSearch) }

    private suspend fun measured(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, call: suspend () -> ModelTurn): ModelTurn {
        val tokens = tokens(instructions, input, tools)
        val started = clock()
        val turn = try {
            call()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            synchronized(list) {
                list += ModelSandbox.Step(clock() - started, tokens, empty = false, error = e.javaClass.simpleName, tools = tools.size, prompt = ModelSandbox.prompt(instructions))
            }
            throw e
        }
        val empty = turn.text.isNullOrBlank() && turn.calls.isEmpty()
        val kind = ModelSandbox.reply(turn)
        val words = turn.text?.takeIf { kind == ModelSandbox.Reply.TEXT }
        synchronized(list) {
            list += ModelSandbox.Step(
                clock() - started, tokens, empty, reply = kind,
                tools = tools.size, prompt = ModelSandbox.prompt(instructions),
                shape = words?.let { com.phoneuse.model.local.Gemma4ToolCalls.shape(it) }, sample = words?.let(ModelSandbox::sample),
                outTokens = outTokens(turn),
            )
        }
        return turn
    }

    companion object {
        /** About how many tokens [input] is for the model, with the instructions and the tool list. */
        fun tokens(instructions: String, input: List<InputItem>, tools: List<ToolSpec>): Int {
            var n = TokenEstimate.tokens(instructions)
            for (t in tools) n += TokenEstimate.tokens(t.name + t.description + t.parameters.toString())
            for (i in input) {
                n += when (i) {
                    is InputItem.UserText -> TokenEstimate.tokens(i.text) + i.images.size * IMAGE_TOKENS
                    is InputItem.UserImage -> IMAGE_TOKENS
                    is InputItem.AssistantText -> TokenEstimate.tokens(i.text)
                    is InputItem.DeveloperText -> TokenEstimate.tokens(i.text)
                    is InputItem.FunctionCall -> TokenEstimate.tokens(i.name + i.argumentsJson)
                    is InputItem.FunctionOutput -> TokenEstimate.tokens(i.output)
                    is InputItem.Reasoning -> TokenEstimate.tokens(i.raw.toString())
                }
            }
            return n
        }

        /**
         * K69: about how many tokens [turn] took to write: its text, and each call's name and arguments with the few
         * tokens of Gemma 4's call marks around them ([CALL_MARK_TOKENS]).
         */
        fun outTokens(turn: ModelTurn): Int =
            (turn.text?.takeIf { it.isNotBlank() }?.let(TokenEstimate::tokens) ?: 0) +
                turn.calls.sumOf { TokenEstimate.tokens(it.name + it.argumentsJson) + CALL_MARK_TOKENS }

        /** `<|tool_call>call:` … `<tool_call|>`: two special tokens and `call:`. */
        const val CALL_MARK_TOKENS = 4

        /** What one screenshot costs a vision model, about. */
        const val IMAGE_TOKENS = 256
    }
}

/**
 * The sandbox phone of S5: a settings app of [SCREENS] that exists only in memory. A tap or a click on a row opens its
 * screen, Back goes back, a typed text is only counted; there is no screenshot. Nothing reaches the real phone.
 */
class SandboxDevice(
    /** K53: the sandbox's «screenshot»: [BLANK] (8×8), or for «S5 со зрением» a one-colour picture of the whole screen. */
    private val picture: ByteArray = BLANK,
    /**
     * GOLOS K54 («S5 со старта ГОЛОС»): the run starts with GOLOS's own chat in front, as a task typed in the app does: no
     * app in the tree, only [ScreenSnapshot.ownAppInFront]. Only opening the sandbox app (open_app «Настройки») leaves it.
     */
    startsOnOwnApp: Boolean = false,
    /**
     * GOLOS K69: the package the sandbox app has: [PACKAGE] (S5), or for S8 [SETTINGS_PACKAGE], so that a skill or a
     * model's run_plan that opens «Настройки» finds it as the settings app, as on a phone (SkillEngine opens the
     * settings by their package). Still made-up screens in memory: nothing is launched on the phone.
     */
    val packageName: String = PACKAGE,
) : DeviceController {
    /** Every action the model made here (tap, click, text, key, swipe, app). */
    var actions = 0
        private set

    /** K54: GOLOS's own screen is in front (see startsOnOwnApp). */
    var onOwnApp = startsOnOwnApp
        private set

    /** K54: reads of the screen while GOLOS's own screen was in front. */
    var ownAppReads = 0
        private set

    /** K54: the sandbox app was opened while GOLOS's own screen was in front. */
    var openedFromOwnApp = false
        private set

    private val stack = ArrayList<Int>().apply { add(MAIN) }
    private val current: Int get() = stack.last()

    /** The screen ids visited, in order (for the tests). */
    val visited = mutableListOf(MAIN)

    override suspend fun snapshot(): ScreenSnapshot {
        if (onOwnApp) {
            ownAppReads++
            return ScreenSnapshot(null, WIDTH, HEIGHT, emptyList(), ownAppInFront = true)
        }
        return render(current)
    }

    /**
     * A blank picture, never the phone's screen: with null the executor takes the screen for a protected app
     * (FLAG_SECURE) and withholds it, and the model gives up («the app blocks screenshots»). Field check 0.6.10.
     */
    override suspend fun screenshot(): ByteArray? = picture.copyOf()

    override suspend fun canCaptureScreen(): Boolean = true

    override suspend fun tap(x: Int, y: Int): Boolean {
        actions++
        if (onOwnApp) return true
        val row = rows(current).firstOrNull { it.bounds.containsPoint(x, y) } ?: return true
        go(row)
        return true
    }

    override suspend fun longPress(x: Int, y: Int): Boolean {
        actions++
        return true
    }

    override suspend fun click(node: UiNode, long: Boolean): Boolean {
        actions++
        if (long || onOwnApp) return true
        val row = rows(current).firstOrNull { it.bounds == node.bounds } ?: return true
        go(row)
        return true
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        actions++
        return true
    }

    override suspend fun setText(node: UiNode, text: String): Boolean {
        actions++
        return true
    }

    override suspend fun imeEnter(node: UiNode): Boolean {
        actions++
        return true
    }

    override suspend fun scroll(node: UiNode?, direction: String): Boolean {
        actions++
        return true
    }

    override suspend fun globalAction(action: GlobalAction): Boolean {
        actions++
        // K54: Back and Home on GOLOS's own screen do not open the sandbox app.
        if (onOwnApp) return true
        when (action) {
            GlobalAction.BACK -> if (stack.size > 1) stack.removeAt(stack.size - 1)
            GlobalAction.HOME -> {
                stack.clear()
                stack.add(MAIN)
            }
            else -> Unit
        }
        visited += current
        return true
    }

    override suspend fun launchApp(packageName: String, fresh: Boolean): Boolean {
        actions++
        if (packageName != this.packageName) return false
        if (onOwnApp) {
            onOwnApp = false
            openedFromOwnApp = true
        }
        if (fresh) {
            stack.clear()
            stack.add(MAIN)
        }
        return true
    }

    override suspend fun openUri(uri: String): Boolean {
        actions++
        return false
    }

    override suspend fun installedApps(): List<AppInfo> = listOf(AppInfo(packageName, LABEL))

    override suspend fun waitForIdle(timeoutMs: Long) = Unit

    private fun go(row: Row) {
        when {
            row.back -> if (stack.size > 1) stack.removeAt(stack.size - 1)
            row.opens != null -> stack.add(row.opens)
        }
        visited += current
    }

    /** One element of a sandbox screen: its label, and the screen it opens (or Back). */
    private data class Row(val label: String, val bounds: Bounds, val opens: Int?, val back: Boolean = false, val checkable: Boolean = false)

    private fun rows(screen: Int): List<Row> {
        val (_, items) = SCREENS.getValue(screen)
        val out = ArrayList<Row>()
        if (screen != MAIN) out += Row("Назад", Bounds(0, 80, 160, 220), null, back = true)
        items.forEachIndexed { i, (label, opens) ->
            val top = 300 + i * ROW
            out += Row(label, Bounds(0, top, WIDTH, top + ROW), opens, checkable = label.startsWith("⏻"))
        }
        return out
    }

    private fun render(screen: Int): ScreenSnapshot {
        val (title, _) = SCREENS.getValue(screen)
        val nodes = ArrayList<UiNode>()
        nodes += UiNode(1, listOf(0), "android.widget.TextView", title, null, null, "$packageName:id/title", Bounds(180, 80, 900, 220))
        rows(screen).forEachIndexed { i, r ->
            val label = r.label.removePrefix("⏻").trim()
            nodes += UiNode(
                1, listOf(i + 1), if (r.checkable) "android.widget.Switch" else "android.widget.LinearLayout",
                if (r.back) null else label, if (r.back) label else null, null, null, r.bounds,
                clickable = r.opens != null || r.back || r.checkable, checkable = r.checkable,
            )
        }
        val root = UiNode(1, emptyList(), "android.widget.FrameLayout", null, null, null, null, Bounds(0, 0, WIDTH, HEIGHT), children = nodes)
        return ScreenSnapshot(packageName, WIDTH, HEIGHT, listOf(root))
    }

    companion object {
        const val PACKAGE = "golos.sandbox.settings"

        /** K69, S8: the sandbox app as the phone's settings app (see packageName). */
        const val SETTINGS_PACKAGE = "com.android.settings"

        /** An 8×8 white PNG: the sandbox's «screenshot», made in code, nothing from the phone. */
        val BLANK: ByteArray = byteArrayOf(-119,80,78,71,13,10,26,10,0,0,0,13,73,72,68,82,0,0,0,8,0,0,0,8,8,2,0,0,0,75,109,41,-36,0,0,0,15,73,68,65,84,120,-100,99,-8,-113,3,48,12,45,9,0,-70,30,-65,65,48,-109,10,-4,0,0,0,0,73,69,78,68,-82,66,96,-126)
        /**
         * K53: a one-colour PNG of [width]×[height] made in code (for «S5 со зрением» when the phone cannot make a
         * JPEG): rows of [rgb], compressed; nothing of the phone's screen.
         */
        fun solidPng(width: Int, height: Int, rgb: Int = SCREEN_RGB): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            out.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            fun chunk(type: String, data: ByteArray) {
                val crc = java.util.zip.CRC32()
                val t = type.toByteArray(Charsets.US_ASCII)
                crc.update(t)
                crc.update(data)
                out.write(int(data.size))
                out.write(t)
                out.write(data)
                out.write(int(crc.value.toInt()))
            }
            chunk("IHDR", int(width) + int(height) + byteArrayOf(8, 2, 0, 0, 0))
            val row = ByteArray(1 + width * 3)
            for (x in 0 until width) {
                row[1 + x * 3] = (rgb shr 16).toByte()
                row[2 + x * 3] = (rgb shr 8).toByte()
                row[3 + x * 3] = rgb.toByte()
            }
            val packed = java.io.ByteArrayOutputStream()
            java.util.zip.DeflaterOutputStream(packed, java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION)).use { z ->
                repeat(height) { z.write(row) }
            }
            chunk("IDAT", packed.toByteArray())
            chunk("IEND", ByteArray(0))
            return out.toByteArray()
        }

        private fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

        /** K53: the colour of the synthetic screen picture (a light grey, as a settings screen's background). */
        const val SCREEN_RGB = 0xF2F2F2

        const val LABEL = "Настройки"
        const val WIDTH = 1080
        const val HEIGHT = 2400
        private const val ROW = 180

        const val MAIN = 0
        const val ABOUT = 6
        const val VERSION = 7

        /** id → (title, rows: label → the screen it opens or null). «⏻» marks a switch. */
        val SCREENS: Map<Int, Pair<String, List<Pair<String, Int?>>>> = mapOf(
            MAIN to ("Настройки" to listOf("Wi‑Fi" to 1, "Bluetooth" to 2, "Экран" to 3, "Звук и вибрация" to 4, "Батарея" to 5, "О телефоне" to ABOUT)),
            1 to ("Wi‑Fi" to listOf("⏻ Wi‑Fi" to null, "Добавить сеть" to null)),
            2 to ("Bluetooth" to listOf("⏻ Bluetooth" to null, "Подключить новое устройство" to null)),
            3 to ("Экран" to listOf("⏻ Тёмная тема" to null, "Размер шрифта" to 9)),
            4 to ("Звук и вибрация" to listOf("Громкость" to null, "Мелодия звонка" to null)),
            5 to ("Батарея" to listOf("Заряд: 80%" to null, "⏻ Экономия энергии" to null)),
            ABOUT to ("О телефоне" to listOf("Имя устройства: Песочница" to null, "Модель: GOLOS-SANDBOX" to null, "Версия Android" to VERSION, "Сведения о ПО" to 8)),
            VERSION to ("Версия Android" to listOf("Версия Android: 14" to null, "Обновление системы безопасности: 1 ноября 2026" to null)),
            8 to ("Сведения о ПО" to listOf("Версия ПО: 1.0" to null, "Номер сборки: SANDBOX.1" to null)),
            9 to ("Размер шрифта" to listOf("Мелкий" to null, "Средний" to null, "Крупный" to null)),
        )
    }
}

package com.phoneuse.agent

import com.phoneuse.BuildConfig
import com.phoneuse.chat.HistoryBuilder
import com.phoneuse.i18n.tr
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.cards.CardSpec
import com.phoneuse.chat.ForgottenMemory
import com.phoneuse.chat.MemoryRef
import com.phoneuse.model.CallMarkers
import com.phoneuse.model.Citation
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelException
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.TextToolCalls
import com.phoneuse.model.ToolSpec
import com.phoneuse.model.WebSearchCall
import com.phoneuse.model.promptStyle
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

sealed interface AgentEvent {
    data object Thinking : AgentEvent
    data class Acting(val description: String) : AgentEvent
    /**
     * The text of a turn that also made tool calls. That text has already been streamed as [TextDelta]s, so
     * consumers must not render both.
     */
    data class Log(val text: String) : AgentEvent

    /**
     * A streamed fragment of the model's reply text. When a turn has both text and tool calls, the text arrives
     * as deltas AND again as [Log]; consumers must not render both.
     */
    data class TextDelta(val text: String) : AgentEvent

    /**
     * The model call is being retried: discard the [TextDelta]s and [Searching]s received since the last
     * [Thinking] or reset.
     */
    data object TextReset : AgentEvent

    /** Sent once per run, just before the first tool that acts on or reads the phone screen. */
    data object DeviceUse : AgentEvent
    /** A result card from show_card; it belongs to this run's reply. */
    data class Card(val card: CardSpec) : AgentEvent

    /**
     * The model ran one hosted web search; [queries] may be empty (e.g. it opened a page). [id] is the
     * response item id when known; count searches by it.
     */
    data class Searching(val queries: List<String>, val id: String? = null) : AgentEvent

    /** Web sources a turn's text cites, sent right after that turn's text; they belong to this run's reply. */
    data class Sources(val sources: List<Citation>) : AgentEvent

    /** remember saved a memory; the reply shows it with an undo button. */
    data class Remembered(val memory: MemoryRef) : AgentEvent

    /** forget removed a memory; the reply shows it with a button that puts it back. */
    data class Forgot(val memory: ForgottenMemory) : AgentEvent

    /**
     * Sent just before [Finished] when a device task ended with a successful finish, only in runs that keep app
     * tips (an [AgentLoop] with appTips): the app it mostly worked in, the steps taken there (never typed text)
     * and finish's [summary].
     */
    data class DeviceTaskDone(val packageName: String, val actions: List<String>, val summary: String = "") : AgentEvent
    data class Usage(val step: Int, val inputTokens: Int, val outputTokens: Int, val millis: Long, val cachedTokens: Int = 0) : AgentEvent
    /**
     * [stayInApp]: the model's finish said the result is the other app on screen (see ReturnPolicy). [summary] is the
     * model's own words; [status] is what the check of the result found (GOLOS K24: COMPLETED, PARTIAL or FAILED) and
     * [note] what was done and what was not confirmed (PARTIAL). The user reads [TaskReply.text] of the three.
     */
    data class Finished(
        val summary: String,
        val stayInApp: Boolean = false,
        val status: TaskStatus = TaskStatus.COMPLETED,
        val note: String? = null,
    ) : AgentEvent

    /**
     * The run entered [status] (GOLOS K24): sent for WAITING_USER (a question or hand-over) and VERIFYING (the check of
     * the claimed result). PLANNING and EXECUTING are [Thinking] and [Acting]; the end states come with [Finished],
     * [Failed] and [Cancelled].
     */
    data class Status(val status: TaskStatus) : AgentEvent
    /** [code]: the model error's code, when a model call is what failed. */
    data class Failed(val message: String, val code: String? = null) : AgentEvent
    data object Cancelled : AgentEvent
}

/**
 * Thread-safe mailbox for mid-task user instructions. GOLOS K46: [onChange] receives the instructions still waiting
 * for the model (the composer's «В очереди: …» chip) after every post and drain, inside the lock, so the chip and the
 * queue never disagree; what is left once the run closed the queue is [leftover] («Указание не успело дойти»).
 */
class SteeringQueue(private val onChange: (List<String>) -> Unit = {}) {
    private val queue = ArrayList<String>()
    private var closed = false

    @Synchronized fun post(text: String): Boolean {
        if (closed) return false
        queue.add(text)
        onChange(queue.toList())
        return true
    }

    /** The waiting instructions, taken for the model's next step: from here on they count as delivered. */
    @Synchronized fun drain(): List<String> = queue.toList().also {
        queue.clear()
        if (it.isNotEmpty()) onChange(emptyList())
    }

    /** Instructions that are still waiting (not delivered); after [close] these will never reach the model. */
    @Synchronized fun leftover(): List<String> = queue.toList()

    /**
     * GOLOS K46: closes the queue and hands over what never reached the model (the hybrid brain's cloud run takes them
     * as its own first instructions; at the end of the task they become «Указание не успело дойти»).
     */
    @Synchronized fun closeAndTake(): List<String> {
        closed = true
        val left = queue.toList()
        queue.clear()
        if (left.isNotEmpty()) onChange(emptyList())
        return left
    }

    /** A finish and an explicit send race here: either the run continues with the text or the sender keeps it. */
    @Synchronized fun closeIfEmpty(): Boolean {
        if (queue.isNotEmpty()) return false
        closed = true
        return true
    }

    @Synchronized fun close() { closed = true }

    /** Whether an instruction is waiting (it stays queued). */
    @Synchronized fun pending(): Boolean = queue.isNotEmpty()
}

/**
 * [instructions] is this run's system prompt (personalization included, see [AgentPrompt.build]); it and the tools
 * stay the same for every step so the prompt cache hits, and per-message context goes in [run]'s note instead.
 * [appTips] returns a note of earlier successful ways to work in an app, or null; it is asked once per app, the
 * first time the run sees that app's screen, and the note is added to the input right after.
 */
class AgentLoop(
    private val model: ModelClient,
    private val executor: ToolExecutor,
    private val steering: SteeringQueue,
    /** Model steps without a word from the user (GOLOS K24: [AgentLimits.MAX_STEPS]); each steering message gives as many again. */
    private val maxSteps: Int = AgentLimits.MAX_STEPS,
    private val instructions: String = AgentPrompt.INSTRUCTIONS,
    private val appTips: (suspend (packageName: String) -> String?)? = null,
    /** Receives each step's [StepTimings] (logged to logcat by the app); null = not measured. */
    private val onTimings: ((StepTimings) -> Unit)? = null,
    /** The fast helper model behind `delegate`; null = the tool is not offered and the main model does everything. */
    helperModel: ModelClient? = null,
    /**
     * Input size (characters of text and reasoning) above which older parts of the run are cut down (see
     * [compact]); about a third to half of the model's window, so a long task never reaches the limit.
     */
    private val inputBudgetChars: Int = INPUT_BUDGET_CHARS,
    /** Jitter for retry waits (tests pass a seeded one). */
    private val random: kotlin.random.Random = kotlin.random.Random.Default,
    /**
     * Check a claimed result before reporting it ([ResultCheck], GOLOS K24 F1). Off only in tests of other things,
     * whose scripted models have no answer for the check; then the status follows finish's success alone.
     */
    private val checkResults: Boolean = true,
    /**
     * The prompt this run sends (GOLOS K31): COMPACT for a model on the user's own hardware. The runner passes the
     * backend's style explicitly (K34, K31's note); without it the style the model client carries is used.
     */
    promptStyle: PromptStyle = model.promptStyle,
    /**
     * GOLOS K43: a simple request in the user's own message ([QuickIntent]) is done by [QuickPath] before any model
     * call. Off by default (tests of the model's route); the runner turns it on with Settings "Quick commands" for a
     * message the user typed or said, never for a card button, a routine, a side-button suggestion or attachments.
     */
    private val quickCommands: Boolean = false,
    /** The clock of the quick time, date and «через N минут» (tests pass a fixed one). */
    private val quickClock: () -> java.time.ZonedDateTime = java.time.ZonedDateTime::now,
    /** GOLOS K56: the phone's facts for the quick «какая версия андроида» (the runner reads them; tests pass fixed ones). */
    private val quickPhone: () -> com.phoneuse.diagnostics.PhoneInfo? = { null },
    /** GOLOS K84: the phone's storage, battery and RAM for the quick «сколько свободной памяти» (tests pass fixed ones). */
    private val quickLevels: () -> DeviceLevels? = { null },
    /**
     * GOLOS K59: the skills (built-in and saved) for the quick path, and the run_plan tool with them; null (the default)
     * leaves both out. Every skill and plan step runs through [executor] and its guards.
     */
    private val skills: com.phoneuse.agent.skills.SkillBook? = null,
    /** GOLOS K65: the «Глаза закрыты» screen commands on the quick path ([com.phoneuse.eyesfree.EyesFreePath]); null leaves them out. */
    private val eyesFree: com.phoneuse.eyesfree.EyesFreeOptions? = null,
    /**
     * GOLOS K86: no model is set up (the runner's [model] is a stand-in that is never called): the quick ways, the
     * skills and the saved paths still work, and anything that needs a model ends with this honest reason instead.
     * Null (the default): there is a model.
     */
    private val noModel: (suspend () -> String)? = null,
    /** GOLOS K108: the owner's own computer turns a phrase no rule read into one ready command, asked «да / нет»; null: off. */
    private val translator: com.phoneuse.agent.intent.Translator? = null,
) {
    private val helper = helperModel?.let { Helper(it, executor) }

    /**
     * GOLOS K42: why this run ended unfinished for a reason of the model ([ModelFault]: going round in circles, the
     * step limit, a reply with no tool call, a model error or timeout), or null. Read by the runner once the run's
     * events are collected; the "Auto (hybrid)" brain offers the cloud only for such a reason.
     */
    @Volatile var fault: String? = null
        private set

    /** GOLOS K43: true when [QuickPath] gave this run's result: no model was called (the reply's "⚡" line). */
    @Volatile var quick: Boolean = false
        private set

    /** GOLOS K65: the result came from a «Глаза закрыты» screen command, whose words already say where the user is. */
    @Volatile var eyesFreeDone: Boolean = false
        private set

    /**
     * GOLOS K31: a local model gets the compact prompt and tool list ([CompactPrompt]); every other model the full
     * [instructions] and every tool, exactly as before. Only what is sent differs: the executor, its gates, the
     * repeat limit and the result check below run the same for both.
     */
    private val compactPrompt = promptStyle == PromptStyle.COMPACT

    /** The system prompt sent: [instructions], or their compact form. */
    private val prompt: String = if (compactPrompt) CompactPrompt.instructions(instructions, plans = skills != null) else instructions

    /**
     * Every tool this run has: delegate whenever there is a helper. It stays listed after the helper fails (it then
     * answers with an error), so the tool list, and with it the prompt cache, never changes mid-run.
     */
    private val allTools = executor.specs.filter { it.name != "delegate" || helper != null } +
        listOfNotNull(com.phoneuse.agent.skills.RunPlan.spec.takeIf { skills != null })

    /**
     * Compact prompt: the tools it may offer. A tool that cannot work in this run (the file tools without the
     * all-files permission, K34 D4) is left out: a small model's list stays short and it is not led to a dead end.
     * Called anyway, it still answers with the honest error.
     */
    private val compactNames: List<String> = allTools.map { it.name }.filter { it !in executor.unavailable }

    /**
     * The tools offered to the main model: [allTools]; with the compact prompt the ones offered so far, in short
     * form. That list grows only when the user's words or the model's more_tools call ask for more.
     */
    private var tools: List<ToolSpec> = if (compactPrompt) emptyList() else allTools

    /** K84: the tools a call written as words may name (every tool of this run that can work, and more_tools). */
    private val textCallSpecs: List<ToolSpec> by lazy {
        allTools.filter { it.name in compactNames && it.name != "delegate" } + CompactPrompt.moreToolsSpec
    }

    private val textCallNames: Set<String> by lazy { textCallSpecs.mapTo(LinkedHashSet()) { it.name } }

    /** Compact prompt: the names offered so far (see [offerCompact]). */
    private val offeredNames = LinkedHashSet<String>()

    /** Compact prompt: adds [names] to the offered tools; the list keeps [allTools]' order, more_tools last. */
    private fun offerCompact(names: Collection<String>) {
        if (!offeredNames.addAll(names) && tools.isNotEmpty()) return
        tools = allTools.filter { it.name in offeredNames && it.name != "delegate" }.map(CompactPrompt::spec) +
            listOfNotNull(CompactPrompt.moreToolsSpec.takeIf { CompactPrompt.MORE_TOOLS in offeredNames })
    }

    /**
     * Runs one user [message] on top of the earlier conversation [history]. With [observeFirst] the current
     * screen is added up front (side-button sheet); otherwise the model starts without one and the screen is
     * only read when a tool needs it. [images] are the photos attached to [message]; they go with the first
     * model call only. [attached] says the message carries attachments (photos or file text): content the user
     * did not write, so the run is marked as having seen third-party text (remember then saves only a guess).
     * [note] is per-message app context (the matching memories), sent as a developer message just before
     * [message] so the instructions stay the same and the prompt cache hits.
     *
     * Events are emitted synchronously: the collector has handled one (e.g. [AgentEvent.DeviceUse]) before the
     * loop moves on. Cancelling the collector cancels any in-flight model call or tool; the flow ends with
     * CancellationException.
     */
    fun run(
        history: List<InputItem>,
        message: String,
        observeFirst: Boolean,
        images: List<InputItem.UserImage> = emptyList(),
        attached: Boolean = images.isNotEmpty(),
        note: String? = null,
    ): Flow<AgentEvent> = flow {
        val failure = try {
            // K75: a phrase cut short («…и поставь», «…в») is asked about first, and the answer joined to it.
            val said = if (quickCommands && images.isEmpty() && !attached) wholePhrase(message) ?: return@flow else message
            if (attached) executor.markThirdParty()
            // The user's own words, which a send's user_authorized is checked against once the run read other text.
            // A message with attachments may carry file text the user did not write, so it does not count.
            if (!attached) executor.userSaid(said)
            if (compactPrompt) {
                offerCompact(CompactPrompt.select(said, compactNames) + listOfNotNull(com.phoneuse.agent.skills.RunPlan.NAME.takeIf { skills != null }))
                if (TRACE_ON) TRACE.info("prompt=compact chars=${CompactPrompt.size(prompt, tools)} tools=${tools.joinToString(",") { it.name }}")
            }
            loop(history, said, observeFirst, images, note)
            return@flow
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServiceUnavailableException) {
            AgentEvent.Failed(tr("Accessibility service was turned off", "접근성 서비스가 꺼졌어요"))
        } catch (e: Fail) {
            AgentEvent.Failed(e.message, e.code)
        } catch (e: Exception) {
            AgentEvent.Failed(tr("Error: ${e.message}", "오류: ${e.message}"))
        } finally {
            steering.close()
        }
        emit(failure)
    }

    private class Fail(override val message: String, val code: String? = null) : Exception(message)

    /**
     * GOLOS K75: [message] whole. A phrase cut short at its end ([com.phoneuse.agent.intent.HalfPhrase]: «…и поставь»,
     * «напиши», «…в») goes to no skill and no model: the run asks «Не расслышал до конца: «…и поставь» — что поставить?»
     * on ask_user ([UserGate.ask], by voice too) and returns the phrase with the answer joined, to be done as one. The
     * answer to such a question asked in the previous message (a run without ask_user) is joined the same way. Null:
     * the run ended here (a cancel, or the question asked for the next message).
     */
    private suspend fun FlowCollector<AgentEvent>.wholePhrase(message: String): String? {
        val half = com.phoneuse.agent.intent.HalfPhrase
        when (val a = half.answer(message)) {
            is com.phoneuse.agent.intent.HalfPhrase.Answer.Joined -> return a.phrase
            com.phoneuse.agent.intent.HalfPhrase.Answer.Cancelled -> {
                quick = true
                emit(AgentEvent.Finished(half.NOT_DONE, false, TaskStatus.COMPLETED))
                return null
            }
            null -> Unit
        }
        // K93: the hesitations at the end are not the end of the request.
        val cut = half.cut(com.phoneuse.agent.intent.Utterance.fluent(message)) ?: return message
        if (TRACE_ON) TRACE.info("quick=half tail=${cut.tail}")
        if ("ask_user" in executor.unavailable || executor.specs.none { it.name == "ask_user" }) {
            quick = true
            half.ask(cut)
            emit(AgentEvent.Finished(half.question(cut), false, TaskStatus.COMPLETED))
            return null
        }
        emit(AgentEvent.Status(TaskStatus.WAITING_USER))
        val args = buildJsonObject {
            put("question", half.question(cut))
            put("options", JsonArray(half.options(cut).map { JsonPrimitive(it) }))
        }
        val out = executor.execute(InputItem.FunctionCall("k75_ask", "ask_user", args.toString()), null).output.trim()
        val answer = out.removePrefix("User answered:").trim().takeIf { out.startsWith("User answered:") }
        if (answer == null || half.cancels(answer)) {
            quick = true
            emit(AgentEvent.Finished(half.NOT_DONE, false, TaskStatus.COMPLETED))
            return null
        }
        return half.join(cut, answer)
    }

    /** What the quick ways left for the model ([quickFirst]). */
    private class QuickStart {
        /** K54: «открой X и …»: the code opened X (as the quick «открой X»), the model does [rest], starting in X. */
        var opened: QuickPath.Opened? = null
        var rest: String = ""

        /** K90: a saved path run by a close phrase (or by «да» to its question) broke on the way: the note for the model. */
        var brokenPath: String? = null

        /** The note the model goes on from, when a path broke. */
        var handoff: String? = null
    }

    /** K71: a phrase the fuzzy layer understood, done by the same quick ways (the screen, the skills, the quick commands). */
    private suspend fun FlowCollector<AgentEvent>.quickOf(text: String, evidence: RunEvidence, q: QuickStart): AgentEvent.Finished? {
        eyesFree?.let { o -> with(com.phoneuse.eyesfree.EyesFreePath(executor, evidence, o)) { perform(text) } }?.let { eyesFreeDone = true; return it }
        skills?.let { book ->
            val path = com.phoneuse.agent.skills.SkillPath(executor, evidence, book, modelReady = noModel == null)
            with(path) { perform(text) }?.let { return it }
            path.handoff?.let { q.brokenPath = it; return null }
        }
        val i = QuickIntent.parse(text) ?: return null
        return with(QuickPath(executor, evidence, quickClock, quickPhone, quickLevels)) { perform(i) }
    }

    /**
     * The request done by the code, without the model: true when it was answered (the end of the run is emitted), false
     * when the model goes on, with what is left in [q]. Apart from [loop]: together they passed the JVM's 64 KB a method.
     */
    private suspend fun FlowCollector<AgentEvent>.quickFirst(message: String, evidence: RunEvidence, q: QuickStart): Boolean {
        // K96: «Петров», «второй» to «Кому написать?»: the request it was asked for goes on, its text kept.
        when (val a = WhomAsk.answer(message)) {
            null -> Unit
            WhomAsk.Answer.Cancelled -> {
                quick = true
                emit(AgentEvent.Finished(WhomAsk.NOT_DONE, false, TaskStatus.COMPLETED))
                return true
            }
            is WhomAsk.Answer.Unclear -> {
                quick = true
                emit(AgentEvent.Finished(a.question, false, TaskStatus.COMPLETED))
                return true
            }
            is WhomAsk.Answer.Chosen -> {
                val done = with(QuickPath(executor, evidence, quickClock, quickPhone, quickLevels)) { goOnWith(a.intent, a.person) }
                if (done != null) {
                    quick = true
                    emit(done)
                    return true
                }
            }
        }
        // K71: «да» / «нет» to the fuzzy layer's question just asked («Найти в YouTube «кофе»? Да или нет»).
        when (val a = com.phoneuse.agent.intent.FuzzyAsk.answer(message)) {
            null -> Unit
            com.phoneuse.agent.intent.FuzzyAsk.Answer.No -> {
                quick = true
                emit(AgentEvent.Finished(com.phoneuse.agent.intent.FuzzyAsk.NOT_DONE, false, TaskStatus.COMPLETED))
                return true
            }
            is com.phoneuse.agent.intent.FuzzyAsk.Answer.Yes -> {
                if (TRACE_ON) TRACE.info("quick=fuzzy yes")
                val done = quickOf(a.phrase, evidence, q)
                if (done != null || q.brokenPath == null) {
                    quick = true
                    emit(done ?: AgentEvent.Finished("", false, TaskStatus.FAILED, com.phoneuse.agent.intent.FuzzyIntent.NOT_QUICK))
                    return true
                }
            }
        }
        // K93: how it was really said (hesitations, repeats, a word taken back, talk around the request) → the request itself.
        val heard = com.phoneuse.agent.intent.Utterance.resolve(message, skills?.saved().orEmpty())
        val spoken = heard.phrase
        if (heard.ask) {
            quick = true
            emit(with(QuickPath(executor, evidence, quickClock, quickPhone, quickLevels)) { perform(QuickIntent.Maybe(spoken)) } ?: return true)
            return true
        }
        // K102: «напиши маме в вайбере …», «позвони маме в ватсапе»: never done elsewhere (the message in WhatsApp, an
        // ordinary call) by a quick way. The owner's own path of these words goes first; then the model, or the honest reason.
        val elsewhere = OtherMessenger.parse(spoken)
        if (elsewhere != null && noModel != null) {
            quick = true
            val own = skills?.let { book -> with(com.phoneuse.agent.skills.SavedPaths(executor, evidence, book, modelReady = false)) { perform(spoken) } }
            emit(own ?: AgentEvent.Finished("", false, TaskStatus.FAILED, elsewhere.refusal()))
            return true
        }
        // K65: «что на экране», «прочитай всё», «нажми …», «открой третий», «назад»: the screen by voice, no model.
        val seen = eyesFree?.takeIf { q.brokenPath == null && elsewhere == null }?.let { o -> with(com.phoneuse.eyesfree.EyesFreePath(executor, evidence, o)) { perform(spoken) } }
        if (seen != null) {
            quick = true
            eyesFreeDone = true
            emit(seen)
            return true
        }
        // K59: a skill's words («найди в ютубе …», «навык …», «запомни как навык …») are done by the skill engine.
        // K86: and the owner's saved paths, by their phrase; one that broke on the way goes on with the model.
        val skillPath = skills?.takeIf { q.brokenPath == null }?.let { book -> com.phoneuse.agent.skills.SkillPath(executor, evidence, book, modelReady = noModel == null) }
        val skilled = skillPath?.let { p -> with(p) { perform(spoken, ownOnly = elsewhere != null) } }
        if (skilled != null) {
            quick = true
            if (TRACE_ON) TRACE.info("quick=skill status=${skilled.status}")
            emit(skilled)
            return true
        }
        val handoff = q.brokenPath ?: skillPath?.handoff
        q.handoff = handoff
        val intent = if (handoff == null && elsewhere == null) QuickIntent.parse(spoken) else null
        if (intent != null) {
            val done = with(QuickPath(executor, evidence, quickClock, quickPhone, quickLevels)) { perform(intent) }
            if (done != null) {
                quick = true
                if (TRACE_ON) TRACE.info("quick=${intent::class.simpleName} status=${done.status}")
                emit(done)
                return true
            }
        } else if (handoff == null && elsewhere == null) {
            val compound = QuickIntent.compound(spoken)
            if (compound != null) {
                q.opened = with(QuickPath(executor, evidence, quickClock, quickPhone, quickLevels)) { openFirst(compound) }
                // K56: the rest is a quick command of its own («открой камеру и включи фонарик»): the code does it
                // too, in the app it just opened, instead of handing it to the model.
                val restIntent = if (q.opened != null) QuickIntent.parse(compound.rest) else null
                if (restIntent != null) {
                    val rest = with(QuickPath(executor, evidence, quickClock, quickPhone, quickLevels)) { perform(restIntent) }
                    // K102: the second half done is not the whole request when the app of the first never came up.
                    val done = rest?.let { r ->
                        val missed = q.opened?.takeIf { !it.reached && r.status == TaskStatus.COMPLETED } ?: return@let r
                        r.copy(status = TaskStatus.PARTIAL, note = QuickPath.notReached(missed.label))
                    }
                    if (done != null) {
                        quick = true
                        if (TRACE_ON) TRACE.info("quick open first, then quick=${restIntent::class.simpleName} status=${done.status}")
                        emit(done)
                        return true
                    }
                }
                q.rest = compound.rest
            }
        }
        // K71: live speech the exact rules missed («найди в ю тубе кофе», «открой инстограм»), understood without the
        // model; never two requests in one (K54 above), a send, a payment or a deletion (FuzzyIntent).
        val guess = if (q.opened == null && handoff == null && elsewhere == null) com.phoneuse.agent.intent.FuzzyIntent.understand(spoken) else null
        if (guess != null) {
            if (TRACE_ON) TRACE.info("quick=fuzzy kind=${guess.kind} level=${guess.level} score=${"%.2f".format(guess.score)}")
            val asked = guess.question
            if (asked != null) {
                quick = true
                com.phoneuse.agent.intent.FuzzyAsk.ask(guess)
                emit(AgentEvent.Finished(asked, false, TaskStatus.COMPLETED))
                return true
            }
            val done = quickOf(guess.phrase, evidence, q)
            if (done != null) {
                quick = true
                emit(done)
                return true
            }
            q.handoff = q.brokenPath
        }
        // K108: the computer's model rewrites the phrase; the rules read it, and the person says «да» first.
        val meant = if (guess == null && q.opened == null && handoff == null && elsewhere == null) translator?.command(message) else null
        if (meant != null) {
            quick = true
            if (TRACE_ON) TRACE.info("quick=translated")
            com.phoneuse.agent.intent.FuzzyAsk.askPhrase(meant)
            emit(AgentEvent.Finished(com.phoneuse.agent.intent.Translator.question(meant), false, TaskStatus.COMPLETED))
            return true
        }
        return false
    }

    private suspend fun FlowCollector<AgentEvent>.loop(
        history: List<InputItem>,
        message: String,
        observeFirst: Boolean,
        images: List<InputItem.UserImage>,
        note: String?,
    ) {
        // K70: an earlier false refusal («нет доступа к вашему аккаунту») is not carried into this task.
        val input = ArrayList<InputItem>(FalseRefusal.history(history))
        note?.takeIf { it.isNotBlank() }?.let { input += InputItem.DeveloperText(it) }
        // K48: where the user's message is; a fold keeps it whatever else goes.
        var taskAt = input.size
        input += InputItem.UserText(message, images)
        // Where the newest full screen tree is in the input and that screen; older ones are cut to a one-line digest.
        // Only results that carry a screen (ToolResult.screen) count, never text that merely looks like one.
        var screenAt = -1
        var shownScreen: CompressedScreen? = null
        fun addOutput(item: InputItem, screen: CompressedScreen?) {
            if (screen != null) {
                shownScreen?.let { if (screenAt >= 0) input[screenAt] = elideScreen(input[screenAt], it) }
                screenAt = input.size
                shownScreen = screen
            }
            input += item
        }
        // Where the run has been: a revisited screen says so (facts for the model to judge, no rules).
        val journal = ScreenJournal()
        fun annotate(output: String, step: Int, action: String, screen: CompressedScreen?): String {
            val seen = screen?.let { journal.revisit(step, action, it) } ?: return output
            return ScreenJournal.withNote(output, seen)
        }
        // The latest screen the model has seen; null until it has seen one.
        var current: CompressedScreen? = null
        var deviceUsed = false
        // The run worked inside an app, instead of only opening one (see stayHonoured).
        var worked = false
        // Apps whose tips were already looked up, and the device actions taken in each app (for a new tip).
        val tipped = HashSet<String>()
        val actions = LinkedHashMap<String, MutableList<String>>()
        // What the run did, for the check of its claimed result (K24 F1), and the limit on repeating a failure (F2).
        val evidence = RunEvidence()
        // K34: the user's own words, which an alarm's time or a claim of an action is checked against.
        evidence.userSaid(message)
        val repeats = RepeatGuard()
        // K54: looks at the screen in a row without an action; the third gets a hint, the sixth stops the run.
        val looks = ObserveGuard()
        // K35: a one-goal request («открой настройки») is done by the code once its app is on the screen; going round
        // in circles stops the run. A word from the user mid-run may change the task: it is then an ordinary run.
        var goal = GoalGuard.parse(message)
        var circling = GoalGuard.Circling(oneGoal = goal != null)
        // K75: taps at random in a social app (Instagram, TikTok, …) on what the user did not name stop the run.
        val blind = GoalGuard.BlindTaps(message)
        // K56 (D10): words that hold a tool call's service marks are asked once more with a hint on the format.
        var leakRetried = false
        // K70: a false refusal («нет доступа к вашему аккаунту») before any tool call gets one reminder, never the screen.
        var refusalNudged = false
        var modelCalls = 0
        // K45: a send in a messenger touches only the recipient's chat (never folder tabs or other chats on the way),
        // stops after two such touches, and is never reported done when that chat was not found.
        val messenger = MessengerGuard.parse(message)?.let { MessengerGuard.Watch(it) }
        val sendsBefore = executor.sendsConfirmed
        val lastSendBefore = executor.lastSend
        // K59: the model's whole-chain plans of this run (one more after one that stopped on the way).
        val plans = skills?.let { com.phoneuse.agent.skills.RunPlan(executor, it) }
        // K86: what this run does on the phone, for the path a done run offers to keep («запомни как …»).
        var pathJournal: com.phoneuse.agent.skills.PathJournal? = if (skills != null) com.phoneuse.agent.skills.PathJournal() else null

        /**
         * K45: the end of a send task that claims success while the recipient's chat never opened, no notification
         * reply went and no send was confirmed on a card: an honest «не нашёл», whatever the model says. Else null.
         */
        fun unbackedSend(): AgentEvent.Finished? {
            val m = messenger ?: return null
            if (!m.unbacked() || executor.sendsConfirmed != sendsBefore) return null
            if (TRACE_ON) TRACE.info("messenger guard: success claimed, the chat never opened")
            return AgentEvent.Finished("", false, TaskStatus.FAILED, m.notFoundNote())
        }

        /** The end of a run the code stopped ([note] says why): PARTIAL when something went through, else FAILED. */
        fun stopped(note: String, why: String): AgentEvent.Finished {
            fault = why
            return AgentEvent.Finished("", false, if (evidence.done.isNotEmpty()) TaskStatus.PARTIAL else TaskStatus.FAILED, note)
        }

        /** The finish of the run, with the status the check of [summary] found (only COMPLETED when confirmed). */
        suspend fun FlowCollector<AgentEvent>.finished(summary: String, success: Boolean, stay: Boolean): AgentEvent.Finished {
            if (!checkResults) {
                return AgentEvent.Finished(summary, stay, if (success) TaskStatus.COMPLETED else TaskStatus.FAILED)
            }
            if (success && evidence.actions > 0) emit(AgentEvent.Status(TaskStatus.VERIFYING))
            // K89 (S5): the send this run made, if any: confirmed and gone through.
            evidence.sent = executor.lastSend?.takeIf { it !== lastSendBefore }
            var pre = ResultCheck.precheck(summary, success, evidence)
            if ((pre.needsModel || pre.lookAgain) && evidence.actions > 0) {
                // The screen after the last action may have been read mid-transition (a form still closing after
                // Save): look once more at the live screen before asking the model.
                val fresh = try {
                    executor.observe().screen
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (fresh != null) {
                    evidence.screen = fresh
                    pre = ResultCheck.precheck(summary, success, evidence)
                }
            }
            val verdict = pre.verdict ?: ResultCheck.afterModel(ResultCheck.ask(model, summary, evidence), pre, evidence)
            if (TRACE_ON) TRACE.info("verdict=${verdict.status} missing=${pre.missing.size}")
            return AgentEvent.Finished(summary, stay && verdict.status == TaskStatus.COMPLETED, verdict.status, verdict.note)
        }
        // K43: a simple request is done by the code, before any model call and before the side-button sheet's screen is
        // read (nothing third-party yet). Only the message itself: an instruction sent mid-run is never a quick command.
        // K54, K71, K90: what the quick ways left for the model, see [quickFirst].
        val q = QuickStart()
        // K86: the model goes on from where a saved path broke.
        fun goOn(handoff: String) {
            if (TRACE_ON) TRACE.info("quick=path broke, handed to the model")
            deviceUsed = true
            pathJournal = null
            executor.lastScreen?.let { current = it }
            // The message may be a bare «да»: the tools are chosen by the path's words too.
            if (compactPrompt) offerCompact(CompactPrompt.select(handoff, compactNames))
            addOutput(InputItem.UserText(handoff), null)
        }
        if (quickCommands && images.isEmpty()) {
            if (quickFirst(message, evidence, q)) return
            q.handoff?.let { goOn(it) }
            q.opened?.let { o ->
                if (TRACE_ON) TRACE.info("quick open first: reached=${o.reached}")
                pathJournal?.record("open_app", buildJsonObject { put("name", o.label) }, null, o.result.screen, o.reached, executor.lastLaunched)
                deviceUsed = true
                val screen = o.result.screen
                if (screen != null) {
                    current = screen
                    journal.revisit(0, "start", screen)
                }
                addOutput(InputItem.UserText(QuickPath.handoff(o.label, o.reached, q.rest) + "\n\n" + o.result.output), screen)
                o.result.screenshot?.let { addImage(input, it) }
                addTips(input, screen, tipped)
            }
        }
        // K86: no model is set up and the quick ways did not do it: the honest reason, never the stand-in's call.
        // K90: what stopped it may be another thing than the model (no such app, a bank): then that is said.
        noModel?.let { why ->
            val honest = if (quickCommands && images.isEmpty()) {
                val heard = com.phoneuse.agent.intent.Utterance.resolve(message, skills?.saved().orEmpty()).phrase
                // K93: a lone «дальше» with nothing being read and no model to take it: the screen goes on.
                val on = com.phoneuse.eyesfree.EyesFreeCommand.parse(heard)
                (if (on is com.phoneuse.eyesfree.EyesFreeCommand.ReadMore && on.bare) quickOf("листай вниз", evidence, q) else null)
                    ?: with(QuickPath(executor, evidence, quickClock, quickPhone, quickLevels)) { withoutModel(heard, q.opened) }
            } else {
                null
            }
            if (honest != null) quick = true
            // K100: the nearest thing it can do, asked shortly, instead of a dead end.
            emit(honest ?: AgentEvent.Failed(why().let { reason -> com.phoneuse.agent.intent.NotHeard.hint(message, quickCommands && images.isEmpty()) ?: reason }))
            return
        }
        if (observeFirst && q.opened == null) {
            emit(AgentEvent.DeviceUse)
            deviceUsed = true
            val observed = executor.observe()
            current = observed.screen ?: throw Fail(tr("Error: couldn't read the screen", "오류: 화면을 읽지 못했어요"))
            journal.revisit(0, "start", observed.screen)
            evidence.screen = observed.screen
            addOutput(InputItem.UserText(observed.output), observed.screen)
            observed.screenshot?.let { addImage(input, it) }
            addTips(input, observed.screen, tipped)
        }

        // Where each step's items start in the input (for compaction: the last few steps are kept whole).
        val stepStarts = ArrayList<Int>()

        /**
         * Cuts down everything before the last [keepSteps] steps: the model's older reasoning is dropped, and older
         * tool results other than screens and the latest plan are cut to their first lines. It runs rarely and in
         * one large cut (only when the input passed the budget, down to well below it), so the cached prompt
         * prefix stays the same between cuts. Returns whether anything changed.
         */
        fun compact(keepSteps: Int): Boolean {
            val keepFrom = stepStarts.getOrNull(stepStarts.size - keepSteps) ?: return false
            val names = input.filterIsInstance<InputItem.FunctionCall>().associate { it.callId to it.name }
            val lastPlan = input.indexOfLast { it is InputItem.FunctionOutput && names[it.callId] == PlanModule.NAME }
            val out = ArrayList<InputItem>(input.size)
            val moved = IntArray(input.size + 1)
            var changed = false
            for ((i, item) in input.withIndex()) {
                moved[i] = out.size
                if (i >= keepFrom || i == lastPlan || i == screenAt) {
                    out += item
                    continue
                }
                when {
                    item is InputItem.Reasoning -> changed = true
                    item is InputItem.FunctionOutput && item.output.length > TRIM_HEAD_CHARS + TRIMMED.length -> {
                        out += item.copy(output = head(item.output, TRIM_HEAD_CHARS) + TRIMMED)
                        changed = true
                    }
                    else -> out += item
                }
            }
            moved[input.size] = out.size
            if (!changed) return false
            if (screenAt >= 0) screenAt = moved[screenAt]
            for (k in stepStarts.indices) stepStarts[k] = moved[stepStarts[k]]
            input.clear()
            input.addAll(out)
            return true
        }

        /** When the input passed the budget: compacts it to well below, keeping as many recent steps as that allows. */
        fun trimToBudget() {
            if (inputSize(input) <= inputBudgetChars) return
            var keep = KEEP_STEPS
            while (keep >= MIN_KEEP_STEPS) {
                compact(keep)
                if (inputSize(input) <= inputBudgetChars * TRIM_TARGET) return
                keep /= 2
            }
        }

        /**
         * K48: folds everything before the last [keepSteps] steps into one summary ([ContextFold]), keeping the task,
         * the user's instructions, the latest plan and the newest screen; with [dropHistory] the earlier conversation
         * goes too. Returns whether anything changed.
         */
        fun fold(keepSteps: Int, dropHistory: Boolean = false): Boolean {
            val keepFrom = stepStarts.getOrNull(stepStarts.size - keepSteps) ?: (taskAt + 1)
            val names = input.filterIsInstance<InputItem.FunctionCall>().associate { it.callId to it.name }
            val planAt = input.indexOfLast { it is InputItem.FunctionOutput && names[it.callId] == PlanModule.NAME }
            val folded = ContextFold.fold(input, taskAt, keepFrom, screenAt, planAt, STEERING_PREFIX, dropHistory) ?: return false
            val moved = folded.moved
            if (screenAt >= 0) screenAt = moved[screenAt]
            taskAt = moved[taskAt]
            for (k in stepStarts.indices) stepStarts[k] = moved[stepStarts[k]]
            input.clear()
            input.addAll(folded.input)
            if (TRACE_ON) TRACE.info("fold keep=$keepSteps history=$dropHistory items=${input.size}")
            return true
        }

        /** K48: the estimated input of a small-window model, against its budget; false for a cloud model. */
        fun overBudget(): Boolean {
            val window = model.contextTokens ?: return false
            return ContextBudget.tokens(prompt, tools, input) > ContextBudget.limit(window)
        }

        /** K48: before a small-window model's call, folds older steps while the input is over its budget. */
        fun fitWindow() {
            if (!overBudget()) return
            if (fold(FOLD_KEEP_STEPS) && !overBudget()) return
            if (fold(MIN_KEEP_STEPS) && !overBudget()) return
            fold(MIN_KEEP_STEPS, dropHistory = true)
        }

        var step = 0
        // The screen of the last step may still change (see Speculation); the next model call watches it.
        var watch: ScreenWatch? = null
        var overflowRetried = false
        // The step limit counts from the user's last word: an instruction sent while the run works extends it.
        var stepLimit = maxSteps
        while (true) {
            if (addSteering(input, evidence) > 0) {
                stepLimit = step + maxSteps
                if (goal != null) {
                    goal = null
                    circling = GoalGuard.Circling(oneGoal = false)
                }
            }
            // K35: a one-goal request has [GoalGuard.ONE_GOAL_STEPS] model steps; then the run stops with an honest status.
            if (goal != null && step >= minOf(stepLimit, GoalGuard.ONE_GOAL_STEPS)) {
                emit(stopped(GoalGuard.stepsNote(), ModelFault.STEP_LIMIT))
                return
            }
            if (step >= stepLimit) {
                fault = ModelFault.STEP_LIMIT
                throw Fail(tr("Step limit exceeded", "단계 한도 초과"))
            }
            step++
            emit(AgentEvent.Thinking)
            trimToBudget()
            fitWindow()

            val started = System.nanoTime()
            var restarts = 0
            // K48: an empty reply is asked again once per step, on a folded input.
            var emptyRetried = false
            var turn: ModelTurn
            while (true) {
                val next = try {
                    streamTurn(input, watch.takeIf { restarts < Speculation.MAX_RESTARTS })
                } catch (e: Overflow) {
                    // Too long for the model after all: cut down to the last couple of steps and try once more.
                    val small = model.contextTokens != null
                    val cut = if (small) fold(MIN_KEEP_STEPS) || fold(MIN_KEEP_STEPS, dropHistory = true) else compact(MIN_KEEP_STEPS)
                    if (overflowRetried || !cut) {
                        fault = ModelFault.MODEL_ERROR
                        throw Fail(if (small) outOfMemoryNote() else ModelRetry.message(e.error))
                    }
                    overflowRetried = true
                    continue
                }
                if (next != null && next.text == null && next.calls.isEmpty() && !emptyRetried) {
                    // K48: neither words nor a call (a small model's window filled up, or it lost the thread): fold the
                    // older steps and ask once more before calling it a fault.
                    emptyRetried = true
                    if (TRACE_ON) TRACE.info("step=$step empty reply: folding and asking again")
                    if (!fold(FOLD_KEEP_STEPS - 1)) fold(MIN_KEEP_STEPS, dropHistory = true)
                    continue
                }
                if (next != null) {
                    turn = next
                    break
                }
                // The screen changed after the model was sent it: show the new one and ask again.
                restarts++
                val observed = executor.observe()
                observed.screen?.let { current = it; evidence.screen = it }
                addOutput(InputItem.UserText(SCREEN_CHANGED + observed.output.removePrefix("# Screen\n")), observed.screen)
                watch = executor.takeWatch()
            }
            watch = null
            // K84 (D2): the computer's model (qwen2.5 through Ollama, compact prompt) wrote its call as words
            // («[scroll direction: up]»): read for this run's tools, each checked by its schema, and run as a real call.
            if (compactPrompt && turn.calls.isEmpty()) {
                TextToolCalls.recover(turn.text, textCallSpecs)?.let { (calls, rest) ->
                    if (TRACE_ON) TRACE.info("step=$step calls read from the words: ${calls.joinToString { it.name }}")
                    emit(AgentEvent.TextReset)
                    turn = turn.copy(text = rest, calls = calls)
                }
            }
            // Attached photos go with the first model call only; later steps carry the model's own reading of them.
            if (step == 1) dropAttachedImages(input)
            val millis = (System.nanoTime() - started) / 1_000_000
            turn.usage?.let { emit(AgentEvent.Usage(step, it.inputTokens, it.outputTokens, millis, it.cachedTokens)) }
            val timing = StepTimings(
                step, millis, turn.firstByteMs, turn.firstOutputMs, turn.usage?.inputTokens,
                prompt.length + textSize(input), restarts = restarts,
            )
            executor.clock.reset()
            val toolsStarted = System.nanoTime()
            val toolNames = ArrayList<String>()
            fun reportTimings() {
                val report = onTimings ?: return
                val c = executor.clock
                report(
                    timing.copy(
                        tools = toolNames, toolMs = (System.nanoTime() - toolsStarted) / 1_000_000,
                        settleMs = c.settleMs, settle = c.settle, readMs = c.readMs, shotMs = c.shotMs,
                        screenChars = c.screenChars,
                    ),
                )
            }
            if (turn.citations.isNotEmpty()) {
                executor.markThirdParty()
                emit(AgentEvent.Sources(turn.citations))
            }

            stepStarts += input.size
            if (turn.calls.isEmpty()) {
                reportTimings()
                // An empty reply is a fault (a response we failed to read), never a silent success.
                if (turn.text == null) fault = ModelFault.EMPTY_REPLY
                // K48: empty again after the folded retry: an honest failure, never a success.
                val text = turn.text ?: throw Fail(
                    if (model.contextTokens != null) outOfMemoryNote()
                    else tr("Error: the model's reply was empty. Please try again", "오류: 모델 답이 비어 있어요. 다시 시도해 주세요"),
                )
                // K56 (D10): a call the parser could not read («<|call>call:tap{index:tap{…}<tool_call|>») is not an
                // answer: once, the model is told nothing ran and how a call is written, and the step is asked again.
                // K84: so is a call of this run's tools written as words that could not be read («[tap index: шестой]»).
                val rawCall = compactPrompt && TextToolCalls.looksLikeCall(text, textCallNames)
                if ((CallMarkers.has(text) || rawCall) && !leakRetried) {
                    leakRetried = true
                    if (TRACE_ON) TRACE.info("step=$step broken tool call in the words: asking again with the format")
                    emit(AgentEvent.TextReset)
                    input += turn.reasoning
                    input += InputItem.UserText(CallMarkers.hint(text))
                    continue
                }
                // Whatever reaches the user carries no service marks; a reply that was nothing else is not an answer.
                val said = CallMarkers.scrub(text).let { if (rawCall) TextToolCalls.scrub(it, textCallNames) else it }
                if (said.isBlank()) {
                    emit(stopped(BROKEN_CALL_NOTE, ModelFault.NO_TOOL_CALL))
                    return
                }
                // K70: «нет доступа к вашему аккаунту» before any tool call is not an answer: once, the model is
                // reminded that it operates the apps through the screen; a second one ends honestly, its words unshown.
                if (modelCalls == 0 && FalseRefusal.isFalse(said)) {
                    emit(AgentEvent.TextReset)
                    if (!refusalNudged) {
                        refusalNudged = true
                        if (TRACE_ON) TRACE.info("step=$step false refusal in words: reminding once")
                        input += turn.reasoning
                        input += InputItem.UserText(FalseRefusal.REMINDER)
                        continue
                    }
                    fault = ModelFault.NO_TOOL_CALL
                    emit(AgentEvent.Finished("", false, TaskStatus.FAILED, FalseRefusal.note()))
                    return
                }
                // The user wrote while this answer was being written: it goes on with the new instruction.
                if (!steering.closeIfEmpty()) {
                    input += turn.reasoning
                    emit(AgentEvent.Log(said))
                    input += InputItem.AssistantText(said)
                    continue
                }
                // K45: words after the run acted (not a question before it began) claiming a send whose chat never opened.
                if (evidence.actions > 0) unbackedSend()?.let { emit(it); return }
                // K42: words instead of a tool call that the check did not confirm as the answer.
                val done = finished(said, success = true, stay = false)
                if (done.status != TaskStatus.COMPLETED) fault = ModelFault.NO_TOOL_CALL
                emit(done)
                return
            }
            // The model's own reasoning goes back in, so the next step remembers its plan and what it tried.
            input += turn.reasoning
            if (turn.text != null) {
                // K56: the words next to a call never show a call's service marks (the model gets them back as they were).
                CallMarkers.scrub(turn.text).takeIf { it.isNotBlank() }?.let { emit(AgentEvent.Log(it)) }
                input += InputItem.AssistantText(turn.text)
            }
            val runs = runnable(turn.calls)
            var ended = false
            // K70: the turn's only call is a finish that refuses falsely, before any tool call of the run.
            val falseFinish = turn.calls.singleOrNull()?.takeIf { c ->
                modelCalls == 0 && c.name == "finish" && FalseRefusal.isFalse((parseArgs(c)?.get("summary") as? JsonPrimitive)?.content)
            }
            if (falseFinish == null) modelCalls += turn.calls.size
            for (call in turn.calls) {
                if (call === falseFinish) {
                    input += call
                    if (!refusalNudged) {
                        refusalNudged = true
                        if (TRACE_ON) TRACE.info("step=$step false refusal in finish: reminding once")
                        addOutput(InputItem.FunctionOutput(call.callId, "NOT FINISHED. " + FalseRefusal.REMINDER), null)
                        continue
                    }
                    fault = ModelFault.NO_TOOL_CALL
                    reportTimings()
                    emit(AgentEvent.Finished("", false, TaskStatus.FAILED, FalseRefusal.note()))
                    return
                }
                // Parallel calls exist so a plan update or data lookups can ride along with the action; any other
                // screen action after the first is sent back unrun, since it was chosen on a screen that is gone.
                // After a finish that the user's new instruction overrode, the rest of the turn is not run either.
                if (ended || runs.none { it === call }) {
                    input += call
                    addOutput(InputItem.FunctionOutput(call.callId, if (ended) AFTER_FINISH else ONE_ACTION), null)
                    continue
                }
                // K31: the compact prompt's more_tools only widens the tool list; it never reaches the executor.
                if (compactPrompt && call.name == CompactPrompt.MORE_TOOLS) {
                    val (text, added) = CompactPrompt.more(parseArgs(call), compactNames, offeredNames)
                    offerCompact(added)
                    if (TRACE_ON) TRACE.info("step=$step call=${call.name} args=${call.argumentsJson.take(300)} -> $text")
                    input += call
                    addOutput(InputItem.FunctionOutput(call.callId, text), null)
                    continue
                }
                if (!deviceUsed && (call.name in ToolExecutor.DEVICE_TOOLS || call.name == "delegate" || call.name == com.phoneuse.agent.skills.RunPlan.NAME)) {
                    // Before the helper's first look as well: the touch blocker and the service check come first.
                    emit(AgentEvent.DeviceUse)
                    deviceUsed = true
                }
                if (call.name in WORK_TOOLS) worked = true
                // finish is reported once, by the Finished event below; a card shows itself.
                val description = describe(call, current)
                // App tips are kept in Korean, whatever the app language.
                val tipDescription = if (Lang.current == AppLanguage.KOREAN) description else describe(call, current, AppLanguage.KOREAN)
                // K24 F2: an action that already failed as often as allowed is not run again.
                val refusal = repeats.refusal(call)
                if (refusal != null) {
                    if (TRACE_ON) TRACE.info("step=$step refused=${call.name} args=${call.argumentsJson.take(300)}")
                    if (repeats.exhausted) {
                        fault = ModelFault.CIRCLING
                        throw Fail(
                            tr("Stopped: the same step kept failing", "같은 단계가 계속 실패해서 멈췄어요") + " ($description). " +
                                tr("The task is not done.", "작업을 끝내지 못했어요."),
                        )
                    }
                    input += call
                    addOutput(InputItem.FunctionOutput(call.callId, refusal), null)
                    continue
                }
                when (val verdict = messenger?.check(call.name, parseArgs(call), current)) {
                    is MessengerGuard.Verdict.Block -> {
                        if (TRACE_ON) TRACE.info("step=$step messenger guard refused=${call.name} args=${call.argumentsJson.take(300)}")
                        input += call
                        addOutput(InputItem.FunctionOutput(call.callId, verdict.reason), null)
                        continue
                    }
                    is MessengerGuard.Verdict.Stop -> {
                        if (TRACE_ON) TRACE.info("step=$step messenger guard stopped the run")
                        fault = ModelFault.CIRCLING
                        reportTimings()
                        emit(AgentEvent.Finished("", false, TaskStatus.FAILED, verdict.note))
                        return
                    }
                    else -> Unit
                }
                if (call.name !in QUIET_TOOLS) emit(AgentEvent.Acting(description))
                if (call.name in USER_TOOLS) emit(AgentEvent.Status(TaskStatus.WAITING_USER))

                val screenBefore = current
                val before = current?.packageName
                toolNames += call.name
                if (call.name == "delegate" && helper != null) {
                    input += call
                    if (!helper.available) {
                        addOutput(InputItem.FunctionOutput(call.callId, HELPER_DOWN), null)
                        continue
                    }
                    val r = runHelper(helper, call, step)
                    pathJournal?.spoil()
                    looks.record(call.name, null)
                    addOutput(InputItem.FunctionOutput(call.callId, annotate(Helper.output(r), step, description, r.screen)), r.screen)
                    r.screen?.let { current = it; evidence.screen = it }
                    evidence.action(description, r.ok)
                    continue
                }
                // K59: a whole plan, run step by step by the code through the executor; the model gets one result.
                if (call.name == com.phoneuse.agent.skills.RunPlan.NAME && plans != null) {
                    input += call
                    val r = with(plans) { run(parseArgs(call), evidence, messenger, current) }
                    // K86: a plan that passed whole is part of the path; one that stopped on the way is not repeatable.
                    val passed = skills?.lastPlan?.takeIf { r.ok }
                    if (passed != null) pathJournal?.plan(passed.steps) else pathJournal?.spoil()
                    if (TRACE_ON) TRACE.info("step=$step call=run_plan -> ${r.output.take(600).replace('\n', '|')}")
                    addOutput(InputItem.FunctionOutput(call.callId, r.output), r.screen)
                    r.screen?.let { current = it; evidence.screen = it }
                    continue
                }
                val result = executor.execute(call, current)
                // K31: a tool of this run that the compact list left out ran through the same checks; offer it from now on.
                if (compactPrompt && call.name !in offeredNames && call.name in compactNames) offerCompact(listOf(call.name))
                // Only a build made with the trace flag (K20): arguments and outputs carry typed text, messages and
                // screen contents, and logcat ends up in bug reports.
                if (TRACE_ON) {
                    TRACE.info("step=$step call=${call.name} args=${call.argumentsJson.take(300)} -> ${result.output.take(1500).replace('\n', '|')}")
                }
                // The user wrote while the run was finishing: it goes on with the new instruction instead.
                val overridden = result.finishedSummary != null && !steering.closeIfEmpty()
                // K54: the same screen read again and again without an action: a hint from the third look, a stop at the sixth.
                val look = looks.record(call.name, result.screen?.let { ScreenJournal.fingerprint(it) } ?: result.output.hashCode())
                val output = when {
                    overridden -> NOT_FINISHED
                    look != ObserveGuard.Verdict.GO -> ScreenJournal.withNote(result.output, ObserveGuard.HINT)
                    else -> result.output
                }
                input += call
                addOutput(InputItem.FunctionOutput(call.callId, annotate(output, step, description, result.screen)), result.screen)
                result.screenshot?.let { addImage(input, it) }
                result.screen?.let { current = it; evidence.screen = it }
                repeats.record(call, result.output, screenBefore, result.screen)
                messenger?.seen(call.name, result.output, result.screen)
                val wentThrough = !RepeatGuard.failed(call.name, result.output, screenBefore, result.screen)
                pathJournal?.record(call.name, parseArgs(call), screenBefore, result.screen, wentThrough, if (call.name == "open_app") executor.lastLaunched else null)
                when (call.name) {
                    in TIP_ACTIONS -> {
                        evidence.action(description, wentThrough)
                        if (call.name == "open_app" && wentThrough) evidence.opened(argOf(call, "name"), argOf(call, "package"))
                    }
                    in NO_EVIDENCE -> Unit
                    else -> evidence.tool(call.name, result.output, wentThrough, parseArgs(call))
                }
                // K35: the goal reached (judged by the tool, its target and the screen read after it), or circling.
                if (result.finishedSummary == null && call.name !in NO_EVIDENCE) {
                    val reached = goal?.takeIf { wentThrough && (call.name == "open_app" || call.name == "open_uri") }?.let { g ->
                        val a = parseArgs(call)
                        val args = listOf("name", "package", "uri").associateWith { k -> (a?.get(k) as? JsonPrimitive)?.content }
                        val launched = if (call.name == "open_app") executor.lastLaunched else null
                        val label = launched?.let { executor.labelOf(it) }
                        g.reachedBy(call.name, args, launched, label, result.screen)
                    } == true
                    if (reached && steering.closeIfEmpty()) {
                        if (TRACE_ON) TRACE.info("step=$step goal reached by ${call.name}")
                        reportTimings()
                        emit(AgentEvent.Finished(goal!!.summary(), stayInApp = true, status = TaskStatus.COMPLETED))
                        return
                    }
                    val reason = circling.record(call.name, result.output, screenBefore, result.screen, wentThrough)
                    if (reason != null) {
                        if (TRACE_ON) TRACE.info("step=$step circling: $reason")
                        reportTimings()
                        emit(stopped(GoalGuard.stopNote(reason), ModelFault.CIRCLING))
                        return
                    }
                    val index = (parseArgs(call)?.get("index") as? JsonPrimitive)?.intOrNull
                    if (blind.record(call.name, index, screenBefore, result.screen, wentThrough)) {
                        if (TRACE_ON) TRACE.info("step=$step blind taps: ${GoalGuard.BLIND_TAPS} in a row in ${screenBefore?.packageName}")
                        reportTimings()
                        emit(stopped(GoalGuard.blindNote(compactPrompt), ModelFault.CIRCLING))
                        return
                    }
                }
                result.card?.let { emit(AgentEvent.Card(it)) }
                result.remembered?.let { emit(AgentEvent.Remembered(it)) }
                result.forgotten?.let { emit(AgentEvent.Forgot(it)) }
                if (appTips != null && call.name in TIP_ACTIONS &&
                    !result.output.startsWith("ERROR") && !result.output.startsWith("CANCELLED")
                ) {
                    // Opening an app counts for the app it opened; other actions for the app they acted in.
                    val pkg = if (call.name == "open_app" || call.name == "open_uri") current?.packageName else before
                    val stepText = tipStep(call, screenBefore, tipDescription)
                    if (pkg != null && pkg !in NO_TIP_PACKAGES && stepText != null) actions.getOrPut(pkg) { ArrayList() } += stepText
                }
                addTips(input, result.screen, tipped)
                if (look == ObserveGuard.Verdict.STOP) {
                    if (TRACE_ON) TRACE.info("step=$step observe loop: ${looks.count} looks in a row without an action")
                    reportTimings()
                    emit(stopped(ObserveGuard.stopNote(evidence.done.isNotEmpty()), ModelFault.OBSERVE_LOOP))
                    return
                }
                if (result.finishedSummary != null) {
                    if (overridden) {
                        ended = true
                        continue
                    }
                    reportTimings()
                    // K45: a send whose recipient's chat never opened is not done, whatever the model says.
                    if (result.finishedOk) unbackedSend()?.let { emit(it); return }
                    // The model's stay_in_app is not taken on its word: a game it finished or a form it filled is
                    // not something the user stays to watch, so after working in an app only live media or a call keeps it.
                    val stayHonoured = result.stayInApp && (!worked || executor.playingOrInCall())
                    val done = finished(result.finishedSummary, result.finishedOk, stayHonoured)
                    // Only a confirmed result becomes an app tip.
                    if (appTips != null && result.finishedOk && done.status == TaskStatus.COMPLETED) {
                        // The app with the most actions; the later one on a tie.
                        actions.entries.toList().asReversed().maxWithOrNull(compareBy { it.value.size })
                            ?.let { (pkg, list) -> emit(AgentEvent.DeviceTaskDone(pkg, list.toList(), result.finishedSummary)) }
                    }
                    emit(offerPath(done, pathJournal))
                    return
                }
            }
            watch = executor.takeWatch()
            reportTimings()
        }
    }

    /**
     * GOLOS K86: a done run's path is held in memory ([com.phoneuse.agent.skills.SkillBook.lastPlan]) and the reply gets
     * one line: «Запомнить этот путь? Скажите: запомни как <фраза>». Nothing is saved without those words.
     */
    private fun offerPath(done: AgentEvent.Finished, journal: com.phoneuse.agent.skills.PathJournal?): AgentEvent.Finished {
        val book = skills ?: return done
        if (done.status != TaskStatus.COMPLETED) return done
        val path = journal?.skill() ?: return done
        // K59: a run that was one whole plan keeps that plan as it is (its words are the model's, typed text and all).
        if (!journal.onlyPlans) {
            book.lastPlan = path
            book.lastFromPath = true
        }
        val offer = com.phoneuse.agent.skills.PathJournal.OFFER
        return done.copy(summary = if (done.summary.isBlank()) offer else done.summary.trimEnd() + "\n" + offer)
    }

    /** Adds the user's instructions sent while the run works, as user messages; they count as the user's words. Returns how many. */
    private fun addSteering(input: MutableList<InputItem>, evidence: RunEvidence): Int {
        val texts = steering.drain()
        for (text in texts) {
            executor.userSaid(text)
            evidence.userSaid(text)
            if (compactPrompt) offerCompact(CompactPrompt.select(text, compactNames))
            input += InputItem.UserText(STEERING_PREFIX + text)
        }
        return texts.size
    }

    /** [call]'s arguments, or null when they are not a JSON object. */
    private fun parseArgs(call: InputItem.FunctionCall): JsonObject? = try {
        Json.parseToJsonElement(call.argumentsJson) as? JsonObject
    } catch (e: Exception) {
        null
    }

    /** A string argument of [call], or null. */
    private fun argOf(call: InputItem.FunctionCall, key: String): String? = try {
        ((Json.parseToJsonElement(call.argumentsJson) as? JsonObject)?.get(key) as? JsonPrimitive)?.content
    } catch (e: Exception) {
        null
    }

    /** Characters of text and reasoning in [input] (images not counted), for the trim budget. */
    private fun inputSize(input: List<InputItem>): Int = textSize(input) + input.sumOf {
        if (it is InputItem.Reasoning) ((it.raw["encrypted_content"] as? JsonPrimitive)?.content?.length ?: it.raw.toString().length) else 0
    }

    /** The first [max] characters of [s], never ending in half of a surrogate pair. */
    private fun head(s: String, max: Int): String {
        val cut = s.take(max)
        return if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
    }

    /** Runs [call] (a delegate) on [helper], showing each helper action as a progress line. */
    private suspend fun FlowCollector<AgentEvent>.runHelper(helper: Helper, call: InputItem.FunctionCall, step: Int): Helper.Result {
        val args = try {
            Json.parseToJsonElement(call.argumentsJson) as? JsonObject
        } catch (e: Exception) {
            null
        }
        val task = (args?.get("task") as? JsonPrimitive)?.content
        if (task.isNullOrBlank()) return Helper.Result(false, "ERROR: task required", null, 0, 0)
        val doneWhen = (args["done_when"] as? JsonPrimitive)?.content
        val steps = ((args["max_steps"] as? JsonPrimitive)?.content?.toIntOrNull() ?: Helper.DEFAULT_STEPS)
            .coerceIn(1, Helper.MAX_STEPS)
        emit(AgentEvent.Acting(tr("Quick helper: ${task.take(60)}", "빠른 도우미: ${task.take(60)}")))
        return helper.run(
            task, doneWhen, steps,
            onAction = { c, screen -> emit(AgentEvent.Acting("⚡ " + describe(c, screen))) },
            onUsage = { u -> emit(AgentEvent.Usage(step, u.inputTokens, u.outputTokens, 0)) },
            interrupted = { steering.pending() },
            random = random,
        )
    }

    /** The text of an item that can carry a screen tree (a tool result or the first observation). */
    private fun screenText(item: InputItem): String? = when (item) {
        is InputItem.FunctionOutput -> item.output
        is InputItem.UserText -> item.text
        else -> null
    }

    /** [item] with [screen]'s tree replaced by its one-line digest; the result line before it stays. */
    private fun elideScreen(item: InputItem, screen: CompressedScreen): InputItem {
        val text = screenText(item) ?: return item
        val tree = screen.text
        if (tree.isEmpty() || !text.endsWith(tree)) return item
        val cut = text.dropLast(tree.length) + ScreenJournal.digest(screen)
        return when (item) {
            is InputItem.FunctionOutput -> item.copy(output = cut)
            is InputItem.UserText -> item.copy(text = cut)
            else -> item
        }
    }

    /** Characters of text in [input] (images not counted), for the timing log. */
    private fun textSize(input: List<InputItem>): Int = input.sumOf {
        when (it) {
            is InputItem.UserText -> it.text.length
            is InputItem.AssistantText -> it.text.length
            is InputItem.DeveloperText -> it.text.length
            is InputItem.FunctionCall -> it.argumentsJson.length
            is InputItem.FunctionOutput -> it.output.length
            is InputItem.UserImage -> 0
            is InputItem.Reasoning -> 0
        }
    }

    /**
     * Calls the model while forwarding its text deltas as [AgentEvent.TextDelta]. The callback may run on another
     * thread and cannot emit, so deltas (and [AgentEvent.Searching]) go through a channel that this coroutine
     * drains; all of a turn's deltas are emitted before the turn is returned. A retry after deltas were sent
     * emits [AgentEvent.TextReset], in order.
     */
    /**
     * One model call, streaming its text and searches as events. With [watch], the live screen is compared with the
     * one the model was sent for [ScreenWatch.windowMs]; if it changes within that time, the call is cancelled and this
     * returns null (the caller shows the new screen and asks again).
     */
    private suspend fun FlowCollector<AgentEvent>.streamTurn(input: List<InputItem>, watch: ScreenWatch?): ModelTurn? = coroutineScope {
        val events = Channel<AgentEvent>(Channel.UNLIMITED)
        val streamed = AtomicBoolean(false)
        val changed = AtomicBoolean(false)
        val watching = AtomicBoolean(watch != null)
        val turn = async {
            try {
                callModel(
                    input,
                    onTextDelta = {
                        streamed.set(true)
                        events.trySend(AgentEvent.TextDelta(it))
                    },
                    onSearch = {
                        // Search results are text the user did not write (see ToolExecutor.markThirdParty).
                        executor.markThirdParty()
                        streamed.set(true)
                        events.trySend(AgentEvent.Searching(it.queries, it.id))
                    },
                    onRetry = { if (streamed.getAndSet(false)) events.trySend(AgentEvent.TextReset) },
                )
            } finally {
                events.close()
            }
        }
        // The live text's hash last found to match the shown screen apart from digits (a ticking clock).
        var same = watch?.hash
        /** Whether the live screen differs from the one shown, digits aside; null when it cannot be read. */
        suspend fun differs(w: ScreenWatch): Boolean? {
            val live = executor.liveScreenHash() ?: return null
            if (live == w.hash || live == same) return false
            val print = w.print ?: return true
            if (executor.liveFingerprint() != print) return true
            same = live
            return false
        }
        val watcher = watch?.let { w ->
            launch {
                withTimeoutOrNull(w.windowMs) {
                    while (true) {
                        delay(Speculation.POLL_MS)
                        val d = differs(w) ?: break
                        if (d) {
                            changed.set(true)
                            turn.cancel()
                            break
                        }
                    }
                }
                watching.set(false)
            }
        }
        for (event in events) emit(event)
        val result = try {
            turn.await()
        } catch (e: CancellationException) {
            // Only the watcher's own cancel is absorbed; a Stop that lands at the same moment still stops the run.
            if (!changed.get() || !isActive) throw e
            null
        } finally {
            watcher?.cancel()
        }
        // Still inside the window: one last look before acting on what the model decided.
        if (result != null && watch != null && watching.get()) {
            if (differs(watch) == true) changed.set(true)
        }
        if (changed.get()) {
            if (streamed.get()) emit(AgentEvent.TextReset)
            null
        } else {
            result
        }
    }


    private suspend fun callModel(
        input: List<InputItem>,
        onTextDelta: (String) -> Unit,
        onSearch: (WebSearchCall) -> Unit,
        onRetry: () -> Unit,
    ): ModelTurn = try {
        ModelRetry.call(onRetry, random) { model.next(prompt, input, tools, onTextDelta, onSearch) }
    } catch (e: ModelException) {
        val status = e.status
        when {
            status == 401 || status == 403 -> throw Fail(e.message ?: tr("Authentication failed", "인증에 실패했어요"))
            ModelRetry.contextOverflow(e) -> throw Overflow(e)
            else -> {
                // K42: the model failed or timed out (not the plan's usage limit, which another model would not change).
                if (e.code != ModelException.PLAN_USAGE_LIMIT) fault = ModelFault.MODEL_ERROR
                throw Fail(ModelRetry.message(e), e.code)
            }
        }
    }

    /** The input no longer fits the model's window; the loop compacts it and tries once more. */
    private class Overflow(val error: ModelException) : Exception(error.message)

    /** K48: what the user is told when the phone's model could not answer even on a folded input. */
    private fun outOfMemoryNote(): String = tr(
        "Error: the phone's model could not answer twice in a row, most likely it ran out of memory (context) for this task. The task is not done. Split it into shorter steps or choose the brain \"Auto (hybrid)\".",
        "오류: 휴대폰 모델이 두 번 연달아 답하지 못했어요. 이 작업에 쓸 메모리(컨텍스트)가 부족했던 것 같아요. 작업을 끝내지 못했어요. 더 짧은 단계로 나누거나 두뇌를 '자동(하이브리드)'으로 바꿔 주세요.",
    )

    /** Adds the tip note for [screen]'s app the first time the run sees that app. */
    private suspend fun addTips(input: MutableList<InputItem>, screen: CompressedScreen?, tipped: MutableSet<String>) {
        val lookup = appTips ?: return
        val pkg = screen?.packageName ?: return
        if (pkg in NO_TIP_PACKAGES || !tipped.add(pkg)) return
        val note = try {
            lookup(pkg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return
        input += InputItem.UserText(note)
    }

    /** Replaces the image parts of user messages with one "[photo]" mark each, keeping the text. */
    private fun dropAttachedImages(input: MutableList<InputItem>) {
        for (i in input.indices) {
            val item = input[i]
            if (item is InputItem.UserText && item.images.isNotEmpty()) {
                val marks = List(item.images.size) { PHOTO_MARK }.joinToString(" ")
                input[i] = InputItem.UserText(if (item.text.isEmpty()) marks else "$marks ${item.text}")
            }
        }
    }

    private fun addImage(input: MutableList<InputItem>, bytes: ByteArray) {
        for (i in input.indices) {
            if (input[i] is InputItem.UserImage) input[i] = InputItem.UserText(OMITTED_SCREENSHOT)
        }
        input += InputItem.UserImage(Base64.getEncoder().encodeToString(bytes), "image/jpeg")
    }

    /**
     * How an action is kept in an app tip. Typed text never is: type_text becomes "입력" plus the field's hint or
     * name, and a field that looks like a code or secret (OTP, PIN, 인증번호, ...) is left out. A link keeps only
     * its scheme and host. Null = leave the step out.
     */
    private fun tipStep(call: InputItem.FunctionCall, screen: CompressedScreen?, description: String): String? {
        val args = try {
            Json.parseToJsonElement(call.argumentsJson) as? JsonObject
        } catch (e: Exception) {
            null
        }
        return when (call.name) {
            "type_text" -> {
                val node = (args?.get("index") as? JsonPrimitive)?.intOrNull?.let { screen?.elements?.get(it) }
                val hay = listOfNotNull(node?.hint, node?.contentDescription, node?.viewId).joinToString(" ")
                if (node?.password == true || SECRET_FIELD.containsMatchIn(hay)) return null
                // The field's hint or id says what it is for; its description may be a person (finding 9).
                val label = node?.hint?.takeIf { it.isNotBlank() } ?: tipRole(node, withClass = false)
                if (label != null) "입력: ${label.trim().take(30)}" else "입력"
            }
            "open_uri" -> {
                val uri = (args?.get("uri") as? JsonPrimitive)?.content.orEmpty()
                val head = Regex("^[A-Za-z][A-Za-z0-9+.-]*:(//[^/?#]*)?").find(uri)?.value
                if (head != null) "링크 열기: $head" else "링크 열기"
            }
            // A batch may type; keep only that it was one.
            "batch" -> VERBS["batch"]?.second
            else -> {
                // Audit 0.2 finding 9: a step keeps the element's role (its id or kind), never its label, which is
                // often a contact's name or a message ("탭: 엄마"). Typed text in any argument is never kept.
                val verb = VERBS[call.name]?.second ?: return description
                val index = (args?.get("index") as? JsonPrimitive)?.intOrNull
                when {
                    index != null -> tipRole(screen?.elements?.get(index))?.let { "$verb: $it" } ?: verb
                    args?.containsKey("text") == true -> verb
                    else -> description
                }
            }
        }
    }

    /**
     * What an element is for, without what it says: the last part of its view id ("send_button"), or else its
     * kind ("Button") when [withClass]. Null when neither is known.
     */
    private fun tipRole(node: UiNode?, withClass: Boolean = true): String? {
        node ?: return null
        node.viewId?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(30) }
        if (!withClass) return null
        return node.className?.substringAfterLast('.')?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun describe(call: InputItem.FunctionCall, current: CompressedScreen?, lang: AppLanguage = Lang.current): String {
        val verb = VERBS[call.name]?.let {
            when (lang) {
                AppLanguage.KOREAN -> it.second
                AppLanguage.RUSSIAN -> VERBS_RU[call.name] ?: it.first
                AppLanguage.ENGLISH -> it.first
            }
        } ?: call.name
        val args = try {
            Json.parseToJsonElement(call.argumentsJson) as? JsonObject
        } catch (e: Exception) {
            null
        }
        val target = args?.let { a ->
            (a["index"] as? JsonPrimitive)?.intOrNull?.let { current?.labels?.get(it) }
                ?: TARGET_KEYS.firstNotNullOfOrNull { k -> (a[k] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } }
        }
        if (call.name == "update_plan") return PlanModule.current(args)?.let { "$verb: $it" } ?: verb
        return if (target != null) "$verb: ${target.removePrefix("/storage/emulated/0/")}" else verb
    }

    internal companion object {
        const val ONE_ACTION = "NOT RUN: one phone action per turn (update_plan and data tools may go along with it). Call it again if it is still needed on the screen above."
        const val AFTER_FINISH = "NOT RUN: the user sent a new instruction before the task finished."
        const val NOT_FINISHED = "NOT FINISHED: the user sent a new instruction (below) while you were finishing. Follow it, then finish again."
        const val HELPER_DOWN = "ERROR: the helper is unavailable for the rest of this task; do this yourself."

        /**
         * Calls that act on the phone or end the turn's work: only the first of them in a turn runs, since the
         * others were chosen on a screen it may change (or after a question not yet answered).
         */
        private val SINGLE: Set<String> = ToolExecutor.DEVICE_TOOLS + setOf("delegate", "ask_user", "hand_to_user", "finish", "run_plan")

        /**
         * The calls of a turn that run: every update_plan and data tool (in order), and the first call that acts on
         * the phone or ends the task ([SINGLE]).
         */
        fun runnable(calls: List<InputItem.FunctionCall>): List<InputItem.FunctionCall> {
            val action = calls.firstOrNull { it.name in SINGLE }
            return calls.filter { it.name !in SINGLE || it === action }
        }

        /** Default [inputBudgetChars]. */
        const val INPUT_BUDGET_CHARS = 300_000

        /** A trim goes down to this share of the budget, so the next one is many steps away. */
        const val TRIM_TARGET = 0.6

        /** Steps kept whole by a trim (halved while the input is still too big), and the least kept. */
        const val KEEP_STEPS = 12
        const val MIN_KEEP_STEPS = 2

        /** K48: steps a fold for a small window keeps whole (the retry after an empty reply keeps one fewer). */
        const val FOLD_KEEP_STEPS = 3

        /** How much of an older tool result a trim keeps. */
        const val TRIM_HEAD_CHARS = 400
        const val TRIMMED = "\n[…trimmed]"

        /** Starts the note sent when the screen changed while the model was deciding (see [Speculation]). */
        const val SCREEN_CHANGED = "# Screen changed while you were deciding (act on this one)\n"

        /** K56 (D10): the model's last words were only a broken tool call, even after the hint on the format. */
        val BROKEN_CALL_NOTE: String
            get() = tr(
                "The model answered with a broken command instead of an answer, so it did nothing more. Try again or say it differently.",
                "모델이 답 대신 깨진 명령을 보내서 더 진행하지 않았어요. 다시 시도하거나 다르게 말해 주세요.",
            )

        val QUIET_TOOLS = setOf("finish", "show_card", "remember", "forget", "delegate", "run_plan")

        /** Tools that wait for the user (K24: the run is WAITING_USER). */
        val USER_TOOLS = setOf("ask_user", "hand_to_user")

        /** Tools whose results say nothing about the claimed result (reads of the screen count as the screen). */
        val NO_EVIDENCE = setOf("finish", "update_plan", "wait", "get_screen", "screenshot", "ask_user", "hand_to_user", "list_apps", "show_card")

        /** Actions that make up an app tip: the ones that change the screen. */
        val TIP_ACTIONS = setOf("tap", "long_press", "type_text", "scroll", "swipe", "pinch", "rotate", "two_finger_swipe", "press_key", "open_app", "open_uri", "batch")

        /** Actions that work inside an app, as opposed to only opening one. */
        val WORK_TOOLS = TIP_ACTIONS - setOf("open_app", "open_uri") + "delegate" + "run_plan"

        /** Fields whose input must never be kept, even as a label. */
        val SECRET_FIELD = Regex("(?i)(?<![a-z])(otp|pin|passcode|password|passwd|cvc|cvv|code)(?![a-z])|인증|비밀번호|보안|코드")

        /** Never tipped: this app and the system UI. */
        val NO_TIP_PACKAGES = setOf(BuildConfig.APPLICATION_ID, "com.android.systemui")
        const val STEERING_PREFIX = "User instruction: "
        const val OMITTED_SCREENSHOT = "[earlier screenshot omitted]"
        const val PHOTO_MARK = HistoryBuilder.PHOTO_MARK
        val TARGET_KEYS = listOf("package", "name", "uri", "key", "text", "path", "to_dir", "from")
        /** English and Korean verb for each tool; the Korean one is also what app tips store. */
        /** Tool calls and results in logcat (tag PU_TRACE), for debugging runs; only with [TRACE_ON]. */
        private val TRACE: java.util.logging.Logger = java.util.logging.Logger.getLogger("PU_TRACE")

        val VERBS: Map<String, Pair<String, String>> = mapOf(
            "update_plan" to ("Plan" to "계획"),
            "tap" to ("Tap" to "탭"), "long_press" to ("Long press" to "길게 누르기"), "type_text" to ("Type" to "입력"),
            "scroll" to ("Scroll" to "스크롤"), "swipe" to ("Swipe" to "스와이프"), "pinch" to ("Zoom" to "확대/축소"),
            "rotate" to ("Rotate" to "회전"), "two_finger_swipe" to ("Two-finger swipe" to "두 손가락 스와이프"), "press_key" to ("Key" to "키"),
            "open_app" to ("Open app" to "앱 열기"), "open_uri" to ("Open link" to "링크 열기"),
            "list_apps" to ("App list" to "앱 목록"), "screenshot" to ("Screenshot" to "스크린샷"), "wait" to ("Wait" to "대기"),
            "batch" to ("Action sequence" to "연속 동작"), "ask_user" to ("Question" to "질문"),
            "hand_to_user" to ("Hand over to you" to "사용자에게 넘김"), "finish" to ("Done" to "완료"),
            "remember" to ("Remember" to "기억"), "forget" to ("Forget" to "기억 지우기"), "recall" to ("Recall" to "기억 찾기"),
            "search_conversations" to ("Search past chats" to "지난 대화 찾기"),
            "get_location" to ("Check my location" to "내 위치 확인"), "geocode" to ("Find place" to "장소 찾기"),
            "open_route" to ("Open directions" to "길찾기 열기"), "remind_at" to ("Schedule reminder" to "알림 예약"),
            "make_routine" to ("Create routine" to "루틴 만들기"),
            "list_dir" to ("Look in folder" to "폴더 보기"), "search_files" to ("Find files" to "파일 찾기"),
            "file_info" to ("File details" to "파일 정보"), "mkdir" to ("Make folder" to "폴더 만들기"),
            "move_file" to ("Move file" to "파일 옮기기"), "move_files" to ("Move files" to "파일 여러 개 옮기기"),
            "copy_file" to ("Copy file" to "파일 복사"), "rename_file" to ("Rename file" to "이름 바꾸기"),
            "trash_files" to ("Move to trash" to "휴지통으로 옮기기"),
        )

        /** [VERBS] in Russian, by tool name. */
        val VERBS_RU: Map<String, String> = mapOf(
            "update_plan" to "План",
            "tap" to "Нажатие", "long_press" to "Долгое нажатие", "type_text" to "Ввод",
            "scroll" to "Прокрутка", "swipe" to "Свайп", "pinch" to "Масштаб",
            "rotate" to "Поворот", "two_finger_swipe" to "Свайп двумя пальцами", "press_key" to "Клавиша",
            "open_app" to "Открыть приложение", "open_uri" to "Открыть ссылку",
            "list_apps" to "Список приложений", "screenshot" to "Снимок экрана", "wait" to "Ожидание",
            "batch" to "Серия действий", "ask_user" to "Вопрос",
            "hand_to_user" to "Передано вам", "finish" to "Готово",
            "remember" to "Запомнить", "forget" to "Забыть", "recall" to "Вспомнить",
            "search_conversations" to "Поиск в прошлых чатах",
            "get_location" to "Моё местоположение", "geocode" to "Поиск места",
            "open_route" to "Открыть маршрут", "remind_at" to "Напоминание",
            "make_routine" to "Создать рутину",
            "list_dir" to "Просмотр папки", "search_files" to "Поиск файлов",
            "file_info" to "Сведения о файле", "mkdir" to "Создать папку",
            "move_file" to "Переместить файл", "move_files" to "Переместить файлы",
            "copy_file" to "Копировать файл", "rename_file" to "Переименовать файл",
            "trash_files" to "В корзину",
        )
    }
}

/** The build flag PU_TRACE (Gradle property golos.trace, K20, audit finding 8): false in every build unless asked for. */
internal val TRACE_ON: Boolean get() = BuildConfig.PU_TRACE

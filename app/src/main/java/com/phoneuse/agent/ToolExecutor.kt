package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.cards.CardSpec
import com.phoneuse.chat.ForgottenMemory
import com.phoneuse.chat.MemoryRef
import com.phoneuse.files.FileTools
import com.phoneuse.model.InputItem
import com.phoneuse.model.ToolSpec
import com.phoneuse.phone.ContactAdder
import com.phoneuse.phone.SmsTool
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.risk.RiskCategory
import com.phoneuse.risk.RiskGuard
import com.phoneuse.risk.SystemSwitch
import com.phoneuse.risk.RiskMatch
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.hypot

data class ToolResult(
    val output: String,
    val screen: CompressedScreen?,
    val screenshot: ByteArray?,
    val finishedSummary: String?,
    /** True when the tool acted on or read the phone screen (not a file, ask_user, finish or list_apps call). */
    val deviceTool: Boolean = false,
    /** A valid card from show_card, to be shown with this run's reply. */
    val card: CardSpec? = null,
    /** finish's stay_in_app: the result is the other app on screen, so the run does not return to the chat. */
    val stayInApp: Boolean = false,
    /** finish's success (default true); false when the model reported the task could not be done. */
    val finishedOk: Boolean = true,
    /** A memory remember saved; the reply shows "기억했어요 · <text> [취소]" for it. */
    val remembered: MemoryRef? = null,
    /** A memory forget removed; the reply shows "잊었어요 · <text> [되돌리기]" for it. */
    val forgotten: ForgottenMemory? = null,
)

/** Malformed or missing arguments; reported as "ERROR: invalid arguments: ...". */

/** A step that could not be carried out; reported as "ERROR: ...". */
private class StepFail(message: String) : Exception(message)

/** The element the model chose is no longer on the live screen [fresh]; nothing was done. */
private class StaleTarget(val fresh: CompressedScreen) : Exception("screen changed")

/** GOLOS K89 (S7): after the user's yes, the button, the message or the chat is no longer the one on the card. */
private class ConfirmedGone(val fresh: CompressedScreen) : Exception("confirmed target changed")
private class WithheldScreen(val screen: CompressedScreen) : Exception("screen capture failed")

/**
 * [trustUserAuthorized] false (a run started from a card button, whose text the user did not write) makes
 * every SEND ask for confirmation even when the model sets user_authorized.
 */
class ToolExecutor(
    private val device: DeviceController,
    private val gate: UserGate,
    files: FileTools? = null,
    private val trustUserAuthorized: Boolean = true,
    memory: MemoryAccess? = null,
    phone: PhoneAccess? = null,
    /** Tools of connected MCP servers and Google for this run (see [ConnectorTools]); null = none. */
    private val connectors: ConnectorTools? = null,
    /** Notification and text-message tools (see [MessagingAccess]); null = none. */
    messaging: MessagingAccess? = null,
    /** make_routine; null leaves it out. */
    routines: RoutineAccess? = null,
    /**
     * Settings "confirm before changes" (see [ConfirmPolicy]): false lets CHANGE (alarm, wallpaper) go without a card.
     * It applies only where the user wrote the request ([trustUserAuthorized]). SEND, MONEY and SECURITY always ask,
     * and so do DELETE and CALL (K20).
     */
    confirmSend: Boolean = true,
    /** Settings "모델에 보내는 화면 내용: 글자만": false keeps screenshots out of the run (the screen tree still goes). */
    private val screenshots: Boolean = true,
    /**
     * An earlier run of this conversation read third-party text (ChatRepository.thirdPartySeen): its
     * history may carry that text, so remember only guesses, user_authorized is ignored, the confirm setting
     * does not skip cards and a typed confirmed write is refused. The card's own button still saves.
     */
    private val historyTainted: Boolean = false,
    /**
     * A routine run's saved message (see [FixedSend]). It no longer skips the SEND card (K02: a send always asks); it
     * still marks the run as a routine's, so the user's-words shortcuts (calls, alarms, contacts) stay off.
     */
    val fixedSend: FixedSend? = null,
    /** The app context, for modules that read the phone themselves (see [ToolDeps.context]); null in unit tests. */
    appContext: android.content.Context? = null,
    /** Settings "AI 안전 검사": the acting model's inline risk declaration counts (see [RiskJudge]); false = keywords only. */
    private val inlineRisk: Boolean = false,
    /**
     * Whether an app's screen may go to this run's model (K20, audit finding 4): a cloud run asks per app and never
     * sends the closed ones (privacy/CloudScreenGuard); null (the local model) sends every screen.
     */
    private val screenPrivacy: ScreenPrivacy? = null,
    /** Builds the run's tool modules; tests may add one (see [ToolRegistry] for adding a module for real). */
    registry: (ToolDeps) -> List<ToolModule> = ToolRegistry::modules,
) {
    /**
     * The gate for every confirmation the setting may skip (CHANGE only: a SEND always asks, see [ConfirmPolicy]);
     * send_sms keeps [gate]. Decided at each confirmation: a card is skipped only while the switch is off, the user
     * wrote the request, the history is clean and this run has not read third-party text so far (a screen, a
     * notification, a mail). A routine run ignores the switch (the runner also passes confirmSend for every routine).
     */
    private val confirming: UserGate = ConfirmPolicyGate(gate) {
        confirmSend || !trustUserAuthorized || historyTainted || runThirdParty || fixedSend != null
    }
    /** Third-party text entered this run itself (history aside). */
    @Volatile private var runThirdParty = false

    /** True once text the user did not write entered the run, here or in an earlier run (see [markThirdParty]). */
    val thirdPartySeen: Boolean get() = historyTainted || runThirdParty

    /**
     * Records that text the user did not write entered the run (e.g. a hosted web search, reported by the loop);
     * from then on remember only stores guesses. Tool outputs and screens mark it by themselves.
     */
    fun markThirdParty() {
        runThirdParty = true
    }

    /** What the user wrote in this run (the message and any instruction sent while it works), normalized. */
    private val userWords = StringBuilder()

    /**
     * Records [text] as the user's own words for this run. Once the run has read third-party text, user_authorized
     * only counts for a send whose text appears in them verbatim (see [userAuthorized]).
     */
    fun userSaid(text: String) {
        userWords.append(' ').append(norm(text))
        askedToAnswer = askedToAnswer || QuickParser.asksToAnswer(text)
    }

    private var askedToAnswer = false

    /** K94: whether the user's own words in this run ask to take the call. Never in a routine or card-started run, and never for the helper. */
    private fun userAskedToAnswer(): Boolean = askedToAnswer && trustUserAuthorized && !helperCall && fixedSend == null

    /**
     * K94: a call is taken only when the user asked for it: a touch that would take one (the answer button of any app
     * while the phone rings; a swipe or a button without a name on the call's own screen) is refused, whatever the model says.
     */
    private fun refuseAnswering(tool: String, index: Int?, point: Pair<Int, Int>, screen: CompressedScreen) {
        val state = device.callState()
        val pkg = screen.packageName
        val dialer = RiskGuard.isDialerPackage(pkg)
        // K101: in the phone app whatever the state: before K101 it was always UNKNOWN on a phone, and knowing it must not allow more.
        if (state != CallState.RINGING && !dialer || userAskedToAnswer()) return
        val under = screen.elements.entries.filter { (i, n) -> i == index || n.bounds.containsPoint(point.first, point.second) }
        val answers = under.any { (i, n) -> listOf(screen.fullLabels[i], n.text, n.contentDescription).any { RiskGuard.answersCall(it, null) } || RiskGuard.answersCall(null, n.viewId) }
        val callScreen = state == CallState.RINGING && (dialer || RiskGuard.isCallPackage(pkg) || pkg == SystemSwitch.SYSTEM_UI)
        val nameless = under.none { (i, n) -> !screen.fullLabels[i].isNullOrBlank() && (i == index || n.clickable) }
        if (answers || callScreen && (tool == "swipe" || nameless)) throw StepFail(ANSWER_REFUSAL)
    }

    /**
     * Whether a send_sms may skip its card because the user's own words fixed the recipient and the text. Never: a
     * SEND always asks (K02), whatever the user said, the model claimed or a routine saved. Kept for [ToolDeps].
     */
    fun userFixedSend(to: String, body: String): Boolean = false

    /**
     * Whether the user's own words in this run ask for a deletion (a delete verb in [userWords]). Deterministic: what
     * the run read on screens never counts. Never in a routine or card-started run, and never for the helper.
     */
    fun userAskedDelete(): Boolean {
        if (!trustUserAuthorized || helperCall || fixedSend != null) return false
        val words = userWords.toString()
        return DELETE_VERBS_CJK.any { it in words } || DELETE_VERBS_EN.containsMatchIn(words) || DELETE_VERBS_RU.containsMatchIn(words)
    }

    /**
     * Whether the user's own words in this run ask to call this recipient: a call word, and either [number] as a
     * number of its own or one of [names] as a word of its own ([saysNumber], [saysName]). Asking about a phone
     * number or the call log, or not to call, is not asking to call. Deterministic like [userAskedDelete].
     * It no longer skips the call's card (K09: a call always asks, naming the contact and the number; see ToolRegistry).
     */
    fun userAskedCall(names: List<String>, number: String): Boolean {
        if (!trustUserAuthorized || helperCall || fixedSend != null) return false
        var words = userWords.toString()
        NOT_A_CALL.forEach { words = words.replace(it, " ") }
        words = NOT_A_CALL_EN.replace(words, " ")
        if (CALL_WORDS_CJK.none { it in words } && !CALL_WORDS_EN.containsMatchIn(words)) return false
        return saysNumber(words, number) || names.any { saysName(words, it) }
    }

    /**
     * Whether the user's own words in this run ask for a new alarm; asking to stop, remove or look at one does not
     * count. The time and the label are the model's, so this holds only while the run has read nothing third-party
     * that could have chosen them. Deterministic like [userAskedDelete].
     */
    fun userAskedAlarm(): Boolean {
        if (!trustUserAuthorized || helperCall || fixedSend != null || runThirdParty) return false
        val words = NOT_AN_ALARM.fold(userWords.toString()) { left, phrase -> phrase.replace(left, " ") }
        // K93: Russian words only as an order («поставь», «разбуди»): a story or a question about an alarm gets the card.
        return ALARM_WORDS_CJK.any { it in words } || ALARM_WORDS_EN.containsMatchIn(words) ||
            ALARM_WORDS_RU.containsMatchIn(words) && com.phoneuse.agent.intent.ClockWords.asked(words)
    }

    /** Whether the user's own words in this run ask to start a timer; as [userAskedAlarm]. */
    fun userAskedTimer(): Boolean {
        if (!trustUserAuthorized || helperCall || fixedSend != null || runThirdParty) return false
        val words = NOT_A_TIMER.fold(userWords.toString()) { left, phrase -> phrase.replace(left, " ") }
        return TIMER_WORDS_CJK.any { it in words } || TIMER_WORDS_EN.containsMatchIn(words) ||
            TIMER_WORDS_RU.containsMatchIn(words) && com.phoneuse.agent.intent.ClockWords.asked(words)
    }

    /**
     * Whether the user's own words in this run give this contact: [number] (6+ digits) as a number of its own, the
     * [name], and the [email] when there is one. A name or an address the model chose still gets the card.
     */
    fun userGaveContact(name: String, number: String, email: String?): Boolean {
        if (!trustUserAuthorized || helperCall || fixedSend != null) return false
        val words = userWords.toString()
        return number.count(Char::isDigit) >= 6 && saysNumber(words, number) && saysName(words, name) &&
            (email == null || norm(email).let { it.isNotEmpty() && it in words })
    }

    /** True while the delegate helper's call runs: the helper never saw the user's words (see [userAuthorized]). */
    private var helperCall = false

    /** This run's tool modules, from [ToolRegistry] unless a test passes its own list. */
    private val modules: List<ToolModule> = registry(
        ToolDeps(
            device, gate, confirming, files, memory, phone, messaging, routines, connectors,
            runTainted = { runThirdParty }, historyTainted = historyTainted, screen = ScreenModule(), context = appContext,
            userFixedSend = ::userFixedSend, userAskedDelete = ::userAskedDelete,
            userAskedCall = ::userAskedCall, userAskedAlarm = ::userAskedAlarm, userAskedTimer = ::userAskedTimer,
            userGaveContact = ::userGaveContact,
        ),
    )

    /** Tools whose output is the user's own words or data (see [ToolModule.userText]). */
    private val userText: Set<String> = modules.flatMapTo(HashSet()) { it.userText }

    /** Every module's offered tools, in registry order (the model prompt; see ToolSpecsPinTest). */
    val specs: List<ToolSpec> = modules.flatMap { m -> m.offered.let { offered -> m.specs.filter { it.name in offered } } }

    /** Offered tools that cannot work in this run (see [ToolModule.unavailable]); the compact prompt leaves them out. */
    val unavailable: Set<String> = modules.flatMapTo(HashSet()) { it.unavailable }

    /** [DeviceController.interruptions] when the screen was last read; a newer count makes indices stale. */
    private var seenInterruptions: Int? = null

    /** The app the last open_app / open_route opened; its settle is short when that app was already in front. */
    private var launchedPackage: String? = null

    /** The package the last open_app launched (GOLOS K35: whether a one-goal request reached its app). */
    val lastLaunched: String? get() = launchedPackage

    /** GOLOS K65: the last screen a tool returned in this run (any path: the model, a skill, a quick command), or null. */
    @Volatile var lastScreen: CompressedScreen? = null
        private set

    /**
     * GOLOS K45: screen steps the user confirmed on a SEND card (a count; a run compares it with its start). A send task
     * whose chat was never seen open is reported as not found only when none was confirmed in the run: else something
     * may have gone, and the result check decides.
     */
    var sendsConfirmed = 0
        private set

    /** GOLOS K89 (S5): the last SEND that was confirmed and went through, for the check of a «отправлено». */
    @Volatile var lastSend: SentProof? = null
        private set

    /**
     * GOLOS K70: one card for a whole series of public actions a skill is about to take from the owner's account («Поставить
     * 10 лайков в ленте Instagram от вашего имени?»), through the same gate as every card (voice «да/нет» included). Asked
     * as a SEND, so the «confirm before changes» setting never skips it. It adds to, never replaces, RiskGuard: each tap of
     * the series still goes through [execute] and asks on its own card wherever RiskGuard would.
     */
    suspend fun confirmSeries(summary: String): Boolean = confirming.confirm(RiskCategory.SEND, summary)

    /** The launcher name of [pkg], or null (GOLOS K35: the app the user named). */
    suspend fun labelOf(pkg: String): String? = launcherLabel(pkg)

    /** The apps the launcher lists (GOLOS K43: the app a quick «открой …» names); not a tool, so nothing third-party. */
    suspend fun installedApps(): List<AppInfo> = device.installedApps()

    /** GOLOS K73: the copies of [packageName] ([DeviceController.appCopies]); just the phone's own when they cannot be read. */
    suspend fun appCopies(packageName: String): List<Int> = try {
        device.appCopies(packageName)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ServiceUnavailableException) {
        throw e
    } catch (e: Exception) {
        listOf(AppCopy.MAIN)
    }

    /** GOLOS K73: the copy of an app chosen in this task (package → [AppCopy] number), so it is asked once. */
    val appCopyChoice: MutableMap<String, Int> = HashMap()

    /** Settle and screen-read time of the calls since the loop last reset it (step timing log). */
    val clock = ToolClock()

    /** Set by a quick settle (see [Speculation]); the loop takes it after each step. */
    private var watch: ScreenWatch? = null

    /** Apps checked this run (see [checkedScreen]): true for a confirmed block, false for a previous success. */
    private val protectedApps = HashMap<String, Boolean>()

    private class ScreenRead(val tree: ScreenSnapshot, val session: Int?) {
        val screen = TreeCompressor.compress(tree)
        var captureSucceeded = false
    }

    private var lastRead: ScreenRead? = null

    /** The pending [ScreenWatch] of the last screen read, if that read ended early; clears it. */
    fun takeWatch(): ScreenWatch? = watch.also { watch = null }

    fun playingOrInCall(): Boolean = device.playingOrInCall()

    /** The live screen's hash (see [DeviceController.screenHash]). */
    suspend fun liveScreenHash(): Int? = device.screenHash()

    /** GOLOS K93: a call that rings or goes on now ([DeviceController.callState]). */
    fun callState(): CallState = device.callState()

    enum class Handset { DONE, FAILED, LOCKED, NOT_ASKED }

    /**
     * GOLOS K93: the headset's button for the user's own «возьми трубку» / «положи трубку» (never offered to the model): takes
     * the call that rings or ends the one that goes on, and waits for the line to be [wanted].
     */
    suspend fun headsetButton(wanted: CallState): Handset {
        if (com.phoneuse.voice.headset.LockedHandsFree.isActive) return Handset.LOCKED
        if (wanted == CallState.ACTIVE && !userAskedToAnswer()) return Handset.NOT_ASKED
        if (!device.headsetButton()) return Handset.FAILED
        repeat(HANDSET_LOOKS) {
            kotlinx.coroutines.delay(HANDSET_WAIT_MS)
            if (device.callState() == wanted) return Handset.DONE
        }
        return Handset.FAILED
    }

    suspend fun observe(): ToolResult {
        markThirdParty()
        return screenResult("", refresh()).also { r -> r.screen?.let { lastScreen = it } }
    }

    /**
     * [current] may be null; a tool that needs the screen then observes first. [fromHelper]: the delegate helper
     * made the call; its user_authorized never counts (it did not see what the user wrote).
     */
    suspend fun execute(call: InputItem.FunctionCall, current: CompressedScreen?, fromHelper: Boolean = false): ToolResult {
        helperCall = fromHelper
        return try {
            executeInner(call, current).let {
                // Any output but the user's own answer, a memory tool's echo or the user's own contacts and alarms is text the user did not write.
                if (call.name !in userText) markThirdParty()
                it.screen?.let { s -> lastScreen = s }
                it.copy(deviceTool = call.name in DEVICE_TOOLS)
            }
        } finally {
            helperCall = false
        }
    }

    private suspend fun executeInner(call: InputItem.FunctionCall, current: CompressedScreen?): ToolResult =
        try {
            // K40: a request from the headset button on a locked phone is only answered; nothing on the phone is touched.
            com.phoneuse.voice.headset.LockedHandsFree.refusal(call.name)?.let { return error(it) }
            if (current != null && call.name in SCREEN_TOOLS && interruptedSinceRead()) return interrupted()
            val args = parseArgs(call.argumentsJson)
            if (call.name in TWO_FINGER_TOOLS) checkGestureTarget(args)
            if (current == null && call.name in SCREEN_TOOLS) markThirdParty()
            if (current == null && call.name in SCREEN_TOOLS && namesSpot(call.name, args)) {
                // An element number or point chosen before any screen was seen (a guess, or one remembered from an
                // earlier run) would hit whatever is there now: show the screen instead.
                return screenResult("STOPPED: $UNSEEN Nothing was done.", refresh())
            }
            val screen = current ?: if (call.name in SCREEN_TOOLS) refresh() else null
            // K26: a banking or payment app is never operated; each step checks the live screen again (liveScreen).
            if (screen != null && call.name in SCREEN_TOOLS) refuseBank(call.name, null, screen)
            // An app that hides its screen from capture is never operated (see PROTECTED); leaving it is still allowed.
            if (screen != null && call.name in SCREEN_TOOLS &&
                (screen.captureBlocked || protectedApps[screen.packageName] == true)
            ) {
                throw WithheldScreen(screen)
            }
            dispatch(call, args, screen)
        } catch (e: ScreenInterruptedException) {
            interrupted()
        } catch (e: WithheldScreen) {
            withheldResult("STOPPED: nothing was done.\n\n# Screen\n", e.screen)
        } catch (e: StaleTarget) {
            screenResult("STOPPED: $STALE Nothing was done.", e.fresh)
        } catch (e: ConfirmedGone) {
            screenResult("STOPPED: $CONFIRMED_GONE", e.fresh)
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: ArgException) {
            error("invalid arguments: ${e.message}")
        } catch (e: StepFail) {
            error(e.message ?: "failed")
        } catch (e: Exception) {
            error(e.message ?: e.toString())
        }

    /** Routes the call to the first module that takes it (a module refuses a tool this run does not offer). */
    private suspend fun dispatch(call: InputItem.FunctionCall, args: JsonObject, current: CompressedScreen?): ToolResult {
        val module = modules.firstOrNull { it.handles(call.name) } ?: return error("unknown tool ${call.name}")
        return module.run(call.name, args, CallContext(current))
    }

    private inner class CallContext(override val screen: CompressedScreen?) : ToolContext {
        override suspend fun settled(head: String, afterTool: String?, launched: String?): ToolResult {
            if (afterTool != null) launchedPackage = launched
            return this@ToolExecutor.settled(head, afterTool)
        }
    }

    /**
     * The screen tools. They stay in the executor because they share its screen state: the last read and its
     * interruption count, the element a step acted on, the app last launched and the settle after each step.
     */
    private inner class ScreenModule : ToolModule {
        override val specs: List<ToolSpec> get() = ScreenToolSpecs.all

        override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
            val current = context.screen
            return when (name) {
                "list_apps" -> listApps(args.str("query"))
                "screenshot" -> screenshotTool()
                "get_screen" -> observe()
                "batch" -> batch(args, current ?: return error("no screen"))
                in BATCH_TOOLS -> {
                    // The settle compares against the live screen the step acted on, when it read one.
                    val result = runStep(name, args, current) ?: return cancelled()
                    settled(result, name, actedOn ?: current)
                }
                // delegate is AgentLoop's (its helper model); it never reaches the executor while offered.
                else -> error("unknown tool $name")
            }
        }
    }

    // ---- single steps -------------------------------------------------------------------------

    /**
     * The live screen the last step acted on (read just before it), or null when it read none; the settle after
     * the step compares against it.
     */
    private var actedOn: CompressedScreen? = null

    /** The live screen: [live] when the caller just read it (batch steps after the first), else read now. */
    private suspend fun liveScreen(live: CompressedScreen?, tool: String): CompressedScreen {
        // K26: judged before the capture check, so a banking app that also blocks capture gets the banking notice.
        val screen = live ?: readNow().also { refuseBank(tool, null, it) }.let { requireVisible(it) }
        refuseBank(tool, null, screen)
        actedOn = screen
        return screen
    }

    /**
     * GOLOS K26: throws [WithheldScreen] (nothing done, the screen withheld with [bankNotice]) when [tool] may not run
     * on [screen] because a banking or payment app is in front ([BankAppPolicy.allows]). The one check every screen
     * step passes before it acts: the executor's entry, [liveScreen], the two-finger step and press_key.
     */
    private suspend fun refuseBank(tool: String, key: String?, screen: CompressedScreen) {
        val pkg = screen.packageName ?: return
        if (BankAppPolicy.allows(tool, key, pkg, launcherLabel(pkg))) return
        privateNotices[pkg] = bankNotice()
        throw WithheldScreen(screen)
    }

    /** Packages already judged a banking or payment app this run (true) or not (false); see [isBankScreen]. */
    private val bankApps = HashMap<String, Boolean>()

    /** Whether [screen] is of an app [BankAppPolicy] blocks: by its package, else by its launcher label. */
    private suspend fun isBankScreen(screen: CompressedScreen): Boolean {
        val pkg = screen.packageName ?: return false
        bankApps[pkg]?.let { return it }
        val blocked = BankAppPolicy.isBlocked(pkg, launcherLabel(pkg))
        bankApps[pkg] = blocked
        return blocked
    }

    /**
     * Runs one screen-changing tool. Returns its result line, or null when the user declined. [live] is a screen read
     * just now (batch steps after the first); without it a step that names an element reads the live screen
     * first and acts on the same element there (see [liveIndex]), so every check judges what is there now.
     */
    private suspend fun runStep(
        tool: String,
        args: JsonObject,
        screenOrNull: CompressedScreen?,
        live: CompressedScreen? = null,
    ): String? {
        actedOn = null
        when (tool) {
            "tap", "long_press" -> {
                val seen = need(screenOrNull)
                var now = liveScreen(live, tool)
                var t = liveTarget(args, seen, now)
                // K102: every chat has the same send button in the same place: in another chat it is another message's.
                if (args.int("index") != null && RiskGuard.isMessengerPackage(now.packageName) && sendsMessage(now, t.index, null) && !sameChat(seen, now)) throw StaleTarget(now)
                // A point, or an element with no label, is also judged by what is around it.
                refuseAnswering(tool, t.index, t.x to t.y, now)
                val judgeAround = args.int("index") == null || t.index?.let { now.fullLabels[it] }.isNullOrBlank()
                val gated = allowed(tool, t.index, now, args, if (judgeAround) t.x to t.y else null)
                if (gated.gate == Gate.DENIED) return null
                var proof: SentProof? = null
                if (gated.fresh != null && gated.check != null) {
                    t = confirmedTarget(tool, t, now, gated.fresh, args, gated.check, judgeAround)
                    now = gated.fresh
                    actedOn = now
                    if (gated.gate == Gate.CONFIRMED_SEND) proof = proofOf(ScreenSend.draft(now), now)
                }
                // An element is clicked as itself first (works under the touch blocker); a point, or an element
                // that cannot be clicked that way, gets a real touch.
                val long = tool == "long_press"
                val clicked = t.index?.let { now.elements[it] }?.let { device.click(it, long) } == true
                val ok = clicked || if (long) device.longPress(t.x, t.y) else device.tap(t.x, t.y)
                if (!ok) throw StepFail("$tool failed")
                if (proof != null) lastSend = proof
            }
            "type_text" -> {
                val seen = need(screenOrNull)
                val asked = args.requireInt("index")
                var now = liveScreen(live, tool)
                var index = liveIndex(asked, seen, now)
                var node = element(index, now)
                // K102: the message field of another chat, opened meanwhile, looks the same: the text and its draft are not its.
                if (RiskGuard.isMessengerPackage(now.packageName) && MessengerGuard.messageField(now, index, node) && !sameChat(seen, now)) throw StaleTarget(now)
                // K89 (S4): before any card, so the value is never shown or read out.
                if (node.password || isPasswordField(node)) secretToUser("password field")
                if (isSensitiveField(node) || SecretField.names(node, now)) secretToUser("card, code or ID number field")
                if (!node.editable) throw StepFail("element [$asked] is not editable")
                val text = args.requireStr("text")
                // A field whose label reads as a send ("Send a message") asks with the text on the card, so the user
                // never approves a send without seeing what goes.
                val gated = allowed(tool, index, now, args, typed = text)
                if (gated.gate == Gate.DENIED) return null
                /** K89 (S7): the same field in the same chat after a yes, else nothing is typed. */
                fun again(fresh: CompressedScreen) {
                    index = sameAfter(index, now, fresh) ?: throw ConfirmedGone(fresh)
                    if (!sameChat(now, fresh)) throw ConfirmedGone(fresh)
                    now = fresh
                    node = element(index, now)
                    actedOn = now
                }
                gated.fresh?.let(::again)
                // A browser's address bar (K20, audit finding 3): what is typed there goes out as a page address or a
                // search, even before Enter (suggestions), so it always asks with the whole text on the card.
                var sendConfirmed = gated.gate == Gate.CONFIRMED_SEND
                if (!sendConfirmed && isAddressBar(node)) {
                    val summary = tr("Type in the browser's address bar: \"${fullText(text)}\"", "브라우저 주소창에 입력: \"${fullText(text)}\"")
                    again(confirmOnScreen(now, RiskCategory.SEND, summary) ?: return null)
                    sendConfirmed = true
                }
                val submit = args.bool("submit") == true
                if (submit && !sendConfirmed && !isSearchField(node, now.packageName)) {
                    val summary = if (RiskGuard.isMessengerPackage(now.packageName)) {
                        screenSend(now, text).summary()
                    } else {
                        tr("Type and send: \"${fullText(text)}\"", "입력 후 전송: \"${fullText(text)}\"")
                    }
                    again(confirmOnScreen(now, RiskCategory.SEND, summary) ?: return null)
                    sendConfirmed = true
                }
                val proof = if (submit && sendConfirmed && !isAddressBar(node)) proofOf(text, now) else null
                if (!device.setText(node, text)) throw StepFail("$tool failed")
                if (submit && !device.imeEnter(node)) throw StepFail("$tool failed")
                if (proof != null) lastSend = proof
            }
            "scroll" -> {
                val direction = args.requireStr("direction")
                if (direction !in DIRECTIONS) throw ArgException("direction must be one of $DIRECTIONS")
                val now = liveScreen(live, tool)
                val node = args.int("index")?.let { asked ->
                    val seen = need(screenOrNull)
                    element(liveIndex(asked, seen, now), now)
                }
                if (!device.scroll(node, direction)) throw StepFail("$tool failed")
            }
            "swipe" -> {
                need(screenOrNull)
                val duration = (args.int("duration_ms") ?: DEFAULT_SWIPE_MS).toLong()
                val x1 = args.requireInt("x1")
                val y1 = args.requireInt("y1")
                val x2 = args.requireInt("x2")
                val y2 = args.requireInt("y2")
                // A swipe that barely moves lands as a tap and is judged like one; a real swipe may be a slider
                // ("밀어서 결제"), so its start element and container are judged, never the text around it.
                val now = liveScreen(live, tool)
                val asTap = hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()) < TAP_SLOP_PX
                val from = pointTarget(x1, y1, now)
                refuseAnswering(tool, from.index, x1 to y1, now)
                val gated = allowed(tool, from.index, now, args, x1 to y1, swipe = !asTap)
                if (gated.gate == Gate.DENIED) return null
                if (gated.fresh != null && gated.check != null) {
                    if (!sameContact(x1, y1, now, gated.fresh) || !sameChat(now, gated.fresh, gated.check.category == RiskCategory.SEND) ||
                        !gated.check.same(requiredConfirmation(tool, pointTarget(x1, y1, gated.fresh).index, gated.fresh, args, x1 to y1, swipe = !asTap))
                    ) throw ConfirmedGone(gated.fresh)
                    actedOn = gated.fresh
                }
                if (!device.swipe(x1, y1, x2, y2, duration)) throw StepFail("$tool failed")
            }
            "pinch" -> {
                need(screenOrNull)
                val zoomIn = when (args.requireStr("zoom")) {
                    "in" -> true
                    "out" -> false
                    else -> throw ArgException("zoom must be in or out")
                }
                liveScreen(live, tool)
                if (!device.pinch(args.requireInt("x"), args.requireInt("y"), zoomIn)) throw StepFail("$tool failed")
            }
            in TWO_FINGER_TOOLS -> return twoFingerStep(tool, args, need(screenOrNull), live, seenInterruptions ?: device.interruptions())
            "press_key" -> {
                val key = args.requireStr("key")
                val action = KEYS[key] ?: throw ArgException("unknown key")
                // K26: in a banking app only the keys that leave it (home, recents, the system panels) are pressed.
                // Judged on the screen the model last saw; read now only when there is none and the key is back.
                (live ?: screenOrNull ?: if (BankAppPolicy.keyLeavesApp(key)) null else readNow())?.let { refuseBank(tool, key, it) }
                if (!device.globalAction(action)) throw StepFail("$tool failed")
            }
            "open_app" -> {
                // GOLOS K73: «Instagram копия» / "copy": 1 opens the app's second copy (a clone in another profile).
                val named = args.str("name")?.let { AppCopy.parse(it) }
                val pkg = args.str("package") ?: findPackage(named?.name ?: throw ArgException("package or name required"))
                launchedPackage = pkg
                val copy = AppCopy.forCall(args.int("copy"), named?.want ?: AppCopy.Want.ANY, appCopyChoice[pkg])
                if (copy != AppCopy.MAIN) appCopyChoice[pkg] = copy
                if (!device.launchApp(pkg, args.bool("fresh") == true, copy)) throw StepFail("$tool failed")
            }
            "open_uri" -> {
                val uri = args.requireStr("uri").trim()
                // K20, audit findings 1 and 3: a USSD code is never opened, and a link that can carry data out (a
                // query, a fragment, intent extras, a message body) asks first, with the whole address on the card;
                // after third-party text every link does.
                UriRisk.refusal(uri)?.let { throw StepFail(it) }
                if (UriRisk.needsConfirm(uri, tainted = thirdPartySeen) &&
                    !confirming.confirm(RiskCategory.SEND, smsCard(uri) ?: tr("Open link: $uri", "링크 열기: $uri"))
                ) {
                    return null
                }
                if (!device.openUri(uri)) throw StepFail("$tool failed")
                UriRisk.telNumber(uri)?.let { lastDialed = it }
            }
            "wait" -> delay(args.requireInt("ms").coerceIn(0, MAX_WAIT_MS).toLong())
            else -> throw StepFail("unknown tool $tool")
        }
        return "OK"
    }

    private fun checkGestureTarget(args: JsonObject?) {
        if (args?.containsKey("target") == true) throw ArgException("two-finger gestures take coordinates only")
    }

    private fun planTwoFinger(tool: String, args: JsonObject): TwoFingerGesture {
        val plan = if (tool == "rotate") {
            val degrees = args.requireInt("degrees")
            if (degrees !in 1..180) throw ArgException("degrees must be between 1 and 180")
            val angle = when (args.requireStr("direction")) {
                "clockwise" -> degrees
                "counterclockwise" -> -degrees
                else -> throw ArgException("direction must be clockwise or counterclockwise")
            }
            val spread = args.int("spread_px")
            if (spread != null && (spread <= 0 || args.prim("spread_px")?.isString == true)) {
                throw ArgException("spread_px must be a positive integer")
            }
            device.planRotate(args.requireInt("x"), args.requireInt("y"), angle, spread)
        } else {
            val x1 = args.requireInt("x1")
            val y1 = args.requireInt("y1")
            val x2 = args.requireInt("x2")
            val y2 = args.requireInt("y2")
            if (x1 == x2 && y1 == y2) throw ArgException("the swipe must move")
            device.planTwoFingerSwipe(x1, y1, x2, y2)
        }
        return plan ?: throw StepFail(
            if (tool == "rotate") "rotate does not fit here; choose a point away from the edges"
            else "two_finger_swipe does not fit here; choose a shorter swipe away from the edges",
        )
    }

    private suspend fun twoFingerStep(tool: String, args: JsonObject, seen: CompressedScreen, live: CompressedScreen?, session: Int): String? {
        fun checkSession() {
            if (device.interruptions() != session) throw ScreenInterruptedException()
        }
        checkSession()
        val duration = if (tool == "rotate") 400 else args.int("duration_ms") ?: DEFAULT_SWIPE_MS
        if (duration !in 1..10_000) throw ArgException("duration_ms must be between 1 and 10000")
        val plan = planTwoFinger(tool, args)
        suspend fun checkScreen(before: CompressedScreen, fresh: CompressedScreen) {
            // Each check needs its own capture: a past success cannot authorize a new view in the same app.
            val visible = requireVisible(fresh, freshCapture = true)
            if (visible !== fresh) throw StaleTarget(visible)
            if (before.packageName != fresh.packageName ||
                before.displayWidth != fresh.displayWidth || before.displayHeight != fresh.displayHeight ||
                plan.starts.any { (x, y) -> !sameContact(x, y, before, fresh) }
            ) throw StaleTarget(fresh)
        }
        fun confirmations(screen: CompressedScreen): List<Confirmation> {
            val contacts = plan.starts.map { (x, y) -> pointTarget(x, y, screen) }
            val checks = contacts.mapNotNull { contact ->
                requiredConfirmation(tool, contact.index, screen, args, contact.x to contact.y, swipe = plan.travelPx >= TAP_SLOP_PX)
            }
            // Two distinct buttons can have the same label. Show which contact lands on each.
            if (checks.size == 2 && checks[0].control == checks[1].control &&
                (contacts[0].index == null || contacts[0].index != contacts[1].index)
            ) {
                return checks.mapIndexed { i, check -> check.copy(control = "${check.control} ${plan.starts[i]}") }
            }
            return checks.distinct()
        }

        // checkScreen makes the one fresh capture check; probing here too would only add a rate-limited capture.
        val now = (live ?: readNow()).also { actedOn = it }
        refuseBank(tool, null, now)
        checkScreen(seen, now)
        val checks = confirmations(now)
        if (checks.isNotEmpty()) {
            val strongest = checks.maxBy { RiskCombine.rank(it.category) }
            val summary = (listOfNotNull(strongest.effect) + checks.map { it.control }.distinct()).joinToString("\n")
            if (!confirming.confirm(strongest.category, summary)) return null
            // A confirmation can remain on screen while the app or controls under the two fingers change.
            checkSession()
            val fresh = readNow().also { actedOn = it }
            checkScreen(now, fresh)
            if (confirmations(fresh) != checks) throw StaleTarget(fresh)
        }
        checkSession()
        if (!device.executeTwoFinger(plan, duration.toLong())) throw StepFail("$tool failed")
        return if (plan is TwoFingerGesture.Rotation) {
            val (left, right) = plan.starts
            "OK — pivot (${plan.cx}, ${plan.cy}), finger starts $left and $right"
        } else "OK"
    }

    /**
     * A field named as a password or PIN (hint, description or view id) that is not flagged as one: a web view, a
     * "show password" toggle or a custom PIN pad. Only the user types into it.
     */
    private fun isPasswordField(node: UiNode): Boolean {
        val hay = listOfNotNull(node.hint, node.contentDescription, node.viewId).joinToString(" ").lowercase()
        return PASSWORD_FIELD.containsMatchIn(hay)
    }

    /** Whether [args] of screen tool [name] point at an element number or a screen position. */
    private fun namesSpot(name: String, args: JsonObject): Boolean = when (name) {
        in COORDINATE_GESTURES -> true
        "batch" -> (args["actions"] as? JsonArray).orEmpty().any { a ->
            val action = a as? JsonObject ?: return@any false
            val tool = (action["tool"] as? JsonPrimitive)?.content
            val step = action["args"] as? JsonObject
            tool in COORDINATE_GESTURES || (step != null && SPOT_KEYS.any { it in step })
        }
        else -> SPOT_KEYS.any { it in args }
    }

    private fun need(screen: CompressedScreen?): CompressedScreen = screen ?: throw StepFail("no screen")

    private enum class Gate { DENIED, PASSED, CONFIRMED_SEND, CONFIRMED_OTHER }

    /**
     * K89 (S4): a secret is never typed by a tool: control goes to the user for it, and the step ends as not done. The
     * value the model gave is in no card, no result and no reason.
     */
    private suspend fun secretToUser(what: String): Nothing {
        gate.handToUser(tr("Enter this yourself: passwords, codes and card details are typed only by you.", "직접 입력해 주세요: 비밀번호, 인증 코드, 카드 정보는 사용자만 입력해요."))
        throw StepFail("$what — nothing was typed: only the user types it, and the user was just asked to. Look at the screen again (get_screen); do not type it.")
    }

    /**
     * A card number, CVC or resident registration number field: only the user types these. Judged by what
     * names the field (hint, description, view id), never by what is typed in it (a draft may mention "카드번호").
     */
    private fun isSensitiveField(node: UiNode): Boolean {
        val hay = listOfNotNull(node.hint, node.contentDescription, node.viewId).joinToString(" ").lowercase()
        return SENSITIVE_FIELD.containsMatchIn(hay)
    }

    private fun isSearchField(node: UiNode, packageName: String?): Boolean {
        // K89 (S12): «Сообщение», "Reply": what is typed there goes to someone, whatever the view's id says.
        val named = listOfNotNull(node.contentDescription, node.hint).joinToString(" ").lowercase()
        if (MESSAGE_FIELD.containsMatchIn(named) && !SEARCH_WORDS.containsMatchIn(named)) return false
        val hay = listOfNotNull(node.contentDescription, node.hint, node.viewId, node.className)
            .joinToString(" ").lowercase()
        // K94: the search line of Google and Maps has no id and is named only in the user's language.
        return SEARCH_MARKERS.any { it in hay } || packageName in SEARCH_APPS && SEARCH_WORDS.containsMatchIn(named)
    }

    /** A browser's address bar, by its view id (Chrome's url_bar, Samsung Internet's location_bar, Firefox, Edge). */
    private fun isAddressBar(node: UiNode): Boolean {
        val id = node.viewId?.lowercase() ?: return false
        return ADDRESS_BAR_IDS.any { it in id }
    }

    /**
     * The whole text that goes out (K20, audit finding 7): whitespace collapsed, never cut short; past
     * [SEND_FULL_CHARS] code points the rest is named as "N more characters", so nothing is hidden without a word.
     */
    private fun fullText(s: String): String {
        val t = s.replace(Regex("\\s+"), " ").trim()
        val total = t.codePointCount(0, t.length)
        if (total <= SEND_FULL_CHARS) return t
        val more = total - SEND_FULL_CHARS
        return t.substring(0, t.offsetByCodePoints(0, SEND_FULL_CHARS)).trimEnd() + "… " + tr("($more more characters)", "(${more}자 더)")
    }

    /** Whitespace collapsed to single spaces, cut to [max] code points so emoji are never split. */
    private fun preview(s: String, max: Int): String {
        val t = s.replace(Regex("\\s+"), " ").trim()
        return if (t.codePointCount(0, t.length) <= max) t else t.substring(0, t.offsetByCodePoints(0, max)).trimEnd()
    }

    private suspend fun findPackage(name: String): String {
        val apps = device.installedApps()
        val hit = apps.firstOrNull { it.label.equals(name, ignoreCase = true) }
            ?: apps.firstOrNull { it.label.contains(name, ignoreCase = true) }
            ?: throw StepFail("app not found: $name")
        return hit.packageName
    }

    private class Target(val x: Int, val y: Int, val index: Int?)

    /**
     * Where to touch on the live screen [now]. An index names the element the model saw on [seen]; it is tapped
     * only if that same element (class, label and bounds) is on [now], else [StaleTarget]. A point is taken as
     * is, and the element under it on [now] is what the risk gate judges.
     */
    private fun liveTarget(args: JsonObject, seen: CompressedScreen, now: CompressedScreen): Target {
        val index = args.int("index")
        if (index != null) {
            val live = liveIndex(index, seen, now)
            val c = now.tapPoint(live)
            return Target(c.first, c.second, live)
        }
        val x = args.int("x")
        val y = args.int("y")
        if (x == null || y == null) throw ArgException("index or x and y required")
        return pointTarget(x, y, now)
    }

    /** The index on [now] of the element the model called [index] on [seen]; [StaleTarget] when it is gone. */
    private fun liveIndex(index: Int, seen: CompressedScreen, now: CompressedScreen): Int {
        element(index, seen)
        return sameElement(index, seen, now) ?: throw StaleTarget(now)
    }

    /**
     * The index on [now] of element [index] of [seen]:
     * - the same app, class, label and bounds: at the same index, else the one such element;
     * - else, when it only moved (a list scrolled a few pixels, a banner pushed it down): the same app, a non-blank
     *   class-and-label pair that is unique on both screens, the same width and height, and visible now.
     * Null otherwise (gone, blank label, duplicates, resized). The caller acts on the live element and the risk
     * gate judges that element, so a match never skips a confirmation.
     */
    private fun sameElement(index: Int, seen: CompressedScreen, now: CompressedScreen): Int? {
        val want = identity(index, seen) ?: return null
        if (identity(index, now) == want) return index
        now.elements.keys.singleOrNull { identity(it, now) == want }?.let { return it }

        if (seen.packageName != now.packageName) return null
        val node = seen.elements.getValue(index)
        val kind = kind(index, seen)
        if (kind.second.isNullOrBlank()) return null
        if (seen.elements.keys.count { kind(it, seen) == kind } != 1) return null
        val moved = now.elements.keys.singleOrNull { kind(it, now) == kind } ?: return null
        val b = now.elements.getValue(moved).bounds
        val sameSize = b.right - b.left == node.bounds.right - node.bounds.left &&
            b.bottom - b.top == node.bounds.bottom - node.bounds.top
        val visible = !b.isEmpty && b.right > 0 && b.bottom > 0 && b.left < now.displayWidth && b.top < now.displayHeight
        return moved.takeIf { sameSize && visible }
    }

    private data class Identity(val packageName: String?, val className: String?, val label: String?, val bounds: Bounds)

    private fun identity(index: Int, screen: CompressedScreen): Identity? {
        val node = screen.elements[index] ?: return null
        return Identity(screen.packageName, node.className, screen.fullLabels[index], node.bounds)
    }

    private fun kind(index: Int, screen: CompressedScreen): Pair<String?, String?> =
        screen.elements[index]?.className to screen.fullLabels[index]

    /** A replacement control can occupy exactly the same place and show the same label. */
    private fun sameContact(x: Int, y: Int, before: CompressedScreen, fresh: CompressedScreen): Boolean {
        val was = pointTarget(x, y, before).index
        val now = pointTarget(x, y, fresh).index
        if (was == null || now == null) return was == now
        val oldNode = before.elements.getValue(was)
        val newNode = fresh.elements.getValue(now)
        return oldNode.windowId == newNode.windowId && oldNode.path == newNode.path &&
            oldNode.viewId == newNode.viewId && identity(was, before) == identity(now, fresh)
    }

    /** The smallest element containing (x, y), if any. */
    private fun pointTarget(x: Int, y: Int, screen: CompressedScreen): Target {
        val hit = screen.elements.entries
            .filter { (_, n) -> x >= n.bounds.left && x < n.bounds.right && y >= n.bounds.top && y < n.bounds.bottom }
            .minByOrNull { (_, n) -> (n.bounds.right - n.bounds.left).toLong() * (n.bounds.bottom - n.bounds.top) }
        return Target(x, y, hit?.key)
    }

    private fun element(index: Int, screen: CompressedScreen): UiNode =
        screen.elements[index] ?: throw StepFail("no element [$index]")

    /** [send]: a messenger's send button (K89): the card names the recipient and the text, never the model's own words. */
    private data class Confirmation(
        val category: RiskCategory, val control: String, val effect: String?, val send: ScreenSend? = null,
        /** K94: a payment's sums on its window ([RiskGuard.sums]): another sum after the yes is another payment. */
        val sums: List<String> = emptyList(),
    ) {
        val summary: String get() = send?.summary() ?: effect?.let { "$it\n$control" } ?: control

        /** Whether [other], judged on the screen after the yes, is what the user said yes to (the chat: see sameChat). */
        fun same(other: Confirmation?): Boolean =
            other != null && other.category == category && other.sums == sums && if (send != null) other.send?.text == send.text else other.control == control
    }

    /** K96: the contact QuickPath found for a number: the code's own lookup, never the model's words. */
    internal var smsName: Pair<String, String>? = null

    /** K96: an SMS link as its card tells it: who (the name and the number) and the words, never «smsto:…%D0%AF…». Null: shown whole. */
    private fun smsCard(uri: String): String? = UriRisk.sms(uri)?.let { (number, text) ->
        SmsTool.confirmSummary(smsName?.takeIf { it.first == number }?.let { "${it.second} ($number)" } ?: number, text)
    }

    /** A confirmation's outcome; after a yes, what was asked and the screen read then. */
    private class Allowed(val gate: Gate, val check: Confirmation? = null, val fresh: CompressedScreen? = null)

    private fun screenSend(screen: CompressedScreen, text: String?): ScreenSend = ScreenSend(
        chatTitle(screen)?.let { preview(it, LABEL_PREVIEW_CHARS) },
        appLabels?.get(screen.packageName) ?: MessengerGuard.App.entries.firstOrNull { it.owns(screen.packageName) }?.label ?: screen.packageName.orEmpty(),
        text?.takeIf { it.isNotBlank() }?.let(::fullText),
        when (chatKind(screen)) {
            ChatHead.Kind.GROUP -> tr("group", "그룹")
            ChatHead.Kind.CHANNEL -> tr("channel", "채널")
            else -> null
        },
    )

    /** K96: the open chat's whole title, without the line under it; and whether it is a person's (messengers only). */
    private fun chatTitle(screen: CompressedScreen): String? =
        (if (RiskGuard.isMessengerPackage(screen.packageName)) ChatHead.of(screen).title else null) ?: ScreenSend.title(screen)

    private fun chatKind(screen: CompressedScreen): ChatHead.Kind? =
        if (RiskGuard.isMessengerPackage(screen.packageName)) ChatHead.of(screen).kind else null

    private fun proofOf(text: String?, screen: CompressedScreen) = SentProof(
        text, text?.let { ScreenSend.shown(it, screen) } ?: 0,
        chat = RiskGuard.isMessengerPackage(screen.packageName) && RiskGuard.rowSwipe(screen.packageName) == null,
    )

    /**
     * K89 (S7): whether the open chat of [before] is still the one of [fresh] (messengers; other headers tick). K94: also
     * the page of a browser, when something is sent from it ([send]).
     */
    private fun sameChat(before: CompressedScreen, fresh: CompressedScreen, send: Boolean = true): Boolean =
        if (RiskGuard.isBrowserPackage(before.packageName)) !send || ScreenSend.pageKey(before, ::isAddressBar) == ScreenSend.pageKey(fresh, ::isAddressBar)
        else !RiskGuard.isMessengerPackage(before.packageName) ||
            // K96: a group of the same name is another chat.
            ScreenSend.titleKey(chatTitle(before)) == ScreenSend.titleKey(chatTitle(fresh)) && chatKind(before) == chatKind(fresh)

    /**
     * K89 (S7): element [index] of [before] on [fresh], read after the user's yes: the same label, class, view id and
     * container. It may have moved (the keyboard closed under the card); an icon without a label is then known by its id.
     */
    private fun sameAfter(index: Int, before: CompressedScreen, fresh: CompressedScreen): Int? {
        val old = before.elements[index] ?: return null
        fun size(n: UiNode) = (n.bounds.right - n.bounds.left) to (n.bounds.bottom - n.bounds.top)
        fun alike(i: Int, n: UiNode, on: CompressedScreen) =
            n.viewId == old.viewId && n.className == old.className && on.fullLabels[i] == before.fullLabels[index]
        val found = sameElement(index, before, fresh) ?: old.viewId?.let {
            if (before.elements.count { (i, n) -> alike(i, n, before) } != 1) return null
            fresh.elements.entries.singleOrNull { (i, n) -> alike(i, n, fresh) }?.takeIf { size(it.value) == size(old) }?.key
        } ?: return null
        val now = fresh.elements.getValue(found)
        return found.takeIf { now.viewId == old.viewId && now.windowId == old.windowId && now.path.dropLast(1) == old.path.dropLast(1) }
    }

    /** K89 (S7): where to touch after the yes: the confirmed element on [fresh], in the same chat, asking the same. */
    private fun confirmedTarget(
        tool: String, t: Target, before: CompressedScreen, fresh: CompressedScreen, args: JsonObject, check: Confirmation, around: Boolean,
    ): Target {
        if (!sameChat(before, fresh, check.category == RiskCategory.SEND)) throw ConfirmedGone(fresh)
        val now = if (args.int("index") != null && t.index != null) {
            val i = sameAfter(t.index, before, fresh) ?: throw ConfirmedGone(fresh)
            fresh.tapPoint(i).let { (x, y) -> Target(x, y, i) }
        } else {
            if (!sameContact(t.x, t.y, before, fresh)) throw ConfirmedGone(fresh)
            pointTarget(t.x, t.y, fresh)
        }
        if (!check.same(requiredConfirmation(tool, now.index, fresh, args, if (around) now.x to now.y else null, swipe = false))) throw ConfirmedGone(fresh)
        return now
    }

    private suspend fun allowed(
        tool: String,
        index: Int?,
        screen: CompressedScreen,
        args: JsonObject,
        /** The touched point when the label alone may not tell (see [PointRisk]). */
        point: Pair<Int, Int>? = null,
        /** [point] starts a swipe: only its element and container are judged. */
        swipe: Boolean = false,
        /** type_text's text: shown on the card, and what user_authorized is checked against. */
        typed: String? = null,
    ): Allowed {
        val check = requiredConfirmation(tool, index, screen, args, point, swipe, typed) ?: return Allowed(Gate.PASSED)
        val fresh = confirmOnScreen(screen, check.category, check.summary) ?: return Allowed(Gate.DENIED)
        return Allowed(if (check.category == RiskCategory.SEND) Gate.CONFIRMED_SEND else Gate.CONFIRMED_OTHER, check, fresh)
    }

    private fun requiredConfirmation(
        tool: String, index: Int?, screen: CompressedScreen, args: JsonObject, point: Pair<Int, Int>?,
        swipe: Boolean, typed: String? = null,
    ): Confirmation? {
        val label = index?.let { screen.fullLabels[it] }
        var (match, context) = classify(tool, index, label, screen, touch = !swipe && tool != "type_text")
        var name = label?.takeIf { it.isNotBlank() }?.let { preview(it, LABEL_PREVIEW_CHARS) } ?: index?.let { "[$it]" } ?: "<unlabeled>"
        if (match == null && point != null && !swipe && PointRisk.messengerSendAt(screen, point.first, point.second)) {
            match = RiskMatch(RiskCategory.SEND, true)
        }
        if (match == null && point != null && !swipe && PointRisk.callAt(screen, point.first, point.second)) {
            match = RiskMatch(RiskCategory.CALL, true)
        }
        // K94: a chat's row, a video's card only opens: the words around it are not its own.
        val opens = !swipe && index != null && contentRow(index, screen) != null
        if (match == null && point != null && !opens) {
            PointRisk.judge(screen, point.first, point.second, swipe)?.let {
                match = RiskMatch(it.category, it.strong)
                context = it.context
                name = preview(it.name, LABEL_PREVIEW_CHARS)
            }
        }
        // K89 (S2): an icon known only by its view id, and a tap on something inside a control that is the dangerous one.
        val touch = !swipe && (tool == "tap" || tool == "long_press")
        if (match == null && touch) {
            iconAt(screen, index, point)?.let { (m, id) ->
                match = m
                name = tr("Button without a name: $id", "이름 없는 버튼: $id")
            }
        }
        if (match == null && touch && index != null) {
            enclosing(screen, index)?.let { c ->
                val own = screen.fullLabels[c]
                val (m, around) = classify(tool, c, own, screen, touch = true)
                if (m != null) {
                    match = m
                    context = around
                    name = own?.takeIf { it.isNotBlank() }?.let { preview(it, LABEL_PREVIEW_CHARS) } ?: name
                }
            }
        }
        // K89 (S9): a row swiped aside places a call (the phone app) or removes the letter (mail).
        val rowSwipe = swipe && tool == "swipe" && point != null && sideways(args) && onRow(screen, point.first, point.second)
        if (rowSwipe) RiskGuard.rowSwipe(screen.packageName)?.let { if (match == null || match!!.category == RiskCategory.SEND) match = it }
        // The model's own declaration may only add risk (K20, K89); without one the keywords decide alone.
        // K35: the lock screen is never touched; a system switch (a switch in Settings, Wi-Fi, Bluetooth, Phone Link…)
        // always asks on a SECURITY card, whatever the keywords found.
        systemTouch(tool, index, label, screen, point)?.let { m ->
            if (match == null || match!!.category == RiskCategory.SEND || match!!.category == RiskCategory.CHANGE) match = m
        }
        val judgment = if (inlineRisk && RiskJudge.judges(tool, screen.packageName)) RiskJudge.fromArgs(args) else null
        val cat = RiskCombine.combine(match, judgment) ?: return null
        // Every category asks: a send, a payment, a call and (K20, audit finding 16) a deletion, whatever the user's
        // words, user_authorized, the settings switch or a routine's saved message say.
        val control = cardControl(tool, name, context, typed)
        // K89 (S7): who gets it and the text, not the button's name.
        if (cat == RiskCategory.SEND && context == null && RiskGuard.isMessengerPackage(screen.packageName)) {
            if (typed != null && args.bool("submit") == true) return Confirmation(cat, control, null, screenSend(screen, typed))
            if (touch && sendsMessage(screen, index, point)) return Confirmation(cat, control, null, screenSend(screen, ScreenSend.draft(screen)))
        }
        if (cat == RiskCategory.SEND && touch && context == null) {
            // Elsewhere («Опубликовать» under a comment field): the button, and the text that goes with it.
            ScreenSend.draft(screen)?.let { return Confirmation(cat, cardControl(tool, name, null, it), judgment?.effect) }
        }
        if (cat == RiskCategory.CALL && !rowSwipe) return Confirmation(cat, "${callLine(screen)}\n$control", judgment?.effect)
        return Confirmation(cat, control, judgment?.effect, sums = if (cat == RiskCategory.MONEY) sums(screen, index) else emptyList())
    }

    /** K94: the sums on the window of [index] (of the whole screen without one). */
    private fun sums(screen: CompressedScreen, index: Int?): List<String> {
        val window = index?.let { screen.elements[it]?.windowId }
        return RiskGuard.sums(screen.elements.entries.filter { (_, n) -> window == null || n.windowId == window }.mapNotNull { screen.fullLabels[it.key] })
    }

    /**
     * K94: what a chat's row or a video's card [index] is judged by ([RiskGuard.contentTitle]), its words told apart when
     * they are its children's; null when it is an ordinary control.
     */
    private fun contentRow(index: Int, screen: CompressedScreen): String? {
        val n = screen.elements[index] ?: return null
        if (n.editable) return null
        if (n.text.isNullOrBlank() && n.contentDescription.isNullOrBlank()) {
            fun words(of: UiNode): List<String> = of.children.filterNot { it.isActionable }
                .flatMap { c -> listOfNotNull(c.text?.takeIf { it.isNotBlank() } ?: c.contentDescription?.takeIf { it.isNotBlank() }) + words(c) }
            return RiskGuard.contentTitle(words(n).joinToString(" | "), screen.packageName)
        }
        return RiskGuard.contentTitle(screen.fullLabels[index], screen.packageName)
    }

    /** K89 (S7): whether the touch at [index] or [point] is on the messenger's own send button (labelled, by id or a bare icon). */
    private fun sendsMessage(screen: CompressedScreen, index: Int?, point: Pair<Int, Int>?): Boolean {
        val n = index?.let { screen.elements[it] }
        if (n != null && RiskGuard.messengerSend(screen.packageName, n.viewId, n.contentDescription, n.text)) return true
        if (point != null && PointRisk.messengerSendAt(screen, point.first, point.second)) return true
        return index == null || screen.fullLabels[index].isNullOrBlank()
    }

    /** K89 (S2): what the control without any label at [index] or under [point] does by its view id, and that id. */
    private fun iconAt(screen: CompressedScreen, index: Int?, point: Pair<Int, Int>?): Pair<RiskMatch, String>? {
        val nodes = listOfNotNull(index) + if (point == null) emptyList() else screen.elements.entries
            .filter { (_, n) -> (n.clickable || n.longClickable) && point.first >= n.bounds.left && point.first < n.bounds.right && point.second >= n.bounds.top && point.second < n.bounds.bottom }
            .sortedBy { (_, n) -> (n.bounds.right - n.bounds.left).toLong() * (n.bounds.bottom - n.bounds.top) }.take(1).map { it.key }
        return nodes.distinct().firstNotNullOfOrNull { i ->
            val n = screen.elements[i]
            if (n == null || n.editable || !screen.fullLabels[i].isNullOrBlank()) null
            else RiskGuard.iconRisk(screen.packageName, n.viewId)?.let { it to n.viewId.orEmpty().substringAfterLast('/') }
        }
    }

    /**
     * K89 (S2): the control a tap on [index] really presses when the element itself takes no clicks: its nearest clickable
     * ancestor, else the smallest clickable element around its centre. Null when it is clickable itself.
     */
    private fun enclosing(screen: CompressedScreen, index: Int): Int? {
        val n = screen.elements[index] ?: return null
        if (n.clickable || n.longClickable || n.editable) return null
        val controls = screen.elements.entries.filter { (i, c) -> i != index && (c.clickable || c.longClickable) && c.windowId == n.windowId && !c.editable }
        controls.filter { (_, c) -> c.path.size < n.path.size && n.path.subList(0, c.path.size) == c.path }.maxByOrNull { it.value.path.size }?.let { return it.key }
        val (x, y) = screen.tapPoint(index)
        return controls.filter { (_, c) -> !c.scrollable && x >= c.bounds.left && x < c.bounds.right && y >= c.bounds.top && y < c.bounds.bottom }
            .minByOrNull { (_, c) -> (c.bounds.right - c.bounds.left).toLong() * (c.bounds.bottom - c.bounds.top) }?.key
    }

    private fun sideways(args: JsonObject): Boolean {
        val dx = args.requireInt("x2") - args.requireInt("x1")
        val dy = args.requireInt("y2") - args.requireInt("y1")
        return kotlin.math.abs(dx) > kotlin.math.abs(dy)
    }

    /** Whether a list's row is at the point: something lower than a quarter of the screen that does not scroll itself. */
    private fun onRow(screen: CompressedScreen, x: Int, y: Int): Boolean = screen.elements.values.any { n ->
        !n.scrollable && x >= n.bounds.left && x < n.bounds.right && y >= n.bounds.top && y < n.bounds.bottom &&
            n.bounds.bottom - n.bounds.top <= screen.displayHeight / 4
    }

    /**
     * GOLOS K35: a touch on the lock screen is refused; a touch on a system switch is a strong SECURITY. The element is
     * [index]'s, or the smallest one under [point]; the elements within its bounds count too (a settings row's switch).
     */
    private fun systemTouch(tool: String, index: Int?, label: String?, screen: CompressedScreen, point: Pair<Int, Int>?): RiskMatch? {
        if (tool !in SYSTEM_TOUCH_TOOLS) return null
        val node = index?.let { screen.elements[it] } ?: point?.let { (x, y) ->
            screen.elements.values.filter { n -> x >= n.bounds.left && x < n.bounds.right && y >= n.bounds.top && y < n.bounds.bottom }
                .minByOrNull { n -> (n.bounds.right - n.bounds.left).toLong() * (n.bounds.bottom - n.bounds.top) }
        }
        val words = listOfNotNull(label, node?.text, node?.contentDescription).joinToString(" ")
        if (SystemSwitch.isLockScreen(screen.packageName, words, node?.viewId)) throw StepFail(SystemSwitch.LOCK_REFUSAL)
        if (tool == "swipe" || node == null && label == null) return null
        val inside = node?.let { n ->
            screen.elements.values.filter { o ->
                o !== n && o.bounds.left >= n.bounds.left && o.bounds.right <= n.bounds.right &&
                    o.bounds.top >= n.bounds.top && o.bounds.bottom <= n.bounds.bottom
            }
        }.orEmpty()
        return if (SystemSwitch.isSystemSwitch(screen.packageName, node, label, inside)) RiskMatch(RiskCategory.SECURITY, true) else null
    }

    /**
     * The number a call button would dial, for its card (K20): the dialer's number field, else the tel: number this
     * run opened, else a phone number shown on the screen. A USSD or MMI code (with * or #) is never dialled: such a
     * code can forward calls and the one-time codes in them to someone else.
     */
    private fun callLine(screen: CompressedScreen): String {
        val field = screen.elements.values.firstNotNullOfOrNull { n -> n.text?.trim()?.takeIf { n.editable && UriRisk.looksLikeNumber(it) } }
        val shown = screen.fullLabels.values.firstNotNullOfOrNull { it.trim().takeIf(UriRisk::looksLikeNumber) }
        val number = field ?: lastDialed ?: shown
        if (number != null && UriRisk.isServiceCode(number)) throw StepFail(UriRisk.SERVICE_CODE_REFUSAL)
        return number?.let { tr("Number: $it", "번호: $it") } ?: tr("The number is not shown on the screen", "화면에 번호가 보이지 않아요")
    }

    /** The number of the last tel: link this run opened (see [callLine]). */
    private var lastDialed: String? = null

    /** Asks; the live screen read after a yes (K89: the caller acts on what is there then), or null after a no. */
    private suspend fun confirmOnScreen(before: CompressedScreen, category: RiskCategory, summary: String): CompressedScreen? {
        val session = device.interruptions()
        if (!confirming.confirm(category, summary)) return null
        if (category == RiskCategory.SEND) sendsConfirmed++
        if (device.interruptions() != session) throw ScreenInterruptedException()
        val now = requireVisible(readNow(), freshCapture = true)
        if (now.packageName != before.packageName) throw StaleTarget(now)
        return now
    }

    /**
     * A generic affirmative ("확인", "OK", ...) says nothing by itself, so for a tap on one the
     * non-actionable text of the same window (the dialog's message) decides the category. The
     * second value is that context text when it was what decided, else null.
     */
    private fun classify(tool: String, index: Int?, label: String?, screen: CompressedScreen, touch: Boolean = false): Pair<RiskMatch?, String?> {
        // [touch]: a tap on a messenger's or mail app's send button, by view id, description or text (an icon with no
        // label too), is always a strong SEND.
        val node = index?.let { screen.elements[it] }
        val own = if (node != null && touch) {
            val title = if (label.isNullOrBlank()) null else contentRow(index, screen)
            RiskGuard.matchControl(title ?: label, screen.packageName, node.viewId, node.contentDescription, node.text)
                ?: RiskMatch(RiskCategory.MONEY, true).takeIf { title == null && node.clickable && pushes(node) && RiskGuard.namesSum(label) }
        } else {
            RiskGuard.match(label, screen.packageName)
        }
        if (tool == "type_text" || index == null || label == null) return own to null
        if (GENERIC_AFFIRMATIVES.none { it.equals(label.trim(), ignoreCase = true) }) return own?.let { it to null } ?: commit(tool, index, label, screen)
        val windowId = screen.elements[index]?.windowId ?: return own to null
        val context = screen.elements.entries
            .filter { (i, n) -> i != index && n.windowId == windowId && !n.isActionable }
            .mapNotNull { (i, _) -> screen.fullLabels[i] }
            .joinToString(" ")
        // The button's word goes along ("Allow" + "...wants to access your account"); the field-clear exemption
        // is for a button's own label only, never for a dialog's text.
        val fromContext = RiskGuard.match("$label $context", screen.packageName, allowFieldClear = false)
            ?: return own?.let { it to null } ?: commit(tool, index, label, screen)
        return fromContext to context
    }

    /**
     * K89 (S2): «Оформить», «Далее», «Готово» beside a total or a question about a deletion ([RiskGuard.commitContext]);
     * nothing in a wizard that shows neither.
     */
    private fun commit(tool: String, index: Int, label: String, screen: CompressedScreen): Pair<RiskMatch?, String?> {
        if (tool == "swipe" || !RiskGuard.isCommitLabel(label)) return null to null
        val window = screen.elements[index]?.windowId
        val around = screen.elements.entries.filter { (i, n) -> i != index && n.windowId == window && !n.editable }
        fun texts(of: List<Map.Entry<Int, UiNode>>) = of.mapNotNull { screen.fullLabels[it.key]?.takeIf(String::isNotBlank) }
        val plain = texts(around.filterNot { it.value.isActionable })
        // K94: a price counts too, but for a catalogue's cards that open a product; one in the button's own block always.
        val self = screen.elements.getValue(index)
        val priced = around.filterNot { (i, n) -> n.clickable && !n.checkable && !n.selected && screen.fullLabels[i]?.let(RiskGuard::isProductCard) == true }
        val reach = PointRisk.radiusPx(screen.density)
        val near = priced.filter { (_, n) ->
            self.path.size > 1 && n.path.size > 1 && n.path.dropLast(1) == self.path.dropLast(1) && !n.isActionable && n.path.size > 2 ||
                maxOf(self.bounds.top - n.bounds.bottom, n.bounds.top - self.bounds.bottom, 0) <= reach
        }
        val m = RiskGuard.commitContext(texts(around), plain, texts(priced), texts(near)) ?: return null to null
        return m to plain.joinToString(" ").ifBlank { texts(around).joinToString(" ") }
    }

    /** A real button by its class; a radio button or a switch only chooses. */
    private fun pushes(n: UiNode): Boolean = n.className?.let { c -> c.endsWith("Button") && CHOOSES.none { it in c } } == true

    /** Describes one touched control under the confirmation card's effect. */
    private fun cardControl(tool: String, name: String, context: String?, typed: String?): String {
        val dialog = context?.let { " — \"${preview(it, CONTEXT_PREVIEW_CHARS)}\"" }.orEmpty()
        val text = typed?.let { " — \"${fullText(it)}\"" }.orEmpty()
        return "$tool: $name$dialog$text"
    }

    // ---- batch --------------------------------------------------------------------------------

    private suspend fun batch(args: JsonObject, current: CompressedScreen): ToolResult {
        val actions = args["actions"] as? JsonArray ?: throw ArgException("actions must be an array")
        if (actions.isEmpty()) throw ArgException("actions is empty")
        // A gesture's coordinates refer to the initial screen. Reject a malformed batch before moving it.
        actions.forEachIndexed { i, action ->
            val step = action as? JsonObject ?: return@forEachIndexed
            if ((step["tool"] as? JsonPrimitive)?.content in TWO_FINGER_TOOLS) {
                if (i != 0) throw ArgException("a two-finger gesture must be the first step in a batch")
                checkGestureTarget(step["args"] as? JsonObject)
            }
        }
        val lines = ArrayList<String>()
        var working = current
        var finalScreen: CompressedScreen? = null
        // The last step that ran; the UI is settled after it before the next step and before the final read.
        var acted: String? = null
        for ((i, action) in actions.withIndex()) {
            val n = i + 1
            val obj = action as? JsonObject ?: throw ArgException("action $n must be an object")
            val tool = obj.requireStr("tool")
            var stepArgs = obj["args"] as? JsonObject ?: JsonObject(emptyMap())
            // The helper only sees the text tree. It cannot use the visual transform tools indirectly via batch.
            if (tool !in BATCH_TOOLS || (helperCall && tool in TWO_FINGER_TOOLS)) {
                lines += "$n. $tool: ERROR: not allowed in batch"
                break
            }
            try {
                val target = stepArgs.str("target")?.takeIf { it.isNotBlank() && stepArgs.int("index") == null }
                if (n >= 2 && interruptedSinceRead()) {
                    lines += "$n. $tool: STOPPED: $INTERRUPTED"
                    break
                }
                if (target != null) {
                    // A label on a screen the model has not seen yet: wait for it to appear, then act on it there.
                    // The first step looks on the live screen too: the model's screen may be seconds old, and the
                    // risk gate and the touch must see what is there now.
                    val start = if (n >= 2) refresh(afterTool = acted, baseline = working) else readNow()
                    val (seen, found) = awaitTarget(target, start, tool)
                    working = seen
                    if (found == null) {
                        val result = screenResult("", seen)
                        val reason = if (result.screen?.captureBlocked == true) "screen capture failed"
                            else "timed out waiting for \"$target\""
                        lines += "$n. $tool: STOPPED: $reason"
                        return result.copy(output = lines.joinToString("\n") + "\n\n" + result.output)
                    }
                    stepArgs = JsonObject(stepArgs + ("index" to JsonPrimitive(found)))
                } else if (n >= 2) {
                    val next = refresh(afterTool = acted, baseline = working)
                    refuseBank(tool, stepArgs.str("key"), next)
                    // A two-finger gesture can change what the app allows to be captured without changing the tree.
                    val fresh = if (tool in SCREEN_TOOLS) requireVisible(next, freshCapture = acted in TWO_FINGER_TOOLS) else next
                    val index = stepArgs.int("index")
                    if (index != null) {
                        // Indices refer to the screen the model saw; find that same element now.
                        val now = if (fresh.packageName == current.packageName) relocate(index, current, fresh) else null
                        if (now == null) {
                            lines += "$n. $tool: STOPPED: screen changed at step $n"
                            finalScreen = fresh
                            break
                        }
                        if (now != index) stepArgs = JsonObject(stepArgs + ("index" to JsonPrimitive(now)))
                    }
                    working = fresh
                }
                val result = runStep(tool, stepArgs, working, live = if (n >= 2 || target != null) working else null)
                if (result == null) {
                    lines += "$n. $tool: CANCELLED by user"
                    break
                }
                lines += "$n. $tool: $result"
                acted = tool
                actedOn?.let { working = it }
            } catch (e: ScreenInterruptedException) {
                lines += "$n. $tool: STOPPED: $INTERRUPTED"
                break
            } catch (e: WithheldScreen) {
                lines += "$n. $tool: STOPPED: nothing was done."
                return withheldResult(lines.joinToString("\n") + "\n\n# Screen\n", e.screen)
            } catch (e: StaleTarget) {
                lines += "$n. $tool: STOPPED: $STALE"
                finalScreen = e.fresh
                break
            } catch (e: ConfirmedGone) {
                lines += "$n. $tool: STOPPED: $CONFIRMED_GONE"
                finalScreen = e.fresh
                break
            } catch (e: ServiceUnavailableException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: ArgException) {
                lines += "$n. $tool: ERROR: invalid arguments: ${e.message}"
                break
            } catch (e: Exception) {
                lines += "$n. $tool: ERROR: ${e.message ?: e.toString()}"
                break
            }
        }
        return screenResult(lines.joinToString("\n"), finalScreen ?: refresh(afterTool = acted, baseline = working))
    }

    /**
     * The screen on which an element labelled [label] shows, and its index there: [first], else screens re-read
     * every [TARGET_POLL_MS] until [TARGET_WAIT_MS] has passed (a new screen still loading). When it never shows,
     * the last screen read and null.
     */
    private suspend fun awaitTarget(label: String, first: CompressedScreen, tool: String): Pair<CompressedScreen, Int?> {
        var screen = first
        var waited = 0L
        val session = seenInterruptions ?: device.interruptions()
        while (true) {
            if (device.interruptions() != session) throw ScreenInterruptedException()
            refuseBank(tool, null, screen)
            val index = findLabel(label, screen)
            if (index != null) {
                // Poll the tree locally. Check capture on the match, then use the index from that same tree.
                val visible = requireVisible(screen, freshCapture = true)
                val confirmedIndex = if (visible === screen) index else findLabel(label, visible)
                if (confirmedIndex != null) return visible to confirmedIndex
                screen = visible
            }
            if (waited >= TARGET_WAIT_MS) return screen to null
            delay(TARGET_POLL_MS)
            waited += TARGET_POLL_MS
            screen = readNow()
        }
    }

    /**
     * The index in [fresh] of the element [index] of [old]: same window, child path and label;
     * failing that, a label that names exactly one element on both screens. Null if it is gone.
     */
    private fun relocate(index: Int, old: CompressedScreen, fresh: CompressedScreen): Int? {
        val node = element(index, old)
        val label = old.fullLabels[index]
        fresh.elements.entries
            .firstOrNull { (i, n) -> n.windowId == node.windowId && n.path == node.path && fresh.fullLabels[i] == label }
            ?.let { return it.key }
        if (label.isNullOrBlank() || old.fullLabels.values.count { it == label } != 1) return null
        return fresh.fullLabels.entries.singleOrNull { it.value == label }?.key
    }

    // ---- non-step tools -----------------------------------------------------------------------

    private suspend fun listApps(query: String?): ToolResult {
        val apps = device.installedApps().filter {
            query.isNullOrBlank() || it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
        return ToolResult(apps.joinToString("\n") { "${it.label} (${it.packageName})" }, null, null, null)
    }

    private suspend fun screenshotTool(): ToolResult {
        if (!screenshots) return error("screenshots are off in settings (text only); use get_screen")
        val read = readNow()
        if (ownAppInFront(read)) return ownAppResult("OK\n\n# Screen\n", read)
        privateScreen(read)?.let { return privateResult("OK\n\n# Screen\n", read, it) }
        val (screen, shot) = checkedScreen(read, Capture.PLAIN)
        return ToolResult("OK\n\n# Screen\n${screen.text}", screen, shot, null)
    }

    /** Why [screen] may not go to the model ([screenPrivacy]), or null. */
    private suspend fun privateScreen(screen: CompressedScreen): String? {
        // K26: a banking or payment app's screen goes to no model, local or cloud, whatever the settings.
        if (isBankScreen(screen)) return bankNotice()
        val guard = screenPrivacy ?: return null
        val pkg = screen.packageName
        // K80: the gate sees the screen too (password and one-time-code screens never go to the computer).
        return guard.refusal(screen) { appLabel(pkg) }
    }

    /** The app's name as the launcher shows it, for the privacy card; its package when it has none. */
    private suspend fun appLabel(pkg: String?): String {
        if (pkg == null) return tr("this screen", "이 화면")
        val labels = appLabels ?: runCatching { device.installedApps().associate { it.packageName to it.label } }.getOrDefault(emptyMap()).also { appLabels = it }
        return labels[pkg] ?: pkg
    }

    private var appLabels: Map<String, String>? = null

    /** The launcher label of [pkg], or null when it has none or the apps could not be listed (not cached then). */
    private suspend fun launcherLabel(pkg: String): String? {
        appLabels?.let { return it[pkg] }
        val labels = try {
            device.installedApps().associate { it.packageName to it.label }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        appLabels = labels
        return labels[pkg]
    }

    /** Notices for apps whose screens this run keeps from the model (see [privateResult]), by package. */
    private val privateNotices = HashMap<String?, String>()

    /** In place of a screen the model may not get: the app's package and why; nothing of its content. */
    private fun privateResult(prefix: String, screen: CompressedScreen, notice: String): ToolResult {
        privateNotices[screen.packageName] = notice
        return withheldResult(prefix, screen)
    }

    // ---- results ------------------------------------------------------------------------------

    /**
     * Waits for the UI, then reads the screen. [afterTool] is the action just taken, if any: then the wait is the
     * settle after an action (see [DeviceController.settleAfterAction]), [baseline] being the screen it acted on.
     */
    private suspend fun refresh(afterTool: String? = null, baseline: CompressedScreen? = null): CompressedScreen {
        seenInterruptions = device.interruptions()
        watch = null
        val waitStart = System.nanoTime()
        var remaining = 0L
        val how = when (afterTool) {
            // Nothing acted (a plain read, or the user had the screen), or "wait" already waited.
            null, "wait" -> {
                device.waitForIdle()
                null
            }
            else -> if (Speculation.enabled) {
                val quick = device.settleQuick(baseline?.text, settleKind(afterTool, baseline))
                remaining = quick.remainingMs
                quick.how
            } else {
                device.settleAfterAction(baseline?.text, settleKind(afterTool, baseline))
            }
        }
        clock.settled(sinceMs(waitStart), how)
        val readStart = System.nanoTime()
        var screen = readTree()
        // K24 F3: right after a launch the tree may still be the status bar and shade (no package) or the app before
        // it; the launched app's own window comes a moment later. Read again until it is there, for a short while.
        val launched = launchedPackage
        if ((afterTool == "open_app" || afterTool == "open_route") && launched != null) {
            var looks = 0
            while (screen.packageName != launched && notYetLaunched(screen, baseline) && looks++ < LAUNCH_LOOKS) {
                delay(LAUNCH_POLL_MS)
                screen = readTree()
            }
        } else if (afterTool == "open_uri") {
            // K34 D8: a link opens an app the executor cannot name beforehand (sms:, tel:, a settings page). Read again
            // while the tree is still the status bar and shade, the system UI or the app before, for the same short while.
            var looks = 0
            while (notYetLaunched(screen, baseline) && looks++ < LAUNCH_LOOKS) {
                delay(LAUNCH_POLL_MS)
                screen = readTree()
            }
        }
        clock.read(sinceMs(readStart), screen.text.length)
        if (remaining > 0) watch = ScreenWatch(screen.text.hashCode(), remaining, ScreenJournal.fingerprint(screen))
        return screen
    }

    /** A screen read right after a launch that is not the launched app yet: no package, the system UI, or the app before. */
    private fun notYetLaunched(screen: CompressedScreen, baseline: CompressedScreen?): Boolean {
        val pkg = screen.packageName ?: return true
        return pkg == SYSTEM_UI || (baseline?.packageName != null && pkg == baseline.packageName)
    }

    /**
     * The live screen's [ScreenJournal.fingerprint] (digits left out), read without waiting and without touching
     * the interruption count; for the speculative watch, which ignores a ticking clock or a progress number.
     */
    suspend fun liveFingerprint(): Int = ScreenJournal.fingerprint(TreeCompressor.compress(device.snapshot()))

    private fun sinceMs(startNs: Long) = (System.nanoTime() - startNs) / 1_000_000

    /** Opening the app that is already in front changes little, so it settles like a tap. */
    private fun settleKind(tool: String, baseline: CompressedScreen?): SettleKind = when (tool) {
        "open_app", "open_route" ->
            if (launchedPackage != null && launchedPackage == baseline?.packageName) SettleKind.ACTION else SettleKind.APP
        "open_uri" -> SettleKind.LINK
        else -> SettleKind.ACTION
    }

    /** Reads the live screen now, without waiting (the model took seconds to answer; the UI has had its time). */
    private suspend fun readNow(): CompressedScreen {
        seenInterruptions = device.interruptions()
        val readStart = System.nanoTime()
        val screen = readTree()
        clock.read(sinceMs(readStart), screen.text.length)
        return screen
    }

    /** Reuse a checked read only while the complete tree, including window IDs and bounds, still matches. */
    private suspend fun readTree(): CompressedScreen {
        val tree = device.snapshot()
        val previous = lastRead
        if (previous != null && previous.session == seenInterruptions && !tree.truncated &&
            tree.packageName != null && tree.roots.isNotEmpty() && previous.tree == tree
        ) return previous.screen
        return ScreenRead(tree, seenInterruptions).also { lastRead = it }.screen
    }

    private suspend fun settled(head: String, afterTool: String? = null, baseline: CompressedScreen? = null): ToolResult =
        screenResult(head, refresh(afterTool, baseline))

    private suspend fun screenResult(head: String, screen: CompressedScreen): ToolResult {
        val prefix = if (head.isEmpty()) "# Screen\n" else "$head\n\n# Screen\n"
        if (ownAppInFront(screen)) return ownAppResult(prefix, screen)
        privateScreen(screen)?.let { return privateResult(prefix, screen, it) }
        return try {
            val (visible, image) = checkedScreen(screen, if (screenshots) Capture.MARKED else Capture.PROBE)
            ToolResult(prefix + visible.text, visible, image, null)
        } catch (e: WithheldScreen) {
            withheldResult(prefix, e.screen)
        }
    }

    /**
     * The screenshot that goes with every screen read (vision first): each listed element that can be acted on is
     * outlined and tagged with its number, so what the model sees matches the list it acts by.
     */
    private suspend fun markedScreenshot(screen: CompressedScreen): ByteArray? {
        val start = System.nanoTime()
        return device.markedScreenshot(marks(screen)).also { clock.shot(sinceMs(start)) }
    }

    /** The elements a marked screenshot tags: the actionable ones, or every listed one on a screen with none. */
    private fun marks(screen: CompressedScreen): List<ScreenMark> {
        val tagged = screen.elements.filterValues { it.isActionable }.ifEmpty { screen.elements }
        return tagged.entries.take(MAX_MARKS).map { (i, n) ->
            ScreenMark(i, (n.uncovered ?: n.bounds).clippedTo(screen.displayWidth, screen.displayHeight))
        }
    }

    private enum class Capture { PROBE, MARKED, PLAIN }

    /** A past success cannot authorize a new view in the same app. Each published image doubles as its check. */
    private suspend fun checkedScreen(
        screen: CompressedScreen, capture: Capture, retryFor: String? = null,
    ): Pair<CompressedScreen, ByteArray?> {
        val pkg = screen.packageName
        val read = lastRead
        read?.captureSucceeded = false
        if (protectedApps[pkg] == true) throw WithheldScreen(screen)
        val image = when (capture) {
            Capture.PROBE -> null
            Capture.MARKED -> markedScreenshot(screen)
            Capture.PLAIN -> device.screenshot()
        }
        val visible = if (capture == Capture.PROBE) device.canCaptureScreen() else image != null
        if (visible) {
            if (pkg != null) protectedApps[pkg] = false
            if (read?.screen === screen) read.captureSucceeded = true
            return screen to image
        }
        if (pkg == null) throw WithheldScreen(screen)
        val previouslyVisible = protectedApps.remove(pkg) == false
        if (retryFor != null) {
            if (pkg == retryFor) protectedApps[pkg] = true
            throw WithheldScreen(screen)
        }
        // Stop on the first failure in a previously visible app. A fresh read can recover or confirm the block.
        if (previouslyVisible) throw WithheldScreen(screen)
        delay(PROTECTED_RETRY_MS)
        // Do not pair a successful retry with labels from a window whose capture failed.
        return checkedScreen(readNow(), capture, retryFor = pkg)
    }

    private suspend fun requireVisible(screen: CompressedScreen, freshCapture: Boolean = false): CompressedScreen {
        val session = seenInterruptions ?: device.interruptions()
        if (session != device.interruptions()) throw ScreenInterruptedException()
        val read = lastRead
        if (!freshCapture && read?.screen === screen && read.captureSucceeded) return screen
        val (visible, _) = checkedScreen(screen, Capture.PROBE)
        if (session != device.interruptions()) throw ScreenInterruptedException()
        if (visible.packageName != screen.packageName) throw StaleTarget(visible)
        return visible
    }

    /**
     * GOLOS K54: [screen] is the read of GOLOS's own chat in front (its windows are never read, so the tree has no app
     * and only the status bar): true only for the read just made ([lastRead]), whose tree says so.
     */
    private fun ownAppInFront(screen: CompressedScreen): Boolean =
        screen.packageName == null && lastRead?.let { it.screen === screen && it.tree.ownAppInFront } == true

    /**
     * GOLOS K54 (D8): in place of GOLOS's own screen, which used to reach the model as «app: null» and the status bar
     * (or «capture failed, call get_screen again»), so a small model kept reading it: [OWN_APP], which says to open the
     * app the task is in. Nothing of the chat is in it; screen actions on it are refused like on a withheld screen.
     */
    private fun ownAppResult(prefix: String, screen: CompressedScreen): ToolResult {
        watch = null
        lastRead = null
        val text = "app: $OWN_APP_NAME\n$OWN_APP"
        val masked = CompressedScreen(
            text, emptyMap(), emptyMap(), null, emptyMap(),
            screen.displayWidth, screen.displayHeight, screen.density, captureBlocked = true,
        )
        return ToolResult(prefix + text, masked, null, null)
    }

    /** Journals and later tool calls get the same redacted screen and recovery instructions as the model. */
    private fun withheldResult(prefix: String, screen: CompressedScreen): ToolResult {
        watch = null
        lastRead = null
        // K54: a screen action aimed at GOLOS's own masked screen gets the same way out (open the app), not «look again».
        if (screen.captureBlocked && screen.packageName == null && screen.text.endsWith(OWN_APP)) {
            return ToolResult(prefix + screen.text, screen, null, null)
        }
        val notice = privateNotices[screen.packageName]
            ?: if (protectedApps[screen.packageName] == true) PROTECTED else CAPTURE_FAILED
        val text = "app: ${screen.packageName}\n$notice"
        val masked = CompressedScreen(
            text, emptyMap(), emptyMap(), screen.packageName, emptyMap(),
            screen.displayWidth, screen.displayHeight, screen.density, captureBlocked = true,
        )
        return ToolResult(prefix + text, masked, null, null)
    }

    private fun error(reason: String) = ToolResult("ERROR: $reason", null, null, null)

    private fun cancelled() = ToolResult("CANCELLED by user", null, null, null)

    private fun interruptedSinceRead(): Boolean = seenInterruptions.let { it != null && it != device.interruptions() }

    /** Nothing done: the screen the model aimed at may be gone; it gets the fresh screen to retry on. */
    private suspend fun interrupted(): ToolResult = screenResult("STOPPED: $INTERRUPTED Nothing more was done; use the screen below.", refresh())

    // ---- argument helpers ---------------------------------------------------------------------

    private fun parseArgs(json: String): JsonObject {
        if (json.isBlank()) return JsonObject(emptyMap())
        val element = try {
            Json.parseToJsonElement(json)
        } catch (e: Exception) {
            throw ArgException("bad JSON")
        }
        return element as? JsonObject ?: throw ArgException("arguments must be a JSON object")
    }

    companion object {
        /** At most this many tags on a marked screenshot; past it they hide the screen they label. */
        private const val MAX_MARKS = 120

        private const val PROTECTED_RETRY_MS = 400L
        private const val CAPTURE_FAILED = "Screen capture failed. Call get_screen to check again before acting."

        /** GOLOS K54: the «app:» line of GOLOS's own screen (see [OWN_APP]). */
        const val OWN_APP_NAME = "Lucirion Voice (this assistant itself)"

        /**
         * GOLOS K54 (D8): what the model gets when GOLOS's own chat is in front, in place of a screen it cannot read
         * (the tool protocol is English, like every other result).
         */
        const val OWN_APP =
            "OWN APP: Lucirion Voice, your own app, is on the screen; its screen is hidden from you and reading it again " +
                "shows nothing new. To do the task in another app, call open_app with that app's name now. Do not call " +
                "get_screen again before that."

        /**
         * In place of the screen of a banking or payment app (GOLOS K26, see [BankAppPolicy]): the line the user is
         * told (localized), and how the model goes on.
         */
        fun bankNotice(): String =
            "BANK APP: " + BankAppPolicy.userMessage() + "\nThis is a banking or payment app, so Lucirion Voice does not " +
                "operate it: its screen is not read and taps, typing, swipes and scrolling in it are refused. Opening " +
                "apps and links still works. Do not try other ways in. Finish now: tell the user the line above, and " +
                "give them whatever else they asked for that you could do."

        /** In place of the screen of an app that blocks screen capture. */
        const val PROTECTED =
            "PROTECTED APP: this app blocks screen capture (as banking, ticketing and payment apps do), so it is " +
                "not operated: its screen is not read and taps, typing and scrolling in it are refused. Do not try " +
                "other ways in. Finish now: tell the user this app protects its screen, so they need to do this " +
                "part in the app themselves, and give them whatever else they asked for that you could do."
        /** A typed text is shown whole on its card up to this many code points (K20); past it, "N more characters". */
        const val SEND_FULL_CHARS = 4000
        private const val CONTEXT_PREVIEW_CHARS = 80
        private const val LABEL_PREVIEW_CHARS = 120
        /** A field named as a password or PIN; "암호화폐" (crypto) is not one. */
        private val PASSWORD_FIELD = Regex(
            """비밀\s*번호|암호(?!화)|패스워드|(?<![a-z])(password|passcode|passwd|pwd|pin)(?![a-z])""",
        )
        private val SPOT_KEYS = listOf("index", "x", "y", "x1", "y1")
        private const val UNSEEN = "you have not seen the screen yet, so element numbers and positions are guesses; choose on the screen below."

        /** Whitespace collapsed to single spaces, trimmed, lower case (comparing sent text with the user's words). */
        private fun norm(s: String) = s.replace(Regex("\\s+"), " ").trim().lowercase()

        /** Delete verbs in the user's own words (normalized, see [norm]) that make a DELETE skippable ([userAskedDelete]). */
        private val DELETE_VERBS_CJK = listOf("삭제", "지워", "지우", "제거", "없애", "빼줘", "빼 줘", "削除", "删除", "刪除")
        private val DELETE_VERBS_EN = Regex("""(?<![a-z])(?:delete|remove|erase|clear)""")

        /** K34 D3: Russian delete verbs ("удали", "сотри", "убери", "очисти"). A deletion still always asks on its card. */
        private val DELETE_VERBS_RU = Regex("""(?<![а-яё])(?:удали(?:ть|те)?|сотри(?:те)?|стереть|убери(?:те)?|очисти(?:ть|те)?)(?![а-яё])""")

        /** A phone number as people write it inside a sentence: digits with spaces, dashes, dots or brackets between them. */
        private val NUMBER_TOKEN = Regex("""\+?[0-9][0-9 ().\-]*[0-9]""")

        /**
         * Whether [words] hold [number] written as one number: the same digits, or the same line with or without its
         * country code. Digits scattered over the message (a time, a count, a date) never add up to one.
         */
        private fun saysNumber(words: String, number: String): Boolean {
            val wanted = SmsTool.normalizeNumber(number) ?: return false
            return NUMBER_TOKEN.findAll(words).any { token ->
                SmsTool.normalizeNumber(token.value)?.let { ContactAdder.sameNumber(it, wanted) } == true
            }
        }

        /**
         * Whether [words] hold [name] (2+ letters) as a word of its own: not the tail of a longer word ("민수" in
         * "김민수"), nor the head of a longer Latin one ("min" in "minsu"). What follows a Korean name is a particle.
         */
        private fun saysName(words: String, name: String): Boolean {
            val wanted = norm(name)
            if (wanted.length < 2) return false
            val latinEnd = wanted.last().let { it in 'a'..'z' || it in '0'..'9' }
            var at = words.indexOf(wanted)
            while (at >= 0) {
                val before = words.getOrNull(at - 1)
                val after = words.getOrNull(at + wanted.length)
                val runsOn = latinEnd && after != null && (after in 'a'..'z' || after in '0'..'9')
                if (before?.isLetterOrDigit() != true && !runsOn) return true
                at = words.indexOf(wanted, at + 1)
            }
            return false
        }

        /** Phrases with a call word in them that ask about calls, or not to call, instead of asking to place one. */
        private val NOT_A_CALL = listOf(
            "전화번호", "전화 번호", "통화 기록", "통화기록", "통화 내역", "통화내역", "부재중", "전화 왔", "전화왔", "전화 온", "전화온",
            "전화하지", "전화 하지", "통화하지", "통화 하지", "전화했", "전화 했", "통화했", "통화 했", "전화받", "전화 받", "통화 녹음", "통화녹음",
            "電話番号", "着信", "电话号码", "電話號碼", "未接", "phone number", "call log", "call history", "missed call",
        )
        private val NOT_A_CALL_EN = Regex("""(?<![a-z])(?:don['’]?t|do not|never|did(?:n['’]?t)?)(?![a-z])[^.?!]*?(?<![a-z])call""")
        private val CALL_WORDS_CJK = listOf(
            "전화", "통화", "걸어줘", "걸어 줘", "걸어주", "걸어 주", "걸어봐", "걸어 봐", "電話", "かけて", "电话", "打给", "打給", "拨打", "撥打",
        )
        private val CALL_WORDS_EN = Regex("""(?<![a-z])(?:call|dial)(?![a-z])""")

        /** Asking to stop, remove or look at an alarm is not asking for a new one; these are taken out before the alarm words are looked for. */
        private val NOT_AN_ALARM = listOf(
            Regex("""알람[을은이도]?\s*(?:좀\s*|다\s*|모두\s*|전부\s*)*(?:꺼|끄|삭제|지워|지우|취소|해제|없애|몇|언제|있|확인|보여|알려)"""),
            Regex("""(?:アラーム|目覚まし)[をはが]?\s*(?:消|止|解除|キャンセル|削除|オフ)"""),
            Regex("""(?:关闭|取消|删除|關閉|刪除|停止)[^,.。，]{0,6}(?:闹钟|鬧鐘)"""),
            Regex("""(?<![a-z])(?:cancel|delete|remove|dismiss|turn off|disable|stop|snooze|next|what|when|which|any)(?![a-z])[a-z ]{0,20}alarm"""),
            Regex("""(?<![а-яё])(?:выключи|отключи|удали|убери|отмени|сними|сбрось|останови|какой|какие|когда|покажи|проверь|есть ли|во сколько|не)(?![а-яё])[а-яё ]{0,20}(?:будильник|буди)[а-яё]*"""),
            Regex("""будильник[а-яё]*\s+(?:выключи|отключи|удали|убери|отмени|сними)"""),
        )
        private val ALARM_WORDS_CJK = listOf("알람", "깨워", "모닝콜", "アラーム", "目覚まし", "起こして", "闹钟", "鬧鐘", "叫醒")
        private val ALARM_WORDS_EN = Regex("""(?<![a-z])(?:alarms?|wake)(?![a-z])""")

        /** K34 D3: "будильник", "разбуди меня", "подними меня в семь". */
        private val ALARM_WORDS_RU = Regex("""(?<![а-яё])(?:будильник[а-яё]*|разбуд(?:и|ите|ить)|подними(?:те)? меня)(?![а-яё])""")

        /** The same for a timer. */
        private val NOT_A_TIMER = listOf(
            Regex("""타이머[를은이도]?\s*(?:좀\s*|다\s*|모두\s*|전부\s*)*(?:꺼|끄|취소|중지|멈|정지|삭제|지워|지우|해제|없애|얼마|몇|확인)"""),
            Regex("""タイマー[をはが]?\s*(?:消|止|解除|キャンセル|削除|オフ)"""),
            Regex("""(?:关闭|取消|删除|關閉|刪除|停止|暂停|暫停)[^,.。，]{0,6}(?:计时|計時|定时)"""),
            Regex("""(?<![a-z])(?:cancel|delete|remove|dismiss|stop|pause|reset|turn off|how much|how long)(?![a-z])[a-z ]{0,20}timer"""),
            Regex("""(?<![а-яё])(?:выключи|отключи|останови|отмени|сбрось|удали|убери|поставь на паузу|сколько|не)(?![а-яё])[а-яё ]{0,20}(?:таймер[а-яё]*|засек[а-яё]*)"""),
        )
        private val TIMER_WORDS_CJK = listOf("타이머", "タイマー", "计时", "計時", "定时", "倒计时")
        private val TIMER_WORDS_EN = Regex("""(?<![a-z])(?:timers?|countdown)(?![a-z])""")

        /** K34 D3: "таймер", "засеки пять минут", "отсчёт". */
        private val TIMER_WORDS_RU = Regex("""(?<![а-яё])(?:таймер[а-яё]*|засеки(?:те)?|засечь|отсч[её]т[а-яё]*)(?![а-яё])""")

        private val SENSITIVE_FIELD = Regex(
            """카드\s*번호|주민\s*(등록)?\s*번호|보안\s*코드|외국인\s*등록\s*번호|(?<![a-z])(cvc|cvv|card[\s_-]*(number|no)|security[\s_-]*code|ssn)(?![a-z])""",
        )
        // K20: a browser's address bar is not a search field (see ADDRESS_BAR_IDS).
        private val SEARCH_MARKERS = listOf("검색", "찾기", "search", "query")
        private val CHOOSES = listOf("Radio", "Toggle", "Compound")
        private val SEARCH_APPS = setOf("com.google.android.apps.maps", "com.google.android.googlequicksearchbox")
        private val MESSAGE_FIELD = Regex("""сообщени|коммент|ответ|повідомлен|съобщени|отговор|message|comment|reply|mensaje|coment|responder|메시지|댓글|답장""")
        private val SEARCH_WORDS = Regex("""поиск|искать|найти|пошук|знайти|търс|search|find|buscar|검색|찾기""")
        private val ADDRESS_BAR_IDS = listOf("url_bar", "location_bar", "omnibox", "url_edit", "edit_url", "address_bar", "urlbar", "url_field")
        private const val MAX_WAIT_MS = 5000
        private const val DEFAULT_SWIPE_MS = 300

        /** Swipes shorter than this land as taps, and the risk gate judges them as taps. */
        private const val TAP_SLOP_PX = 24.0
        /**
         * A dialog button that only says yes: its risk is judged by the dialog's text instead ("Удалить фото?" + "ОК").
         * Korean, English, Russian, Ukrainian, Bulgarian and Spanish; matched whole, case ignored.
         */
        private val GENERIC_AFFIRMATIVES = listOf(
            "확인", "예", "네", "계속", "동의", "허용", "OK", "Yes", "Continue", "Confirm", "Done", "Accept", "Allow",
            // ru (also the Cyrillic "ОК")
            "ОК", "Да", "Подтвердить", "Продолжить", "Готово", "Принять", "Разрешить",
            // uk
            "Так", "Підтвердити", "Продовжити", "Прийняти", "Дозволити",
            // bg
            "Потвърди", "Потвърждавам", "Продължи", "Приемам", "Разреши",
            // es
            "Aceptar", "Confirmar", "Sí", "Continuar", "Permitir",
        )
        private const val INTERRUPTED = "the user used voice input, so the screen may have changed and element numbers are stale."
        private val DIRECTIONS = setOf("up", "down", "left", "right")
        private val KEYS = mapOf(
            "back" to GlobalAction.BACK,
            "home" to GlobalAction.HOME,
            "recents" to GlobalAction.RECENTS,
            "notifications" to GlobalAction.NOTIFICATIONS,
            "quick_settings" to GlobalAction.QUICK_SETTINGS,
        )
        private const val ANSWER_REFUSAL =
            "a ringing call is taken only when the user asks for it in their own words, and they did not. Nothing was done. " +
                "Do not try another way; tell the user who is calling and that they can say «возьми трубку»."
        private const val CONFIRMED_GONE =
            "the screen changed while the user was deciding: the button, the message or the open chat is no longer the one " +
                "on the card, so nothing was done. Tell the user that it was not done and why; ask again before another try."
        private const val STALE = "the screen changed since you read it, so element numbers are stale; choose again on the screen below."
        private val TWO_FINGER_TOOLS = setOf("rotate", "two_finger_swipe")
        private val COORDINATE_GESTURES = setOf("swipe", "pinch") + TWO_FINGER_TOOLS
        private val SCREEN_TOOLS = setOf("tap", "long_press", "type_text", "scroll", "batch") + COORDINATE_GESTURES
        /** Tools that act on or read the phone screen; their results carry deviceTool=true. */
        val DEVICE_TOOLS: Set<String> = setOf(
            "tap", "long_press", "type_text", "scroll", "swipe", "pinch", "rotate", "two_finger_swipe", "press_key", "open_app", "open_uri", "batch",
            "get_screen", "screenshot", "wait", "open_route",
        )
        /** How long a batch step's target label may take to appear, and how often the screen is re-read. */
        /** How often a launch looks again for the launched app's window in the tree (K24 F3), and at most how many times (~2.4 s). */
        const val LAUNCH_POLL_MS = 150L
        const val LAUNCH_LOOKS = 16
        private const val SYSTEM_UI = "com.android.systemui"

        /** The touches judged for the lock screen and system switches (K35); a batch's steps come through here as these. */
        private val SYSTEM_TOUCH_TOOLS = setOf("tap", "long_press", "swipe")

        const val TARGET_WAIT_MS = 3000L
        private const val HANDSET_LOOKS = 10
        private const val HANDSET_WAIT_MS = 200L
        const val TARGET_POLL_MS = 150L

        /**
         * The element labelled [label] on [screen]: an exact label (ignoring case and spacing) before one that
         * contains it, an actionable element before plain text, the first in reading order. Null if none.
         */
        fun findLabel(label: String, screen: CompressedScreen): Int? {
            val want = squash(label)
            if (want.isEmpty()) return null
            val hits = screen.fullLabels.entries.filter { squash(it.value).contains(want) }
            return hits.sortedWith(
                compareBy<Map.Entry<Int, String>>(
                    { squash(it.value) != want },
                    { screen.elements[it.key]?.isActionable != true },
                ),
            ).firstOrNull()?.key
        }

        private fun squash(t: String) = t.lowercase().replace(Regex("\\s+"), "")

        private val BATCH_TOOLS = setOf(
            "tap", "long_press", "type_text", "scroll", "swipe", "pinch", "rotate", "two_finger_swipe", "press_key", "open_app", "open_uri", "wait",
        )
    }
}

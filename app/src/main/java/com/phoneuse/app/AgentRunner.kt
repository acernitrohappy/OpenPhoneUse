package com.phoneuse.app

import com.phoneuse.i18n.tr
import android.content.Context
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.AgentLoop
import com.phoneuse.agent.TaskReply
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.SteeringQueue
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.ToolRegistry
import com.phoneuse.privacy.CloudModel
import com.phoneuse.privacy.CloudBudget
import com.phoneuse.privacy.HybridBrain
import com.phoneuse.privacy.RunPlace
import com.phoneuse.privacy.ModelSwitch
import com.phoneuse.privacy.CloudScreenGuard
import com.phoneuse.privacy.PrivacyGuard
import com.phoneuse.privacy.PrivacyPolicy
import com.phoneuse.BuildConfig
import com.phoneuse.agent.AgentPrompt
import com.phoneuse.agent.RoutineAccess
import com.phoneuse.routine.RoutineRun
import com.phoneuse.routine.RoutineSystem
import com.phoneuse.chat.ConversationSearch
import com.phoneuse.connectors.Connectors
import com.phoneuse.chat.ForgottenMemory
import com.phoneuse.chat.MemoryRef
import com.phoneuse.memory.AppTipStore
import com.phoneuse.memory.AppTips
import com.phoneuse.memory.MemoryRanker
import com.phoneuse.memory.MemoryStore
import com.phoneuse.cards.CardSpec
import com.phoneuse.cards.ResultsCard
import com.phoneuse.cards.SourceLink
import com.phoneuse.chat.ReplyExtras
import com.phoneuse.usage.RequestKind
import com.phoneuse.usage.UsageStore
import java.util.concurrent.atomic.AtomicInteger
import com.phoneuse.chat.Attachment
import com.phoneuse.chat.ChatRepository
import com.phoneuse.chat.HistoryBuilder
import com.phoneuse.chat.ImageBudget
import com.phoneuse.chat.MessageRole
import com.phoneuse.chat.StepLog
import com.phoneuse.files.AndroidExifReader
import com.phoneuse.files.AttachmentStore
import com.phoneuse.files.FileTools
import com.phoneuse.model.CallMarkers
import com.phoneuse.model.WebSearch
import com.phoneuse.model.ModelAuth
import com.phoneuse.model.ModelException
import com.phoneuse.phone.AndroidMessaging
import com.phoneuse.phone.AndroidPhone
import com.phoneuse.phone.RunTrigger
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.OpenAiResponsesClient
import com.phoneuse.service.PhoneUseAccessibilityService
import com.phoneuse.ui.MainActivity
import com.phoneuse.voice.AndroidConfirmVoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.cancelAndJoin
import com.phoneuse.notify.NeedsOk
import com.phoneuse.notify.Notifier
import com.phoneuse.notify.UpdateThrottle
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Where a message came from. ASSIST (side-button sheet) looks at the screen first and shows the overlay from the start.
 * CARD is a result-card button: its text was not written by the user, so it never counts as user authorization to send.
 * ROUTINE is a routine that fired by itself: like CARD, it sends only after the confirm card (every send asks); it
 * never pulls the user back into the app.
 */
enum class Source {
    APP, ASSIST, CARD, ROUTINE;

    /** Who started a run with [text], for writes confirmed on a card (ConfirmGate). */
    fun trigger(text: String, suggested: Boolean = false): RunTrigger = if (suggested) RunTrigger.Other else when (this) {
        APP -> RunTrigger.Typed
        CARD -> RunTrigger.CardButton(text)
        ASSIST, ROUTINE -> RunTrigger.Other
    }

    /** The attachments a message from this source may carry: none for a card button or a routine. */
    fun allowed(attachments: List<Attachment>): List<Attachment> = if (this == CARD || this == ROUTINE) emptyList() else attachments

    /**
     * Whether the user message itself carries text the user did not write: a routine quoting a notification or
     * an event, a side-button suggestion written from the screen, or attachments. The conversation is
     * flagged together with that message, so a run that ends early still leaves it tainted.
     */
    fun messageIsThirdParty(routine: RoutineRun?, suggested: Boolean, attachments: List<Attachment>): Boolean =
        routine?.thirdParty == true || suggested || allowed(attachments).isNotEmpty()

    /** Whether runs from this source get the conversation's history; a routine run starts from its prompt alone. */
    fun usesHistory(): Boolean = this != ROUTINE

    /** The history taint a run from this source carries, given the conversation's third-party flag. */
    fun historyTainted(conversationFlag: Boolean): Boolean = usesHistory() && conversationFlag

    /**
     * Whether what the user wrote counts as their own request in a run from this source (user_authorized, and the
     * deterministic "the user asked for this call / alarm / timer / contact" checks). Never for a card button or a
     * routine: nobody wrote those words just now. A SEND asks either way (ConfirmPolicy).
     */
    fun trustsUserAuthorized(): Boolean = when (this) {
        CARD, ROUTINE -> false
        APP, ASSIST -> true
    }
}

/**
 * Runs one message of a conversation at a time and stores the user message plus one assistant reply.
 * The overlay (and touch blocking) only comes up once the agent is about to touch the device, or from the
 * start for [Source.ASSIST]; once up, it is always cleaned up.
 */
class AgentRunner(
    private val context: Context,
    private val settings: SettingsStore,
    private val http: OkHttpClient,
    private val chats: ChatRepository,
    private val uiVisible: StateFlow<Boolean>,
    private val usage: UsageStore,
    private val memories: MemoryStore,
    private val tips: AppTipStore,
    private val conversationSearch: ConversationSearch,
    /** Connected MCP servers and Google; their tools are added to each run. */
    private val connectors: Connectors? = null,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> Log.e(TAG, "uncaught runner error: ${e.javaClass.simpleName}") },
    )
    private val runSlot = RunSlot()

    /** GOLOS K47: when the current task started, as its mark for the crash journal says ([com.phoneuse.crash.AppExits]). */
    @Volatile private var markedAt = 0L
    val running: StateFlow<Boolean> = runSlot.running

    private val _activeConversation = MutableStateFlow<Long?>(null)

    /** The conversation of the current run, or of the last run once it ended. */
    val activeConversation: StateFlow<Long?> = _activeConversation.asStateFlow()

    private val _streamingText = MutableStateFlow("")

    // The current turn's text as received; [streamingText] shows it without citation marks.
    private var rawStream = ""

    /** The current model turn's reply text while it streams; empty between turns and once the reply is saved. */
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    private val _liveSteps = MutableStateFlow<List<StepLog>>(emptyList())

    /** The current run's step lines so far; cleared together with [streamingText] once the reply is saved. */
    val liveSteps: StateFlow<List<StepLog>> = _liveSteps.asStateFlow()

    private val _liveSearches = MutableStateFlow(0)

    /** Web searches the current run has made so far ("웹 n곳 확인"); reset with [streamingText]. */
    val liveSearches: StateFlow<Int> = _liveSearches.asStateFlow()

    private val _currentTask = MutableStateFlow("")

    /** The message of the current run, or of the last run once it ended (the home-screen task widget's title). */
    val currentTask: StateFlow<String> = _currentTask.asStateFlow()

    private val _queuedInstructions = MutableStateFlow<List<String>>(emptyList())

    /**
     * GOLOS K46: instructions the user sent while the run works that the model has not taken yet (the composer's
     * «В очереди: …» chip). Empty once they reach the model's next step, and at the end of every run.
     */
    val queuedInstructions: StateFlow<List<String>> = _queuedInstructions.asStateFlow()

    private val _undelivered = MutableStateFlow<UndeliveredInstructions?>(null)

    /**
     * GOLOS K46: instructions of the last run that never reached the model (it finished, failed or was stopped first).
     * Kept until the user sends them as a new task or closes the notice: they never vanish silently.
     */
    val undelivered: StateFlow<UndeliveredInstructions?> = _undelivered.asStateFlow()

    /** The user closed «Указание не успело дойти» (or sent it as a new task). */
    fun dismissUndelivered() {
        _undelivered.value = null
    }

    /** K46: what a closed queue of this run left (the hybrid brain's local part); added to the end's notice. */
    private val carried = ArrayList<String>()

    /** Settings "방해하지 않는 시간", kept current; result notifications inside it arrive silently. */
    @Volatile private var quietHours = QuietHours()

    private fun quietNow(): Boolean = quietHours.contains(java.time.LocalTime.now().let { it.hour * 60 + it.minute })

    /** Cards for the chat screen; requests go here until the overlay comes up. */
    val chatGate = ChatUserGate { _activeConversation.value }
    private val attachmentStore = AttachmentStore(context)

    /** Where the current (or last) run came from; a routine's questions are announced even with the app open. */
    @Volatile private var runSource: Source? = null

    /** The screen-on lock of a run that uses the device. */
    private val awake = ScreenAwake(context)

    init {
        scope.launch {
            try {
                settings.quietHours.collect { quietHours = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "reading quiet hours failed", e)
            }
        }
        // A card left from a previous process can no longer be answered.
        guarded("needs-ok cleanup") { Notifier.cancelNeedsOk(context) }
        // K99: nor does its task run any more, though its notification went on counting the seconds.
        guarded("progress cleanup") { Notifier.cancelProgress(context) }
        scope.launch { announceCards() }
        // The screen stays on from a run's first use of the device (engage) to the run's end; chat-only runs
        // never hold it.
        scope.launch { running.collect { if (!it) awake.release() } }
    }

    /**
     * A card waiting in the chat while the app is not in front (or any card of a routine run, which nobody may be
     * watching) becomes a "needs your OK" notification; it goes away once the card is answered or given up.
     */
    private suspend fun announceCards() {
        var shown: Long? = null
        combine(chatGate.card, uiVisible) { card, visible -> card to visible }.collect { (card, visible) ->
            try {
                if (card == null) {
                    if (shown != null) Notifier.cancelNeedsOk(context)
                    shown = null
                } else if (card.id != shown && (!visible || runSource == Source.ROUTINE)) {
                    val id = _activeConversation.value
                    val title = id?.let { c -> chats.conversations().first().firstOrNull { it.id == c }?.title }
                    if (Notifier.needsOk(context, card, id, title, quietNow())) shown = card.id
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "needs-ok notification failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * A "needs your OK" notification's button: answers the waiting card through the same [ChatUserGate.answer] as
     * the card's own buttons, only when it is still the card the notification showed and the button may answer it
     * ([NeedsOk.answer]). False when nothing was answered.
     */
    fun answerFromNotification(key: String, button: NeedsOk.Button): Boolean {
        val card = chatGate.card.value ?: return false
        val answer = NeedsOk.answer(card, key, button) ?: return false
        chatGate.answer(card.id, answer)
        return true
    }

    /** Model calls of the last run that ended (GOLOS K43: 0 when the code did a simple request without the model). */
    @Volatile var lastModelCalls: Int = -1
        private set

    @Volatile private var job: Job? = null
    @Volatile private var finishing = false
    @Volatile private var steering: SteeringQueue? = null
    @Volatile private var session: OverlaySession? = null
    @Volatile private var steps: MutableList<StepLog>? = null

    /**
     * Sends [text] to [conversationId], or to a new conversation titled with its first 30 characters when null.
     * Returns true only when a run was actually launched. [attachments] go with the user message (never for
     * [Source.CARD]). [suggested]: [text] is a side-button suggestion the model wrote from the screen, so it is
     * never taken as the user's authorization to send (like a card button).
     */
    fun send(
        conversationId: Long?,
        text: String,
        source: Source,
        attachments: List<Attachment> = emptyList(),
        routine: RoutineRun? = null,
        suggested: Boolean = false,
        /** No "already running" toast: a routine firing in the background defers its run by itself. */
        quiet: Boolean = source == Source.ROUTINE,
    ): Boolean {
        if (source == Source.ASSIST && PhoneUseAccessibilityService.instance?.overlay == null) {
            if (!quiet) refuse(if (running.value) tr("Already running", "이미 실행 중이에요") else noService(), Source.ASSIST)
            return false
        }
        val files = source.allowed(attachments)
        var overlay: OverlaySession? = null
        // Atomic: the slot is taken and the job published together, and an older run's completion frees the slot
        // only for its own job, so it can never free (or reset) this run while it is starting.
        val launched = runSlot.claim {
            finishing = false
            runSource = source
            _currentTask.value = text.trim()
            val o = OverlaySession(onStop = { stop() }, onSteer = { steer(it) })
            overlay = o
            session = o
            // Lazy: the job is published before it can run, so stop() can never miss it.
            scope.launch(start = CoroutineStart.LAZY) { run(conversationId, text, source, o, files, routine, suggested) }
                .also { job = it }
        }
        if (launched == null) {
            if (!quiet) refuse(tr("Already running", "이미 실행 중이에요"), source)
            return false
        }
        // A new run silences a reply still being read aloud (not a refused one, e.g. a routine firing while busy).
        ReadAloud.stop()
        val started = overlay!!
        // The run's end, or a job cancelled before its body ever ran: reset state, release the overlay, free the slot.
        launched.invokeOnCompletion {
            runSlot.release(launched) {
                started.releaseNow()
                rawStream = ""
                _streamingText.value = ""
                _liveSteps.value = emptyList()
                _liveSearches.value = 0
            }
        }
        launched.start()
        return true
    }

    fun stop() {
        job?.cancel()
        // K86: the Stop button ends a demonstration being recorded too («смотри и запомни»).
        com.phoneuse.agent.skills.PathDemo.halt()
    }

    /** Stops the run and waits until it has ended: its reply, memories and tips are written (or dropped) by then. */
    suspend fun stopAndWait() {
        job?.cancelAndJoin()
    }

    fun steer(text: String): Boolean {
        if (finishing || job?.isActive != true) return false
        // K93: «стоп», «замолчи» to a running task end it; they are never an instruction for the model.
        if (com.phoneuse.voice.conversation.ConversationWords.stopsNow(text)) {
            stop()
            return true
        }
        val queue = steering ?: return false
        if (!queue.post(text)) return false
        steps?.let { publishStep(it, tr("Me: $text", "나: $text")) }
        session?.addLine(tr("Me: $text", "나: $text"))
        return true
    }

    private suspend fun run(
        conversationId: Long?,
        text: String,
        source: Source,
        overlay: OverlaySession,
        attachments: List<Attachment> = emptyList(),
        routine: RoutineRun? = null,
        suggested: Boolean = false,
    ) {
        // The run's state lives in [RunState] and its body in [runBody]: the end below stays in a small method.
        // A Stop used to abort the process here (ART: 'divide by zero' with a pending JobCancellationException)
        // while this cleanup sat at the end of the very large body, so nothing was saved, the chat never came
        // back and the running-task notification stayed.
        // GOLOS K47: a mark of the running task; found at the next start, it says this task was cut by the process's death.
        markedAt = System.currentTimeMillis()
        com.phoneuse.crash.AppExits.markRun(context, markedAt, null)
        val first = RunState()
        first.speed = SpeedRun.begin(context) // K62: the task's time profile
        // GOLOS K42: the run whose result ends the task: [first], or the cloud run the owner said yes to.
        var st = first
        try {
            runBody(first, conversationId, text, source, overlay, attachments, routine, suggested)
            hybridCloudRun(first, text, source, overlay, attachments, routine, suggested)?.let { st = it }
        } finally {
            st.watcher?.cancel()
            val runJob = currentCoroutineContext().job
            val end = st
            withContext(NonCancellable) {
                // K42: the tokens the cloud provider reported, for Settings › Cloud.
                for (r in setOf(first, end)) if (r.place == RunPlace.CLOUD) guarded("cloud tokens") { settings.addCloudTokens(r.tokens.get()) }
                // K62: the profile of the task (numbers only), whoever ran it.
                SpeedRun.end(settings, first.speed, SpeedRun.route(end.loop?.quick == true, end.place), end.cancelled, text)
                // The run slot is freed by the job's completion (RunSlot, see send()), never here.
                endRun(
                    EndOfRun(
                        overlay, end.progress, end.conversation, end.reply, end.sources, end.searchCount(),
                        end.usedMemories, end.remembered.toList(), end.forgotten.toList(), end.runSteps.toList(), end.runCards.toList(),
                        end.runExecutor?.thirdPartySeen == true, end.cancelled, source, end.learned, end.tipsOn, end.modelCalls.get(),
                        end.deviceUsed, end.stayInApp, end.outcome, end.runTitle, routine, end.serviceLost.get(), end.failureCode, end.notice,
                        end.brainFix,
                    ),
                    runJob,
                )
            }
        }
    }

    private suspend fun runBody(
        st: RunState,
        conversationId: Long?,
        text: String,
        source: Source,
        overlay: OverlaySession,
        attachments: List<Attachment>,
        routine: RoutineRun?,
        suggested: Boolean,
        /** GOLOS K42: the cloud provider of the one task the owner said yes to (the hybrid brain); null = as Settings say. */
        forced: HybridCloud.Offer? = null,
    ) {
        st.runJob = currentCoroutineContext()[Job]
        // Read once: getters in this very large method trip a D8 register bug (VerifyError on device).
        val msg = RunMessages(noService = noService())

        // Shows the overlay; from then on, losing the accessibility service cancels the run as a failure.
        suspend fun engage(): Boolean {
            if (overlay.active) return true
            val id = st.conversation ?: return false
            if (!overlay.engage(id, tr("Start: $text", "시작: $text"))) return false
            // A routine never turns the screen on by itself (it may fire at 3 a.m.); it only keeps a lit one on.
            awake.hold(wakeUp = source != Source.ROUTINE)
            st.watcher = scope.launch {
                PhoneUseAccessibilityService.connected.first { !it }
                st.serviceLost.set(true)
                st.runJob?.cancel()
            }
            return true
        }

        try {
            // The provider is chosen first: it decides which conversation this run continues (K09, ModelSwitch).
            // GOLOS K37: the paired computer when it answers now, else the settings' own backend (with a line why).
            // GOLOS K43: a simple request of the user's own is done without the model; the computer is then not waited for.
            val quickOn = QuickRun.allowed(settings.quickCommands.first(), source, suggested, attachments.size, routine != null, forced != null)
            // K85: with no own backend (brain «Мой компьютер» with only GOLOS PC paired) a quick request still needs one to run
            // the loop: then the computer is asked as usual, else «сколько памяти» failed with «модель не настроена».
            // K86: no brain at all: the user's own words still go through the quick ways, the skills and the saved paths on a
            // stand-in that is never called (anything that needs a model ends with the honest reason, see AgentLoop's noModel).
            val backend = forced?.backend ?: resolveBackend().let { own -> if (own != null && QuickRun.likely(quickOn, text)) own else pcOrOwn(st, own) }
                ?: NoModelBackend.stub(quickOn)
            val pcNotice = st.notice
            // Privacy (K08): a cloud provider only with "Allow the cloud model" on, and never for a routine whose
            // prompt quotes a notification or a calendar event. Nothing goes to the model before this is checked.
            // K42: the owner's "yes" for this one task allows it, never the switch itself.
            val refusal = if (backend == null) null else PrivacyPolicy.refusal(backend.mode, forced != null || settings.cloudAllowed.first(), routine?.thirdParty == true)
            val onPhone = backend != null && PrivacyPolicy.isLocal(backend.mode)
            // K09: a conversation that ran on the local model goes on with a cloud model only as a new one (no history).
            // GOLOS K81: so does one that went to the paired computer; the computer itself goes on with it.
            val start = ModelSwitch.start(
                chats, conversationId, cloud = backend != null && refusal == null && !onPhone, usesHistory = source.usesHistory(),
                title = Attachment.title(text, attachments, TITLE_CHARS), computer = backend is PcBackend,
            )
            if (start.left != null) st.notice = start.notice
            if (pcNotice != null) st.notice = PcBrain.join(pcNotice, st.notice) // K37: why not the computer, kept too
            notePlace(st, backend, refusal, forced) // K42: where the task runs, on its result
            val firstId = start.conversationId
            st.conversation = firstId
            _activeConversation.value = firstId
            // One image budget per request: this message's photos first, then the newest earlier ones
            // (re-read from app storage).
            val budget = ImageBudget()
            val message = withContext(Dispatchers.IO) {
                HistoryBuilder.userItem(text, attachments, withContent = true, loadImage = budget.load(attachmentStore::loadImage))
            }
            // A routine run starts only from its saved prompt; earlier runs stay in the chat for display.
            val history = if (!source.usesHistory()) {
                emptyList()
            } else {
                withContext(Dispatchers.IO) {
                    HistoryBuilder.build(chats.messages(firstId).first(), loadImage = budget.load(attachmentStore::loadImage))
                }
            }
            // A conversation deleted meanwhile (retention, another screen): the run moves to a new one.
            val id = storeUserMessage(firstId, text, attachments, source.messageIsThirdParty(routine, suggested, attachments))
            st.conversation = id
            if (onPhone) ModelSwitch.ranLocal(chats, id)
            if (backend is PcBackend) ModelSwitch.ranOnComputer(chats, id) // K81: its history never goes to a cloud
            if (source == Source.ASSIST && !engage()) {
                st.reply = TaskReply.failure(msg.noService)
                refuse(msg.noService, source)
                return
            }
            // GOLOS K57: «кто мне написал сегодня», «что в вотсапе»: from the message journal, no model and no screen. Names and
            // texts of others are in the reply: the conversation reads as third-party and stays on the phone (ModelSwitch).
            if (quickOn && !com.phoneuse.voice.headset.LockedHandsFree.isActive) {
                val journalAnswer = com.phoneuse.agent.intent.Utterance.resolve(text).takeIf { !it.ask }?.phrase.let { heard ->
                    com.phoneuse.digest.JournalQuickRun.reply(context, heard ?: text) ?: com.phoneuse.agent.LastAnswer.reply(heard ?: text) // K93: «повтори»
                }
                if (journalAnswer != null) {
                    finishing = true
                    chats.markThirdPartySeen(id)
                    ModelSwitch.ranLocal(chats, id)
                    st.reply = TaskReply.text(TaskStatus.COMPLETED, journalAnswer)
                    st.outcome = RunOutcome.FINISHED
                    st.notice = QuickRun.notice(st.notice, st.placeLine)
                    overlay.update(AgentEvent.Finished(journalAnswer, false, TaskStatus.COMPLETED))
                    return
                }
            }

            if (backend == null) {
                finishing = true
                val why = notReady(st, pcNotice) // GOLOS K39: the reason, not always "sign in"
                st.reply = TaskReply.failure(why)
                overlay.update(AgentEvent.Failed(why))
                return
            }
            if (refusal != null) {
                finishing = true
                st.reply = TaskReply.failure(refusal)
                overlay.update(AgentEvent.Failed(refusal))
                return
            }
            val runIsLocal: suspend () -> Boolean = { onPhone }
            // Memory for this message: the prompt's "기억" block, and the chips of the ones that match it.
            val memoryOn = settings.memoryEnabled.first()
            // GOLOS K40: a headset-button request on a locked phone gets no memories at all (whoever holds the headset).
            val lockedHandsFree = com.phoneuse.voice.headset.LockedHandsFree.isActive
            val policy = RunMemoryPolicy.of(memoryOn && !lockedHandsFree, settings.autoRemember.first() && !lockedHandsFree, source, onPhone)
            st.tipsOn = policy.appTips
            // A cloud model gets no memories in its prompt: it asks for them with recall, behind the privacy card.
            val chosen = if (policy.inject && onPhone) {
                try {
                    // A secret saved before the memory filter existed never reaches the model.
                    MemoryRanker.top(text, memories.candidates(text).filter { com.phoneuse.memory.MemorySecrets.refusal(it.text) == null })
                } catch (e: Exception) {
                    Log.e(TAG, "reading memories failed: ${e.javaClass.simpleName}")
                    emptyList()
                }
            } else {
                emptyList()
            }
            st.usedMemories = chosen.filter { it.score > 0 }.map { MemoryRef(it.memory.id, it.memory.text) }
            val personalization = settings.personalization.first()
            // The instructions stay the same from message to message (prompt cache); the matching memories
            // go in a developer message just before this one.
            // Built from settings only (not from where the message came from): a card run's instructions and
            // tools match a typed run's, and remember is refused there instead. Toggling memory, web search
            // or a connector failing still changes them, and costs that message its cache hit.
            val instructions = LocalAgentPath.instructions(personalization, policy, settings.webSearch.first())
            val memoryNote = AgentPrompt.memoryNote(chosen, policy.inject)
            val title = chats.conversations().first().firstOrNull { it.id == id }?.title
            st.runTitle = title
            st.progress = watchProgress(id, title ?: text)
            // K46: the chip follows the queue; a local part's leftovers (the hybrid brain) wait for the end's notice.
            steering?.let { earlier -> earlier.closeAndTake().let { left -> synchronized(carried) { carried += left } } }
            val queue = SteeringQueue { waiting -> _queuedInstructions.value = waiting }
            // Tools of connected services; a connector that fails is skipped, never the whole run.
            val connectorTools = try {
                connectors?.forRun()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "connectors unavailable: ${e.javaClass.simpleName}")
                null
            }
            val options = ModelOptions(
                // Routines use the light model when "루틴은 가벼운 모델로" is on.
                forced?.model ?: if (source == Source.ROUTINE) settings.routineModel.first() else settings.model.first(),
                settings.fastMode.first(),
                settings.reasoningEffort.first().name.lowercase(),
                webSearch = settings.webSearch.first(),
                promptCacheKey = "phoneuse-conversation-$id",
                verbosity = personalization.length.verbosity,
            )
            // GOLOS K55: a cloud step's wait is limited and shown; the hybrid brain finishes on the phone if the cloud stops.
            val model = CloudRun.client(backend, options, http, if (forced != null) resolveBackend() else null, waitLines(st, overlay)) {
                st.notice = PcBrain.join(st.notice, it)
            }
            // The fast helper (delegate): the provider's light model at low effort, unless the run already uses it
            // (a provider without a light model has no helper).
            val light = backend.lightModel
            val helperModel = if (settings.helperModel.first() && light != null && options.model != light) {
                backend.client(
                    options.copy(
                        model = light, effort = "low", webSearch = false,
                        promptCacheKey = options.promptCacheKey?.let { "$it-helper" }, verbosity = null,
                    ),
                    http,
                )
            } else {
                null
            }
            // An earlier run here read text the user did not write; the history may carry it.
            val historyTainted = source.historyTainted(
                source.usesHistory() && try {
                    chats.thirdPartySeen(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "reading the third-party flag failed", e)
                    true
                },
            )
            // The card, also read out and answered by voice (Settings "Voice confirmation"). Nobody may be
            // watching a routine: its voice needs the screen on or headphones, and it gives up after a while. A spoken
            // "yes" counts only on an unlocked phone and never for a payment, security step, deletion or call (K20).
            val runGate = RunGates.build(
                // K92: the task's own questions are said too, not only shown.
                SpokenQuestionGate(
                    patient(source, RoutingUserGate(overlay.gate, chatGate) { overlay.active }),
                    AndroidQuestionVoice(context, settings, source, listening::someoneCanHear, listening::locked),
                    locked = listening::locked,
                    onStop = { stop() },
                ),
                source,
                voice = AndroidConfirmVoice(context),
                voiceSetting = { settings.voiceConfirm.first() },
                someoneCanHear = listening::someoneCanHear,
                onStop = { stop() },
                locked = listening::locked,
            )
            st.gate = runGate
            val cloudLabel = (backend as? PcBackend)?.let { "${PcBrain.LABEL} (${it.pairing.model})" } ?: "${ModelProviders.label(backend.mode)} (${options.model})"
            // GOLOS K80: the paired computer is the owner's, not a cloud; "Trust my computer" (read at each screen, tied to
            // its certificate and code) lets ordinary screens go without the card. Action confirmations do not change.
            val pcInUse = (backend as? PcBackend)?.pairing
            val cloudModel = if (onPhone) {
                null
            } else if (forced != null) {
                HybridBrain.cloudForTask(cloudLabel)
            } else {
                CloudModel(
                    cloudLabel,
                    computer = pcInUse != null,
                    trusted = { pcInUse != null && com.phoneuse.pc.PcTrust.trustedNow(PcBrain.load(settings), pcInUse) },
                ) { settings.cloudAllowed.first() }
            }
            // K55: Gemini gets the screenshot only with its own switch on (Settings › Cloud).
            // K62: no screenshot for the phone's model that loads no vision part (it would only be dropped).
            val seesScreen = SettingsStore.screenshotsFor(backend.mode, settings.screenContent.first(), settings.geminiScreenImage.first()) &&
                !(onPhone && com.phoneuse.model.local.LocalModel.noVision(context))
            // GOLOS K65: Settings «Без экрана» (brief look after actions, short spoken answers); a model that sees takes «что на фото».
            val eyes = com.phoneuse.eyesfree.EyesFreeOptions(mode = settings.eyesFree.first(), vision = seesScreen)
            val loop = AgentLoop(
                model,
                ToolExecutor(
                    LiveDeviceController,
                    runGate,
                    if (Environment.isExternalStorageManager()) {
                        FileTools(Environment.getExternalStorageDirectory(), AndroidExifReader())
                    } else {
                        null
                    },
                    trustUserAuthorized = source.trustsUserAuthorized() && !suggested,
                    memory = policy.access(memories, conversationSearch, id, title),
                    // A side-button suggestion's text was written from the screen: it never counts as typed.
                    phone = AndroidPhone.access(context, http, source.trigger(text, suggested)) {
                        chats.messages(id).first().flatMap { it.cards }
                    },
                    messaging = AndroidMessaging.access(context),
                    connectors = connectorTools,
                    routines = routineAccess(),
                    historyTainted = historyTainted,
                    // The switch never widens a routine run: nobody wrote this request just now.
                    confirmSend = settings.confirmSend.first() || source == Source.ROUTINE,
                    screenshots = seesScreen,
                    appContext = context,
                    inlineRisk = settings.riskJudge.first(),
                    // K20 (audit finding 4): on a cloud model each app's screen asks first, and the most private
                    // apps' screens (messengers, SMS, phone, contacts, gallery, mail, banks, the shade) never go.
                    screenPrivacy = cloudModel?.let { CloudScreenGuard(it, runGate) },
                    // daily_digest checks this run's own model; on a cloud model every personal-data tool asks first
                    // (or refuses while the cloud is not allowed).
                    registry = { d ->
                        // K52: on the phone's model the registry of LocalAgentPath, which S5 uses too.
                        if (onPhone) LocalAgentPath.registry(d) else PrivacyGuard.apply(ToolRegistry.modules(d, runIsLocal), cloudModel, d.gate)
                    },
                ).also {
                    // A suggestion's prompt came from screen text, so the run is third-party from its first step;
                    // so is a run with MCP tools, whose descriptions the server wrote (and may change any time).
                    if (routine?.thirdParty == true || suggested || hasMcpTools(connectorTools)) it.markThirdParty()
                    st.runExecutor = it
                },
                queue,
                instructions = instructions,
                onTimings = {
                    Log.i(TAG, "timing ${it.format()}")
                    st.speed?.step(it) // K62
                },
                helperModel = helperModel,
                // K34 (K31's note): the prompt style comes from the backend, not from a mark on its client.
                promptStyle = backend.promptStyle,
                quickCommands = quickOn,
                // K56: «какая версия андроида» is told from the system at once.
                quickPhone = { PhoneFacts.read() },
                // K84: «сколько свободной памяти», «сколько заряда»: the system's own levels, no screen and no model.
                quickLevels = { PhoneFacts.levels(context) },
                // K59: the skills (quick path) and run_plan; every step goes through this run's executor.
                skills = com.phoneuse.agent.skills.SkillBooks.of(context),
                // K65: «что на экране», «нажми …», «открой третий» without the model, through this run's executor.
                eyesFree = eyes,
                // K86: no model set up: the quick ways still run; the rest ends with why (the stand-in is never called).
                noModel = if (backend === NoModelBackend) noModelWhy(st, pcNotice) else null,
                // K108: only the owner's own computer reads the phrase (never a cloud), and only a phrase typed or said now.
                translator = (backend as? PcBackend)?.takeIf { quickOn }?.let { com.phoneuse.agent.intent.Translator(it.phraseClient(options, http)) },
                appTips = if (policy.appTips) {
                    // Recorded in every run that keeps tips; shown to the model only on the phone (finding 9).
                    { pkg -> if (policy.tipHints) AppTips.note(pkg, tips.top(pkg, text, TIPS_PER_APP)) else null }
                } else {
                    null
                },
            )
            steps = st.runSteps
            steering = queue
            st.loop = loop
            // K62: routing ends here; the phone's model reuses its context only with the setting on.
            if (onPhone) com.phoneuse.model.local.LocalModel.reuseContext = settings.speedReuse.first()
            st.speed?.brain(if (onPhone) null else cloudLabel)
            st.speed?.routed()
            loop.run(history, message.text, observeFirst = LocalAgentPath.observeFirst(source), images = message.images, attached = attachments.isNotEmpty(), note = com.phoneuse.eyesfree.EyesFreeReply.note(memoryNote, eyes.mode)).collect { event ->
                when (event) {
                    AgentEvent.Thinking -> {
                        st.modelCalls.incrementAndGet()
                        st.earlierSearches += st.turnSearches.size
                        st.turnSearches.clear()
                        rawStream = ""
                        _streamingText.value = ""
                    }
                    AgentEvent.TextReset -> {
                        st.turnSearches.clear()
                        _liveSearches.value = st.searchCount()
                        rawStream = ""
                        _streamingText.value = ""
                    }
                    is AgentEvent.TextDelta -> {
                        rawStream += event.text
                        // K56 (D10): a tool call's service marks never show while the words stream in.
                        _streamingText.value = CallMarkers.scrub(WebSearch.stripMarks(rawStream))
                    }
                    // Handled before the loop touches the device, so touches are blocked in time.
                    AgentEvent.DeviceUse -> {
                        st.deviceUsed = true
                        if (!engage()) throw NoServiceException()
                    }
                    is AgentEvent.Acting -> publishStep(st.runSteps, event.description)
                    // This text was also streamed as deltas; it is kept once, as a step.
                    is AgentEvent.Log -> publishStep(st.runSteps, event.text)
                    is AgentEvent.Card -> st.runCards += event.card
                    is AgentEvent.Remembered -> st.remembered += event.memory
                    is AgentEvent.Forgot -> st.forgotten += event.memory
                    is AgentEvent.DeviceTaskDone -> st.learned = event
                    is AgentEvent.Searching -> {
                        st.turnSearches += event.id ?: "#${st.turnSearches.size}"
                        _liveSearches.value = st.searchCount()
                    }
                    is AgentEvent.Sources -> synchronized(st.sources) {
                        for (s in event.sources) st.sources.putIfAbsent(s.url, SourceLink(s.title, s.url))
                    }
                    is AgentEvent.Usage -> {
                        st.tokens.addAndGet((event.inputTokens + event.outputTokens).toLong()) // K42: the cloud's count
                        st.speed?.usage(event.inputTokens, event.outputTokens) // K62
                        Log.i(TAG, "step=${event.step} in=${event.inputTokens} cached=${event.cachedTokens} out=${event.outputTokens} ms=${event.millis}")
                    }
                    is AgentEvent.Finished -> {
                        finishing = true
                        // K24: the status goes in front of the model's words; only a confirmed result reads as done.
                        st.reply = TaskReply.text(event.status, WebSearch.stripMarks(event.summary), event.note)
                        st.outcome = if (event.status == TaskStatus.COMPLETED) RunOutcome.FINISHED else RunOutcome.FAILED
                        st.stayInApp = event.stayInApp
                        // K65: «что сделано и где я сейчас»: the screen the task left, unless the reply says it already.
                        if (!loop.eyesFreeDone) st.reply = st.reply?.let { whereNow(st, source, it, eyes.mode) }
                        st.speed?.finished(event.status) // K62
                    }
                    is AgentEvent.Status -> {
                        Log.i(TAG, "status ${event.status}")
                        st.speed?.status(event.status) // K62
                    }
                    is AgentEvent.Failed -> {
                        finishing = true
                        st.speed?.failed() // K62
                        // K34 D6: an error of the engine reads as not done, with the status in front like a finish.
                        st.reply = TaskReply.failure(event.message)
                        st.failureCode = event.code
                    }
                    AgentEvent.Cancelled -> Unit
                }
                overlay.update(event)
                flagThirdPartyEarly(st.runExecutor, st.conversation, st.flaggedThirdParty)
            }
            // K43: the code gave the result without the model: "⚡ Without the neural network" in place of the place line.
            if (loop.quick) st.notice = QuickRun.notice(st.notice, st.placeLine)
        } catch (e: NoServiceException) {
            finishing = true
            st.reply = TaskReply.failure(msg.noService)
        } catch (e: CancellationException) {
            st.cancelled = true
            finishing = true
            val lost = st.serviceLost.get()
            st.reply = if (lost) TaskReply.failure(msg.serviceLost) else msg.cancelled
            st.outcome = if (lost) RunOutcome.SERVICE_LOST else RunOutcome.CANCELLED
            overlay.update(if (lost) AgentEvent.Failed(msg.serviceLost) else AgentEvent.Cancelled)
            throw e
        } catch (e: Throwable) {
            // K101: an Error too (no memory for a picture, a model library that does not load): the run then ended with no
            // reply at all, neither shown nor said.
            // The class only: a model error's message can quote the request or the answer.
            Log.e(TAG, "agent run failed: ${e.javaClass.simpleName}")
            finishing = true
            st.reply = TaskReply.failure(msg.error)
            overlay.update(AgentEvent.Failed(msg.error))
        }
    }

    /**
     * GOLOS K65 item 3: [reply] with «Сейчас на экране: …» after a task that worked on the phone (the last screen a tool
     * returned, read by [com.phoneuse.eyesfree.ScreenDescriber], no model), or with [mode] a brief look at it. A run that
     * goes back to the chat says so only in «Без экрана». Never breaks the reply: on any error it stays as it was.
     */
    private suspend fun whereNow(st: RunState, source: Source, reply: String, mode: Boolean): String {
        if (!st.deviceUsed) return reply
        val executor = st.runExecutor ?: return reply
        return try {
            val returning = ReturnPolicy.shouldReturn(source, !uiVisible.value, st.stayInApp, st.outcome)
            val now = if (returning) {
                null
            } else {
                executor.lastScreen?.let { screen ->
                    val label = screen.packageName?.let { executor.labelOf(it) }
                    com.phoneuse.eyesfree.ScreenDescriber.read(screen, label, com.phoneuse.risk.BankAppPolicy.isBlocked(screen.packageName, label))
                }
            }
            com.phoneuse.eyesfree.EyesFreeReply.withWhere(reply, now, returning, mode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "where-now line skipped: ${e.javaClass.simpleName}")
            reply
        }
    }

    private fun hasMcpTools(tools: com.phoneuse.agent.ConnectorTools?): Boolean =
        tools?.specs?.any { com.phoneuse.mcp.McpRegistry.isMcpTool(it.name) } == true

    /**
     * The conversation's third-party flag, written as soon as the run has read text the user did not write (not
     * only at the end): a process death mid-run must still leave the next run history-tainted.
     */
    private fun flagThirdPartyEarly(executor: ToolExecutor?, conversationId: Long?, done: AtomicBoolean) {
        if (conversationId == null || executor?.thirdPartySeen != true || !done.compareAndSet(false, true)) return
        scope.launch {
            try {
                chats.markThirdPartySeen(conversationId)
            } catch (e: Exception) {
                Log.e(TAG, "saving the third-party flag failed", e)
            }
        }
    }

    /** GOLOS K55: a waiting line of the cloud model, for the chat's steps and the overlay; any thread. */
    private fun waitLines(st: RunState, overlay: OverlaySession): (String) -> Unit = { line ->
        publishStep(st.runSteps, line)
        overlay.update(AgentEvent.Log(line))
    }

    /** Adds a step line and publishes the list; the run thread and steer() both go through the list's lock. */
    private fun publishStep(list: MutableList<StepLog>, line: String) {
        synchronized(list) {
            list += StepLog(line)
            _liveSteps.value = list.toList()
        }
    }

    /** Stores the run's user message; a conversation gone meanwhile is replaced by a new one, which the run follows. */
    private suspend fun storeUserMessage(conversationId: Long, text: String, attachments: List<Attachment>, thirdParty: Boolean): Long {
        val stored = ConversationStart.storeUserMessage(
            chats, conversationId, Attachment.title(text, attachments, TITLE_CHARS), text, attachments, thirdParty,
        )
        if (stored.movedToNew) {
            Log.w(TAG, "conversation gone; the run continues in a new one")
            _activeConversation.value = stored.conversationId
        }
        return stored.conversationId
    }

    /** One run's state, filled in by [runBody] and read by run()'s end; fields, not locals of the very large body. */
    private class RunState(
        // K42: the cloud run of a task shares the first run's watcher of the accessibility service.
        val serviceLost: AtomicBoolean = AtomicBoolean(false),
    ) {
        @Volatile var cancelled = false
        @Volatile var conversation: Long? = null
        // The assistant reply stored when the run ends; null stores nothing.
        @Volatile var reply: String? = null
        val runSteps: MutableList<StepLog> = Collections.synchronizedList(ArrayList())
        // Cards shown during this run; they are stored with its reply, in order.
        val runCards: MutableList<CardSpec> = Collections.synchronizedList(ArrayList())
        // Web use of this run: searches made and cited sources (first title per URL).
        // Searches are counted by item id; the current turn's are dropped when its model call is retried.
        @Volatile var earlierSearches = 0
        val turnSearches = HashSet<String>()
        fun searchCount() = earlierSearches + turnSearches.size
        val sources = LinkedHashMap<String, SourceLink>()
        val modelCalls = AtomicInteger(0)
        @Volatile var deviceUsed = false
        // How the run ended and finish's stay_in_app; they decide whether the chat comes back (ReturnPolicy).
        @Volatile var outcome = RunOutcome.FAILED
        @Volatile var failureCode: String? = null
        @Volatile var stayInApp = false
        @Volatile var runJob: Job? = null
        @Volatile var watcher: Job? = null
        // The running-task notification, and the conversation's title for it and the result's.
        @Volatile var progress: Job? = null
        @Volatile var runTitle: String? = null
        // Memories the prompt matched (chips above the reply), memories saved, and a device task to keep as a tip.
        @Volatile var usedMemories: List<MemoryRef> = emptyList()
        val remembered: MutableList<MemoryRef> = Collections.synchronizedList(ArrayList())
        val forgotten: MutableList<ForgottenMemory> = Collections.synchronizedList(ArrayList())
        @Volatile var learned: AgentEvent.DeviceTaskDone? = null
        // This run's executor: whether it read third-party text decides the conversation's flag.
        @Volatile var runExecutor: ToolExecutor? = null
        val flaggedThirdParty = AtomicBoolean(false)
        @Volatile var tipsOn = false
        // A line from the app on the reply (K09: the run moved to a new conversation, see ModelSwitch).
        @Volatile var notice: String? = null
        // GOLOS K39: the run had no brain; what the chat's button under the reply does (BrainFix.code).
        @Volatile var brainFix: String? = null
        // K42: where the run went (null: it never reached a model), its confirmation gate, and its loop (its ModelFault).
        @Volatile var place: RunPlace? = null
        // K43: the place line on the reply (replaced by the quick badge when no model was called).
        @Volatile var placeLine: String? = null
        @Volatile var gate: com.phoneuse.agent.UserGate? = null
        @Volatile var loop: AgentLoop? = null
        val tokens = java.util.concurrent.atomic.AtomicLong(0)
        // GOLOS K62: where this task's time goes (SpeedRun); null when measuring could not start.
        @Volatile var speed: com.phoneuse.speed.TaskProfiler? = null
    }

    /**
     * K37: the paired computer when it answers now, else [own] (with a line why). K42, the hybrid brain: with no network
     * at all straight to the phone, and the computer gets at most [HybridBrain.PC_WAIT_MS] to answer.
     */
    private suspend fun pcOrOwn(st: RunState, own: ModelBackend?): ModelBackend? {
        val hybrid = HybridCloud.active(settings.brainHybrid.first(), settings.authMode.first())
        if (hybrid && !Network.any(context)) return own
        // GOLOS K80: a computer that does not answer in ~3 s hands the task to the phone's own model, never to a cloud.
        val phoneModel = if (own != null && PrivacyPolicy.isLocal(own.mode)) null else settings.backendFor(AuthMode.LOCAL, planAuth, LocalModelSource.of(context))
        var away = false
        val chosen = PcBrain.forRun(settings, http, own, HybridBrain.PC_WAIT_MS, phoneModel) {
            st.notice = PcBrain.join(st.notice, it)
            if (it == PcBrain.UNREACHABLE) away = true
        }
        // K92 (UX-04): who does not see the line under the answer hears it; not when the phone has no model to do it with.
        if (away && chosen != null) AppVoice.say(context, PcBrain.UNREACHABLE)
        return chosen
    }

    /** K42: the place of a run that reached a model goes on its result, and a cloud run is counted (Settings › Privacy). */
    private suspend fun notePlace(st: RunState, backend: ModelBackend?, refusal: String?, forced: HybridCloud.Offer?) {
        if (backend == null || refusal != null || backend === NoModelBackend) return
        val place = RunPlace.of(backend.mode, backend is PcBackend)
        st.place = place
        // K47: the brain of the task, for the journal; K51: and the engine of the phone's model when it is loaded already.
        val accel = if (place == RunPlace.PHONE) com.phoneuse.model.local.LocalModel.lastBackend else null
        com.phoneuse.crash.AppExits.markRun(context, markedAt, place.name, accel)
        // K51: the protection moved the phone's model to the CPU (or suggests the hybrid brain): told once, on this reply.
        if (place == RunPlace.PHONE) com.phoneuse.model.local.LocalModel.takeNotice(context)?.let { st.notice = PcBrain.join(st.notice, it) }
        // K72: once after a native crash on the GPU without vision, this task runs in the safe mode, and says so.
        if (place == RunPlace.PHONE) com.phoneuse.model.local.LocalModel.beginTask(context)?.let { st.notice = PcBrain.join(st.notice, it) }
        if (place == RunPlace.CLOUD) guarded("cloud count") { settings.addCloudTask() }
        val line = place.line(forced?.name ?: com.phoneuse.ui.home.Brain.cloudName(backend.mode))
        st.placeLine = line
        st.notice = PcBrain.join(line, st.notice)
        if (forced != null) st.notice = PcBrain.join(st.notice, HybridBrain.CLOUD_RUN)
    }

    /**
     * GOLOS K42, the "Auto (hybrid)" brain ([HybridBrain]): after a run the phone's (or the computer's) model could not
     * do, asks whether to do this task in the cloud. On a yes the local result is stored where it ran and the task
     * runs again on the cloud model in a new conversation with only its words; the state of that run is returned. Null:
     * the local result stays (not offered, no provider, a "no" or no answer in 30 s).
     */
    private suspend fun hybridCloudRun(
        st: RunState,
        text: String,
        source: Source,
        overlay: OverlaySession,
        attachments: List<Attachment>,
        routine: RoutineRun?,
        suggested: Boolean,
    ): RunState? {
        if (!HybridCloud.active(settings.brainHybrid.first(), settings.authMode.first())) return null
        val ended = HybridBrain.Ended(st.place, st.cancelled, st.outcome == RunOutcome.FINISHED, st.loop?.fault)
        val interactive = HybridBrain.interactive(source, suggested, routine != null, attachments.isNotEmpty())
        if (HybridBrain.decide(true, interactive, text, ended, cloudReady = true) == HybridBrain.Offer.NONE) return null
        val offer = HybridCloud.provider(settings, planAuth)
        val today = java.time.LocalDate.now()
        val budget = CloudBudget.state(settings.cloudUsage.first(), today, settings.cloudDayLimit.first(), settings.cloudMonthLimit.first())
        val decision = HybridBrain.decide(true, interactive, text, ended, offer != null, Network.internet(context), budget)
        when (decision) {
            HybridBrain.Offer.SUGGEST_SETUP -> st.notice = PcBrain.join(st.notice, HybridBrain.SETUP_HINT)
            HybridBrain.Offer.OFFLINE -> st.notice = PcBrain.join(st.notice, HybridBrain.OFFLINE_NOTE)
            HybridBrain.Offer.LIMIT -> st.notice = PcBrain.join(st.notice, CloudBudget.reached(budget))
            HybridBrain.Offer.ASK, HybridBrain.Offer.NONE -> Unit
        }
        if (decision != HybridBrain.Offer.ASK || offer == null) return null
        val gate = st.gate ?: return null
        if (!HybridBrain.ask(gate, st.place, offer.name)) {
            st.notice = PcBrain.join(st.notice, HybridBrain.KEPT_LOCAL)
            return null
        }
        st.notice = PcBrain.join(st.notice, HybridBrain.HANDED_OVER)
        keepLocalPart(st)
        // The cloud run posts its own running-task notification.
        endProgress(st.progress)
        val cloud = RunState(st.serviceLost).also { it.watcher = st.watcher; it.speed = st.speed } // K62: one profile for the task
        finishing = false
        val task = HybridBrain.cloudTask(text)
        runBody(cloud, task.conversationId, task.text, source, overlay, task.attachments, null, false, offer)
        return cloud
    }

    /** K42: the local run's reply, steps and cards, stored in its own conversation before the cloud run starts. */
    private suspend fun keepLocalPart(st: RunState) {
        val id = st.conversation ?: return
        val answer = st.reply ?: return
        val thirdParty = st.runExecutor?.thirdPartySeen == true
        try {
            chats.addMessage(id, MessageRole.ASSISTANT, answer, st.runSteps.toList(), st.runCards.toList(), ReplyExtras(notice = st.notice), thirdParty = thirdParty)
        } catch (x: Exception) {
            Log.e(TAG, "saving the reply failed", x)
        }
        if (thirdParty) guarded("third-party flag") { chats.markThirdPartySeen(id) }
        val calls = st.modelCalls.get()
        if (calls > 0) guarded("usage log") { usage.record(if (st.deviceUsed) RequestKind.DEVICE else RequestKind.CHAT, count = calls) }
    }

    /** What a run leaves for [endRun]; kept out of run() itself, whose size already trips the verifier on device. */
    private class EndOfRun(
        val overlay: OverlaySession,
        val progress: Job?,
        val conversation: Long?,
        val reply: String?,
        val sources: LinkedHashMap<String, SourceLink>,
        val searches: Int,
        val usedMemories: List<MemoryRef>,
        val remembered: List<MemoryRef>,
        val forgotten: List<ForgottenMemory>,
        val runSteps: List<StepLog>,
        val runCards: List<CardSpec>,
        val thirdPartySeen: Boolean,
        val cancelled: Boolean,
        val source: Source,
        val learned: AgentEvent.DeviceTaskDone?,
        val tipsOn: Boolean,
        val modelCalls: Int,
        val deviceUsed: Boolean,
        val stayInApp: Boolean,
        val outcome: RunOutcome,
        val runTitle: String?,
        val routine: RoutineRun?,
        val serviceLost: Boolean,
        val failureCode: String?,
        val notice: String?,
        val brainFix: String?,
    )

    /** The end of a run: touches back, the reply stored, usage and tips recorded, and the user told. */
    private suspend fun endRun(e: EndOfRun, runJob: Job) {
        com.phoneuse.crash.AppExits.clearRun(context) // K47: the task ended while the process lived
        com.phoneuse.model.local.LocalModel.endTask() // K72: the safe mode lasts one task
        // K46: an instruction the model never took is told to the user, never dropped.
        val left = synchronized(carried) { (carried + steering?.closeAndTake().orEmpty()).also { carried.clear() } }
        _queuedInstructions.value = emptyList()
        if (left.isNotEmpty()) e.conversation?.let { _undelivered.value = UndeliveredInstructions(it, left) }
        steering = null
        steps = null
        // Touches come back first, before any storage work.
        e.overlay.releaseTouches()
        endProgress(e.progress)
        val id = e.conversation
        val answer = e.reply
        // Not on the "Stopped" reply of a Stop that came just after the failure.
        val usageLimit = !e.cancelled && e.failureCode == ModelException.PLAN_USAGE_LIMIT
        if (e.outcome == RunOutcome.FINISHED) liftPlanPause()
        if (id != null && answer != null) {
            try {
                val cited = synchronized(e.sources) { e.sources.values.toList() }
                val extras = ReplyExtras(
                    e.searches, cited, notice = e.notice, usedMemories = e.usedMemories, remembered = e.remembered, forgotten = e.forgotten,
                    planUsageLimit = usageLimit, brainFix = e.brainFix,
                )
                // A run that read third-party text flags the conversation in the same write as its reply.
                chats.addMessage(
                    id, MessageRole.ASSISTANT, answer, e.runSteps, withSources(e.runCards, cited), extras,
                    thirdParty = e.thirdPartySeen,
                )
            } catch (x: Exception) {
                Log.e(TAG, "saving the reply failed", x)
            }
        }
        // Also when no reply was stored (or storing it failed): the next run must start tainted.
        if (id != null && e.thirdPartySeen) {
            try {
                chats.markThirdPartySeen(id)
            } catch (x: Exception) {
                Log.e(TAG, "saving the third-party flag failed", x)
            }
        }
        // Only in runs that keep tips (memory on); the task is finish's summary, never the message.
        e.learned?.let { tip ->
            val task = AppTips.task(tip.summary)
            if (e.tipsOn && answer != null && !e.cancelled && task != null && tip.actions.isNotEmpty()) {
                guarded("app tip") { tips.add(tip.packageName, task, AppTips.steps(tip.actions)) }
            }
        }
        val calls = e.modelCalls
        lastModelCalls = calls
        if (calls > 0) {
            val kind = when {
                e.source == Source.ROUTINE -> RequestKind.ROUTINE
                e.deviceUsed -> RequestKind.DEVICE
                e.searches > 0 -> RequestKind.SEARCH
                else -> RequestKind.CHAT
            }
            guarded("usage log") { usage.record(kind, count = calls) }
        }
        rawStream = ""
        _streamingText.value = ""
        _liveSteps.value = emptyList()
        _liveSearches.value = 0
        // A run from the chat that operated another app brings the chat back, showing the reply.
        val usedDevice = e.deviceUsed && !uiVisible.value
        val shouldReturn = ReturnPolicy.shouldReturn(e.source, usedDevice, e.stayInApp, e.outcome)
        // Finish any open dictation before bringing another activity forward or reading the reply aloud.
        // K101: who hears the answer does not wait two seconds for a line that only the eyes need.
        val tells = id != null && answer != null && EndSpeech.due(e.source, e.cancelled, e.serviceLost)
        var eyesMode = false
        var aloud = false
        guarded("read aloud settings") {
            // K65: «Без экрана» turns reading aloud on with it; the words are cleaned for the ear (no marks, emoji, links).
            eyesMode = settings.eyesFree.first()
            aloud = tells && (settings.readAloud.first() || eyesMode)
        }
        val last = e.overlay.release(if (e.cancelled || shouldReturn || aloud) 0 else RESULT_LINGER_MS, runJob)
        if (tells && answer != null) {
            com.phoneuse.agent.LastAnswer.said(answer) // K93
            guarded("read aloud") {
                if (aloud) {
                    ReadAloud.speak(context, if (eyesMode) com.phoneuse.eyesfree.SpeechText.clean(answer) else answer, settings.voiceLanguage.first().tag)
                }
            }
        }
        var returned = false
        if (id != null && shouldReturn) {
            val launchedAt = SystemClock.elapsedRealtime()
            guarded("return to chat") {
                MainActivity.open(PhoneUseAccessibilityService.instance ?: context, id)
                returned = true
            }
            // Fallback for a launch the system blocked: the chat never resumed after it, so notify.
            if (returned) {
                val text = answer ?: ReturnPolicy.fallbackText(null)
                scope.launch {
                    var waited = 0L
                    for (check in ReturnPolicy.FALLBACK_CHECKS_MS) {
                        delay(check - waited)
                        waited = check
                        if (!ReturnPolicy.needsFallback(launchedAt, MainActivity.lastResumedAt)) return@launch
                    }
                    notifyResult(id, e.runTitle, text, usageLimit)
                }
            }
        }
        // The whole reply, not the overlay's last line: the notification shows its first line and expands.
        val summary = answer ?: last
        if (e.source == Source.ROUTINE) {
            // Routine results always come as a notification that opens the routine's conversation.
            if (summary != null) notifyRoutineResult(id, e.routine, summary, usageLimit)
            guarded("routine result") { e.routine?.onDone?.invoke(if (e.cancelled) null else answer) }
        } else if (summary != null && !returned && !uiVisible.value && !(e.cancelled && !e.serviceLost)) {
            // Not after the user's own Stop: they know, and a "Stopped" notification is noise.
            notifyResult(id, e.runTitle, summary, usageLimit)
        }
    }

    /** A run on the plan went through, so the limit isn't in the way: automatic requests may go again ([PlanPause]). */
    private suspend fun liftPlanPause() {
        guarded("plan pause") { if (settings.authMode.first() == AuthMode.CHATGPT) settings.setPlanPausedUntil(0) }
    }

    /** Results cards without their own sources show the reply's citations. */
    private fun withSources(cards: List<CardSpec>, cited: List<SourceLink>): List<CardSpec> {
        if (cited.isEmpty()) return cards
        return cards.map { if (it is ResultsCard && it.sources.isEmpty()) it.copy(sources = cited) else it }
    }

    /**
     * The one ChatGPT sign-in of the process: runs, suggestions, proactive checks and widget briefs all refresh
     * through it, so a rotated refresh token is never spent twice.
     */
    private val planAuth by lazy {
        com.phoneuse.auth.PlanAuth(com.phoneuse.auth.SettingsPlanStore(settings), com.phoneuse.auth.PlanTokenClient(http), usageLimitHit = {
            settings.setPlanPausedUntil(PlanPause.until(System.currentTimeMillis()))
        })
    }

    /** The provider and sign-in the settings choose, or null when it has nothing configured (signed out, no key, no model file). */
    internal suspend fun resolveBackend(): ModelBackend? = settings.chosenBackend(planAuth, LocalModelSource.of(context))

    /** K86: why a run on the stand-in ([NoModelBackend]) cannot go on, asked only when it needs a model. */
    private fun noModelWhy(st: RunState, pcNotice: String?): suspend () -> String = { notReady(st, pcNotice) }

    /**
     * GOLOS K39: why the task got no brain (resolveBackend and GOLOS PC gave nothing), in the run's language. The fix
     * goes with the reply for the chat's button; GOLOS PC's "working on the phone's model" line is dropped, since the
     * phone has no model either.
     */
    private suspend fun notReady(st: RunState, pcNotice: String?): String {
        val pcUnreachable = pcNotice?.lines()?.contains(PcBrain.UNREACHABLE) == true
        val problem = try {
            BrainReadiness.whyNot(brainFacts(configured = false, pcReachable = if (pcUnreachable) false else null))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "brain readiness: ${e.javaClass.simpleName}")
            if (settings.authMode.first() == AuthMode.LOCAL) BrainProblem.PhoneModelMissing else BrainProblem.CloudSignIn
        }
        st.brainFix = problem.fix.code
        st.notice = BrainReadiness.withoutPcFallback(st.notice, PcBrain.UNREACHABLE)
        return problem.text
    }

    private suspend fun brainFacts(configured: Boolean, pcReachable: Boolean?): BrainReadiness.Facts = BrainReadiness.Facts(
        mode = settings.authMode.first(),
        configured = configured,
        download = com.phoneuse.model.manager.ModelManager.llmDownload(context),
        pcChosen = BrainReadiness.pcChosen(PcBrain.load(settings)),
        pcReachable = pcReachable,
        cloudAllowed = settings.cloudAllowed.first(),
    )

    /**
     * GOLOS K39: the home screen's banner: why a task could not start now, or null when it could. GOLOS PC is asked
     * (a short health probe) only when it alone could take the task.
     */
    suspend fun brainProblem(): BrainProblem? {
        val configured = resolveBackend() != null
        // K92 (UX-04): with GOLOS PC off a task goes to the phone's own model (pcOrOwn), whatever brain is chosen.
        val facts = brainFacts(configured, null).copy(phoneModel = settings.backendFor(AuthMode.LOCAL, planAuth, LocalModelSource.of(context)) != null)
        if (configured || !facts.pcChosen || !facts.cloudAllowed || facts.phoneModel) return BrainReadiness.problem(facts)
        val pairing = PcBrain.load(settings)
        val reachable = pairing != null && try {
            com.phoneuse.pc.PcLink(http).reachable(pairing)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        return BrainReadiness.problem(facts.copy(pcReachable = reachable))
    }

    /** Whether a routine's question can be asked aloud: screen on or headphones. */
    private val listening by lazy { Listening(context) }

    /** Whether automatic requests stay off the server for now, after the plan's usage limit. */
    internal suspend fun planPaused(): Boolean =
        PlanPause.holds(settings.authMode.first() == AuthMode.CHATGPT, settings.planPausedUntil.first(), System.currentTimeMillis())

    /**
     * [resolveBackend] for what nobody asked for just now (side-button suggestions, briefs, proactive checks, notification
     * analysis): also null during [planPaused], and null for every cloud provider (K08: background work sends
     * personal data, so it runs only on the on-phone model, see [PrivacyPolicy.background]).
     */
    internal suspend fun automaticBackend(): ModelBackend? = PrivacyPolicy.background(if (planPaused()) null else resolveBackend())

    /** Ends collection when the device is needed but the accessibility service is off. */
    /** The run's user-facing failure texts, in the app language at the start of the run. */
    private class RunMessages(
        val serviceLost: String = SERVICE_LOST,
        val noService: String = NO_SERVICE,
        val cancelled: String = CANCELLED,
        val error: String = ERROR,
    )

    private class NoServiceException : CancellationException("accessibility service not connected")

    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.e(TAG, "cleanup step failed: $what", e)
        }
    }

    /** K92 (UX-10): why nothing started, shown and said; a request from the voice sheet is always answered aloud. */
    private fun refuse(message: String, source: Source) = Refusals.tell(context, message, byVoice = source == Source.ASSIST)

    /** K101: a task the user started does not wait on a card for ever; a routine has its own limit ([TimedUserGate]). */
    private fun patient(source: Source, cards: com.phoneuse.agent.UserGate): com.phoneuse.agent.UserGate =
        if (source == Source.ROUTINE) {
            cards
        } else {
            PatientGate(cards) {
                Refusals.tell(context, PatientGate.GAVE_UP, byVoice = source == Source.ASSIST)
                stop()
            }
        }

    /** Why the phone cannot be operated: the service is off, or on and silent (K92, UX-03). */
    private fun noService(): String =
        if (com.phoneuse.service.ServiceWatch.state(context) == com.phoneuse.service.AccessState.NOT_ANSWERING) com.phoneuse.service.ServiceText.NOT_ANSWERING else NO_SERVICE

    private fun routineTitle(routine: RoutineRun?): String? = routine?.let { tr("Routine · ${it.title}", "루틴 · ${it.title}") }

    /** make_routine: place names from memories or a geocode; Play services decides whether places work at all. */
    private fun routineAccess(): RoutineAccess {
        val system = RoutineSystem.get(context)
        return RoutineAccess(
            places = AndroidPhone.geocoder(http),
            memories = memories,
            permissionFor = { system.missingPermission(it) },
            placesSupported = system.geofences.available(),
        )
    }

    /**
     * The running-task notification while the app is not in front: the latest progress line (the overlay's), the
     * step count and Stop. Throttled ([UpdateThrottle]): never for a quick answer, at most once per
     * [PROGRESS_EVERY_MS], and taken away while the app is in front; the run's end cancels it.
     */
    private fun watchProgress(conversationId: Long, title: String): Job = scope.launch {
        val throttle = UpdateThrottle(SystemClock.elapsedRealtime(), PROGRESS_FIRST_MS, PROGRESS_EVERY_MS)
        val startedAt = System.currentTimeMillis()
        val writing = _streamingText.map { it.isNotEmpty() }.distinctUntilChanged()
        combine(_liveSteps, writing, uiVisible) { steps, typing, visible ->
            if (visible) {
                null
            } else {
                val line = steps.lastOrNull()?.text ?: if (typing) tr("Writing the answer…", "답을 쓰는 중…") else tr("Thinking…", "생각하는 중…")
                ProgressLine(line, steps.size)
            }
        }.collectLatest { line ->
            try {
                if (line == null) {
                    Notifier.cancelProgress(context)
                    throttle.cleared()
                    return@collectLatest
                }
                val wait = throttle.waitFor(line, SystemClock.elapsedRealtime()) ?: return@collectLatest
                delay(wait)
                if (Notifier.progress(context, conversationId, title, line.text, line.steps, startedAt)) {
                    throttle.posted(line, SystemClock.elapsedRealtime())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "progress notification failed: ${e.javaClass.simpleName}")
            }
        }
    }

    private data class ProgressLine(val text: String, val steps: Int)

    // Kept out of run(): that method is at the size where more code trips D8 (see RunMessages).

    /** Stops the running-task notification's updates, then takes it away. */
    private suspend fun endProgress(progress: Job?) {
        progress?.cancelAndJoin()
        guarded("progress notification") { Notifier.cancelProgress(context) }
    }

    private fun notifyResult(conversationId: Long?, title: String?, answer: String, usageLimit: Boolean) {
        guarded("notify") { Notifier.result(context, conversationId, title, answer, quietNow(), planUsageLimit = usageLimit) }
    }

    /** A routine's result has its own id per routine, so it never replaces an ordinary result (or another routine's). */
    private fun notifyRoutineResult(conversationId: Long?, routine: RoutineRun?, answer: String, usageLimit: Boolean) {
        guarded("notify") {
            Notifier.result(
                context, conversationId, routineTitle(routine), answer, quietNow(),
                Notifier.TAG_ROUTINE_RESULT, routine?.routineId?.toInt() ?: conversationId?.toInt() ?: 0,
                planUsageLimit = usageLimit,
            )
        }
    }

    private companion object {
        const val TAG = "PhoneUse"
        const val PROGRESS_FIRST_MS = 2_500L
        const val PROGRESS_EVERY_MS = 1_000L
        const val RESULT_LINGER_MS = 2000L
        const val TITLE_CHARS = 30
        const val TIPS_PER_APP = 3
        val SERVICE_LOST: String get() = tr("Accessibility service was turned off", "접근성 서비스가 꺼졌어요")
        val NO_SERVICE: String get() = tr("Please turn on the accessibility service", "접근성 서비스를 켜주세요")
        val CANCELLED: String get() = tr("Stopped", "중단됨")
        val ERROR: String get() = tr("Something went wrong", "오류가 발생했어요")
    }
}

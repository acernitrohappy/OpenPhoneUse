package com.phoneuse.assist

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.phoneuse.app.AppGraph
import com.phoneuse.app.ReadAloud
import com.phoneuse.app.Source
import com.phoneuse.app.voiceLanguageNow
import com.phoneuse.i18n.Lang
import com.phoneuse.voice.ConfirmVoiceBusy
import com.phoneuse.voice.VoiceEngine
import com.phoneuse.voice.VoiceError
import com.phoneuse.voice.VoicePhase
import com.phoneuse.voice.VoiceRecognizer
import com.phoneuse.voice.VoiceState
import com.phoneuse.voice.conversation.ConversationAction
import com.phoneuse.voice.conversation.ConversationEnd
import com.phoneuse.voice.conversation.ConversationLine
import com.phoneuse.voice.conversation.ConversationMachine
import com.phoneuse.voice.conversation.ConversationPhase
import com.phoneuse.voice.conversation.ConversationPolicy
import com.phoneuse.voice.conversation.ConversationText
import com.phoneuse.voice.headset.ConversationButton
import com.phoneuse.voice.headset.HandsFree
import com.phoneuse.voice.headset.HeadsetSettings
import com.phoneuse.voice.speechLanguageTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** Where a conversation's tasks go and when its microphone may open: the home screen or the hands-free window. */
interface ConversationPort {
    /** Starts a task with [text]; false when none started (another one runs, no brain). */
    suspend fun send(text: String): Boolean

    /**
     * Waits for the task just started (by [send] or by the host) to end. Null when no task started at all; else
     * whether its answer is being read aloud now ([readAnswer] false: the user stopped it, nothing is read by us).
     */
    suspend fun awaitRun(readAnswer: () -> Boolean): Boolean?

    /** Gives [text] to the running task (the K46 instruction queue); false when it no longer takes instructions. */
    fun steer(text: String): Boolean

    /** Stops the running task: the same stop as the screen's Stop button. */
    fun stopRun()

    /** Whether the microphone may open now (GOLOS's window is in front: Android lets a visible app record). */
    fun canListen(): Boolean
}

/** What the conversation panel ([com.phoneuse.ui.voice.ConversationBar]) shows. */
data class ConversationUi(
    val phase: ConversationPhase = ConversationPhase.OFF,
    val listening: Boolean = false,
    val heard: String = "",
)

/**
 * GOLOS K66 «Непрерывный разговор», the Android side: carries out [ConversationMachine]'s actions on the main thread.
 * The first request is heard by the host (the home screen's mic, the hands-free window); [follow] takes over from
 * there: waits for the task, waits for its answer to be read, beeps and listens with its own [VoiceRecognizer]
 * (the same engines, microphone choice and audio focus as every other GOLOS microphone), sends what it hears as the
 * next task in the same conversation, and so on until a stop phrase or [HeadsetSettings.silenceSeconds] of silence.
 *
 * While it is on, the headset button ([HandsFree.setConversation]) and [interrupt] stop the answer and listen at once,
 * or, during a task, open the microphone for a new instruction ([ConversationMachine.press]). The microphone never
 * opens while GOLOS speaks, nor while a spoken confirmation holds it ([ConfirmVoiceBusy]). Closing the conversation
 * does not stop a running task.
 */
object ConversationLoop {
    private const val TAG = "ConversationLoop"

    /** How long an answer may take to start being read once the task ended. */
    private const val READ_START_MS = 5_000L
    private const val MAX_READ_MS = 120_000L
    // GOLOS K73: the «слушаю» beep shorter and the microphone sooner after it, so the first word is not spoken before
    // the microphone is open (the on-phone recognizer also keeps what it hears while its model loads).
    private const val BEEP_MS = 90
    private const val BEEP_GAP_MS = 110L
    private const val TICK_MS = 500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private val _ui = MutableStateFlow(ConversationUi())
    val ui: StateFlow<ConversationUi> = _ui.asStateFlow()

    private var machine: ConversationMachine? = null
    private var port: ConversationPort? = null
    private var app: Context? = null
    private var recognizer: VoiceRecognizer? = null
    private var recognizerWatch: Job? = null
    private var listenJob: Job? = null
    private var runJob: Job? = null
    private var answerJob: Job? = null
    private var lineJob: Job? = null
    private var ticker: Job? = null
    private var expectSpeech = false
    private var languageTag: String? = null

    /** Whether a conversation is on now. */
    val active: Boolean get() = machine?.phase?.let { it != ConversationPhase.OFF } == true

    private val buttons = object : ConversationButton {
        override fun press() = interrupt()
        override fun speechStopped() = interrupt()
    }

    /** Whether a voice request should become a conversation now: Settings, by where the sound goes ([ConversationPolicy]). */
    fun wanted(context: Context): Boolean {
        HeadsetSettings.load(context)
        return ConversationPolicy.enabled(
            headphones = headphones(context),
            inHeadphones = HeadsetSettings.conversationHeadphones.value,
            onSpeaker = HeadsetSettings.conversationSpeaker.value,
        )
    }

    /**
     * The home screen's big mic heard a task and is about to send it: follow it when the conversation is wanted and no
     * other task runs (that one is not the user's new request and must not be followed).
     */
    fun followAppVoiceTask(context: Context) {
        if (AppGraph.runner.running.value || !wanted(context)) return
        follow(context, AppConversationPort(context.applicationContext))
    }

    /** The host has just started a task from the user's voice: the conversation follows it. Main thread. */
    fun follow(context: Context, port: ConversationPort) = onMain {
        if (active) perform(machine?.close().orEmpty())
        val c = context.applicationContext
        app = c
        HeadsetSettings.load(c)
        val m = ConversationMachine(HeadsetSettings.silenceSeconds.value * 1_000L)
        machine = m
        this.port = port
        languageTag = null
        HandsFree.setConversation(buttons)
        perform(m.follow(now()))
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                // A phrase being finished is not silence.
                if (recognizer?.state?.value?.phase != VoicePhase.PROCESSING) perform(machine?.tick(now()).orEmpty())
            }
        }
    }

    /** The screen's button (and the headset button): stop the answer and listen, or speak during a task. */
    fun interrupt() = onMain { perform(machine?.press(now()).orEmpty()) }

    /** The screen's «Done» while listening: the phrase is over, keep what was heard. */
    fun done() = onMain { recognizer?.stop() }

    /** «Закончить разговор»: the conversation ends; a running task goes on. */
    fun close() = onMain { perform(machine?.close().orEmpty()) }

    private fun perform(actions: List<ConversationAction>) {
        val ending = actions.any { it is ConversationAction.End }
        for (a in actions) {
            when (a) {
                is ConversationAction.Listen -> listen(a.beep)
                ConversationAction.CancelListening -> {
                    listenJob?.cancel()
                    recognizer?.cancel()
                }
                is ConversationAction.Send -> send(a.text)
                ConversationAction.AwaitRun -> awaitRun()
                is ConversationAction.Steer -> {
                    val taken = runCatching { port?.steer(a.text) == true }.getOrDefault(false)
                    if (!taken) perform(machine?.steerRefused(a.text, now()).orEmpty())
                }
                ConversationAction.StopRun -> runCatching { port?.stopRun() }
                ConversationAction.StopSpeech -> {
                    lineJob?.cancel()
                    ReadAloud.stop()
                }
                ConversationAction.AwaitAnswer -> awaitAnswer()
                is ConversationAction.Say -> say(a.line, wait = !ending)
                is ConversationAction.End -> end(a.reason)
            }
        }
        publish()
    }

    private fun listen(beep: Boolean) {
        val m = machine ?: return
        val c = app ?: return
        listenJob?.cancel()
        val allowed = runCatching { port?.canListen() == true }.getOrDefault(false) &&
            c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            !ConfirmVoiceBusy.busy
        if (!allowed) {
            perform(m.cannotListen(now()))
            return
        }
        listenJob = scope.launch {
            val tag = languageTag ?: speechLanguageTag(AppGraph.voiceLanguageNow(), Locale.getDefault()).also { languageTag = it }
            if (beep) {
                beep()
                delay(BEEP_GAP_MS)
            }
            if (machine !== m || !m.micOpen) return@launch
            val r = recognizer ?: newRecognizer(c)
            if (r.needsModel || r.engine == VoiceEngine.Dialog) {
                perform(m.cannotListen(now()))
                return@launch
            }
            r.start(tag)
        }
    }

    private fun newRecognizer(c: Context): VoiceRecognizer {
        val r = VoiceRecognizer(
            c,
            onText = { text -> perform(machine?.heard(text, now()).orEmpty()) },
            onPartial = { machine?.activity(now()) },
            onInterrupted = {},
            onAudioActivity = { machine?.activity(now()) },
        )
        recognizer = r
        recognizerWatch?.cancel()
        recognizerWatch = scope.launch { r.state.collect { onRecognizer(r, it) } }
        return r
    }

    private fun onRecognizer(r: VoiceRecognizer, s: VoiceState) {
        val m = machine ?: return
        if (s.phase == VoicePhase.PROCESSING || s.partial.isNotBlank()) m.activity(now())
        if (s.phase == VoicePhase.ERROR) {
            val error = s.error
            r.clearError()
            // Silence or not understood: listen on within the silence time. Anything else: the microphone is not usable.
            perform(if (error == VoiceError.NO_MATCH) m.heardNothing(now()) else m.cannotListen(now()))
            return
        }
        publish()
    }

    private fun send(text: String) {
        val p = port ?: return
        val waitLine = lineJob
        runJob = scope.launch {
            // «Отменяю и начинаю новую» is said before the new task silences every reading.
            waitLine?.join()
            val started = runCatching { p.send(text) }.getOrDefault(false)
            if (!started) {
                perform(machine?.runFailed().orEmpty())
                return@launch
            }
            awaitRunBody(p)
        }
    }

    private fun awaitRun() {
        val p = port ?: return
        runJob = scope.launch { awaitRunBody(p) }
    }

    private suspend fun awaitRunBody(p: ConversationPort) {
        val m = machine ?: return
        val read = try {
            p.awaitRun { !m.stoppedByUser }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            warn("waiting for the task", e)
            null
        }
        if (machine !== m) return
        if (read == null) {
            perform(m.runFailed())
        } else {
            expectSpeech = read
            perform(m.runEnded(now()))
        }
    }

    private fun awaitAnswer() {
        answerJob?.cancel()
        val m = machine ?: return
        val expect = expectSpeech
        val line = lineJob
        answerJob = scope.launch {
            line?.join()
            if (expect) withTimeoutOrNull(READ_START_MS) { ReadAloud.speaking.first { it } }
            withTimeoutOrNull(MAX_READ_MS) { ReadAloud.speaking.first { !it } }
            if (machine === m) perform(m.speechEnded(now()))
        }
    }

    private fun say(line: ConversationLine, wait: Boolean) {
        val c = app ?: return
        val text = ConversationText.line(line)
        // The lines are in the app's language (tr), so they are read in it.
        if (!wait) {
            ReadAloud.speak(c, text, Lang.tag)
            return
        }
        lineJob?.cancel()
        val m = machine ?: return
        lineJob = scope.launch {
            ReadAloud.speakAndWait(c, text, Locale.forLanguageTag(Lang.tag))
            if (machine === m) perform(m.lineDone(now()))
        }
    }

    private fun end(reason: ConversationEnd) {
        runCatching { Log.i(TAG, "conversation ended: $reason") }
        listenJob?.cancel()
        recognizerWatch?.cancel()
        recognizer?.destroy()
        recognizer = null
        ticker?.cancel()
        answerJob?.cancel()
        runJob?.cancel()
        machine = null
        port = null
        HandsFree.setConversation(null)
        _ui.value = ConversationUi()
    }

    private fun publish() {
        val m = machine
        if (m == null) {
            _ui.value = ConversationUi()
            return
        }
        val s = recognizer?.state?.value
        _ui.value = ConversationUi(phase = m.phase, listening = s?.listening == true, heard = if (s != null && s.active) s.partial else "")
    }

    /** The short «слушаю» signal, in the sound's current route (the headphones when they are on). */
    private fun beep() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, BEEP_MS)
            main.postDelayed({ runCatching { tone.release() } }, BEEP_MS + 300L)
        }.onFailure { warn("beep", it) }
    }

    /** Whether sound goes to headphones, a headset or a car now ([ConversationPolicy.isHeadphones]). */
    fun headphones(context: Context): Boolean = runCatching {
        val audio = context.getSystemService(AudioManager::class.java) ?: return@runCatching false
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { ConversationPolicy.isHeadphones(it.type) }
    }.getOrDefault(false)

    private fun now(): Long = System.currentTimeMillis()

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun warn(message: String, t: Throwable) {
        runCatching { Log.w(TAG, message, t) }
    }
}

/**
 * The conversation on GOLOS's own screen: tasks go to the conversation the last task ran in (Source.APP, like
 * a typed message), the answer is read aloud (by the runner when Settings "Read answers aloud" is on, else here),
 * and the microphone may open while GOLOS's screen is in front.
 */
internal class AppConversationPort(private val context: Context) : ConversationPort {
    @Volatile private var startedAt = System.currentTimeMillis()

    override suspend fun send(text: String): Boolean {
        startedAt = System.currentTimeMillis()
        val runner = AppGraph.runner
        return runner.send(runner.activeConversation.value, text, Source.APP)
    }

    override suspend fun awaitRun(readAnswer: () -> Boolean): Boolean? {
        val runner = AppGraph.runner
        if (!runner.running.value && withTimeoutOrNull(START_WAIT_MS) { runner.running.first { it } } == null) return null
        runner.running.first { !it }
        if (!readAnswer()) return false
        val answer = HandsFreeRun.answerSince(startedAt) ?: return false
        if (!AppGraph.settings.readAloud.first()) {
            ReadAloud.speak(context, answer, AppGraph.settings.voiceLanguage.first().tag ?: Lang.tag)
        }
        return true
    }

    override fun steer(text: String): Boolean = AppGraph.runner.steer(text)

    override fun stopRun() = AppGraph.runner.stop()

    override fun canListen(): Boolean = AppGraph.uiVisible.value

    private companion object {
        const val START_WAIT_MS = 5_000L
    }
}

/**
 * The conversation in the hands-free window ([HeadsetVoiceActivity]): tasks go through [HandsFreeRun] (so a locked
 * phone stays [com.phoneuse.voice.headset.LockedHandsFree] for every turn: once locked at the start, always treated as
 * locked), and the microphone may open while the window is shown.
 */
internal class HeadsetConversationPort(
    private val context: Context,
    private val lockedAtStart: Boolean,
    private val visible: () -> Boolean,
) : ConversationPort {
    override suspend fun send(text: String): Boolean {
        HandsFreeRun.reset()
        HandsFreeRun.ask(context, text, lockedAtStart || deviceLocked(context))
        return HandsFreeRun.state.value is HandsFreeRun.State.Working
    }

    override suspend fun awaitRun(readAnswer: () -> Boolean): Boolean? {
        val done = HandsFreeRun.state.first { it !is HandsFreeRun.State.Working } as? HandsFreeRun.State.Done ?: return null
        // HandsFreeRun reads the answer itself unless the runner already does.
        return done.answer != null && readAnswer()
    }

    override fun steer(text: String): Boolean = AppGraph.runner.steer(text)

    override fun stopRun() = AppGraph.runner.stop()

    override fun canListen(): Boolean = visible()
}

package com.phoneuse.voice

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.phoneuse.voice.headset.AndroidMicRouter
import com.phoneuse.voice.headset.HandsFree
import com.phoneuse.voice.headset.HeadsetSettings
import com.phoneuse.voice.headset.ListenHandle
import com.phoneuse.voice.headset.MicLoss
import com.phoneuse.voice.headset.RoutedSpeechToText

/**
 * Runs the in-app speech recognizer without the system dialog and exposes what the mic UI draws as [state].
 * The recognised text goes to [onText] once per session. [VoiceEngines] picks the recognizer for each session's
 * language: a downloaded on-phone model ([SherpaSpeechToText]) when there is one, else Android's SpeechRecognizer
 * ([SystemSpeechToText]), except while Settings "Only local voice" is on: then never the system one, and without a
 * model a session ends at once with [VoiceError.NEEDS_MODEL]. Main thread only; call [destroy] when the UI goes.
 */
class VoiceRecognizer(
    private val context: Context,
    private val onText: (String) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onInterrupted: (String) -> Unit,
    private val onAudioActivity: () -> Unit,
    private val engines: VoiceEngines = VoiceEngines.of(context),
    /** GOLOS K89 (S6): instead of [onText] when no final result came and only the words shown so far are left; null: [onText]. */
    private val onUnfinished: ((String) -> Unit)? = null,
    /**
     * GOLOS K91 (V5, V9): the open microphone was closed from outside, with the words heard so far ("" when none).
     * Without it the words are dropped and the session ends as [VoiceError.NO_MATCH]: a cut-off phrase is no answer.
     */
    private val onTaken: ((MicLoss, String) -> Unit)? = null,
    /** K101: this microphone was opened by the app, not by the user ([ListenHandle.yields]). */
    private val yields: Boolean = false,
) {
    private val _state = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    private val main = Handler(Looper.getMainLooper())

    /** The system recognizer this device offers; [VoiceEngine.Dialog] when it has none. */
    private val systemEngine: VoiceEngine by lazy { detectEngine(context) }

    /** The recognizer of the last session; the system one is made only when "Only local voice" allows it. */
    private val slot = RecognizerSlot(
        engines,
        systemAvailable = { systemEngine != VoiceEngine.Dialog },
        // GOLOS K41: GigaAM hears the finished phrase again when it is downloaded and Settings allow it.
        local = { model, fallback -> SherpaSpeechToText(context, model, fallback = fallback, onBroken = engines::markBroken, secondPass = engines::secondPass) },
        // While "Only local voice" is on, the one system recognizer allowed is the on-device one (K20).
        system = { SystemSpeechToText(context, if (engines.onlyLocal) VoiceEngine.OnDevice else systemEngine) },
    )

    /** Bumped by every start and cancel, so callbacks from an older session are ignored. */
    private var session = 0

    /** K40: the slot's recognizer listening through the microphone Settings → Voice → Headphones picks. */
    private var routed: RoutedSpeechToText? = null
    private val routeTimers = Handler(Looper.getMainLooper())

    init {
        HandsFree.install(context)
        // GOLOS K73: the app names the system recognizer is told to expect, read once off the main thread.
        BiasingWords.warm(context)
        EyesFreeVoice.warm()
    }

    /** [r] through the chosen microphone; one wrapper per recognizer the slot made. */
    private fun routedFor(r: SpeechToText): RoutedSpeechToText =
        routed?.takeIf { it.inner === r } ?: RoutedSpeechToText(
            r,
            AndroidMicRouter(context),
            mode = HeadsetSettings::micModeNow,
            // Its own handler: the recognizer's removeCallbacksAndMessages(null) must not drop the fall-back timer.
            schedule = { ms, block ->
                val run = Runnable(block)
                routeTimers.postDelayed(run, ms)
                ({ routeTimers.removeCallbacks(run) })
            },
            settleMs = SCO_SETTLE_MS,
        ).also {
            routed?.end()
            routed = it
        }

    /** The recognizer of the current session, through its microphone route. */
    private val current: SpeechToText? get() = slot.current?.let { r -> routed?.takeIf { it.inner === r } ?: r }

    /**
     * Which recognizer this device offers: [VoiceEngine.Local] when an on-phone model is installed, else the
     * system one; [VoiceEngine.Dialog] means the caller shows the system dialog. Never the system one or the dialog
     * while "Only local voice" is on: [start] then says [VoiceError.NEEDS_MODEL]. Read on every use, so a model
     * downloaded or the setting changed meanwhile counts.
     */
    val engine: VoiceEngine
        get() = engineFor(engines.canListenLocally(), engines.onlyLocal) { systemEngine }

    /** "Only local voice" is on and no language has a usable model: nothing can listen. */
    val needsModel: Boolean get() = engines.onlyLocal && !engines.canListenLocally() && !engines.onDeviceListening

    /** GOLOS K73: Settings → Voice → "Pause at the end of a phrase", read when a session starts. */
    private val tuning = RecognitionModeStore(context)

    /**
     * Starts a session in [languageTag]. [hold]: push to talk (GOLOS K73), it listens until [stop] (the mic let go),
     * whatever the pause.
     */
    fun start(languageTag: String, hold: Boolean = false) {
        val id = ++session
        main.removeCallbacksAndMessages(null)
        val r = when (val opened = slot.open(languageTag)) {
            is RecognizerSlot.Opened.Ready -> routedFor(opened.recognizer)
            // Shown (and read by TalkBack) in place of the mic, so the user knows what to download.
            is RecognizerSlot.Opened.Failed -> return if (opened.error == VoiceError.NEEDS_MODEL) {
                fail(opened.error)
            } else {
                emit(VoiceEvent.Failed(opened.error))
            }
        }
        emit(VoiceEvent.Start)
        val options = ListenOptions(
            endPause = runCatching { tuning.endPause }.getOrDefault(EndPause.NORMAL),
            hold = hold,
            biasing = BiasingWords.now(context, languageTag),
            noSpeechMs = ListenTuning.WAIT_FOR_SPEECH_MS,
        )
        aliveAt = SystemClock.elapsedRealtime()
        if (!r.start(languageTag, Listener(id), options)) emit(VoiceEvent.Failed(VoiceError.UNAVAILABLE)) else watch(id, hold)
    }

    /** K101: when the recognizer last gave any sign of life in this session. */
    @Volatile private var aliveAt = 0L

    /**
     * K101: a recognizer in another process may be ended by the phone (ColorOS) and then never reports anything: the
     * microphone looked open for ever. No sign of life for the time [ListenWatch] gives: the session ends and says so.
     */
    private fun watch(id: Int, hold: Boolean) {
        main.postDelayed({
            val phase = _state.value.phase
            if (id == session && (phase == VoicePhase.STARTING || phase == VoicePhase.LISTENING)) {
                if (ListenWatch.dead(phase, SystemClock.elapsedRealtime() - aliveAt, hold)) dead() else watch(id, hold)
            }
        }, ListenWatch.CHECK_MS)
    }

    private fun dead() {
        val heard = _state.value.partial
        session++
        main.removeCallbacksAndMessages(null)
        releaseRecognizer()
        emit(VoiceEvent.Failed(VoiceError.UNAVAILABLE))
        if (heard.isNotBlank()) onInterrupted(heard)
    }

    /** Done: stop listening and keep what was said (the final text follows shortly). */
    fun stop() {
        if (!_state.value.listening) return
        emit(VoiceEvent.EndOfSpeech)
        awaitFinal()
        current?.stop()
    }

    /** Some engines never return a final. Recover their last words if they stop responding. */
    private fun awaitFinal() {
        val id = session
        main.removeCallbacksAndMessages(null)
        main.postDelayed({
            if (id == session && _state.value.phase == VoicePhase.PROCESSING) {
                finish(emptyList(), timedOut = true)
            }
        }, FINAL_WAIT_MS)
    }

    /** Cancel: drop what was heard. */
    fun cancel() {
        session++
        main.removeCallbacksAndMessages(null)
        current?.cancel()
        emit(VoiceEvent.Reset)
    }

    /** An external UI change ends recording but keeps any words already shown. */
    fun interrupt() {
        val heard = _state.value.partial
        cancel()
        if (heard.isNotBlank()) onInterrupted(heard)
    }

    /** GOLOS K91: a call or the app's own speech closes the microphone ([HandsFree]). */
    private fun taken(loss: MicLoss) {
        val heard = _state.value.partial
        val told = onTaken
        if (told != null) {
            cancel()
            told(loss, heard)
            return
        }
        session++
        main.removeCallbacksAndMessages(null)
        current?.cancel()
        // K95: a «нет» or «стоп» already heard to a confirmation stands; a «да» never does (K89, S6).
        val refusal = ConfirmAnswerParser.fromInterrupted(heard)
        if (refusal != null && onUnfinished != null) {
            emit(VoiceEvent.Reset)
            onUnfinished.invoke(refusal)
            return
        }
        emit(VoiceEvent.Failed(VoiceError.NO_MATCH))
    }

    /** Shows [error] inline without running the recognizer (permission denied, no dialog either). */
    fun fail(error: VoiceError) {
        emit(VoiceEvent.Start)
        emit(VoiceEvent.Failed(error))
    }

    /** Clears an error message once it has been shown. */
    fun clearError() {
        if (_state.value.phase == VoicePhase.ERROR) emit(VoiceEvent.Reset)
    }

    fun destroy() {
        interrupt()
        releaseRecognizer()
    }

    private fun releaseRecognizer() {
        routed?.end()
        routed = null
        slot.release()
    }

    private fun finish(results: List<String>, timedOut: Boolean = false) {
        val text = finalText(_state.value, results)
        session++
        main.removeCallbacksAndMessages(null)
        // A provider that never sent a terminal callback may still own the mic. Give a retry a new listener and service session.
        if (timedOut) releaseRecognizer()
        if (text == null) {
            emit(VoiceEvent.Failed(VoiceError.NO_MATCH))
        } else {
            emit(VoiceEvent.Final(results))
            com.phoneuse.speed.SpeedMarks.heard(speechEndedAt) // K62: recognition time of the task that follows
            if (onUnfinished != null && results.all { it.isBlank() }) onUnfinished.invoke(text) else onText(text)
        }
    }

    /** GOLOS K62: when the speaker stopped (end of speech or the Stop press) in the current session; null before. */
    @Volatile private var speechEndedAt: Long? = null

    private fun emit(event: VoiceEvent) {
        when (event) {
            VoiceEvent.Start -> speechEndedAt = null
            VoiceEvent.EndOfSpeech -> if (speechEndedAt == null) speechEndedAt = System.currentTimeMillis()
            else -> Unit
        }
        val was = _state.value.listening
        _state.value = _state.value.reduce(event)
        // K40: an open microphone holds the audio focus (music pauses) and stops an answer being read (barge-in).
        val now = _state.value.listening
        if (was != now) HandsFree.listening(this, now, ListenHandle(stop = ::stop, close = ::taken, yields = yields))
    }

    private inner class Listener(private val id: Int) : SpeechToText.Listener {
        private var nextAudioReport = 0L

        private fun reportAudioActivity() {
            val now = SystemClock.elapsedRealtime()
            if (now >= nextAudioReport) {
                nextAudioReport = now + AUDIO_REPORT_INTERVAL_MS
                onAudioActivity()
            }
        }

        private fun current(block: () -> Unit) {
            if (id != session) return
            aliveAt = SystemClock.elapsedRealtime()
            block()
        }

        override fun onReady() = current { emit(VoiceEvent.Ready) }

        // K91 (V13): heard while the mic is still held, before the phrase is taken as it is.
        override fun onEndingSoon() = current { VoiceCues.play(VoiceCue.WARNING) }
        override fun onBeginningOfSpeech() = current {
            emit(VoiceEvent.Ready)
            reportAudioActivity()
        }
        override fun onLevel(rmsDb: Float) = current {
            emit(VoiceEvent.Rms(rmsDb))
            if (_state.value.listening && rmsDb >= 2f) reportAudioActivity()
        }
        override fun onEndOfSpeech() = current {
            if (_state.value.listening) {
                emit(VoiceEvent.EndOfSpeech)
                awaitFinal()
            }
        }

        override fun onPartial(text: String?) = current {
            val previous = _state.value.partial
            text?.let { emit(VoiceEvent.Partial(it)) }
            val heard = _state.value.partial
            // The constructor's callback, not this listener's method of the same name.
            if (heard != previous && heard.isNotBlank()) this@VoiceRecognizer.onPartial(heard)
        }

        override fun onResults(results: List<String>) = current { finish(results) }

        override fun onError(error: VoiceError) = current {
            // A manual stop that ends in "no match" still has whatever was heard.
            if (_state.value.partial.isNotBlank() && error == VoiceError.NO_MATCH) {
                finish(emptyList())
            } else {
                val heard = _state.value.partial
                session++
                main.removeCallbacksAndMessages(null)
                emit(VoiceEvent.Failed(error))
                if (heard.isNotBlank()) onInterrupted(heard)
            }
        }
    }

    companion object {
        private const val AUDIO_REPORT_INTERVAL_MS = 10_000L

        /**
         * The in-app mic's engine: [VoiceEngine.Local] when some language has a usable model or "Only local voice"
         * is on (then [system] is not asked, so the system dialog is never opened), else [system].
         */
        fun engineFor(localModel: Boolean, onlyLocal: Boolean, system: () -> VoiceEngine): VoiceEngine =
            if (localModel || onlyLocal) VoiceEngine.Local else system()

        /** GOLOS K73: a Bluetooth headset's sound flows a moment after its call-audio link is up. */
        const val SCO_SETTLE_MS = 300L

        /** How long to wait after speech ends before using the latest partial. */
        const val FINAL_WAIT_MS = 4_000L

        fun detectEngine(context: Context): VoiceEngine {
            val services = runCatching {
                context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                    .mapNotNull { it.serviceInfo?.let { s -> s.packageName to s.name } }
            }.getOrDefault(emptyList())
            return pickVoiceEngine(services, context.packageName, VoiceEngines.onDeviceAvailable(context))
        }
    }
}

/** K101: when a recognizer that says nothing is taken for dead. Pure. */
object ListenWatch {
    const val CHECK_MS = 3_000L

    /** The microphone has not opened: longer than both waits for a headset's link and the phone's microphone after it. */
    const val START_MS = 12_000L

    /** An open one: the on-phone recognizer reports the sound ten times a second, the system's ends by itself sooner. */
    const val SILENT_MS = 20_000L

    fun dead(phase: VoicePhase, silentMs: Long, hold: Boolean): Boolean = when (phase) {
        VoicePhase.STARTING -> silentMs >= START_MS
        // Push to talk: the user holds the mic and lets it go.
        VoicePhase.LISTENING -> !hold && silentMs >= SILENT_MS
        else -> false
    }
}

/**
 * The recognizer behind [VoiceRecognizer] for each session, kept while the choice stays the same. Asks [engines]
 * which one may listen: without one ("Only local voice" on and no usable model) the session fails with
 * [VoiceError.NEEDS_MODEL] and [system] is never called; the local engine then gets no system fallback either.
 * Pure apart from the factories, so it is tested on the JVM with fakes.
 */
internal class RecognizerSlot(
    private val engines: VoiceEngines,
    private val systemAvailable: () -> Boolean,
    private val local: (model: SttModel, fallback: (() -> SpeechToText)?) -> SpeechToText,
    private val system: () -> SpeechToText,
) {
    sealed interface Opened {
        data class Ready(val recognizer: SpeechToText) : Opened
        data class Failed(val error: VoiceError) : Opened
    }

    private data class Made(val choice: VoiceEngines.Choice, val onlyLocal: Boolean, val recognizer: SpeechToText)

    private var made: Made? = null

    /** The recognizer of the last session, if any. */
    val current: SpeechToText? get() = made?.recognizer

    /** The recognizer for a session in [languageTag], or why there is none. */
    fun open(languageTag: String): Opened {
        val choice = engines.listening(languageTag) ?: return Opened.Failed(VoiceError.NEEDS_MODEL)
        if (choice == VoiceEngines.Choice.System && !systemAvailable()) return Opened.Failed(VoiceError.UNAVAILABLE)
        val onlyLocal = engines.onlyLocal
        made?.let { if (it.choice == choice && it.onlyLocal == onlyLocal) return Opened.Ready(it.recognizer) }
        release()
        val fallback = if (onlyLocal) null else system
        val r = engines.create(choice, local = { model -> local(model as SttModel, fallback) }, system = system)
            ?: return Opened.Failed(VoiceError.NEEDS_MODEL)
        made = Made(choice, onlyLocal, r)
        return Opened.Ready(r)
    }

    fun release() {
        made?.recognizer?.release()
        made = null
    }
}

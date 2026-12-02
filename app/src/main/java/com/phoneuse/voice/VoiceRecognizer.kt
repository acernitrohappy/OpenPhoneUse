package com.phoneuse.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Runs the in-app speech recognizer without the system dialog and exposes what the mic UI draws as [state].
 * The recognised text goes to [onText] once per session. [VoiceEngines] picks the recognizer for each session's
 * language: a downloaded on-phone model ([SherpaSpeechToText]) when there is one, else Android's SpeechRecognizer
 * ([SystemSpeechToText]). Main thread only; call [destroy] when the UI goes.
 */
class VoiceRecognizer(
    private val context: Context,
    private val onText: (String) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onInterrupted: (String) -> Unit,
    private val onAudioActivity: () -> Unit,
    private val engines: VoiceEngines = VoiceEngines.of(context),
) {
    private val _state = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    private val main = Handler(Looper.getMainLooper())

    /** The recognizer of the last session and the choice it was made for. */
    private var recognizer: Pair<VoiceEngines.Choice, SpeechToText>? = null

    /** Bumped by every start and cancel, so callbacks from an older session are ignored. */
    private var session = 0

    /** The system recognizer this device offers; [VoiceEngine.Dialog] when it has none. */
    private val systemEngine: VoiceEngine by lazy { detectEngine(context) }

    /**
     * Which recognizer this device offers: [VoiceEngine.Local] when an on-phone model is installed, else the
     * system one; [VoiceEngine.Dialog] means the caller shows the system dialog.
     */
    val engine: VoiceEngine by lazy { if (engines.canListenLocally()) VoiceEngine.Local else systemEngine }

    fun start(languageTag: String) {
        val choice = engines.forListening(languageTag)
        if (choice == VoiceEngines.Choice.System && systemEngine == VoiceEngine.Dialog) {
            emit(VoiceEvent.Failed(VoiceError.UNAVAILABLE))
            return
        }
        val id = ++session
        main.removeCallbacksAndMessages(null)
        val r = recognizerFor(choice)
        emit(VoiceEvent.Start)
        if (!r.start(languageTag, Listener(id))) emit(VoiceEvent.Failed(VoiceError.UNAVAILABLE))
    }

    /** Done: stop listening and keep what was said (the final text follows shortly). */
    fun stop() {
        if (!_state.value.listening) return
        emit(VoiceEvent.EndOfSpeech)
        awaitFinal()
        recognizer?.second?.stop()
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
        recognizer?.second?.cancel()
        emit(VoiceEvent.Reset)
    }

    /** An external UI change ends recording but keeps any words already shown. */
    fun interrupt() {
        val heard = _state.value.partial
        cancel()
        if (heard.isNotBlank()) onInterrupted(heard)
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
        recognizer?.second?.release()
        recognizer = null
    }

    private fun recognizerFor(choice: VoiceEngines.Choice): SpeechToText {
        recognizer?.let { (made, r) -> if (made == choice) return r }
        releaseRecognizer()
        val system = { SystemSpeechToText(context, systemEngine) }
        val r = engines.create<SpeechToText>(
            choice,
            local = { model -> SherpaSpeechToText(context, model as SttModel, fallback = system, onBroken = engines::markBroken) },
            system = system,
        )
        recognizer = choice to r
        return r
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
            onText(text)
        }
    }

    private fun emit(event: VoiceEvent) {
        _state.value = _state.value.reduce(event)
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
            if (id == session) block()
        }

        override fun onReady() = current { emit(VoiceEvent.Ready) }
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

        /** How long to wait after speech ends before using the latest partial. */
        const val FINAL_WAIT_MS = 4_000L

        fun detectEngine(context: Context): VoiceEngine {
            val services = runCatching {
                context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                    .mapNotNull { it.serviceInfo?.let { s -> s.packageName to s.name } }
            }.getOrDefault(emptyList())
            val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
            return pickVoiceEngine(services, context.packageName, onDevice)
        }
    }
}

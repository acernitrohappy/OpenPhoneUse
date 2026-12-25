package com.phoneuse.voice

import android.content.Context
import com.phoneuse.app.AppVoice
import com.phoneuse.voice.headset.MicLoss
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * K101: the microphone that opens by itself after a task's question («Какой Иван?»). Used after the question has been said.
 * It sounds the «speak» signal once it is really open, gives way to a microphone the user opens, and never opens in a call.
 */
class QuestionEar(context: Context) {
    sealed interface Heard {
        /** What was said; null: silence, or a phrase that was cut short (never an answer). */
        data class Words(val text: String?) : Heard

        /** The user opened a microphone of their own: nothing more is heard or said here. */
        data object Closed : Heard

        /** The microphone cannot be used. */
        data object Broken : Heard

        /** K105: a call (or another app) took over; what was heard by then may have been for the other person. */
        data object Interrupted : Heard
    }

    private val app = context.applicationContext

    suspend fun hear(lang: SpeechLang): Heard = withContext(Dispatchers.Main) {
        val heard = CompletableDeferred<Heard>()
        val recognizer = VoiceRecognizer(
            app,
            onText = { heard.complete(Heard.Words(it)) },
            onPartial = {},
            onInterrupted = { heard.complete(Heard.Words(null)) },
            onAudioActivity = {},
            onTaken = { loss, _ -> heard.complete(after(loss)) },
            yields = true,
        )
        val watch = launch {
            var open = false
            recognizer.state.collect { s ->
                if (s.phase == VoicePhase.LISTENING && !open) {
                    open = true
                    VoiceCues.play(VoiceCue.START)
                }
                if (s.phase == VoicePhase.ERROR) {
                    val said = after(s.error)
                    // Nothing ends in silence (K91); a microphone given to the user's own press makes no sound.
                    if (said == Heard.Broken) VoiceCues.play(VoiceCue.ERROR)
                    heard.complete(said)
                }
            }
        }
        // K105: while it listens too, not only before it opens.
        val call = launch {
            CallNow.begins(app)
            heard.complete(Heard.Interrupted)
        }
        try {
            AppVoice.awaitReader(app) // TalkBack may still be reading the question
            if (CallNow.on(app)) return@withContext Heard.Interrupted
            recognizer.start(lang.tag(Locale.getDefault()))
            val result = withTimeoutOrNull(LISTEN_MS) { heard.await() } ?: Heard.Words(null)
            // The answer and the call may come at the same moment: the call wins.
            if (CallNow.on(app)) return@withContext Heard.Interrupted
            if (result is Heard.Words) VoiceCues.play(VoiceCue.END)
            result
        } finally {
            watch.cancel()
            call.cancel()
            recognizer.destroy()
        }
    }

    companion object {
        /** A long answer still fits; the recognizer ends on silence itself. */
        const val LISTEN_MS = 30_000L

        /** Pure. */
        fun after(error: VoiceError?): Heard = if (error == VoiceError.NO_MATCH) Heard.Words(null) else Heard.Broken

        /** Pure. */
        fun after(loss: MicLoss): Heard = when (loss) {
            MicLoss.OWN_SPEECH -> Heard.Words(null)
            MicLoss.TAKEN -> Heard.Interrupted
            MicLoss.GIVEN_WAY -> Heard.Closed
        }
    }
}

package com.phoneuse.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.phoneuse.app.AppGraph
import com.phoneuse.app.ReadAloud
import com.phoneuse.i18n.Lang
import com.phoneuse.voice.headset.MicRouting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * GOLOS K91 (V10): the short signals, told apart by ear. [tone] is a ToneGenerator TONE_PROP_* (kept literal, so this
 * stays plain JVM code): made by the phone itself, with no voice model and no sound file.
 */
enum class VoiceCue(val tone: Int, val ms: Int) {
    /** «Speak»: one high beep (TONE_PROP_BEEP). Only once the microphone is really open (V2). */
    START(24, 90),

    /** The microphone is closed, what was said is taken: two quick beeps (TONE_PROP_ACK). */
    END(25, 200),

    /** Something did not work: one low buzz (TONE_PROP_NACK). */
    ERROR(26, 300),

    /** The time is nearly over: two beeps, low and high (TONE_PROP_BEEP2). */
    WARNING(28, 300),
}

/** GOLOS K91 (V10): the one place that tells the user something by sound. Nothing the voice does ends in silence. */
object VoiceCues {
    private const val TAG = "VoiceCues"
    private const val VOLUME = 60
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Sounds [cue] where the user hears it: in the headset's call link while it is up, else as media. */
    fun play(cue: VoiceCue) {
        runCatching {
            val tone = ToneGenerator(if (MicRouting.linkUp) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC, VOLUME)
            tone.startTone(cue.tone, cue.ms)
            main.postDelayed({ runCatching { tone.release() } }, cue.ms + 300L)
        }.onFailure { e -> runCatching { Log.w(TAG, "signal", e) } }
    }

    /** [cue] at once, then [text] by whatever voice may speak: without any voice the signal is still heard. */
    fun tell(context: Context, cue: VoiceCue, text: String?) {
        play(cue)
        if (!text.isNullOrBlank()) ReadAloud.speak(context, text, Lang.tag)
    }

    /** Says a line ([say]), or sounds [cue] in its place when no voice could; true when it was said. */
    suspend fun sayOrSignal(cue: VoiceCue, say: suspend () -> Boolean, play: (VoiceCue) -> Unit = ::play): Boolean {
        val said = say()
        if (!said) play(cue)
        return said
    }
}

/** GOLOS K91 (V6): whether «Without the screen» is on, kept at hand for the voice code, which cannot wait for the store. */
object EyesFreeVoice {
    @Volatile
    var on: Boolean = false
        private set

    private var following = false

    @Synchronized
    fun warm() {
        if (following) return
        following = true
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch { runCatching { AppGraph.settings.eyesFree.collect { on = it } } }
    }
}

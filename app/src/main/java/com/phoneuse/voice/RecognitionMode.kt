package com.phoneuse.voice

import android.content.Context

/**
 * GOLOS K41: Settings → Voice → Recognition. [FAST]: only the streaming recognizer (Vosk small-ru): the text is there
 * the moment the phrase ends. [ACCURATE]: the streaming one shows the words, then GigaAM hears the finished phrase
 * again and its text is taken (voice/SecondPass), when GigaAM is downloaded. [AUTO]: accurate on phones with
 * [SpeechPolicy.ACCURATE_MIN_RAM_GB] GB of memory or more, fast on the others.
 */
enum class RecognitionMode { AUTO, FAST, ACCURATE }

/** Which recognizers this phone uses and offers. Pure, so it is tested on the JVM. */
object SpeechPolicy {
    /**
     * GigaAM holds about 400 MB while it decodes (GOLOS K32 bench), beside the streaming recognizer and the local
     * language model: phones with less memory get only Vosk offered and used by default.
     */
    const val ACCURATE_MIN_RAM_GB = 8

    /** GigaAM is suggested in the setup and listed in the model manager. */
    fun offerAccurate(ramGb: Int): Boolean = ramGb >= ACCURATE_MIN_RAM_GB

    /**
     * A model of the manager's speech list is shown: GigaAM only where it is offered, or when it is already on the
     * phone or being downloaded (so it can be deleted or cancelled). Every other model is always shown.
     */
    fun listed(modelIsAccurate: Boolean, ramGb: Int, onPhoneOrLoading: Boolean): Boolean =
        !modelIsAccurate || offerAccurate(ramGb) || onPhoneOrLoading

    /** The second pass runs: GigaAM is on the phone and the setting asks for it ([RecognitionMode]). */
    fun useSecondPass(mode: RecognitionMode, ramGb: Int, accurateInstalled: Boolean): Boolean = accurateInstalled && when (mode) {
        RecognitionMode.FAST -> false
        RecognitionMode.ACCURATE -> true
        RecognitionMode.AUTO -> offerAccurate(ramGb)
    }

    /** The stored name of a mode; an unknown or missing one is [RecognitionMode.AUTO]. */
    fun parse(name: String?): RecognitionMode = RecognitionMode.entries.firstOrNull { it.name == name } ?: RecognitionMode.AUTO
}

/**
 * Where [RecognitionMode] is kept: the app's own small preferences file (read on the spot by voice/VoiceEngines when a
 * phrase starts, so no suspending store is needed). Nothing is written until the owner picks a mode.
 */
class RecognitionModeStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var mode: RecognitionMode
        get() = SpeechPolicy.parse(prefs.getString(KEY, null))
        set(value) {
            prefs.edit().putString(KEY, value.name).apply()
        }

    /**
     * GOLOS K73: Settings → Voice → "Pause at the end of a phrase". Until the owner picks one: [EndPause.NORMAL], or
     * [EndPause.LONG] with «Without the screen» on (GOLOS K91, V6).
     */
    var endPause: EndPause
        get() = ListenTuning.pause(prefs.getString(PAUSE_KEY, null), EyesFreeVoice.on)
        set(value) {
            prefs.edit().putString(PAUSE_KEY, value.name).apply()
        }

    companion object {
        const val FILE = "golos_voice"
        private const val KEY = "recognition"
        private const val PAUSE_KEY = "end_pause"
    }
}

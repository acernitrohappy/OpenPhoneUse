package com.phoneuse.voice

import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

/**
 * One voice that reads text aloud, one text at a time (a new one replaces the last). [SystemTextToSpeech] is
 * Android's TextToSpeech; [SherpaTextToSpeech] runs a downloaded sherpa-onnx model on the phone. [VoiceEngines]
 * picks one; [com.phoneuse.app.ReadAloud] is what the app calls. Text is plain (no Markdown).
 */
interface TextToSpeechEngine {
    /** Whether this voice can speak [locale] (may start the engine). */
    suspend fun canSpeak(locale: Locale): Boolean

    /** Starts reading [text] in [locale], replacing whatever was being read, and returns at once. */
    fun speak(text: String, locale: Locale)

    /**
     * Reads [text] in [locale] and returns once it has been said: true, or false when it could not be (no engine,
     * an error, or [stop] / another reading replaced it). Cancelling the caller silences it.
     */
    suspend fun speakAndWait(text: String, locale: Locale): Boolean

    /** Silences it now; a waiting [speakAndWait] returns false. */
    fun stop()
}

/**
 * GOLOS K91 (V1): which reading is the current one, and [speaking] with it, under one lock. Before, a stop that came
 * while the voice was still loading cleared [speaking] and the reading then set it for good: the music stayed lowered
 * and the headset button «stopped» a silent answer. Pure.
 */
class ReadingGate(private val speaking: MutableStateFlow<Boolean>) {
    private var current = 0

    /** A new reading, replacing the one before; its number. */
    @Synchronized
    fun next(): Int = ++current

    @Synchronized
    fun isCurrent(id: Int): Boolean = id == current

    /** Reading [id] is about to be heard; false when it was stopped or replaced meanwhile (then it must stay silent). */
    @Synchronized
    fun start(id: Int): Boolean {
        if (id != current) return false
        speaking.value = true
        return true
    }

    /** Reading [id] is over, or never came to a sound; nothing when another one took its place. */
    @Synchronized
    fun end(id: Int) {
        if (id == current) speaking.value = false
    }

    /** Whatever is read or about to be read is not any more. */
    @Synchronized
    fun stop() {
        current++
        speaking.value = false
    }
}

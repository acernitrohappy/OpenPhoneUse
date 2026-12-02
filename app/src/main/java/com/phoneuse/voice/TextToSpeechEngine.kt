package com.phoneuse.voice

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

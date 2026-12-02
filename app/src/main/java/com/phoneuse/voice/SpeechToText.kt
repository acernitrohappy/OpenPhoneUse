package com.phoneuse.voice

/**
 * One speech recognizer behind the in-app mic ([VoiceRecognizer]): streams what it hears as partial text and ends
 * with the final text. [SystemSpeechToText] is Android's SpeechRecognizer; [SherpaSpeechToText] runs a downloaded
 * sherpa-onnx model on the phone. [VoiceEngines] picks one. Main thread only; events arrive on the main thread.
 */
interface SpeechToText {
    /**
     * Opens the microphone and listens in [languageTag] (BCP-47), sending this session's events to [listener].
     * False when it could not start at all; then no event follows.
     */
    fun start(languageTag: String, listener: Listener): Boolean

    /** Done: stop listening and keep what was heard; the final text follows. */
    fun stop()

    /** Drop what was heard. */
    fun cancel()

    /** Frees the recognizer; a later [start] makes a new one. */
    fun release()

    /** What one session reports, in the order a recognizer reports it. */
    interface Listener {
        /** The microphone is open. */
        fun onReady()

        fun onBeginningOfSpeech()

        /** Input loudness, on SpeechRecognizer's onRmsChanged scale (roughly -2..10 dB). */
        fun onLevel(rmsDb: Float)

        /** The best guess so far (null when the recognizer sent none). */
        fun onPartial(text: String?)

        /** Silence after speech: no more audio is taken. */
        fun onEndOfSpeech()

        /** The final candidates, best first (may be empty). */
        fun onResults(results: List<String>)

        fun onError(error: VoiceError)
    }
}

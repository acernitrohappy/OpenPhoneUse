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

    /**
     * As [start], with GOLOS K73's [options] (the pause that ends a phrase, push to talk, biasing words). A recognizer
     * that has no use for them listens as [start] does.
     */
    fun start(languageTag: String, listener: Listener, options: ListenOptions): Boolean = start(languageTag, listener)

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

        /** GOLOS K91 (V13): the longest session is nearly over; what was said so far will be taken. */
        fun onEndingSoon() = Unit

        /** Silence after speech: no more audio is taken. */
        fun onEndOfSpeech()

        /** The final candidates, best first (may be empty). */
        fun onResults(results: List<String>)

        fun onError(error: VoiceError)
    }
}

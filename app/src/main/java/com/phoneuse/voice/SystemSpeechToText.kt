package com.phoneuse.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * [SpeechToText] on Android's SpeechRecognizer, run without the system dialog: the recognizer [engine] names
 * ([VoiceRecognizer.detectEngine]: the on-device one first, K20). The same recognizer is kept between sessions until
 * [release]. A named service (Google's) may send the audio to its servers; every session asks it to stay offline
 * ([PREFER_OFFLINE]). Main thread only.
 */
class SystemSpeechToText(private val context: Context, private val engine: VoiceEngine) : SpeechToText {
    private var recognizer: SpeechRecognizer? = null
    private var recognizerEngine: VoiceEngine? = null

    override fun start(languageTag: String, listener: SpeechToText.Listener): Boolean = start(languageTag, listener, ListenOptions())

    override fun start(languageTag: String, listener: SpeechToText.Listener, options: ListenOptions): Boolean {
        val r = recognizerFor(engine) ?: return false
        r.setRecognitionListener(Bridge(listener))
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // K20 (audit finding 5): ask the recognizer to stay on the phone where it can.
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, PREFER_OFFLINE)
        // K73: a pause between words must not end the phrase; app names and frequent commands are expected (API 33+).
        for ((key, value) in ListenTuning.systemExtras(options, Build.VERSION.SDK_INT)) {
            when (value) {
                is Long -> intent.putExtra(key, value)
                is ArrayList<*> -> intent.putStringArrayListExtra(key, ArrayList(value.filterIsInstance<String>()))
            }
        }
        return try {
            r.startListening(intent)
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "speech recognition could not start", e)
            false
        }
    }

    override fun stop() {
        runCatching { recognizer?.stopListening() }
    }

    override fun cancel() {
        runCatching { recognizer?.cancel() }
    }

    override fun release() {
        recognizer?.let { runCatching { it.destroy() } }
        recognizer = null
    }

    private fun recognizerFor(engine: VoiceEngine): SpeechRecognizer? {
        recognizer?.let { if (recognizerEngine == engine) return it }
        release()
        recognizer = try {
            when (engine) {
                is VoiceEngine.Service -> SpeechRecognizer.createSpeechRecognizer(context, ComponentName(engine.packageName, engine.className))
                VoiceEngine.OnDevice -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else null
                VoiceEngine.Dialog, VoiceEngine.Local -> null
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "speech recognizer could not be created", e)
            null
        }
        recognizerEngine = engine
        return recognizer
    }

    /** SpeechRecognizer's callbacks, passed on as they come. */
    private class Bridge(private val listener: SpeechToText.Listener) : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = listener.onReady()
        override fun onBeginningOfSpeech() = listener.onBeginningOfSpeech()
        override fun onRmsChanged(rmsdB: Float) = listener.onLevel(rmsdB)
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = listener.onEndOfSpeech()
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
        // K73: the stable words and the tail still being decided (Google's UNSTABLE_TEXT), so the phrase's end is kept.
        override fun onPartialResults(partialResults: Bundle?) = listener.onPartial(
            PhraseJoin.partial(texts(partialResults).firstOrNull(), partialResults?.getStringArrayList(PhraseJoin.UNSTABLE_TEXT)?.firstOrNull()),
        )
        override fun onResults(results: Bundle?) = listener.onResults(texts(results))
        override fun onError(error: Int) = listener.onError(voiceErrorOf(error))

        private fun texts(bundle: Bundle?): List<String> =
            bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
    }

    companion object {
        private const val TAG = "VoiceRecognizer"

        /** RecognizerIntent.EXTRA_PREFER_OFFLINE for every system session (K20). */
        const val PREFER_OFFLINE = true
    }
}

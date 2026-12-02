package com.phoneuse.app

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * "소리 내어 읽기": replies read with the system text-to-speech, one at a time (a new one replaces the last).
 * The engine starts on first use; text asked for before it is ready is spoken once it is.
 */
object ReadAloud {
    private const val TAG = "ReadAloud"
    private const val UTTERANCE = "phoneuse-reply"
    private const val CONFIRM = "phoneuse-confirm"

    /** How long a spoken confirmation waits for the engine to start. */
    private const val INIT_WAIT_MS = 5_000L

    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: Pair<String, Locale>? = null

    /** Callers waiting for the engine to start: completed with it, or null when it is unavailable. */
    private val starting = mutableListOf<CompletableDeferred<TextToSpeech?>>()

    /** The last chunk of each [speakAndWait], completed when it ends: true once said, false on error or stop. */
    private val finished = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    /** Each reading's chunks share a number; only the last chunk's end clears [speaking]. */
    private var reading = 0

    @Volatile
    private var lastChunk: String? = null

    private val _speaking = MutableStateFlow(false)

    /** True while a reply is being read; the chat's menu offers "읽기 멈추기" then. */
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /** Reads [text] (Markdown marks dropped) in [language] (a BCP-47 tag; null = the device language). */
    @Synchronized
    fun speak(context: Context, text: String, language: String? = null) {
        val plain = plain(text)
        if (plain.isBlank()) return
        val locale = language?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()
        val engine = tts
        if (engine == null) {
            pending = plain to locale
            tts = TextToSpeech(context.applicationContext) { status -> onInit(status) }
            return
        }
        if (!ready) {
            pending = plain to locale
            return
        }
        say(engine, plain, locale)
    }

    @Synchronized
    fun stop() {
        pending = null
        lastChunk = null
        tts?.stop()
        _speaking.value = false
        finished.values.forEach { it.complete(false) }
        finished.clear()
    }

    @Synchronized
    private fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "text-to-speech unavailable ($status)")
            engine.shutdown()
            tts = null
            pending = null
            starting.forEach { it.complete(null) }
            starting.clear()
            return
        }
        ready = true
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _speaking.value = true
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId == lastChunk) _speaking.value = false
                utteranceId?.let { finished.remove(it)?.complete(true) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == lastChunk) _speaking.value = false
                utteranceId?.let { finished.remove(it)?.complete(false) }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == lastChunk) _speaking.value = false
                utteranceId?.let { finished.remove(it)?.complete(false) }
            }
        })
        pending?.let { (text, locale) -> say(engine, text, locale) }
        pending = null
        starting.forEach { it.complete(engine) }
        starting.clear()
    }

    /** The started engine, starting it if needed; null when there is none or it takes too long. */
    private suspend fun engine(context: Context): TextToSpeech? {
        val waiter = synchronized(this) {
            val engine = tts
            if (engine != null && ready) return engine
            CompletableDeferred<TextToSpeech?>().also {
                starting += it
                if (engine == null) tts = TextToSpeech(context.applicationContext) { status -> onInit(status) }
            }
        }
        return withTimeoutOrNull(INIT_WAIT_MS) { waiter.await() }.also {
            if (it == null) synchronized(this) { starting.remove(waiter) }
        }
    }

    /** Whether the engine can speak [locale] (starting the engine if needed). */
    suspend fun canSpeak(context: Context, locale: Locale): Boolean {
        val engine = engine(context) ?: return false
        return runCatching { engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)
    }

    /**
     * Speaks [text] in [locale] and returns once it has been said: true, or false when it could not be (no engine,
     * an error, or another reading replaced it). Cancelling the caller silences it. Used by the spoken confirmation,
     * which listens only after the question has been read, so the microphone does not hear the speaker.
     */
    suspend fun speakAndWait(context: Context, text: String, locale: Locale): Boolean {
        val plain = plain(text)
        if (plain.isBlank()) return false
        val engine = engine(context) ?: return false
        val done = CompletableDeferred<Boolean>()
        val last = synchronized(this) {
            pending = null
            say(engine, plain, locale, CONFIRM) { id -> finished[id] = done } ?: return false
        }
        try {
            return done.await()
        } finally {
            if (finished.remove(last) != null) stop()
        }
    }

    private fun say(
        engine: TextToSpeech,
        text: String,
        locale: Locale,
        prefix: String = UTTERANCE,
        beforeSpeak: (String) -> Unit = {},
    ): String? {
        if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) engine.language = locale
        // Long answers go in pieces the engine accepts; the first flushes whatever was being read.
        val max = TextToSpeech.getMaxSpeechInputLength() - 1
        val parts = text.chunked(max)
        val id = ++reading
        val last = "$prefix-$id-${parts.lastIndex}"
        lastChunk = last
        beforeSpeak(last)
        parts.forEachIndexed { i, part ->
            val queued = engine.speak(part, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "$prefix-$id-$i")
            if (queued != TextToSpeech.SUCCESS) {
                finished.remove(last)
                return null
            }
        }
        return last
    }

    /** The reply as it should sound: no Markdown marks, links read by their text. */
    fun plain(markdown: String): String =
        markdown
            .replace(Regex("""```[\s\S]*?```"""), " ")
            .replace(Regex("""!?\[([^\]]*)]\((?:[^()]|\([^()]*\))*\)"""), "$1")
            .replace(Regex("""(?m)^\s{0,3}(#{1,6}\s+|>\s?|[-*+]\s+|\d+\.\s+)"""), "")
            .replace(Regex("""[*_`~|]"""), "")
            .replace(Regex("""[ \t]+"""), " ")
            .trim()
}

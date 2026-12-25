package com.phoneuse.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * GOLOS K91 (V16): how long the system voice may take. It lives in another process, and one that has died or hung never
 * reports back: before, «speaking» then stayed on and a spoken question waited for ever. Pure.
 */
object SpeechLimits {
    /** The engine has not started by then: given up, and tried anew with the next text. */
    const val ENGINE_START_MS = 15_000L

    /** Room for the first sound of a reading. */
    private const val READ_START_MS = 15_000L

    /** Even the slowest speech rate says a character faster than this (about 70 ms at the normal one). */
    private const val CHAR_MS = 400L

    /** A reading of [chars] characters is over by then, whatever the engine says. */
    fun readMs(chars: Int): Long = READ_START_MS + chars * CHAR_MS
}

/**
 * [TextToSpeechEngine] on Android's TextToSpeech (the code [com.phoneuse.app.ReadAloud] had before GOLOS K10).
 * The engine starts on first use; text asked for before it is ready is spoken once it is. [speaking] is true while
 * a reading is heard.
 *
 * GOLOS K92: [offlineOnly] (while Settings "Only local voice" is on and no local voice is downloaded) speaks only with a
 * voice that works on the device ([OfflineSystemVoice]); without one [canSpeak] is false and nothing is said.
 *
 * [speaking] is also true from just before a reading (K91, V5: the microphones close first). Every wait has a limit
 * ([SpeechLimits], K91).
 */
class SystemTextToSpeech(
    context: Context,
    private val speaking: MutableStateFlow<Boolean>,
    private val offlineOnly: Boolean = false,
) : TextToSpeechEngine {
    private val context = context.applicationContext

    private var tts: TextToSpeech? = null
    private var ready = false
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** The engine reported before its constructor returned (no engine at all does). */
    private var earlyStatus: Int? = null
    private var pending: Pair<String, Locale>? = null

    /** Callers waiting for the engine to start: completed with it, or null when it is unavailable. */
    private val starting = mutableListOf<CompletableDeferred<TextToSpeech?>>()

    /** The last chunk of each [speakAndWait], completed when it ends: true once said, false on error or stop. */
    private val finished = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    /** Each reading's chunks share a number; only the last chunk's end clears [speaking]. */
    private var reading = 0

    @Volatile
    private var lastChunk: String? = null

    @Synchronized
    override fun speak(text: String, locale: Locale) {
        val engine = tts
        if (engine == null) {
            pending = text to locale
            startEngine()
            return
        }
        if (!ready) {
            pending = text to locale
            return
        }
        say(engine, text, locale)
    }

    @Synchronized
    override fun stop() {
        pending = null
        lastChunk = null
        tts?.stop()
        speaking.value = false
        finished.values.forEach { it.complete(false) }
        finished.clear()
    }

    @Synchronized
    private fun startEngine() {
        earlyStatus = null
        val engine = TextToSpeech(context) { status -> onInit(status) }
        tts = engine
        earlyStatus?.let { onInit(it) }
        main.postDelayed({ if (stillStarting(engine)) unavailable("no answer") }, SpeechLimits.ENGINE_START_MS)
    }

    @Synchronized
    private fun stillStarting(engine: TextToSpeech): Boolean = tts === engine && !ready

    /** There is no engine now; what was to be read is signalled, not swallowed. The next text tries again. */
    @Synchronized
    private fun unavailable(why: String) {
        Log.w(TAG, "text-to-speech unavailable ($why)")
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
        if (pending != null) VoiceCues.play(VoiceCue.ERROR)
        pending = null
        starting.forEach { it.complete(null) }
        starting.clear()
    }

    @Synchronized
    private fun onInit(status: Int) {
        val engine = tts
        if (engine == null) {
            earlyStatus = status
            return
        }
        if (status != TextToSpeech.SUCCESS) {
            unavailable(status.toString())
            return
        }
        ready = true
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                com.phoneuse.speed.SpeedMarks.speaking() // K62
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId == lastChunk) speaking.value = false
                utteranceId?.let { finished.remove(it)?.complete(true) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == lastChunk) speaking.value = false
                utteranceId?.let { finished.remove(it)?.complete(false) }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == lastChunk) speaking.value = false
                utteranceId?.let { finished.remove(it)?.complete(false) }
            }
        })
        pending?.let { (text, locale) -> say(engine, text, locale) }
        pending = null
        starting.forEach { it.complete(engine) }
        starting.clear()
    }

    /** The started engine, starting it if needed; null when there is none or it takes too long. */
    private suspend fun engine(): TextToSpeech? {
        val waiter = synchronized(this) {
            val engine = tts
            if (engine != null && ready) return engine
            CompletableDeferred<TextToSpeech?>().also {
                starting += it
                if (engine == null) startEngine()
            }
        }
        return withTimeoutOrNull(INIT_WAIT_MS) { waiter.await() }.also {
            if (it == null) synchronized(this) { starting.remove(waiter) }
        }
    }

    override suspend fun canSpeak(locale: Locale): Boolean {
        val engine = engine() ?: return false
        if (offlineOnly) return offlineVoice(engine, locale) != null
        return runCatching { engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)
    }

    /** The engine's own voice for [locale] that needs no network, or null. */
    private fun offlineVoice(engine: TextToSpeech, locale: Locale): Voice? {
        val voices = runCatching { engine.voices }.getOrNull().orEmpty().filterNotNull()
        val picked = OfflineSystemVoice.pick(voices.map(::describe), locale) ?: return null
        return voices.firstOrNull { it.name == picked.name && !it.isNetworkConnectionRequired }
    }

    private fun describe(v: Voice): SystemVoice = SystemVoice(
        name = v.name.orEmpty(),
        locale = v.locale ?: Locale.ROOT,
        networkRequired = v.isNetworkConnectionRequired,
        notInstalled = v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true,
        quality = v.quality,
    )

    /** Sets a voice that works on the device; false (and nothing may be said) when there is none or it was refused. */
    private fun useOfflineVoice(engine: TextToSpeech, locale: Locale): Boolean {
        val voice = offlineVoice(engine, locale) ?: return false
        if (runCatching { engine.setVoice(voice) }.getOrDefault(TextToSpeech.ERROR) != TextToSpeech.SUCCESS) return false
        // What the engine really took, not what was asked: an engine that keeps a network voice stays silent.
        return runCatching { engine.voice?.isNetworkConnectionRequired == false }.getOrDefault(false)
    }

    override suspend fun speakAndWait(text: String, locale: Locale): Boolean {
        val engine = engine() ?: return false
        val done = CompletableDeferred<Boolean>()
        val last = synchronized(this) {
            pending = null
            say(engine, text, locale, CONFIRM) { id -> finished[id] = done } ?: return false
        }
        try {
            return withTimeoutOrNull(SpeechLimits.readMs(text.length)) { done.await() } ?: false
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
        if (offlineOnly) {
            if (!useOfflineVoice(engine, locale)) return null
        } else if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = locale
        }
        pace(engine)
        // Long answers go in pieces the engine accepts; the first flushes whatever was being read.
        val max = TextToSpeech.getMaxSpeechInputLength() - 1
        val parts = text.chunked(max)
        val id = ++reading
        val last = "$prefix-$id-${parts.lastIndex}"
        lastChunk = last
        beforeSpeak(last)
        // K91 (V5): now, not at the engine's onStart: whoever listens closes the microphone before the first sound.
        speaking.value = true
        main.postDelayed({ timeUp(last) }, SpeechLimits.readMs(text.length))
        parts.forEachIndexed { i, part ->
            val queued = engine.speak(part, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "$prefix-$id-$i")
            if (queued != TextToSpeech.SUCCESS) {
                finished.remove(last)
                lastChunk = null
                speaking.value = false
                VoiceCues.play(VoiceCue.ERROR)
                return null
            }
        }
        return last
    }

    /** An engine that was given a rate of ours keeps it. */
    private var paced = false

    /** K100: the user's «говори медленнее» on top of the speed set in the phone's own settings; untouched until it is asked for. */
    private fun pace(engine: TextToSpeech) {
        val rate = SpeechPace.rate
        if (rate == 1f && !paced) return
        val phone = runCatching { android.provider.Settings.Secure.getInt(context.contentResolver, android.provider.Settings.Secure.TTS_DEFAULT_RATE, 100) }.getOrDefault(100)
        engine.setSpeechRate(phone.coerceIn(10, 600) / 100f * rate)
        paced = true
    }

    /** K91 (V16): the reading [last] ends must be over by now; if the engine never said so, it is ended here. */
    @Synchronized
    private fun timeUp(last: String) {
        if (last == lastChunk && speaking.value) stop()
    }

    private companion object {
        const val TAG = "ReadAloud"
        const val UTTERANCE = "phoneuse-reply"
        const val CONFIRM = "phoneuse-confirm"

        /** How long a spoken confirmation waits for the engine to start. */
        const val INIT_WAIT_MS = 5_000L
    }
}

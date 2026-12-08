package com.phoneuse.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * [TextToSpeechEngine] on the phone: a sherpa-onnx voice ([TtsModel], Supertonic) makes the audio on a worker
 * thread and it is played as it comes; nothing leaves the phone and no audio is written anywhere. When the model
 * does not load, [onBroken] is told and this and later readings use [fallback]; without one (Settings "Only local
 * voice", GOLOS K13) nothing is read and nothing else speaks. [speaking] is true while heard. [load] is replaced in
 * JVM tests.
 */
class SherpaTextToSpeech(
    private val model: TtsModel,
    private val speaking: MutableStateFlow<Boolean>,
    private val fallback: (() -> TextToSpeechEngine)?,
    private val onBroken: (LocalVoiceModel) -> Unit,
    private val load: (TtsModel) -> OfflineTts = SherpaModels::tts,
) : TextToSpeechEngine {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "sherpa-tts").apply { isDaemon = true } }

    /** Bumped by every reading and every stop; a reading that is no longer current stops at its next chunk. */
    private val reading = AtomicInteger()

    @Volatile
    private var track: AudioTrack? = null

    @Volatile
    private var failed = false

    override suspend fun canSpeak(locale: Locale): Boolean =
        if (failed) fallback?.invoke()?.canSpeak(locale) ?: false else locale.language in model.languages

    override fun speak(text: String, locale: Locale) {
        if (failed) {
            fallback?.invoke()?.speak(text, locale)
            return
        }
        val id = begin()
        worker.execute {
            val said = say(id, text, locale)
            val other = fallback
            if (said == null && other != null) main.post { other().speak(text, locale) }
        }
    }

    override suspend fun speakAndWait(text: String, locale: Locale): Boolean {
        if (failed) return fallback?.invoke()?.speakAndWait(text, locale) ?: false
        val id = begin()
        val done = CompletableDeferred<Boolean?>()
        worker.execute { done.complete(say(id, text, locale)) }
        val said = try {
            done.await()
        } catch (e: CancellationException) {
            if (reading.get() == id) stop()
            throw e
        }
        // The model did not load: the system voice says it instead, unless only the local voice may speak.
        return said ?: fallback?.invoke()?.speakAndWait(text, locale) ?: false
    }

    override fun stop() {
        reading.incrementAndGet()
        silence()
        speaking.value = false
    }

    /** A new reading replaces the one being heard. */
    private fun begin(): Int {
        val id = reading.incrementAndGet()
        silence()
        return id
    }

    private fun silence() {
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    /** Makes and plays [text]; true once heard to the end, false when stopped or failed, null when the model did not load. */
    private fun say(id: Int, text: String, locale: Locale): Boolean? {
        if (reading.get() != id) return false
        val tts = try {
            load(model)
        } catch (t: Throwable) {
            warn("local voice did not load", t)
            failed = true
            onBroken(model)
            return null
        }
        val out = openTrack(tts.sampleRate()) ?: return false
        track = out
        var written = 0L
        try {
            out.play()
            speaking.value = true
            val config = GenerationConfig(sid = VOICE, speed = 1.0f, extra = mapOf("lang" to locale.language))
            // GOLOS K74: nothing may be thrown out of this callback. It runs inside sherpa-onnx's native generate(); an
            // exception left pending there makes its next JNI call (NewFloatArray) abort the whole process (SIGABRT in
            // libc, thread «sherpa-tts», seen on the owner's phone 08.12 12:40 and 15:08). Any failure stops this reading.
            var broken: Throwable? = null
            tts.generateWithConfigAndCallback(text, config) { samples ->
                try {
                    if (reading.get() != id) return@generateWithConfigAndCallback 0
                    if (written == 0L) runCatching { com.phoneuse.speed.SpeedMarks.speaking() } // K62: the first sound
                    val n = out.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                    if (n < 0) return@generateWithConfigAndCallback 0 // the track was stopped or is gone
                    written += samples.size
                    if (reading.get() == id) 1 else 0
                } catch (t: Throwable) {
                    broken = t
                    0
                }
            }
            broken?.let { warn("local speech stopped", it); return false }
            // Let the last of it play out.
            val deadline = SystemClock.elapsedRealtime() + written * 1000 / tts.sampleRate() + DRAIN_SLACK_MS
            while (reading.get() == id && out.playbackHeadPosition < written && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(DRAIN_POLL_MS)
            }
            return reading.get() == id && written > 0
        } catch (t: Throwable) {
            warn("local speech failed", t)
            return false
        } finally {
            runCatching { out.stop() }
            out.release()
            if (track === out) track = null
            if (reading.get() == id) speaking.value = false
        }
    }

    private fun openTrack(sampleRate: Int): AudioTrack? {
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (min <= 0) return null
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(min, sampleRate / 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: RuntimeException) {
            warn("audio output could not be opened", e)
            null
        }
    }

    /** android.util.Log is a stub that throws in JVM tests; a log line must never end a reading. */
    private fun warn(message: String, t: Throwable) {
        runCatching { Log.w(TAG, message, t) }
    }

    companion object {
        private const val TAG = "SherpaTextToSpeech"

        /** The voice style in voice.bin (Supertonic 3 has 10); S9 (K77) speaks its test phrases with the same one. */
        const val VOICE = 0
        private const val DRAIN_POLL_MS = 20L
        private const val DRAIN_SLACK_MS = 2_000L
    }
}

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

/**
 * [TextToSpeechEngine] on the phone: a sherpa-onnx voice ([TtsModel], Supertonic) makes the audio on a worker
 * thread and it is played as it comes; nothing leaves the phone and no audio is written anywhere. When the model
 * does not load, [onBroken] is told and this and later readings use [fallback]; without one (Settings "Only local
 * voice", GOLOS K13) nothing is read and nothing else speaks. [speaking] is true while heard. [load] is replaced in
 * JVM tests.
 */
class SherpaTextToSpeech(
    private val model: TtsModel,
    speaking: MutableStateFlow<Boolean>,
    private val fallback: (() -> TextToSpeechEngine)?,
    private val onBroken: (LocalVoiceModel) -> Unit,
    private val load: (TtsModel) -> OfflineTts = SherpaModels::tts,
) : TextToSpeechEngine {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "sherpa-tts").apply { isDaemon = true } }

    /** The current reading and [speaking]; a reading that is no longer current stops at its next chunk (K91, V1). */
    private val reading = ReadingGate(speaking)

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
            // Not after a stop: the voice may have taken seconds to fail (K91, V1).
            if (said == null && other != null) {
                main.post { if (reading.isCurrent(id)) other().speak(text, locale) }
            } else if (said != true && reading.isCurrent(id)) {
                VoiceCues.play(VoiceCue.ERROR) // K101: it could not be read (no sound output, a broken voice): not silence
            }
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
            if (reading.isCurrent(id)) stop()
            throw e
        }
        // The model did not load: the system voice says it instead, unless only the local voice may speak.
        if (said != null) return said
        if (!reading.isCurrent(id)) return false
        return fallback?.invoke()?.speakAndWait(text, locale) ?: false
    }

    override fun stop() {
        reading.stop()
        silence()
    }

    /** A new reading replaces the one being heard. */
    private fun begin(): Int {
        val id = reading.next()
        silence()
        return id
    }

    private fun silence() {
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    /** Makes and plays [text]; true once heard to the end, false when stopped or failed, null when the model did not load. */
    private fun say(id: Int, text: String, locale: Locale): Boolean? = try {
        play(id, text, locale)
    } finally {
        // However it went, also without a sound (no voice, no audio output).
        reading.end(id)
    }

    private fun play(id: Int, text: String, locale: Locale): Boolean? {
        if (!reading.isCurrent(id)) return false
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
            if (!reading.start(id)) return false
            out.play()
            val config = GenerationConfig(sid = VOICE, speed = SpeechPace.rate, extra = mapOf("lang" to locale.language))
            // GOLOS K78: no callback into Kotlin from inside sherpa-onnx's native generate() any more. With one, the
            // owner's phone still died (SIGABRT, thread «sherpa-tts», CheckJNI NewPrimitiveArray in
            // generateWithConfigImpl; 12:40, 15:08 and 21:45 on 08.12, the last after K74). The reply is cut into
            // sentences, each made whole (no callback) under one lock for the shared voice, then played.
            for (piece in SherpaAudio.speechPieces(text)) {
                if (!reading.isCurrent(id)) break
                val audio = synchronized(SherpaModels.TTS_LOCK) { tts.generateWithConfig(piece, config) }
                val samples = audio.samples
                if (samples.isEmpty()) continue
                if (!reading.isCurrent(id)) break
                if (written == 0L) runCatching { com.phoneuse.speed.SpeedMarks.speaking() } // K62: the first sound
                val n = out.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                if (n < 0) break // the track was stopped or is gone
                written += samples.size
            }
            // Let the last of it play out.
            val deadline = SystemClock.elapsedRealtime() + written * 1000 / tts.sampleRate() + DRAIN_SLACK_MS
            while (reading.isCurrent(id) && out.playbackHeadPosition < written && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(DRAIN_POLL_MS)
            }
            return reading.isCurrent(id) && written > 0
        } catch (t: Throwable) {
            warn("local speech failed", t)
            return false
        } finally {
            runCatching { out.stop() }
            out.release()
            if (track === out) track = null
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

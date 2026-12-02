package com.phoneuse.diagnostics

import com.phoneuse.voice.SpeechToText
import com.phoneuse.voice.VoiceError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** The on-phone recognizer as the check uses it: load once, then recognise a whole recording (blocking calls). */
interface SpeechProbe {
    /** "vosk" (transducer) or "t-one" (CTC). */
    val engine: String

    fun load()

    /** The text heard in [samples] (mono, -1..1) at [sampleRate]. */
    fun recognize(samples: FloatArray, sampleRate: Int): String
}

/** The on-phone voice as the check uses it (blocking calls). */
interface VoiceProbe {
    /** [synthesisMs]: making the audio only (it is made whole, then [played]). */
    data class Spoken(val sampleRate: Int, val samples: Long, val synthesisMs: Long, val played: Boolean)

    fun load()

    /**
     * Makes [text] in [language] into memory, then plays it; [onAudio] is called when the first piece of audio is
     * ready (when streamed playback would start).
     */
    fun speak(text: String, language: String, onAudio: () -> Unit): Spoken
}

/**
 * The voice part of the check (GOLOS K23): the local recognizer on the recording that ships with the app (and on a
 * phrase the user says when asked), and the local voice on a fixed phrase. Nothing is written to disk and nothing
 * leaves the phone. Pure apart from the probes, so it is tested on the JVM.
 */
class VoiceDiagnostics(
    private val limits: DiagnosticLimits = DiagnosticLimits(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    suspend fun speech(probe: SpeechProbe?, recording: ByteArray?): SpeechSection {
        if (probe == null) return SpeechSection(CheckStatus.SKIPPED, null, null, null, null, "no local recognizer for Russian")
        val started = clock()
        val loaded = try {
            Blocking.within(limits.loadMs) { probe.load() }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return SpeechSection(CheckStatus.FAILED, probe.engine, clock() - started, null, null, errorText(t))
        }
        if (loaded == null) return SpeechSection(CheckStatus.TIMEOUT, probe.engine, clock() - started, null, null, "loading took longer than ${limits.loadMs / 1000} s")
        val loadMs = clock() - started
        val audio = recording?.let { Wav.read(it) }
            ?: return SpeechSection(CheckStatus.FAILED, probe.engine, loadMs, null, null, "the built-in recording could not be read")
        val sample = recognize(probe, audio)
        return SpeechSection(sample.status, probe.engine, loadMs, sample, null, null)
    }

    private suspend fun recognize(probe: SpeechProbe, audio: Wav.Audio): RecognitionResult {
        val expected = DiagnosticInputs.SPOKEN_PHRASE
        val started = clock()
        val heard = try {
            Blocking.within(limits.recognizeMs) { probe.recognize(audio.samples, audio.sampleRate) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return RecognitionResult(CheckStatus.FAILED, expected, null, null, audio.durationMs, clock() - started, null, errorText(t))
        }
        val ms = clock() - started
        if (heard == null) return RecognitionResult(CheckStatus.TIMEOUT, expected, null, null, audio.durationMs, ms, null, "no result within ${limits.recognizeMs / 1000} s")
        val rtf = if (audio.durationMs > 0) (ms.toDouble() / audio.durationMs).round2() else null
        return RecognitionResult(CheckStatus.OK, expected, heard.take(MAX_HEARD), wordsMatched(expected, heard), audio.durationMs, ms, rtf, null)
    }

    suspend fun voice(probe: VoiceProbe?): VoiceSection {
        val phrase = DiagnosticInputs.VOICE_PHRASE
        if (probe == null) return VoiceSection(CheckStatus.SKIPPED, null, phrase, null, null, null, null, null, false, "no local voice")
        val started = clock()
        val loaded = try {
            Blocking.within(limits.loadMs) { probe.load() }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return VoiceSection(CheckStatus.FAILED, clock() - started, phrase, null, null, null, null, null, false, errorText(t))
        }
        if (loaded == null) return VoiceSection(CheckStatus.TIMEOUT, clock() - started, phrase, null, null, null, null, null, false, "loading took longer than ${limits.loadMs / 1000} s")
        val loadMs = clock() - started
        val begun = clock()
        val firstAt = AtomicLong(-1)
        fun first(): Long? = firstAt.get().takeIf { it >= 0 }
        val spoken = try {
            Blocking.within(limits.speakMs) { probe.speak(phrase, "ru") { firstAt.compareAndSet(-1, clock() - begun) } }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return VoiceSection(CheckStatus.FAILED, loadMs, phrase, first(), null, null, null, null, false, errorText(t))
        }
        if (spoken == null) return VoiceSection(CheckStatus.TIMEOUT, loadMs, phrase, first(), clock() - begun, null, null, null, false, "not done within ${limits.speakMs / 1000} s")
        val audioMs = if (spoken.sampleRate > 0) spoken.samples * 1000 / spoken.sampleRate else 0
        val rtf = if (audioMs > 0) (spoken.synthesisMs.toDouble() / audioMs).round2() else null
        val status = if (audioMs > 0) CheckStatus.OK else CheckStatus.FAILED
        return VoiceSection(status, loadMs, phrase, first(), spoken.synthesisMs, audioMs, rtf, spoken.sampleRate, spoken.played, if (audioMs > 0) null else "no audio was made")
    }

    /**
     * Listens once with [stt] for the phrase the user was asked to say: the text, and the time from the end of speech
     * to the final text. Call on the main thread (the recognizers want it).
     */
    suspend fun listen(stt: SpeechToText, languageTag: String = "ru-RU"): RecognitionResult {
        val expected = DiagnosticInputs.SPOKEN_PHRASE
        val done = CompletableDeferred<Pair<String?, VoiceError?>>()
        val started = clock()
        var spoke: Long? = null
        var ended: Long? = null
        val listener = object : SpeechToText.Listener {
            override fun onReady() {}
            override fun onBeginningOfSpeech() { if (spoke == null) spoke = clock() }
            override fun onLevel(rmsDb: Float) {}
            override fun onPartial(text: String?) {}
            override fun onEndOfSpeech() { ended = clock() }
            override fun onResults(results: List<String>) { done.complete(results.firstOrNull() to null) }
            override fun onError(error: VoiceError) { done.complete(null to error) }
        }
        if (!stt.start(languageTag, listener)) {
            return RecognitionResult(CheckStatus.FAILED, expected, null, null, null, null, null, "the recognizer did not start")
        }
        val outcome = try {
            withTimeoutOrNull(limits.listenMs) { done.await() }
        } finally {
            if (!done.isCompleted) stt.cancel()
        }
        if (outcome == null) return RecognitionResult(CheckStatus.TIMEOUT, expected, null, null, null, null, null, "nothing heard within ${limits.listenMs / 1000} s")
        val (heard, error) = outcome
        val end = clock()
        val recognizeMs = ended?.let { end - it }
        val audioMs = spoke?.let { s -> (ended ?: end) - s } ?: ended?.let { it - started }
        if (error != null) return RecognitionResult(CheckStatus.FAILED, expected, null, null, audioMs, recognizeMs, null, "recognizer error ${error.name}")
        val text = heard.orEmpty()
        return RecognitionResult(
            if (text.isEmpty()) CheckStatus.FAILED else CheckStatus.OK, expected, text.take(MAX_HEARD),
            wordsMatched(expected, text), audioMs, recognizeMs, null, if (text.isEmpty()) "nothing recognised" else null,
        )
    }

    companion object {
        /** The longest heard text kept in the report. */
        const val MAX_HEARD = 120

        /** Share of [expected]'s words that are in [heard] (case, «ё» and punctuation aside), 0..1. */
        fun wordsMatched(expected: String, heard: String): Double {
            val want = words(expected)
            if (want.isEmpty()) return 0.0
            val got = words(heard).toMutableList()
            var hit = 0
            for (w in want) if (got.remove(w)) hit++
            return (hit.toDouble() / want.size).round2()
        }

        private fun words(text: String): List<String> =
            text.lowercase(Locale.ROOT).replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    }
}

/** Reads a PCM WAV recording (16-bit, mono or stereo) into floats. Pure, for the built-in test recording. */
object Wav {
    data class Audio(val samples: FloatArray, val sampleRate: Int) {
        val durationMs: Long get() = if (sampleRate > 0) samples.size * 1000L / sampleRate else 0

        override fun equals(other: Any?) = other is Audio && other.sampleRate == sampleRate && other.samples.contentEquals(samples)
        override fun hashCode() = samples.contentHashCode() * 31 + sampleRate
    }

    /** The recording, or null when [bytes] is not a 16-bit PCM WAV file. Stereo is mixed down to mono. */
    fun read(bytes: ByteArray): Audio? {
        if (bytes.size < 44) return null
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (tag(bytes, 0) != "RIFF" || tag(bytes, 8) != "WAVE") return null
        var pos = 12
        var channels = 0
        var rate = 0
        var bits = 0
        var format = 0
        while (pos + 8 <= bytes.size) {
            val id = tag(bytes, pos)
            val size = b.getInt(pos + 4)
            val body = pos + 8
            if (size < 0 || body + size > bytes.size && id != "data") return null
            when (id) {
                "fmt " -> {
                    format = b.getShort(body).toInt()
                    channels = b.getShort(body + 2).toInt()
                    rate = b.getInt(body + 4)
                    bits = b.getShort(body + 14).toInt()
                }
                "data" -> {
                    if (format != 1 || bits != 16 || channels !in 1..2 || rate <= 0) return null
                    val end = minOf(bytes.size, body + size)
                    val frames = (end - body) / (2 * channels)
                    val out = FloatArray(frames)
                    for (i in 0 until frames) {
                        var sum = 0f
                        for (c in 0 until channels) sum += b.getShort(body + (i * channels + c) * 2) / 32768f
                        out[i] = sum / channels
                    }
                    return Audio(out, rate)
                }
            }
            pos = body + size + (size and 1)
        }
        return null
    }

    private fun tag(bytes: ByteArray, at: Int): String = String(bytes, at, 4, Charsets.US_ASCII)
}

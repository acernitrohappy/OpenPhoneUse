package com.phoneuse.voice

import kotlin.math.log10
import kotlin.math.sqrt

/** The pure parts of the on-phone recognizer's audio path ([SherpaSpeechToText]): no Android, tested on the JVM. */
object SherpaAudio {
    /** The microphone is read at this rate, mono, 16-bit; the recognizer resamples when its model wants another. */
    const val SAMPLE_RATE = 16_000

    /** One read: 100 ms. */
    const val CHUNK = SAMPLE_RATE / 10

    /** Silence fed after a manual stop so the model's last frames are decoded. */
    const val TAIL_PADDING = SAMPLE_RATE * 3 / 10

    /**
     * GOLOS K77: the microphone's own buffer, 2 s (it was 0.4 s). While the first pass decodes the pre-roll ([PreRoll],
     * seconds of audio at once on a slow first load) nobody reads the microphone; a buffer shorter than that decode lost
     * the words said meanwhile.
     */
    const val MIC_BUFFER_BYTES = SAMPLE_RATE * 2 * 2

    /** A session longer than this ends as if the speaker had paused (the recognizer's own rule stops at 20 s). */
    const val MAX_SESSION_MS = 60_000L

    /**
     * GOLOS K77: [samples] at [from] Hz as [to] Hz (S9: the local voice speaks at its own rate, the recognizers hear
     * 16 kHz). A windowed-sinc low-pass at the lower rate's Nyquist, so going down does not alias. Pure.
     */
    fun resample(samples: FloatArray, from: Int, to: Int): FloatArray {
        require(from > 0 && to > 0) { "rates must be positive" }
        if (from == to || samples.isEmpty()) return samples.copyOf()
        val ratio = to.toDouble() / from
        val cutoff = minOf(1.0, ratio) * 0.95
        val halfWidth = (RESAMPLE_TAPS / cutoff).toInt()
        val n = (samples.size * ratio).toLong().toInt()
        return FloatArray(n) { i ->
            val center = i / ratio
            val first = maxOf(0, kotlin.math.ceil(center - halfWidth).toInt())
            val last = minOf(samples.size - 1, kotlin.math.floor(center + halfWidth).toInt())
            var sum = 0.0
            var weights = 0.0
            for (j in first..last) {
                val x = j - center
                val sinc = if (x == 0.0) 1.0 else kotlin.math.sin(Math.PI * x * cutoff) / (Math.PI * x * cutoff)
                val window = 0.5 + 0.5 * kotlin.math.cos(Math.PI * x / (halfWidth + 1))
                val w = sinc * window
                sum += samples[j] * w
                weights += w
            }
            if (weights == 0.0) 0f else (sum / weights).toFloat()
        }
    }

    /** Zero crossings of the resampler's sinc on each side. */
    private const val RESAMPLE_TAPS = 12

    /** 16-bit PCM to floats in -1..1. */
    fun toFloat(pcm: ShortArray, n: Int): FloatArray = FloatArray(n) { pcm[it] / 32768f }

    /**
     * Loudness of [samples] on SpeechRecognizer's onRmsChanged scale (roughly -2..10), which the waveform and the
     * "speaking" check use: -50 dBFS and below is about -2, -2 dBFS is 10.
     *
     * GOLOS K91 (V8): exactly [NO_SOUND_LEVEL] only when there is no sound at all (a mute headset sends zeros); a live
     * microphone in a silent room is a little above it, so it is not taken for a dead one.
     */
    fun levelDb(samples: FloatArray): Float {
        val dbfs = dbfs(samples)
        if (dbfs <= DIGITAL_SILENCE_DB) return NO_SOUND_LEVEL
        return ((dbfs + 50) / 4 - 2).toFloat().coerceIn(QUIET_LEVEL, 10f)
    }

    /** The loudness of [samples] in dBFS; [DIGITAL_SILENCE_DB] for zeros or nothing. */
    fun dbfs(samples: FloatArray): Double {
        if (samples.isEmpty()) return DIGITAL_SILENCE_DB
        var sum = 0.0
        for (s in samples) sum += s * s
        val rms = sqrt(sum / samples.size)
        return if (rms <= 1e-5) DIGITAL_SILENCE_DB else 20 * log10(rms)
    }

    const val DIGITAL_SILENCE_DB = -100.0

    /** onRmsChanged's lowest level: no sound. */
    const val NO_SOUND_LEVEL = -2f
    private const val QUIET_LEVEL = -1.9f

    /**
     * GOLOS K78: a reply cut for the local voice: sentences (after . ! ? … and line ends), a long one cut further at
     * commas or spaces, so no piece is longer than [maxChars]. Empty pieces are dropped; the words stay in order.
     */
    fun speechPieces(text: String, maxChars: Int = 220): List<String> {
        val out = ArrayList<String>()
        for (sentence in text.split(Regex("(?<=[.!?…])\\s+|\\n+"))) {
            var rest = sentence.trim()
            while (rest.length > maxChars) {
                val comma = rest.lastIndexOf(',', maxChars - 1)
                val space = rest.lastIndexOf(' ', maxChars - 1)
                val end = when {
                    comma > maxChars / 3 -> comma + 1
                    space > maxChars / 3 -> space
                    else -> maxChars
                }
                out += rest.substring(0, end).trim()
                rest = rest.substring(end).trim()
            }
            if (rest.isNotEmpty()) out += rest
        }
        return out.filter { it.isNotBlank() }
    }
}

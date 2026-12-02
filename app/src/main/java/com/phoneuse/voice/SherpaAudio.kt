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

    /** A session longer than this ends as if the speaker had paused (the recognizer's own rule stops at 20 s). */
    const val MAX_SESSION_MS = 60_000L

    /** 16-bit PCM to floats in -1..1. */
    fun toFloat(pcm: ShortArray, n: Int): FloatArray = FloatArray(n) { pcm[it] / 32768f }

    /**
     * Loudness of [samples] on SpeechRecognizer's onRmsChanged scale (roughly -2..10), which the waveform and the
     * "speaking" check use: -50 dBFS and below is -2, -2 dBFS is 10.
     */
    fun levelDb(samples: FloatArray): Float {
        if (samples.isEmpty()) return -2f
        var sum = 0.0
        for (s in samples) sum += s * s
        val rms = sqrt(sum / samples.size)
        val dbfs = if (rms <= 1e-9) -100.0 else 20 * log10(rms)
        return ((dbfs + 50) / 4 - 2).toFloat().coerceIn(-2f, 10f)
    }
}

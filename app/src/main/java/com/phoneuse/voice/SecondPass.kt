package com.phoneuse.voice

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GOLOS K41: the second pass of the two-pass scheme. The streaming recognizer (Vosk small-ru, [SherpaSpeechToText])
 * shows the words while the user speaks; once the phrase has ended, this hears the same audio again with a more
 * accurate recognizer of whole phrases (GigaAM) and its text becomes the task's text. When the second pass is not
 * ready in [budgetMs], fails, is still busy with the previous phrase, or hears nothing, the streamed text stays: the
 * user never waits longer than [budgetMs] and never gets less than the first pass gave.
 *
 * The audio stays in memory: nothing is written or sent. [load] makes the recognizer (slow the first time: hundreds
 * of MB), so [prepare] starts it as soon as listening begins; it runs on one worker thread of its own, which a
 * native decode cannot be interrupted on, so a late decode finishes there and is dropped. Pure apart from the
 * recognizer [load] gives, so it is tested on the JVM with fakes.
 */
class SecondPass(
    private val load: () -> PhraseRecognizer,
    private val budgetMs: Long = BUDGET_MS,
    /** The recognizer did not load or failed: the caller stops offering this model until it is reinstalled. */
    private val onBroken: () -> Unit = {},
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sherpa-second-pass").apply { isDaemon = true }
    },
) {
    /** A recognizer of whole phrases: 16 kHz mono float samples in, text out. */
    fun interface PhraseRecognizer {
        fun recognize(samples: FloatArray, sampleRate: Int): String
    }

    /** Which text a phrase got and why (for tests and the log). */
    enum class Source { SECOND_PASS, FIRST_PASS_TIMEOUT, FIRST_PASS_BUSY, FIRST_PASS_FAILED, FIRST_PASS_EMPTY, FIRST_PASS_NO_AUDIO, FIRST_PASS_TOO_LONG, FIRST_PASS_LONGER }

    data class Result(val text: String, val source: Source)

    @Volatile private var recognizer: PhraseRecognizer? = null
    @Volatile private var broken = false
    private val decoding = AtomicBoolean(false)
    private var loading: Future<*>? = null

    /** Starts loading the recognizer in the background (no-op when it is loaded or loading). Call when listening starts. */
    @Synchronized
    fun prepare() {
        if (broken || recognizer != null || loading?.isDone == false) return
        loading = runCatching { worker.submit(Callable { loaded() }) }.getOrNull()
    }

    /**
     * The text for a finished phrase: [samples] heard again within the budget, else [firstPass]. Blocks the caller
     * (the streaming recognizer's own thread) for at most [budgetMs].
     */
    fun refine(audio: PhraseAudio, firstPass: String): Result {
        if (audio.overflowed) return Result(firstPass, Source.FIRST_PASS_TOO_LONG)
        return refine(audio.samples(), audio.sampleRate, firstPass)
    }

    /** As [refine] above, for samples already in one array. */
    fun refine(samples: FloatArray, sampleRate: Int, firstPass: String): Result {
        if (broken) return Result(firstPass, Source.FIRST_PASS_FAILED)
        if (samples.isEmpty()) return Result(firstPass, Source.FIRST_PASS_NO_AUDIO)
        // The decode of an earlier phrase still runs (it missed its budget): do not queue behind it.
        if (!decoding.compareAndSet(false, true)) return Result(firstPass, Source.FIRST_PASS_BUSY)
        val task = try {
            worker.submit(
                Callable {
                    try {
                        loaded().recognize(samples, sampleRate).trim()
                    } finally {
                        decoding.set(false)
                    }
                },
            )
        } catch (e: RuntimeException) {
            decoding.set(false)
            return Result(firstPass, Source.FIRST_PASS_FAILED)
        }
        return try {
            val text = task.get(budgetMs, TimeUnit.MILLISECONDS)
            choose(firstPass, text)
        } catch (e: TimeoutException) {
            // Left to finish on the worker; its text is not used.
            Result(firstPass, Source.FIRST_PASS_TIMEOUT)
        } catch (e: ExecutionException) {
            markBroken()
            Result(firstPass, Source.FIRST_PASS_FAILED)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Result(firstPass, Source.FIRST_PASS_TIMEOUT)
        }
    }

    /** Frees the worker thread; the loaded recognizer itself is kept by [SherpaModels]. */
    fun shutdown() {
        worker.shutdownNow()
    }

    private fun loaded(): PhraseRecognizer {
        recognizer?.let { return it }
        return try {
            load().also { recognizer = it }
        } catch (t: Throwable) {
            markBroken()
            throw t
        }
    }

    private fun markBroken() {
        if (broken) return
        broken = true
        runCatching(onBroken)
    }

    companion object {
        /** How long the user may wait after the phrase for the accurate text (GOLOS K41 card: 2.5 s). */
        const val BUDGET_MS = 2_500L

        private fun letters(text: String): Int = text.count { it.isLetterOrDigit() }

        /** The second pass's text when it heard something and lost nothing, else the first pass's. */
        fun choose(firstPass: String, secondPass: String?): Result {
            val second = secondPass?.trim().orEmpty()
            if (second.isEmpty()) return Result(firstPass, Source.FIRST_PASS_EMPTY)
            // GOLOS K76: the second pass (GigaAM, Russian only) drops words it does not know — «WhatsApp бизнес» came out
            // «бизнес», «ответь на сообщение» «ответь». It may fix the first pass's letters, never shorten the phrase.
            // Counted in letters, not words: «ю туп» → «ютуб» is a fix, «ватсап бизнес» → «бизнес» a loss.
            if (letters(second) * 4 < letters(firstPass) * 3) return Result(firstPass.trim(), Source.FIRST_PASS_LONGER)
            // GOLOS K91 (V4): nor lose a single word that matters: «не отправляй» → «отправляй», «кофе» → «ко».
            if (PhraseLoss.lost(firstPass, second)) return Result(firstPass.trim(), Source.FIRST_PASS_LONGER)
            return Result(second, Source.SECOND_PASS)
        }
    }
}

/**
 * The audio of one phrase, kept in memory for the second pass (never written anywhere). Past [maxSeconds] it stops
 * keeping: such a long phrase is left to the first pass ([SecondPass.Source.FIRST_PASS_TOO_LONG]).
 */
class PhraseAudio(val sampleRate: Int = SherpaAudio.SAMPLE_RATE, maxSeconds: Int = MAX_SECONDS) {
    private val max = sampleRate * maxSeconds
    private var data = FloatArray(sampleRate * 4)
    private var size = 0

    var overflowed = false
        private set

    val sampleCount: Int get() = size

    fun append(chunk: FloatArray) {
        if (overflowed) return
        if (size + chunk.size > max) {
            overflowed = true
            data = FloatArray(0)
            size = 0
            return
        }
        if (size + chunk.size > data.size) data = data.copyOf(maxOf(size + chunk.size, minOf(max, data.size * 2)))
        chunk.copyInto(data, size)
        size += chunk.size
    }

    fun samples(): FloatArray = data.copyOf(size)

    companion object {
        /** GigaAM was trained on phrases of up to about 25-30 s; a command is far shorter. */
        const val MAX_SECONDS = 30
    }
}

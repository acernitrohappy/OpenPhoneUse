package com.phoneuse.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * GOLOS K41: the second pass gives GigaAM's text when it comes in time, and the streamed (Vosk) text otherwise:
 * after the time limit, on a failure, while the previous phrase is still decoding, or when it heard nothing.
 */
class SecondPassTest {
    private val phrase = FloatArray(16_000) { 0.1f }

    private fun pass(budgetMs: Long = 2_000, onBroken: () -> Unit = {}, recognize: (FloatArray) -> String) =
        SecondPass(load = { SecondPass.PhraseRecognizer { samples, _ -> recognize(samples) } }, budgetMs = budgetMs, onBroken = onBroken)

    @Test fun `the second pass's text is taken when it comes in time`() {
        val p = pass { "позвони сергею" }
        val r = p.refine(phrase, 16_000, "позвони сергей")
        assertEquals(SecondPass.Result("позвони сергею", SecondPass.Source.SECOND_PASS), r)
        p.shutdown()
    }

    @Test fun `it hears exactly the audio of the phrase`() {
        var heard: FloatArray? = null
        val p = pass { heard = it; "да" }
        val audio = PhraseAudio()
        audio.append(floatArrayOf(0.1f, 0.2f))
        audio.append(floatArrayOf(0.3f))
        assertEquals("да", p.refine(audio, "та").text)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f), heard, 0f)
        p.shutdown()
    }

    @Test fun `past the time limit the streamed text stays and the caller does not wait for the decode`() {
        val release = CountDownLatch(1)
        val p = pass(budgetMs = 100) { release.await(5, TimeUnit.SECONDS); "поздно" }
        val started = System.nanoTime()
        val r = p.refine(phrase, 16_000, "открой телеграм")
        val waitedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(SecondPass.Result("открой телеграм", SecondPass.Source.FIRST_PASS_TIMEOUT), r)
        assertTrue("waited $waitedMs ms", waitedMs < 1_500)
        // The late decode still runs: the next phrase does not queue behind it.
        assertEquals(SecondPass.Source.FIRST_PASS_BUSY, p.refine(phrase, 16_000, "сделай громче").source)
        release.countDown()
        p.shutdown()
    }

    @Test fun `once the late decode is done the next phrase gets the second pass again`() {
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val p = pass(budgetMs = 100) { if (calls.incrementAndGet() == 1) release.await(5, TimeUnit.SECONDS); "второй" }
        assertEquals(SecondPass.Source.FIRST_PASS_TIMEOUT, p.refine(phrase, 16_000, "первый").source)
        release.countDown()
        var r = p.refine(phrase, 16_000, "первый")
        // The first decode may still be finishing its last line: give it a moment.
        repeat(20) { if (r.source == SecondPass.Source.FIRST_PASS_BUSY) { Thread.sleep(50); r = p.refine(phrase, 16_000, "первый") } }
        assertEquals(SecondPass.Result("второй", SecondPass.Source.SECOND_PASS), r)
        p.shutdown()
    }

    @Test fun `a slow model load counts against the time limit`() {
        val p = SecondPass(load = { Thread.sleep(1_000); SecondPass.PhraseRecognizer { _, _ -> "поздно" } }, budgetMs = 100)
        assertEquals(SecondPass.Source.FIRST_PASS_TIMEOUT, p.refine(phrase, 16_000, "быстро").source)
        p.shutdown()
    }

    @Test fun `prepare loads the model once, ahead of the phrase`() {
        val loads = AtomicInteger()
        val loaded = CountDownLatch(1)
        val p = SecondPass(load = { loads.incrementAndGet(); loaded.countDown(); SecondPass.PhraseRecognizer { _, _ -> "готово" } })
        p.prepare()
        p.prepare()
        assertTrue(loaded.await(5, TimeUnit.SECONDS))
        assertEquals("готово", p.refine(phrase, 16_000, "x").text)
        p.prepare()
        assertEquals("готово", p.refine(phrase, 16_000, "x").text)
        assertEquals(1, loads.get())
        p.shutdown()
    }

    @Test fun `a model that does not load keeps the streamed text and is reported broken once`() {
        val broken = AtomicInteger()
        val p = SecondPass(load = { throw UnsatisfiedLinkError("no native library") }, onBroken = { broken.incrementAndGet() })
        assertEquals(SecondPass.Result("позвони маме", SecondPass.Source.FIRST_PASS_FAILED), p.refine(phrase, 16_000, "позвони маме"))
        // Not tried again.
        assertEquals(SecondPass.Source.FIRST_PASS_FAILED, p.refine(phrase, 16_000, "позвони маме").source)
        assertEquals(1, broken.get())
        p.shutdown()
    }

    @Test fun `a decode that throws keeps the streamed text`() {
        val broken = AtomicInteger()
        val p = pass(onBroken = { broken.incrementAndGet() }) { throw IllegalStateException("onnx") }
        assertEquals(SecondPass.Result("включи фонарик", SecondPass.Source.FIRST_PASS_FAILED), p.refine(phrase, 16_000, "включи фонарик"))
        assertEquals(1, broken.get())
        p.shutdown()
    }

    @Test fun `an empty second pass keeps the streamed text`() {
        val p = pass { "   " }
        assertEquals(SecondPass.Result("включи фонарик", SecondPass.Source.FIRST_PASS_EMPTY), p.refine(phrase, 16_000, "включи фонарик"))
        assertEquals(SecondPass.Source.FIRST_PASS_NO_AUDIO, p.refine(FloatArray(0), 16_000, "x").source)
        p.shutdown()
    }

    @Test fun `a phrase longer than the limit is left to the first pass and not kept in memory`() {
        val p = pass { "не должно" }
        val audio = PhraseAudio(sampleRate = 10, maxSeconds = 1)
        audio.append(FloatArray(8))
        assertFalse(audio.overflowed)
        audio.append(FloatArray(8))
        assertTrue(audio.overflowed)
        assertEquals(0, audio.sampleCount)
        assertEquals(SecondPass.Result("длинная", SecondPass.Source.FIRST_PASS_TOO_LONG), p.refine(audio, "длинная"))
        p.shutdown()
    }

    @Test fun `the choice rule`() {
        assertEquals(SecondPass.Result("б", SecondPass.Source.SECOND_PASS), SecondPass.choose("а", " б "))
        assertEquals(SecondPass.Result("а", SecondPass.Source.FIRST_PASS_EMPTY), SecondPass.choose("а", null))
        assertEquals(2_500L, SecondPass.BUDGET_MS)
    }

    @Test fun `K76 the second pass never shortens the phrase`() {
        assertEquals(
            SecondPass.Result("открой ватсап бизнес", SecondPass.Source.FIRST_PASS_LONGER),
            SecondPass.choose("открой ватсап бизнес", "бизнес"),
        )
        assertEquals(
            SecondPass.Result("ответь на сообщение", SecondPass.Source.FIRST_PASS_LONGER),
            SecondPass.choose("ответь на сообщение", "ответь"),
        )
        // Same length or longer: its letters are better, it is taken.
        assertEquals(SecondPass.Result("открой ютуб", SecondPass.Source.SECOND_PASS), SecondPass.choose("открой ю туп", "открой ютуб"))
        assertEquals(SecondPass.Result("найди кофе рядом", SecondPass.Source.SECOND_PASS), SecondPass.choose("найди кофе", "найди кофе рядом"))
    }

    @Test fun `K76 the trace keeps the last ten phrases and counts words`() {
        VoiceTrace.clear()
        repeat(12) { VoiceTrace.add(VoiceTrace.Phrase(1_000L * it, 3, 2, SecondPass.Source.FIRST_PASS_LONGER, VoiceTrace.End.PAUSE, false)) }
        assertEquals(10, VoiceTrace.last().size)
        assertEquals(2_000L, VoiceTrace.last().first().speechMs)
        assertEquals(3, VoiceTrace.words("  открой  ватсап бизнес "))
        assertEquals(0, VoiceTrace.words(null))
        VoiceTrace.clear()
    }
}

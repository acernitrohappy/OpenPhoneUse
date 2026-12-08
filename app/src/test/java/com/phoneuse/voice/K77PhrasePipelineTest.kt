package com.phoneuse.voice

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * GOLOS K77: the one way from samples to a phrase's text ([PhrasePipeline]) that the microphone and S9 share, with a
 * fake recognizer ([FakeVoice]): the end of the phrase on the recording's own time, the pause in the middle, the first
 * word after the silence, the held mic let go on the last syllable (before K77 and after), the second pass's choice.
 */
class K77PhrasePipelineTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    private val voice = FakeVoice()

    private fun silence(s: Double) = FloatArray((s * SherpaAudio.SAMPLE_RATE).toInt())

    private fun concat(vararg parts: FloatArray): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    private class Run(val heard: PhrasePipeline.Heard, val phrase: PhrasePipeline.Phrase)

    private fun run(
        samples: FloatArray,
        options: ListenOptions = ListenOptions(),
        stopAt: Int? = null,
        stopTail: Int = PhrasePipeline.STOP_TAIL_SAMPLES,
        pass: SecondPass? = null,
        early: FloatArray = FloatArray(0),
    ): Run {
        val stream = voice.stream()
        val feed = PhrasePipeline.ArrayFeed(samples)
        val session = object : PhrasePipeline.Session {
            override fun stopAsked() = stopAt != null && feed.position >= stopAt
        }
        val audio = pass?.let { PhraseAudio() }
        val heard = PhrasePipeline.hear(stream, feed, options, session, PhrasePipeline::sampleMs, audio, early, stopTail)
        return Run(heard, PhrasePipeline.finish(stream, pass, audio))
    }

    @Test fun `a phrase after half a second of silence is heard whole and ends on the pause, by the samples' time`() {
        val speech = voice.say("открой ватсап бизнес")
        val r = run(concat(silence(0.5), speech, silence(4.5)))
        assertEquals("открой ватсап бизнес", r.phrase.text)
        assertEquals(VoiceTrace.End.PAUSE, r.heard.end)
        val speechEnd = (0.5 * 16_000).toInt() + speech.size
        // Ended after the speech: rule 2 (1 s of silence) and the chosen pause (1.8 s) on the recording's clock.
        assertTrue(r.heard.fedSamples > speechEnd + 16_000)
        assertTrue(r.heard.fedSamples < speechEnd + 3 * 16_000)
    }

    @Test fun `a pause of 0,8 s in the middle does not end the phrase`() {
        val r = run(concat(silence(0.5), voice.say("открой мой инстаграм копию"), silence(0.8), voice.say("и поставь три лайка"), silence(4.5)))
        assertEquals("открой мой инстаграм копию и поставь три лайка", r.phrase.text)
        assertEquals(VoiceTrace.End.PAUSE, r.heard.end)
    }

    @Test fun `with the short pause a longer gap ends the phrase before its last words, and it shows`() {
        val first = concat(silence(0.5), voice.say("ответь"))
        val all = concat(first, silence(2.5), voice.say("на сообщение"), silence(4.5))
        val r = run(all, ListenOptions(endPause = EndPause.SHORT))
        assertEquals("ответь", r.phrase.text)
        assertEquals(VoiceTrace.End.PAUSE, r.heard.end)
        assertTrue("ended before the last word", r.heard.fedSamples < all.size - (4.5 * 16_000).toInt())
    }

    @Test fun `the pre-roll's first word reaches the recognizer`() {
        val speech = voice.say("позвони маме")
        val early = concat(silence(0.5), speech.copyOfRange(0, speech.size / 2))
        val r = run(concat(speech.copyOfRange(speech.size / 2, speech.size), silence(4.5)), early = early)
        assertEquals("позвони маме", r.phrase.text)
    }

    @Test fun `before K77 a held mic let go on the last syllable lost the last word, now the tail is heard`() {
        val speech = voice.say("открой мой инстаграм копию и поставь лайки")
        val all = concat(silence(0.5), speech, silence(4.5))
        val releaseAt = (0.5 * 16_000).toInt() + speech.size - (0.25 * 16_000).toInt()
        val hold = ListenOptions(hold = true)
        val before = run(all, hold, stopAt = releaseAt, stopTail = 0)
        assertEquals("открой мой инстаграм копию и поставь", before.phrase.text)
        assertEquals(VoiceTrace.End.RELEASED, before.heard.end)
        val after = run(all, hold, stopAt = releaseAt)
        assertEquals("открой мой инстаграм копию и поставь лайки", after.phrase.text)
        assertEquals(VoiceTrace.End.RELEASED, after.heard.end)
        assertTrue(after.heard.fedSamples >= releaseAt + PhrasePipeline.STOP_TAIL_SAMPLES)
        assertTrue(before.heard.fedSamples < releaseAt + SherpaAudio.CHUNK)
    }

    @Test fun `a held mic is never ended by a pause, only by letting go`() {
        val all = concat(silence(0.5), voice.say("ответь"), silence(3.0), voice.say("на сообщение"), silence(1.0))
        val r = run(all, ListenOptions(hold = true), stopAt = all.size - 8_000)
        assertEquals("ответь на сообщение", r.phrase.text)
        assertEquals(VoiceTrace.End.RELEASED, r.heard.end)
    }

    @Test fun `the second pass that drops the first word does not shorten the phrase, a fix of letters is taken`() {
        val all = concat(silence(0.5), voice.say("открой ватсап бизнес"), silence(4.5))
        val dropping = SecondPass(load = { SecondPass.PhraseRecognizer { _, _ -> "бизнес" } })
        val r = run(all, pass = dropping)
        assertEquals("открой ватсап бизнес", r.phrase.text)
        assertEquals(SecondPass.Source.FIRST_PASS_LONGER, r.phrase.taken)
        dropping.shutdown()
        val fixing = SecondPass(load = { SecondPass.PhraseRecognizer { _, _ -> "открой вотсап бизнес" } })
        val f = run(all, pass = fixing)
        assertEquals("открой вотсап бизнес", f.phrase.text)
        assertEquals(SecondPass.Source.SECOND_PASS, f.phrase.taken)
        assertEquals(3, f.phrase.secondWords)
        fixing.shutdown()
    }

    @Test fun `the second pass hears exactly the samples the first pass got`() {
        val all = concat(silence(0.5), voice.say("что на экране"), silence(4.5))
        var heard = 0
        val pass = SecondPass(load = { SecondPass.PhraseRecognizer { s, _ -> heard = s.size; "что на экране" } })
        val r = run(all, pass = pass)
        assertEquals(r.heard.fedSamples, heard.toLong())
        pass.shutdown()
    }

    @Test fun `the screen's join keeps the longer partial when the final is only its end`() {
        val heard = PhrasePipeline.Heard(PhrasePipeline.Outcome.ENDED, VoiceTrace.End.PAUSE, 3_000, "открой ватсап бизнес", 48_000)
        assertEquals("открой ватсап бизнес", PhrasePipeline.joined(PhrasePipeline.Phrase("бизнес", "бизнес", null, null), heard))
        assertEquals("открой", PhrasePipeline.joined(PhrasePipeline.Phrase("", "", null, null), heard.copy(partial = "открой")))
    }

    @Test fun `a cancel is quiet and a failing microphone is told`() {
        val stream = voice.stream()
        val cancelled = PhrasePipeline.hear(stream, PhrasePipeline.ArrayFeed(silence(1.0)), ListenOptions(), object : PhrasePipeline.Session {
            override fun cancelled() = true
        }, PhrasePipeline::sampleMs)
        assertEquals(PhrasePipeline.Outcome.CANCELLED, cancelled.outcome)
        val failed = PhrasePipeline.hear(voice.stream(), { PhrasePipeline.Read.Failed }, ListenOptions(), object : PhrasePipeline.Session {}, PhrasePipeline::sampleMs)
        assertEquals(PhrasePipeline.Outcome.FAILED, failed.outcome)
    }

    @Test fun `nothing said ends after the no-speech wait`() {
        val r = run(silence(8.0))
        assertEquals("", r.phrase.text)
        assertEquals(VoiceTrace.End.PAUSE, r.heard.end)
        assertTrue(PhrasePipeline.sampleMs(r.heard.fedSamples) >= ListenTuning.NO_SPEECH_MS)
    }

    @Test fun `the resampler keeps a voice tone and drops what the lower rate cannot carry`() {
        fun tone(hz: Double, rate: Int) = FloatArray(rate) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }
        fun rms(x: FloatArray, from: Int) = sqrt(x.drop(from).dropLast(from).sumOf { it.toDouble() * it } / (x.size - 2 * from))
        val voiceTone = SherpaAudio.resample(tone(440.0, 44_100), 44_100, 16_000)
        assertEquals(16_000, voiceTone.size)
        assertEquals(0.5 / sqrt(2.0), rms(voiceTone, 200), 0.02)
        val high = SherpaAudio.resample(tone(12_000.0, 44_100), 44_100, 16_000)
        assertTrue("12 kHz must not fold into the 16 kHz audio: ${rms(high, 200)}", rms(high, 200) < 0.03)
        val same = floatArrayOf(0.1f, 0.2f)
        assertEquals(0.2f, SherpaAudio.resample(same, 16_000, 16_000)[1], 0f)
        val up = SherpaAudio.resample(tone(440.0, 8_000), 8_000, 16_000)
        assertEquals(16_000, up.size)
        assertTrue(abs(rms(up, 200) - 0.5 / sqrt(2.0)) < 0.03)
    }
}

/**
 * A fake voice and recognizer for the K77 tests: each word is [WORD] samples of its own level, silence is 0. The
 * recognizer knows a word once all its samples came; a word cut short is lost (as a recognizer loses a syllable cut
 * off); its endpoint fires after 1 s of silence after words (sherpa-onnx's rule 2 as GOLOS sets it) or 2.4 s without.
 */
class FakeVoice {
    private val words = ArrayList<String>()

    private fun code(word: String): Float {
        var i = words.indexOf(word)
        if (i < 0) {
            words += word
            i = words.size - 1
        }
        return 0.5f + i * 0.001f
    }

    private fun word(level: Float): String? = words.getOrNull(Math.round((level - 0.5f) / 0.001f))

    /** [text] said: its words one after another, [WORD] samples each. */
    fun say(text: String): FloatArray {
        val ws = text.split(' ').filter { it.isNotBlank() }
        val out = FloatArray(ws.size * WORD)
        ws.forEachIndexed { i, w -> java.util.Arrays.fill(out, i * WORD, (i + 1) * WORD, code(w)) }
        return out
    }

    /** What the fake recognizer makes of a whole recording (the «second pass only» way). */
    fun hearWhole(samples: FloatArray): String {
        val s = stream()
        s.accept(samples)
        return s.finish()
    }

    fun stream(): PhrasePipeline.Stream = object : PhrasePipeline.Stream {
        private val heard = ArrayList<String>()
        private var level = 0f
        private var run = 0
        private var quiet = 0L

        override fun accept(samples: FloatArray) {
            for (x in samples) {
                if (x == 0f) {
                    quiet++
                    if (level != 0f) run = 0
                    level = 0f
                    continue
                }
                quiet = 0
                if (x != level) {
                    level = x
                    run = 0
                }
                run++
                if (run == WORD) {
                    word(level)?.let { heard += it }
                    run = 0
                }
            }
        }

        override fun text(): String = heard.joinToString(" ")

        override fun endpoint(): Boolean = if (heard.isEmpty()) quiet >= 2.4 * 16_000 else quiet >= 16_000

        override fun finish(): String = text()
    }

    companion object {
        /** One word: 0.35 s. */
        const val WORD = 5_600
    }
}

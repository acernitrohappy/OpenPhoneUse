package com.phoneuse.diagnostics

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.voice.FakeVoice
import com.phoneuse.voice.PhrasePipeline
import com.phoneuse.voice.SecondPass
import com.phoneuse.voice.SherpaAudio
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K77 «S9 Голос по записи»: the score (word errors, a lost beginning or end), the recordings' silences, the three
 * ways and the verdict, with the fake voice and recognizer of [FakeVoice]; nothing of the phone.
 */
class K77VoiceLoopbackTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    @Test fun `the score counts word errors and tells a lost beginning from a lost end`() {
        val end = VoiceLoopback.score("ответь на сообщение", "ответь")
        assertEquals(2, end.errors)
        assertEquals(2, end.lost)
        assertTrue(end.lostEnd)
        assertFalse(end.lostStart)
        assertEquals(2.0 / 3, end.wer, 1e-9)
        val start = VoiceLoopback.score("открой ватсап бизнес", "бизнес")
        assertTrue(start.lostStart)
        assertFalse(start.lostEnd)
        val tail = VoiceLoopback.score("открой мой инстаграм копию и поставь лайки", "открой мой инстаграм копию и поставь")
        assertTrue(tail.lostEnd)
        assertEquals(1.0 / 7, tail.wer, 1e-9)
        val clean = VoiceLoopback.score("открой ватсап бизнес", "Открой WhatsApp бизнес.")
        assertEquals(0, clean.errors)
        // One letter apart in a long word, digits as words: no error. A word replaced is not a word lost.
        assertEquals(0, VoiceLoopback.score("поставь три лайка", "поставь 3 лайки").errors)
        val replaced = VoiceLoopback.score("позвони маме", "позвони папе")
        assertEquals(1, replaced.errors)
        assertFalse(replaced.lostEnd)
        assertEquals(0, replaced.lost)
        val inserted = VoiceLoopback.score("что на экране", "ну что на экране")
        assertEquals(1, inserted.errors)
        assertFalse(inserted.lostStart)
        assertTrue(VoiceLoopback.score("что на экране", "").let { it.lostStart && it.lostEnd && it.wer == 1.0 })
    }

    @Test fun `a recording has half a second before, 0,8 s between parts and room after, and its speech is found`() {
        val voice = FakeVoice()
        val rec = VoiceLoopback.assemble(listOf(voice.say("открой мой"), voice.say("и поставь")))
        val rate = SherpaAudio.SAMPLE_RATE
        assertEquals((0.5 * rate).toInt(), rec.speechStart)
        assertEquals((0.5 * rate).toInt() + 2 * FakeVoice.WORD + (0.8 * rate).toInt() + 2 * FakeVoice.WORD, rec.speechEnd)
        assertEquals(rec.speechEnd + (VoiceLoopback.TRAIL_S * rate).toInt(), rec.samples.size)
        assertEquals(0f, rec.samples[rec.speechStart + 2 * FakeVoice.WORD + 100], 0f)
    }

    @Test fun `the phrases are Dima's, one with a pause in the middle and one with the mic let go`() {
        val p = VoiceLoopback.PHRASES
        assertTrue(p.size in 12..15)
        assertTrue(p.any { it.shown == "открой WhatsApp Бизнес" })
        assertTrue(p.any { it.shown == "ответь на сообщение" })
        assertEquals(1, p.count { it.parts.size == 2 })
        assertEquals(1, p.count { it.release != null })
        for (x in p) assertEquals(x.shown, x.parts.size, x.said.split(' ').size.let { x.parts.size })
    }

    private fun loopback(voice: FakeVoice, second: (FloatArray) -> String = voice::hearWhole, stopTail: Int = PhrasePipeline.STOP_TAIL_SAMPLES, withSecond: Boolean = true): VoiceLoopback {
        val recognizer = SecondPass.PhraseRecognizer { s, _ -> second(s) }
        return VoiceLoopback(
            speak = { voice.say(it) },
            firstPass = { voice.stream() },
            secondPass = if (withSecond) SecondPass(load = { recognizer }) else null,
            whole = if (withSecond) recognizer else null,
            stopTail = stopTail,
        )
    }

    @Test fun `S9 hears every phrase the three ways and passes when nothing is lost`() = runBlocking {
        val r = loopback(FakeVoice()).run()
        assertEquals(Scenario.VOICE, r.scenario)
        assertEquals("S9", r.scenario.code)
        assertEquals(CheckMark.OK, r.mark)
        val n = VoiceLoopback.PHRASES.size
        assertEquals("Без потерь начала и конца: $n из $n · ошибки слов 0%", r.summary)
        val lines = r.lines.map { it.text }
        assertTrue(lines.any { it.startsWith("«открой WhatsApp Бизнес» → «открой ватсап бизнес» · WER 0%") })
        assertEquals(3, lines.count { it.contains("без потерь $n из $n") })
        assertTrue(lines.any { it.startsWith("(б) «") })
        assertTrue(lines.any { it.startsWith("(в) «") })
    }

    @Test fun `before K77 the let-go phrase lost its end, after K77 it does not`() = runBlocking {
        val p = VoiceLoopback.PHRASES.filter { it.release != null }
        val before = loopback(FakeVoice(), stopTail = 0, withSecond = false).run(p)
        assertTrue(before.lines.any { it.text.contains("→ «открой мой инстаграм копию и поставь» ") && it.text.contains("потерян конец") })
        assertEquals(CheckMark.FAIL, before.mark)
        val after = loopback(FakeVoice(), withSecond = false).run(p)
        assertTrue(after.lines.any { it.text.contains("→ «открой мой инстаграм копию и поставь лайки» ") })
        assertEquals(CheckMark.OK, after.mark)
    }

    @Test fun `a second pass that drops the first word - the way as now keeps the phrase, the second pass alone loses it`() = runBlocking {
        val voice = FakeVoice()
        val r = loopback(voice, second = { s -> voice.hearWhole(s).split(' ').drop(1).joinToString(" ") }).run(VoiceLoopback.PHRASES.take(3))
        assertEquals(CheckMark.OK, r.mark)
        val c = r.lines.first { it.text.startsWith(VoiceLoopback.wayName(VoiceLoopback.Way.SECOND)) }
        assertEquals(CheckMark.FAIL, c.mark)
        assertTrue(r.lines.any { it.text.startsWith("(в) «открой WhatsApp Бизнес» → «ватсап бизнес»") && it.text.contains("потеряно начало") })
        assertTrue(r.lines.any { it.text.contains("Точнее на этих фразах: (а)") || it.text.contains("Точнее на этих фразах: (б)") })
    }

    @Test fun `the verdict needs four phrases of five without a lost beginning or end, half for a warning`() {
        fun t(clean: Int) = VoiceLoopback.Totals(VoiceLoopback.Way.BOTH, 10, clean, 0.0, 10, 0)
        assertEquals(CheckMark.OK, VoiceLoopback.verdict(t(8)))
        assertEquals(CheckMark.WARN, VoiceLoopback.verdict(t(7)))
        assertEquals(CheckMark.WARN, VoiceLoopback.verdict(t(5)))
        assertEquals(CheckMark.FAIL, VoiceLoopback.verdict(t(4)))
        assertNull(VoiceLoopback.best(listOf(t(8))))
        val b = VoiceLoopback.Totals(VoiceLoopback.Way.FIRST, 10, 9, 0.2, 10, 0)
        assertEquals(VoiceLoopback.Way.FIRST, VoiceLoopback.best(listOf(t(8), b)))
    }

    @Test fun `the parse tells where a phrase would go, and a cut phrase is not the whole one's way`() {
        val whole = VoiceLoopback.route("поставь таймер на десять минут")
        assertTrue(whole, whole.startsWith("быстрая команда"))
        assertEquals(whole, VoiceLoopback.route("поставь таймер на 10 минут"))
        val cut = VoiceLoopback.route("открой мой инстаграм копию и поставь")
        assertTrue(cut != VoiceLoopback.route("открой мой инстаграм копию и поставь лайки"))
        assertEquals("ничего не услышано", VoiceLoopback.route(" "))
    }

    @Test fun `no phrase from the voice is a failure, not a pass`() = runBlocking {
        val r = VoiceLoopback(speak = { null }, firstPass = { FakeVoice().stream() }).run()
        assertEquals(CheckMark.FAIL, r.mark)
    }

    @Test fun `the general run has S9 last and skips it without the voice models`() = runBlocking {
        assertEquals(Scenario.VOICE, Scenario.entries.last())
        assertEquals("Голос по записи", Scenario.VOICE.title)
        assertEquals("S9 Голос", SelfCheckText.voice)
    }

    @Test fun `S9 uses no microphone, no speaker, no network and writes nothing`() {
        fun source(rel: String): String =
            listOf(java.io.File("src/main/java/com/phoneuse/$rel"), java.io.File("app/src/main/java/com/phoneuse/$rel"))
                .firstOrNull { it.exists() }?.readText() ?: error("$rel not found")
        for (f in listOf("diagnostics/VoiceLoopback.kt", "diagnostics/AndroidVoiceLoopback.kt", "voice/PhrasePipeline.kt", "voice/SherpaStream.kt")) {
            val code = source(f).lines().filter { l -> !l.trimStart().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") } }
            val bad = listOf("AudioRecord", "AudioTrack", "MediaRecorder", "MediaPlayer", "writeText(", "writeBytes(", "FileOutputStream", ".save(", "java.net", "okhttp", "VoiceTrace.add(")
            val hits = code.filter { l -> bad.any { l.contains(it) } }
            assertTrue("$f: $hits", hits.isEmpty())
        }
        // K74: the voice's callback catches everything it could throw.
        val android = source("diagnostics/AndroidVoiceLoopback.kt")
        val callback = android.substring(android.indexOf("generateWithConfigAndCallback"), android.indexOf("if (done.isFailure"))
        assertTrue(callback.contains("try {") && callback.contains("catch (t: Throwable)"))
    }
}

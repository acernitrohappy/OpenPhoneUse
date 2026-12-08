package com.phoneuse.voice

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * GOLOS K73: the voice is not cut. The system recognizer's intent asks for a longer pause and a minimum length and
 * expects app names; the on-phone recognizer ends a phrase only after the chosen pause; a final that is only a piece
 * of what was heard keeps the whole phrase; the microphone's first audio is kept while the model loads.
 */
class K73ListenTuningTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
    }

    // ---- the system recognizer's intent ---------------------------------------------------------------------------

    @Test fun `the intent asks for the chosen pause and a minimum length, the same keys as the platform`() {
        assertEquals("android.speech.extras.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", ListenTuning.EXTRA_COMPLETE_SILENCE)
        assertEquals("android.speech.extras.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS", ListenTuning.EXTRA_POSSIBLY_COMPLETE_SILENCE)
        assertEquals("android.speech.extras.SPEECH_INPUT_MINIMUM_LENGTH_MILLIS", ListenTuning.EXTRA_MINIMUM_LENGTH)
        assertEquals("android.speech.extra.BIASING_STRINGS", ListenTuning.EXTRA_BIASING_STRINGS)

        val normal = ListenTuning.systemExtras(ListenOptions(), sdk = 36)
        assertEquals(1_800L, normal[ListenTuning.EXTRA_COMPLETE_SILENCE])
        assertEquals(1_800L, normal[ListenTuning.EXTRA_POSSIBLY_COMPLETE_SILENCE])
        assertEquals(1_500L, normal[ListenTuning.EXTRA_MINIMUM_LENGTH])
        assertTrue("normal is 1.5-2 s", (normal[ListenTuning.EXTRA_COMPLETE_SILENCE] as Long) in 1_500L..2_000L)

        assertEquals(1_000L, ListenTuning.systemExtras(ListenOptions(EndPause.SHORT), 36)[ListenTuning.EXTRA_COMPLETE_SILENCE])
        assertEquals(2_800L, ListenTuning.systemExtras(ListenOptions(EndPause.LONG), 36)[ListenTuning.EXTRA_COMPLETE_SILENCE])
        // Held: only letting go ends it.
        assertEquals(ListenTuning.HOLD_SILENCE_MS, ListenTuning.systemExtras(ListenOptions(EndPause.SHORT, hold = true), 36)[ListenTuning.EXTRA_COMPLETE_SILENCE])
    }

    @Test fun `biasing strings go only to Android 13 and later, and only when there are some`() {
        val words = ListenTuning.biasing("ru-RU", listOf("WhatsApp Business", "Instagram", "Сбер"))
        val options = ListenOptions(biasing = words)
        @Suppress("UNCHECKED_CAST")
        val sent = ListenTuning.systemExtras(options, sdk = 33)[ListenTuning.EXTRA_BIASING_STRINGS] as ArrayList<String>
        assertEquals(words, sent)
        assertNull(ListenTuning.systemExtras(options, sdk = 32)[ListenTuning.EXTRA_BIASING_STRINGS])
        assertNull(ListenTuning.systemExtras(ListenOptions(), sdk = 36)[ListenTuning.EXTRA_BIASING_STRINGS])
    }

    @Test fun `biasing has the card's phrases first, the app names after, no duplicates, a cap`() {
        val words = ListenTuning.biasing("ru-RU", listOf("whatsapp business", "Telegram", "Сбер", "Сбер"))
        assertEquals("WhatsApp", words[0])
        assertTrue("WhatsApp Business" in words)
        assertTrue("ответь на сообщение" in words)
        assertTrue("Инстаграм" in words)
        assertTrue("Сбер" in words)
        assertEquals("case ignored", words.size, words.map { it.lowercase() }.distinct().size)
        val many = ListenTuning.biasing("ru-RU", (1..200).map { "Приложение $it" })
        assertEquals(ListenTuning.MAX_BIASING, many.size)
        assertFalse("ответь на сообщение" in ListenTuning.biasing("en-US", emptyList()))
    }

    @Test fun `the setting is stored by name, unknown is normal`() {
        assertEquals(EndPause.NORMAL, ListenTuning.parsePause(null))
        assertEquals(EndPause.NORMAL, ListenTuning.parsePause("x"))
        assertEquals(EndPause.LONG, ListenTuning.parsePause("LONG"))
    }

    // ---- the on-phone recognizer's end of phrase ------------------------------------------------------------------

    @Test fun `a pause shorter than the chosen one between words does not end the phrase`() {
        val normal = ListenOptions()
        // «ответь» … 1.2 s … «на сообщение»: the model's own rule fires at 1 s, the phrase goes on.
        assertFalse(ListenTuning.sherpaEnded(endpoint = true, sinceStartMs = 2_000, sinceTextChangeMs = 1_200, heard = true, options = normal))
        assertTrue(ListenTuning.sherpaEnded(endpoint = true, sinceStartMs = 4_000, sinceTextChangeMs = 1_800, heard = true, options = normal))
        // The model hears speech again: no end however long the text stood.
        assertFalse(ListenTuning.sherpaEnded(endpoint = false, sinceStartMs = 9_000, sinceTextChangeMs = 5_000, heard = true, options = normal))
        // Short and long.
        assertTrue(ListenTuning.sherpaEnded(true, 2_000, 1_000, true, ListenOptions(EndPause.SHORT)))
        assertFalse(ListenTuning.sherpaEnded(true, 4_000, 2_500, true, ListenOptions(EndPause.LONG)))
    }

    @Test fun `never before the minimum length, never while held, nothing said ends after five seconds`() {
        assertFalse(ListenTuning.sherpaEnded(true, 1_200, 1_200, true, ListenOptions(EndPause.SHORT)))
        assertFalse(ListenTuning.sherpaEnded(true, 30_000, 30_000, true, ListenOptions(hold = true)))
        assertFalse(ListenTuning.sherpaEnded(true, 3_000, 3_000, heard = false, options = ListenOptions()))
        assertTrue(ListenTuning.sherpaEnded(true, 5_000, 5_000, heard = false, options = ListenOptions()))
    }

    // ---- pieces joined ----------------------------------------------------------------------------------------------

    @Test fun `a partial keeps its unstable tail`() {
        assertEquals("ответь на сообщение", PhraseJoin.partial("ответь", "на сообщение"))
        assertEquals("ответь", PhraseJoin.partial("ответь", null))
        assertEquals("на сообщение", PhraseJoin.partial(" ", "на сообщение"))
        assertNull(PhraseJoin.partial(null, " "))
    }

    @Test fun `a final that is only the start or the end of what was heard keeps the whole phrase`() {
        assertEquals("ответь на сообщение", PhraseJoin.best("ответь", "ответь на сообщение"))
        assertEquals("WhatsApp бизнес", PhraseJoin.best("бизнес", "WhatsApp бизнес"))
        assertEquals("Открой WhatsApp Бизнес", PhraseJoin.best("бизнес.", "Открой WhatsApp Бизнес"))
        // A corrected final stays: other words, or longer.
        assertEquals("открой WhatsApp", PhraseJoin.best("открой WhatsApp", "открой вацап"))
        assertEquals("открой телеграм", PhraseJoin.best("открой телеграм", "открой"))
        // A stray syllable is not worth it.
        assertEquals("открой телеграм", PhraseJoin.best("открой телеграм", "открой телеграм а"))
        assertEquals("ответь", PhraseJoin.best("ответь", ""))
    }

    @Test fun `the session's text uses the whole phrase`() {
        val heard = VoiceState(phase = VoicePhase.PROCESSING, partial = "ответь на сообщение")
        assertEquals("ответь на сообщение", finalText(heard, listOf("ответь")))
        assertEquals("ответь на сообщение маме", finalText(heard, listOf("ответь на сообщение маме")))
        assertEquals("ответь на сообщение", finalText(heard, emptyList()))
    }

    // ---- the pre-roll -----------------------------------------------------------------------------------------------

    /** A synthetic «word»: 440 Hz, [ms] long, at 16 kHz. */
    private fun tone(ms: Int, from: Int = 0) = FloatArray(ms * 16) { 0.3f * sin(2 * PI * 440 * (from + it) / 16_000.0).toFloat() }

    @Test fun `the audio heard while the model loads reaches the recognizer first and whole`() {
        val signal = tone(1_300)
        val chunks = signal.toList().chunked(SherpaAudio.CHUNK).map { it.toFloatArray() }
        val pre = PreRoll()
        // 800 ms said before the model is ready (the first word right after the tick) …
        chunks.take(8).forEach { pre.write(it) }
        assertEquals(800 * 16, pre.sampleCount)
        val fed = ArrayList<Float>()
        pre.drain().forEach { fed += it }
        // … then the live microphone.
        chunks.drop(8).forEach { c -> c.forEach { fed += it } }
        assertEquals(signal.toList(), fed)
        assertEquals(0L, pre.dropped)
        assertEquals("drained", 0, pre.sampleCount)
    }

    @Test fun `a ring that is full drops the oldest and counts them`() {
        val pre = PreRoll(capacity = 5)
        pre.write(floatArrayOf(1f, 2f, 3f))
        pre.write(floatArrayOf(4f, 5f, 6f, 7f), n = 3)
        assertEquals(listOf(2f, 3f, 4f, 5f, 6f), pre.drain().toList())
        assertEquals(1L, pre.dropped)
        pre.write(floatArrayOf(8f))
        assertEquals(listOf(8f), pre.drain().toList())
    }
}

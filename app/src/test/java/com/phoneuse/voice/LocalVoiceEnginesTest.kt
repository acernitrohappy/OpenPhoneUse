package com.phoneuse.voice

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K10-2 beside the K03 tests: without local models the spoken confirmation picks its language exactly as before
 * (no recognizer: none; else the wanted language, else English); a local recognizer adds its language. And the
 * pure audio helpers of the local recognizer.
 */
class LocalVoiceEnginesTest {
    private fun pick(wanted: SpeechLang, hear: Set<SpeechLang>?, speak: Set<SpeechLang>): SpeechLang? = kotlinx.coroutines.runBlocking {
        AndroidConfirmVoice.confirmLanguage(
            wanted,
            canHear = { hear == null || it in hear },
            canSpeak = { it in speak },
        )
    }

    private val all = SpeechLang.entries.toSet()

    @Test fun `with the system recognizer the choice is the one made before`() {
        assertEquals(SpeechLang.RU, pick(SpeechLang.RU, hear = null, speak = all))
        assertEquals(SpeechLang.EN, pick(SpeechLang.RU, hear = null, speak = setOf(SpeechLang.EN)))
        assertNull(pick(SpeechLang.RU, hear = null, speak = emptySet()))
        assertNull(pick(SpeechLang.EN, hear = null, speak = setOf(SpeechLang.RU)))
    }

    @Test fun `without any recognizer there is no spoken confirmation`() {
        assertNull(pick(SpeechLang.RU, hear = emptySet(), speak = all))
    }

    @Test fun `a local recognizer alone serves its own language`() {
        assertEquals(SpeechLang.RU, pick(SpeechLang.RU, hear = setOf(SpeechLang.RU), speak = all))
        // Bulgarian wanted, only a Russian model and no system recognizer: no language can be heard but Russian.
        assertNull(pick(SpeechLang.BG, hear = setOf(SpeechLang.RU), speak = all))
    }

    @Test fun `speech is not asked for when nothing can be heard`() = runTest {
        var asked = 0
        val lang = AndroidConfirmVoice.confirmLanguage(SpeechLang.RU, canHear = { false }, canSpeak = { asked++; true })
        assertNull(lang)
        assertEquals(0, asked)
    }

    @Test fun `pcm becomes floats in -1 to 1`() {
        val f = SherpaAudio.toFloat(shortArrayOf(0, 16384, -32768, 32767), 3)
        assertEquals(3, f.size)
        assertEquals(0f, f[0], 0f)
        assertEquals(0.5f, f[1], 1e-6f)
        assertEquals(-1f, f[2], 0f)
    }

    @Test fun `loudness uses the recognizer scale`() {
        assertEquals(-2f, SherpaAudio.levelDb(FloatArray(1600)), 0f)
        assertEquals(-2f, SherpaAudio.levelDb(FloatArray(0)), 0f)
        assertEquals(10f, SherpaAudio.levelDb(FloatArray(1600) { if (it % 2 == 0) 1f else -1f }), 0f)
        val speech = SherpaAudio.levelDb(FloatArray(1600) { if (it % 2 == 0) 0.05f else -0.05f })
        // -26 dBFS: loud enough to count as speaking (>= 2) and below the top.
        assertTrue(speech in 2f..10f)
    }
}

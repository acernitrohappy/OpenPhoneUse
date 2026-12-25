package com.phoneuse.app

import com.phoneuse.voice.LocalVoiceModel
import com.phoneuse.voice.LocalVoiceModels
import com.phoneuse.voice.SherpaTextToSpeech
import com.phoneuse.voice.TextToSpeechEngine
import com.phoneuse.voice.TtsModel
import com.phoneuse.voice.VoiceEngines
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

/**
 * K13-2, K13-3 (speaking), K13-5: with Settings "Only local voice" on, [ReadAloud]'s voices never start the system
 * text-to-speech (counted through stand-in factories); off, everything is as before.
 */
class ReadAloudOnlyLocalTest {
    @get:Rule val tmp = TemporaryFolder()

    private var localOnly = true
    private fun engines() = VoiceEngines(tmp.root) { localOnly }

    private val ru = Locale.forLanguageTag("ru-RU")

    private fun putVoice() {
        val dir = File(tmp.root, LocalVoiceModels.TTS_DIR).apply { mkdirs() }
        LocalVoiceModels.SUPERTONIC_FILES.forEach { File(dir, it).writeBytes(byteArrayOf(1, 2, 3)) }
    }

    private class FakeTts : TextToSpeechEngine {
        val said = mutableListOf<String>()
        override suspend fun canSpeak(locale: Locale) = true
        override fun speak(text: String, locale: Locale) {
            said += text
        }

        override suspend fun speakAndWait(text: String, locale: Locale): Boolean {
            said += text
            return true
        }

        override fun stop() = Unit
    }

    private var systemMade = 0
    private val system = FakeTts()

    private fun voices(
        local: (TtsModel, (() -> TextToSpeechEngine)?, (LocalVoiceModel) -> Unit) -> TextToSpeechEngine =
            { _, _, _ -> FakeTts() },
    ) = ReadAloudVoices(system = { systemMade++; system }, local = local)

    @Test fun `K13-2 without a local voice nothing can speak and the system voice is not started`() = runBlocking<Unit> {
        val v = voices()
        val e = engines()
        assertFalse(v.canSpeak(e, ru))
        assertFalse(v.speakAndWait(e, "Привет", ru))
        // K101: told, so that the app signals it instead of staying silent.
        assertFalse(v.speak(e, "Привет", ru))
        assertNull(v.engineFor(e, ru))
        assertEquals(0, systemMade)
        assertTrue(system.said.isEmpty())
    }

    @Test fun `a local voice speaks its languages, gets no system fallback, and others get nothing`() = runBlocking<Unit> {
        putVoice()
        var fallbackSeen: (() -> TextToSpeechEngine)? = { FakeTts() }
        val local = FakeTts()
        val v = voices(local = { _, fallback, _ -> fallbackSeen = fallback; local })
        val e = engines()
        assertTrue(v.canSpeak(e, ru))
        assertTrue(v.speakAndWait(e, "Привет", ru))
        assertEquals(listOf("Привет"), local.said)
        assertNull(fallbackSeen)
        // Supertonic has no Georgian: not the system voice either.
        assertFalse(v.canSpeak(e, Locale.forLanguageTag("ka-GE")))
        assertEquals(0, systemMade)
    }

    @Test fun `K13-3 a local voice that does not load is not replaced by the system voice`() = runBlocking<Unit> {
        putVoice()
        val v = voices(local = { _, _, _ -> throw IllegalStateException("does not load") })
        val e = engines()
        assertFalse(v.canSpeak(e, ru))
        assertFalse(v.speakAndWait(e, "Привет", ru))
        assertEquals(0, systemMade)
    }

    @Test fun `K13-3 a local voice that fails on its own thread says nothing and no system voice takes over`() = runBlocking<Unit> {
        putVoice()
        val model = LocalVoiceModels.tts(tmp.root) ?: throw AssertionError("voice files")
        val broken = mutableListOf<LocalVoiceModel>()
        val tts = SherpaTextToSpeech(
            model,
            MutableStateFlow(false),
            fallback = null,
            onBroken = { synchronized(broken) { broken += it } },
            load = { throw UnsatisfiedLinkError("no native library") },
        )
        assertTrue(tts.canSpeak(ru))
        assertFalse(tts.speakAndWait("Привет", ru))
        assertFalse("failed for good", tts.canSpeak(ru))
        assertFalse(tts.speakAndWait("Привет", ru))
        assertEquals(listOf(model), synchronized(broken) { broken.toList() })
    }

    @Test fun `K13-5 off the system voice is used as before`() = runBlocking<Unit> {
        localOnly = false
        val v = voices()
        val e = engines()
        assertTrue(v.canSpeak(e, ru))
        assertTrue(v.speakAndWait(e, "Привет", ru))
        assertEquals(1, systemMade)
        assertEquals(listOf("Привет"), system.said)
    }

    @Test fun `K13-5 off a local voice keeps the system one as its fallback, and a failing one falls back`() = runBlocking<Unit> {
        localOnly = false
        putVoice()
        var fallbackSeen: (() -> TextToSpeechEngine)? = null
        val v = voices(local = { _, fallback, _ -> fallbackSeen = fallback; FakeTts() })
        assertTrue(v.canSpeak(engines(), ru))
        assertNotNull(fallbackSeen)
        assertEquals(0, systemMade)

        val failing = voices(local = { _, _, _ -> throw IllegalStateException("does not load") })
        assertTrue(failing.speakAndWait(VoiceEngines(tmp.root) { false }, "Привет", ru))
        assertEquals(1, systemMade)
    }

    @Test fun `K13-5 off a local voice that fails on its thread hands the reading to the fallback`() = runBlocking<Unit> {
        putVoice()
        val fallback = FakeTts()
        val tts = SherpaTextToSpeech(
            LocalVoiceModels.tts(tmp.root)!!,
            MutableStateFlow(false),
            fallback = { fallback },
            onBroken = {},
            load = { throw IllegalStateException("does not load") },
        )
        assertTrue(tts.speakAndWait("Привет", ru))
        assertEquals(listOf("Привет"), fallback.said)
    }
}

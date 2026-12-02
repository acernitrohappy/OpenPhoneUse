package com.phoneuse.voice

import com.phoneuse.agent.FakeUserGate
import com.phoneuse.agent.UserGate
import com.phoneuse.app.ReadAloudVoices
import com.phoneuse.phone.SmsTool
import com.phoneuse.risk.RiskCategory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Locale

/**
 * K13-4: the spoken confirmation (K03) with Settings "Only local voice" on and no local models works by the buttons
 * alone; a missing model never counts as a spoken "no".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnlyLocalVoiceConfirmTest {
    @get:Rule val tmp = TemporaryFolder()

    private val device = Locale.forLanguageTag("ru-RU")
    private val summary = SmsTool.confirmSummary("Маша", "привет")

    /** A voice that must not be used; [heard] is what a listen gives. */
    private class Voice(private val lang: SpeechLang?, private val heard: suspend () -> String?) : ConfirmVoice {
        var said = 0
        var listens = 0
        override suspend fun language() = lang
        override suspend fun say(text: String, lang: SpeechLang): Boolean {
            said++
            return true
        }

        override suspend fun listen(lang: SpeechLang): String? {
            listens++
            return heard()
        }

        override fun announce(text: String, lang: SpeechLang) = Unit
    }

    private class Card : UserGate {
        val tap = CompletableDeferred<Boolean>()
        override suspend fun confirm(category: RiskCategory, summary: String) = tap.await()
        override suspend fun ask(question: String, options: List<String>) = "a"
        override suspend fun handToUser(reason: String) = Unit
    }

    @Test fun `without models no language is chosen and the system recognizer is not looked for`() = runTest {
        val engines = VoiceEngines(tmp.root) { true }
        var systemVoices = 0
        val voices = ReadAloudVoices(system = { systemVoices++; error("system voice started") }, local = { _, _, _ -> error("no model") })
        val lang = AndroidConfirmVoice.confirmLanguage(
            wanted = SpeechLang.of(device),
            canHear = { AndroidConfirmVoice.canHear(engines, it.tag(device)) { throw AssertionError("system recognizer looked for") } },
            canSpeak = { voices.canSpeak(engines, it.locale(device)) },
        )
        assertNull(lang)
        assertEquals(0, systemVoices)
    }

    @Test fun `without a language the card alone decides, and a yes on it stays a yes`() = runTest {
        val inner = FakeUserGate().apply { confirmResult = true }
        val voice = Voice(lang = null) { "нет" }
        val gate = VoiceConfirmGate(inner, voice, enabled = { true }, onStop = {})
        assertTrue(gate.confirm(RiskCategory.SEND, summary))
        assertEquals(1, inner.confirms.size)
        assertEquals(0, voice.said)
        assertEquals(0, voice.listens)
    }

    @Test fun `a listen that finds no model leaves the card waiting instead of counting no`() = runTest {
        val card = Card()
        val voice = Voice(SpeechLang.RU) { AndroidConfirmVoice.heardAfter(VoiceError.NEEDS_MODEL) }
        val stops = mutableListOf<Unit>()
        val result = async { VoiceConfirmGate(card, voice, enabled = { true }, onStop = { stops += Unit }).confirm(RiskCategory.SEND, summary) }
        runCurrent()
        assertFalse("not decided by the missing model", result.isCompleted)
        assertEquals("no second question", 1, voice.listens)
        card.tap.complete(true)
        assertTrue(result.await())
        assertTrue(stops.isEmpty())
    }

    @Test fun `other listening errors still count as not understood, as before`() {
        assertNull(AndroidConfirmVoice.heardAfter(VoiceError.NO_MATCH))
        assertNull(AndroidConfirmVoice.heardAfter(null))
    }

    @Test fun `off the system recognizer still serves every language`() {
        val engines = VoiceEngines(tmp.root) { false }
        assertTrue(AndroidConfirmVoice.canHear(engines, "ru-RU") { true })
        assertFalse(AndroidConfirmVoice.canHear(engines, "ru-RU") { false })
    }
}

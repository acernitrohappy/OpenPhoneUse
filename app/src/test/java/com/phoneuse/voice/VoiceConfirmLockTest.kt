package com.phoneuse.voice

import com.phoneuse.agent.UserGate
import com.phoneuse.phone.SmsTool
import com.phoneuse.risk.RiskCategory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K20, audit findings 12 and 7: a spoken "yes" counts only on an unlocked phone, never for a payment, security step,
 * deletion or call, and never for a text too long to read out whole; a locked phone reads nothing out. Before K20 a
 * "да" said near a lit lock screen approved any card, and the card's summary was read aloud.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceConfirmLockTest {
    private class Voice(private val answer: String?) : ConfirmVoice {
        val said = mutableListOf<String>()
        val announced = mutableListOf<String>()
        var listens = 0
        override suspend fun language(): SpeechLang = SpeechLang.RU
        override suspend fun say(text: String, lang: SpeechLang): Boolean {
            said += text
            return true
        }
        override suspend fun listen(lang: SpeechLang): String? {
            listens++
            return answer
        }
        override fun announce(text: String, lang: SpeechLang) {
            announced += text
        }
    }

    /** A card that waits for [tap]. */
    private class Card : UserGate {
        val tap = CompletableDeferred<Boolean>()
        var shown = 0
        override suspend fun confirm(category: RiskCategory, summary: String): Boolean {
            shown++
            return tap.await()
        }
        override suspend fun ask(question: String, options: List<String>) = "a"
        override suspend fun handToUser(reason: String) = Unit
    }

    private fun gate(card: UserGate, voice: ConfirmVoice, locked: Boolean) =
        VoiceConfirmGate(card, voice, enabled = { true }, onStop = {}, locked = { locked })

    private val sms = SmsTool.confirmSummary("Маша", "привет")

    @Test fun aLockedPhoneNeitherReadsNorListens() = runTest {
        val voice = Voice("да")
        val card = Card()
        val result = async { gate(card, voice, locked = true).confirm(RiskCategory.SEND, sms) }
        runCurrent()
        assertTrue(voice.said.isEmpty())
        assertEquals(0, voice.listens)
        card.tap.complete(false)
        assertFalse(result.await())
    }

    @Test fun unlockedAShortSendIsStillApprovedByVoice() = runTest {
        val card = Card()
        assertTrue(gate(card, Voice("да"), locked = false).confirm(RiskCategory.SEND, sms))
    }

    @Test fun aSpokenYesNeverApprovesMoneySecurityDeleteOrACall() = runTest {
        for (category in listOf(RiskCategory.MONEY, RiskCategory.SECURITY, RiskCategory.DELETE, RiskCategory.CALL)) {
            val voice = Voice("да")
            val card = Card()
            val result = async { gate(card, voice, locked = false).confirm(category, "Оплатить 50 лв") }
            runCurrent()
            // The action was read, "да" was heard, and the card still waits for its button.
            assertTrue(category.name, voice.said.single().contains("кнопкой"))
            assertFalse(category.name, result.isCompleted)
            assertEquals(category.name, listOf(ConfirmSpeech.buttonOnlyReply(SpeechLang.RU)), voice.announced)
            card.tap.complete(false)
            assertFalse(category.name, result.await())
        }
        // "Нет" by voice still refuses.
        assertFalse(gate(Card(), Voice("нет"), locked = false).confirm(RiskCategory.MONEY, "Оплатить 50 лв"))
    }

    @Test fun aLongSendIsApprovedOnlyWithTheButton() = runTest {
        val long = SmsTool.confirmSummary("Маша", "Ок, буду в 7. " + "x ".repeat(400))
        val card = Card()
        val result = async { gate(card, Voice("да"), locked = false).confirm(RiskCategory.SEND, long) }
        runCurrent()
        assertFalse(result.isCompleted)
        card.tap.complete(true)
        assertTrue(result.await())
    }
}

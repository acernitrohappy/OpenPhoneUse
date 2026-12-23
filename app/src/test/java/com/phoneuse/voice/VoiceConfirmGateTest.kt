package com.phoneuse.voice

import com.phoneuse.agent.FakeUserGate
import com.phoneuse.agent.UserGate
import com.phoneuse.phone.SmsTool
import com.phoneuse.risk.RiskCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceConfirmGateTest {
    /** Hears [answers] in turn (null = silence or an error); with [hold], each listen waits for it first. */
    private class FakeVoice(
        vararg answers: String?,
        val lang: SpeechLang? = SpeechLang.RU,
        val canSay: Boolean = true,
        val hold: CompletableDeferred<Unit>? = null,
    ) : ConfirmVoice {
        private val queue = ArrayDeque(answers.toList())
        val said = mutableListOf<String>()
        val announced = mutableListOf<String>()
        var listens = 0
        var listenCancelled = false

        override suspend fun language() = lang
        override suspend fun say(text: String, lang: SpeechLang): Boolean {
            said += text
            return canSay
        }

        override suspend fun listen(lang: SpeechLang): String? {
            listens++
            try {
                hold?.await()
            } catch (e: CancellationException) {
                listenCancelled = true
                throw e
            }
            return queue.removeFirstOrNull()
        }

        override fun announce(text: String, lang: SpeechLang) {
            announced += text
        }
    }

    /** A card that waits for a tap ([tap]) and notes when it is taken down. */
    private class Card : UserGate {
        val tap = CompletableDeferred<Boolean>()
        var shown = 0
        var removed = false

        override suspend fun confirm(category: RiskCategory, summary: String): Boolean {
            shown++
            try {
                return tap.await()
            } catch (e: CancellationException) {
                removed = true
                throw e
            }
        }

        override suspend fun ask(question: String, options: List<String>) = "a"
        override suspend fun handToUser(reason: String) = Unit
    }

    private val summary = SmsTool.confirmSummary("Маша", "привет")
    private val prompt = ConfirmSpeech.prompt(RiskCategory.SEND, summary, SpeechLang.RU)

    private fun gate(card: UserGate, voice: ConfirmVoice, enabled: Boolean = true, stops: MutableList<Unit> = mutableListOf()) =
        VoiceConfirmGate(card, voice, enabled = { enabled }, onStop = { stops += Unit })

    @Test
    fun spokenYesAllowsAndRemovesTheCard() = runTest {
        val card = Card()
        val voice = FakeVoice("да, отправляй")
        assertTrue(gate(card, voice).confirm(RiskCategory.SEND, summary))
        assertEquals(listOf(prompt), voice.said)
        assertTrue(card.removed)
        assertEquals(listOf("Хорошо, выполняю."), voice.announced)
    }

    @Test
    fun spokenNoRefuses() = runTest {
        val card = Card()
        assertFalse(gate(card, FakeVoice("нет, не отправляй")).confirm(RiskCategory.SEND, summary))
        assertTrue(card.removed)
    }

    @Test
    fun unknownAsksOnceMoreThenCountsAsNo() = runTest {
        val card = Card()
        val voice = FakeVoice("эээ", null, "да")
        val stops = mutableListOf<Unit>()
        assertFalse(gate(card, voice, stops = stops).confirm(RiskCategory.SEND, summary))
        assertEquals(listOf(prompt, ConfirmSpeech.repeat(SpeechLang.RU)), voice.said)
        assertEquals(2, voice.listens)
        assertTrue(stops.isEmpty())
        assertTrue(card.removed)
    }

    @Test
    fun unknownThenYesAllows() = runTest {
        val voice = FakeVoice("так точно", "да, отправляй")
        assertTrue(gate(Card(), voice).confirm(RiskCategory.SEND, summary))
        assertEquals(2, voice.listens)
    }

    @Test
    fun stopRefusesAndEndsTheTask() = runTest {
        val stops = mutableListOf<Unit>()
        val voice = FakeVoice("стоп")
        assertFalse(gate(Card(), voice, stops = stops).confirm(RiskCategory.SEND, summary))
        assertEquals(1, stops.size)
        assertEquals(listOf("Останавливаю задачу."), voice.announced)
    }

    @Test
    fun stopAfterARepeatAlsoEndsTheTask() = runTest {
        val stops = mutableListOf<Unit>()
        assertFalse(gate(Card(), FakeVoice("что", "cancel"), stops = stops).confirm(RiskCategory.SEND, summary))
        assertEquals(1, stops.size)
    }

    @Test
    fun buttonBeforeVoiceWinsAndTheVoiceIsIgnored() = runTest {
        val card = Card()
        val hold = CompletableDeferred<Unit>()
        val voice = FakeVoice("стоп", hold = hold)
        val stops = mutableListOf<Unit>()
        val result = async { gate(card, voice, stops = stops).confirm(RiskCategory.SEND, summary) }
        runCurrent()
        assertEquals(1, voice.listens)
        card.tap.complete(true)
        assertTrue(result.await())
        assertTrue(voice.listenCancelled)
        hold.complete(Unit)
        runCurrent()
        assertTrue(stops.isEmpty())
        assertTrue(voice.announced.isEmpty())
        assertFalse(card.removed)
    }

    @Test
    fun buttonRefusalBeforeAVoiceYesStaysARefusal() = runTest {
        val card = Card()
        val voice = FakeVoice("да", hold = CompletableDeferred())
        val result = async { gate(card, voice).confirm(RiskCategory.SEND, summary) }
        runCurrent()
        card.tap.complete(false)
        assertFalse(result.await())
        assertTrue(voice.listenCancelled)
    }

    @Test
    fun voiceOffInSettingsSaysNothing() = runTest {
        val inner = FakeUserGate().apply { confirmResult = true }
        val voice = FakeVoice("нет")
        assertTrue(gate(inner, voice, enabled = false).confirm(RiskCategory.SEND, summary))
        assertTrue(voice.said.isEmpty())
        assertEquals(0, voice.listens)
        assertEquals(1, inner.confirms.size)
    }

    @Test
    fun noVoiceOnTheDeviceLeavesTheButtons() = runTest {
        val inner = FakeUserGate().apply { confirmResult = false }
        val voice = FakeVoice("да", lang = null)
        assertFalse(gate(inner, voice).confirm(RiskCategory.SEND, summary))
        assertTrue(voice.said.isEmpty())
    }

    @Test
    fun speakerFailureLeavesTheCardWaiting() = runTest {
        val card = Card()
        val voice = FakeVoice("да", canSay = false)
        val result = async { gate(card, voice).confirm(RiskCategory.SEND, summary) }
        runCurrent()
        assertFalse(result.isCompleted)
        assertEquals(0, voice.listens)
        card.tap.complete(true)
        assertTrue(result.await())
    }

    @Test
    fun brokenSettingsReadMeansNoVoice() = runTest {
        val inner = FakeUserGate()
        val voice = FakeVoice("нет")
        val g = VoiceConfirmGate(inner, voice, enabled = { error("store") }, onStop = {})
        assertTrue(g.confirm(RiskCategory.SEND, summary))
        assertTrue(voice.said.isEmpty())
    }

    @Test
    fun askAndHandOffPassThrough() = runTest {
        val inner = FakeUserGate().apply { askResult = "b" }
        val g = gate(inner, FakeVoice())
        assertEquals("b", g.ask("which?", listOf("a", "b")))
        g.handToUser("login")
        assertEquals(listOf("login"), inner.handoffs)
    }
}

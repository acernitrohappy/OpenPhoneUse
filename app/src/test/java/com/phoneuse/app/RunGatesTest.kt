package com.phoneuse.app

import com.phoneuse.agent.FakeUserGate
import com.phoneuse.agent.UserGate
import com.phoneuse.risk.RiskCategory
import com.phoneuse.voice.ConfirmVoice
import com.phoneuse.voice.SpeechLang
import com.phoneuse.voice.VoiceConfirmGate
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** K06-1: the run's confirmation gate is the spoken one while Settings "Voice confirmation" is on. */
class RunGatesTest {
    /** Says everything and hears [answer] each time it listens. */
    private class Voice(private val answer: String?) : ConfirmVoice {
        val said = mutableListOf<String>()
        override suspend fun language(): SpeechLang = SpeechLang.RU
        override suspend fun say(text: String, lang: SpeechLang): Boolean {
            said += text
            return true
        }
        override suspend fun listen(lang: SpeechLang): String? = answer
        override fun announce(text: String, lang: SpeechLang) = Unit
    }

    /** A card nobody taps: only the voice can answer it. */
    private object Untouched : UserGate {
        override suspend fun confirm(category: RiskCategory, summary: String): Boolean = awaitCancellation()
        override suspend fun ask(question: String, options: List<String>): String = awaitCancellation()
        override suspend fun handToUser(reason: String) = awaitCancellation()
    }

    private fun gate(
        base: UserGate,
        source: Source,
        voice: ConfirmVoice,
        setting: Boolean,
        canHear: Boolean = false,
        stops: MutableList<Unit> = mutableListOf(),
    ) = RunGates.build(base, source, voice, voiceSetting = { setting }, someoneCanHear = { canHear }, onStop = { stops += Unit })

    @Test fun withTheSettingOnAChatRunsGateIsTheVoiceGate() = runTest {
        val voice = Voice("да")
        val g = gate(Untouched, Source.APP, voice, setting = true)
        assertTrue(g is VoiceConfirmGate)
        // The card stays untouched: the spoken "да" confirms.
        assertTrue(g.confirm(RiskCategory.SEND, "Маше: привет"))
        assertEquals(1, voice.said.size)
        assertTrue(gate(Untouched, Source.ASSIST, Voice("да"), setting = true) is VoiceConfirmGate)
    }

    @Test fun withTheSettingOffOnlyTheCardDecides() = runTest {
        val voice = Voice("да")
        val card = FakeUserGate().apply { confirmResult = false }
        val g = gate(card, Source.APP, voice, setting = false)
        assertFalse(g.confirm(RiskCategory.SEND, "Маше: привет"))
        assertEquals(1, card.confirms.size)
        assertTrue(voice.said.isEmpty())
    }

    @Test fun aSpokenStopEndsTheTask() = runTest {
        val stops = mutableListOf<Unit>()
        val g = gate(Untouched, Source.APP, Voice("стоп"), setting = true, stops = stops)
        assertFalse(g.confirm(RiskCategory.DELETE, "Удалить 3 фото"))
        assertEquals(1, stops.size)
    }

    @Test fun aRoutineSpeaksOnlyWhenSomeoneCanHear() = runTest {
        // Screen off, no headphones: only the card (which times out) waits; nothing is said.
        val quiet = Voice("да")
        val card = FakeUserGate().apply { confirmResult = false }
        val alone = gate(card, Source.ROUTINE, quiet, setting = true, canHear = false)
        assertTrue(alone is TimedUserGate)
        assertFalse(alone.confirm(RiskCategory.SEND, "Маме: дома"))
        assertTrue(quiet.said.isEmpty())
        // Screen on or headphones: the voice joins in.
        val heard = Voice("да")
        assertTrue(gate(Untouched, Source.ROUTINE, heard, setting = true, canHear = true).confirm(RiskCategory.SEND, "Маме: дома"))
        assertEquals(1, heard.said.size)
        // The setting off silences a routine too.
        val off = Voice("да")
        assertFalse(gate(card, Source.ROUTINE, off, setting = false, canHear = true).confirm(RiskCategory.SEND, "Маме: дома"))
        assertTrue(off.said.isEmpty())
    }
}

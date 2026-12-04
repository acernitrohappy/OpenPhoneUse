package com.phoneuse.voice.headset

import com.phoneuse.voice.headset.FocusAction.Abandon
import com.phoneuse.voice.headset.FocusAction.Request
import com.phoneuse.voice.headset.FocusAction.StopAnswer
import com.phoneuse.voice.headset.FocusAction.StopListening
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** K40-2, K40-3: the audio focus while GOLOS answers and listens, barge-in, and a call taking the sound. */
class FocusMachineTest {
    @Test fun `an answer lowers the music and gives it back`() {
        val m = FocusMachine()
        assertEquals(listOf(Request(FocusKind.ANSWER)), m.answer(true))
        assertEquals(emptyList<FocusAction>(), m.answer(true))
        assertEquals(listOf(Abandon), m.answer(false))
        assertNull(m.held)
    }

    @Test fun `listening pauses the music and gives it back`() {
        val m = FocusMachine()
        assertEquals(listOf(Request(FocusKind.LISTEN)), m.listen(true))
        assertEquals(listOf(Abandon), m.listen(false))
    }

    @Test fun `opening the microphone during an answer stops the answer - barge-in`() {
        val m = FocusMachine()
        m.answer(true)
        assertEquals(listOf(StopAnswer, Request(FocusKind.LISTEN)), m.listen(true))
        // The answer's own end arriving afterwards changes nothing.
        assertEquals(emptyList<FocusAction>(), m.answer(false))
        assertEquals(FocusKind.LISTEN, m.held)
        assertEquals(listOf(Abandon), m.listen(false))
    }

    @Test fun `speech while the microphone is open keeps the listening focus, then lowers the music`() {
        val m = FocusMachine()
        m.listen(true)
        assertEquals(emptyList<FocusAction>(), m.answer(true))
        assertEquals(listOf(Request(FocusKind.ANSWER)), m.listen(false))
        assertEquals(listOf(Abandon), m.answer(false))
    }

    @Test fun `a call taking the sound stops the answer and the listening, a duck does not`() {
        val m = FocusMachine()
        m.answer(true)
        assertEquals(emptyList<FocusAction>(), m.lost(FocusLoss.CAN_DUCK))
        assertEquals(listOf(StopAnswer, Abandon), m.lost(FocusLoss.TRANSIENT))
        assertNull(m.held)

        val l = FocusMachine()
        l.listen(true)
        assertEquals(listOf(StopListening, Abandon), l.lost(FocusLoss.PERMANENT))
        // Nothing held: nothing to lose.
        assertEquals(emptyList<FocusAction>(), FocusMachine().lost(FocusLoss.PERMANENT))
    }

    @Test fun `reset gives the focus back`() {
        val m = FocusMachine()
        m.listen(true)
        assertEquals(listOf(Abandon), m.reset())
        assertEquals(emptyList<FocusAction>(), m.reset())
    }
}

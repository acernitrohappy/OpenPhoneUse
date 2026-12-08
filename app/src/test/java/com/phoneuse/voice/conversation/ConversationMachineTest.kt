package com.phoneuse.voice.conversation

import com.phoneuse.voice.conversation.ConversationAction.AwaitAnswer
import com.phoneuse.voice.conversation.ConversationAction.AwaitRun
import com.phoneuse.voice.conversation.ConversationAction.CancelListening
import com.phoneuse.voice.conversation.ConversationAction.End
import com.phoneuse.voice.conversation.ConversationAction.Listen
import com.phoneuse.voice.conversation.ConversationAction.Say
import com.phoneuse.voice.conversation.ConversationAction.Send
import com.phoneuse.voice.conversation.ConversationAction.Steer
import com.phoneuse.voice.conversation.ConversationAction.StopRun
import com.phoneuse.voice.conversation.ConversationAction.StopSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** GOLOS K66: the conversation loop — listens → thinks → speaks → listens; stop phrases, silence, interrupting, a new task. */
class ConversationMachineTest {
    private val silence = 8_000L

    /** A conversation whose first task has ended and whose answer has been read: listening at [t]. */
    private fun listeningAt(t: Long = 1_000L): ConversationMachine {
        val m = ConversationMachine(silence)
        m.follow(0L)
        m.runEnded(t)
        m.speechEnded(t)
        return m
    }

    /** A conversation with a task running (sent from listening). */
    private fun thinking(): ConversationMachine {
        val m = listeningAt()
        m.heard("открой погоду", 2_000L)
        return m
    }

    @Test fun `the full loop - listens, thinks, speaks, listens again with a beep`() {
        val m = ConversationMachine(silence)
        assertEquals(listOf(AwaitRun), m.follow(0L))
        assertEquals(ConversationPhase.THINKING, m.phase)
        assertEquals(listOf(AwaitAnswer), m.runEnded(500L))
        assertEquals(ConversationPhase.SPEAKING, m.phase)
        assertFalse("the microphone is never open while the answer is read", m.micOpen)
        assertEquals(listOf(Listen(beep = true)), m.speechEnded(900L))
        assertEquals(ConversationPhase.LISTENING, m.phase)
        assertEquals(listOf(Send("какая погода завтра")), m.heard("какая погода завтра", 2_000L))
        assertEquals(ConversationPhase.THINKING, m.phase)
        assertEquals(listOf(AwaitAnswer), m.runEnded(3_000L))
        assertEquals(listOf(Listen(beep = true)), m.speechEnded(4_000L))
        assertEquals(ConversationPhase.LISTENING, m.phase)
    }

    @Test fun `stop phrases end the conversation with a short goodbye`() {
        for (phrase in listOf("хватит", "стоп", "спасибо, всё", "на сегодня всё", "Thanks, that's all", "enough")) {
            val m = listeningAt()
            assertEquals(phrase, listOf(Say(ConversationLine.BYE), End(ConversationEnd.STOP_WORD)), m.heard(phrase, 2_000L))
            assertEquals(ConversationPhase.OFF, m.phase)
        }
    }

    @Test fun `a task that merely contains a stop word goes to the agent`() {
        val m = listeningAt()
        assertEquals(listOf(Send("останови таймер")), m.heard("останови таймер", 2_000L))
    }

    @Test fun `silence for the set time ends the conversation`() {
        val m = listeningAt(1_000L)
        // The recognizer gave up on silence early: listen on, without another beep.
        assertEquals(listOf(Listen(beep = false)), m.heardNothing(5_000L))
        assertTrue(m.tick(8_000L).isEmpty())
        assertEquals(listOf(CancelListening, End(ConversationEnd.SILENCE)), m.tick(9_000L))
        assertEquals(ConversationPhase.OFF, m.phase)
    }

    @Test fun `silence after the recognizer gives up past the time ends it too`() {
        val m = listeningAt(1_000L)
        assertEquals(listOf(End(ConversationEnd.SILENCE)), m.heardNothing(9_500L))
    }

    @Test fun `speech restarts the silence time`() {
        val m = listeningAt(1_000L)
        m.activity(7_000L)
        assertTrue(m.tick(9_500L).isEmpty())
        assertEquals(End(ConversationEnd.SILENCE), m.tick(15_000L).last())
    }

    @Test fun `the silence time follows the setting`() {
        val m = ConversationMachine(5_000L)
        m.follow(0L)
        m.runEnded(0L)
        m.speechEnded(0L)
        assertEquals(End(ConversationEnd.SILENCE), m.tick(5_000L).last())
    }

    @Test fun `a press while the answer is read stops it and listens at once`() {
        val m = ConversationMachine(silence)
        m.follow(0L)
        m.runEnded(100L)
        assertEquals(ConversationPhase.SPEAKING, m.phase)
        assertEquals(listOf(StopSpeech, Listen(beep = true)), m.press(200L))
        assertEquals(ConversationPhase.LISTENING, m.phase)
        assertTrue(m.micOpen)
        // The end of the (stopped) reading that arrives afterwards changes nothing.
        assertTrue(m.speechEnded(250L).isEmpty())
        assertTrue("a second press while listening is the microphone's (end of phrase)", m.press(300L).isEmpty())
    }

    @Test fun `a press during a task opens the microphone for a new instruction`() {
        val m = thinking()
        assertEquals(listOf(Listen(beep = true)), m.press(2_500L))
        assertTrue(m.micOpen)
        assertEquals(ConversationPhase.THINKING, m.phase)
        assertTrue("one microphone at a time", m.press(2_600L).isEmpty())
    }

    @Test fun `stop said during a task stops the task, then the conversation listens again`() {
        val m = thinking()
        m.press(2_500L)
        assertEquals(listOf(StopRun, Say(ConversationLine.STOPPED)), m.heard("стоп", 3_000L))
        assertTrue(m.stoppedByUser)
        assertTrue(m.lineDone(3_500L).isEmpty())
        assertEquals(listOf(AwaitAnswer), m.runEnded(4_000L))
        assertEquals(listOf(Listen(beep = true)), m.speechEnded(4_100L))
    }

    @Test fun `a new request during a task asks finish or cancel, then listens for the answer`() {
        val m = thinking()
        m.press(2_500L)
        assertEquals(listOf(Say(ConversationLine.ASK_FINISH_OR_CANCEL)), m.heard("напиши маме что я еду", 3_000L))
        assertEquals(ConversationPhase.ASKING, m.phase)
        assertEquals("напиши маме что я еду", m.pending)
        assertFalse("not listening while the question is read", m.micOpen)
        assertEquals(listOf(Listen(beep = true)), m.lineDone(5_000L))
    }

    @Test fun `cancel during a task stops the old one and starts the new one`() {
        val m = thinking()
        m.press(2_500L)
        m.heard("напиши маме что я еду", 3_000L)
        m.lineDone(5_000L)
        assertEquals(listOf(StopRun, Say(ConversationLine.CANCEL_AND_START)), m.heard("отмени", 6_000L))
        assertTrue("the stopped task's answer is not read", m.stoppedByUser)
        assertEquals(listOf(Send("напиши маме что я еду")), m.runEnded(7_000L))
        assertEquals(ConversationPhase.THINKING, m.phase)
        assertTrue(m.runActive)
        assertFalse(m.stoppedByUser)
        assertNull(m.pending)
    }

    @Test fun `finish first waits for the old answer, then starts the new task`() {
        val m = thinking()
        m.press(2_500L)
        m.heard("и поставь будильник", 3_000L)
        m.lineDone(4_000L)
        assertEquals(listOf(Say(ConversationLine.AFTER_THIS)), m.heard("сначала закончи", 5_000L))
        assertEquals(listOf(AwaitAnswer), m.runEnded(6_000L))
        assertEquals(listOf(Send("и поставь будильник")), m.speechEnded(7_000L))
    }

    @Test fun `add hands the words to the running task`() {
        val m = thinking()
        m.press(2_500L)
        m.heard("и ещё сделай громче", 3_000L)
        m.lineDone(4_000L)
        assertEquals(listOf(Steer("и ещё сделай громче"), Say(ConversationLine.ADDED)), m.heard("добавь", 5_000L))
        assertEquals(ConversationPhase.THINKING, m.phase)
        assertNull(m.pending)
    }

    @Test fun `a refused instruction starts after the task instead`() {
        val m = thinking()
        assertTrue(m.steerRefused("сделай громче", 3_000L).isEmpty())
        m.runEnded(4_000L)
        assertEquals(listOf(Send("сделай громче")), m.speechEnded(5_000L))
    }

    @Test fun `an unclear answer is asked once more, a second one keeps the task and queues the new one`() {
        val m = thinking()
        m.press(2_500L)
        m.heard("позвони Пете", 3_000L)
        m.lineDone(4_000L)
        assertEquals(listOf(Say(ConversationLine.ASK_AGAIN)), m.heard("эээ ну это", 5_000L))
        assertEquals(listOf(Listen(beep = true)), m.lineDone(6_000L))
        assertEquals(listOf(Say(ConversationLine.AFTER_THIS)), m.heardNothing(9_000L))
        assertEquals(ConversationPhase.THINKING, m.phase)
        assertEquals("позвони Пете", m.pending)
    }

    @Test fun `stop as the answer stops the task and forgets the new words`() {
        val m = thinking()
        m.press(2_500L)
        m.heard("позвони Пете", 3_000L)
        m.lineDone(4_000L)
        assertEquals(listOf(StopRun, Say(ConversationLine.STOPPED)), m.heard("стоп", 5_000L))
        assertNull(m.pending)
    }

    @Test fun `the task ending while asking - its answer first, then the new task`() {
        val m = thinking()
        m.press(2_500L)
        m.heard("позвони Пете", 3_000L)
        // The question is still being read when the task ends.
        assertEquals(listOf(StopSpeech, AwaitAnswer), m.runEnded(3_500L))
        assertEquals(listOf(Send("позвони Пете")), m.speechEnded(6_000L))
    }

    @Test fun `the task ending while the press-to-talk microphone is open closes it before the answer`() {
        val m = thinking()
        m.press(2_500L)
        assertEquals(listOf(CancelListening, AwaitAnswer), m.runEnded(3_000L))
        assertFalse(m.micOpen)
    }

    @Test fun `no task started - the conversation ends`() {
        val m = ConversationMachine(silence)
        m.follow(0L)
        assertEquals(listOf(End(ConversationEnd.NO_RUN)), m.runFailed())
        assertEquals(ConversationPhase.OFF, m.phase)
    }

    @Test fun `a microphone that cannot open ends listening but not a running task`() {
        val l = listeningAt()
        assertEquals(listOf(End(ConversationEnd.CANNOT_LISTEN)), l.cannotListen(2_000L))
        val t = thinking()
        t.press(2_500L)
        assertTrue(t.cannotListen(2_600L).isEmpty())
        assertEquals(ConversationPhase.THINKING, t.phase)
        assertTrue(t.runActive)
    }

    @Test fun `closing ends the conversation without stopping the task`() {
        val m = thinking()
        val out = m.close()
        assertEquals(listOf<ConversationAction>(End(ConversationEnd.CLOSED)), out)
        assertFalse(out.contains(StopRun))
        assertEquals(ConversationPhase.OFF, m.phase)
        assertTrue("nothing happens after the end", m.runEnded(5_000L).isEmpty())
    }

    @Test fun `closing while speaking silences it`() {
        val m = ConversationMachine(silence)
        m.follow(0L)
        m.runEnded(100L)
        assertEquals(listOf(StopSpeech, End(ConversationEnd.CLOSED)), m.close())
    }

    @Test fun `a second follow while one is on does nothing`() {
        val m = thinking()
        assertTrue(m.follow(5_000L).isEmpty())
    }
}

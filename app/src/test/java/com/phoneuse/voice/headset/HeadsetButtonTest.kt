package com.phoneuse.voice.headset

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** K40-3, K40-4: the headset button stops the answer at once, ends the phrase, or asks again; otherwise it is the player's. */
class HeadsetButtonTest {
    private val hook = 79 // KEYCODE_HEADSETHOOK
    private val playPause = 85 // KEYCODE_MEDIA_PLAY_PAUSE

    @Test fun `a press during an answer stops it - barge-in by button`() {
        assertEquals(ButtonAction.STOP_ANSWER, HeadsetButton.decide(hook, down = true, repeat = 0, answering = true, listening = false, hostOpen = false))
        assertEquals(ButtonAction.STOP_ANSWER, HeadsetButton.decide(playPause, true, 0, answering = true, listening = true, hostOpen = true))
    }

    @Test fun `a press while listening ends the phrase, in the window it listens again`() {
        assertEquals(ButtonAction.STOP_LISTENING, HeadsetButton.decide(hook, true, 0, answering = false, listening = true, hostOpen = true))
        assertEquals(ButtonAction.LISTEN, HeadsetButton.decide(hook, true, 0, answering = false, listening = false, hostOpen = true))
        assertEquals(ButtonAction.NONE, HeadsetButton.decide(hook, true, 0, answering = false, listening = false, hostOpen = false))
    }

    @Test fun `only the first key-down of a headset key counts`() {
        assertEquals(ButtonAction.NONE, HeadsetButton.decide(hook, down = false, repeat = 0, answering = true, listening = false, hostOpen = false))
        assertEquals(ButtonAction.NONE, HeadsetButton.decide(hook, down = true, repeat = 1, answering = true, listening = false, hostOpen = false))
        assertEquals(ButtonAction.NONE, HeadsetButton.decide(24 /* VOLUME_UP */, true, 0, answering = true, listening = false, hostOpen = false))
    }

    @Test fun `GOLOS holds the buttons only while it answers, listens or shows its window`() {
        assertFalse(HeadsetButton.sessionActive(answering = false, listening = false, hostOpen = false))
        assertTrue(HeadsetButton.sessionActive(answering = true, listening = false, hostOpen = false))
        assertTrue(HeadsetButton.sessionActive(answering = false, listening = true, hostOpen = false))
        assertTrue(HeadsetButton.sessionActive(answering = false, listening = false, hostOpen = true))
    }
}

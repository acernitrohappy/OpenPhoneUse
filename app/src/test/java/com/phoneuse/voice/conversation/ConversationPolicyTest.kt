package com.phoneuse.voice.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** GOLOS K66: on in headphones, off on the speaker by default; the silence time; what counts as headphones. */
class ConversationPolicyTest {
    @Test fun `by default the conversation goes on in headphones and not on the speaker`() {
        assertTrue(ConversationPolicy.enabled(headphones = true, inHeadphones = ConversationPolicy.HEADSET_DEFAULT, onSpeaker = ConversationPolicy.SPEAKER_DEFAULT))
        assertFalse(ConversationPolicy.enabled(headphones = false, inHeadphones = ConversationPolicy.HEADSET_DEFAULT, onSpeaker = ConversationPolicy.SPEAKER_DEFAULT))
    }

    @Test fun `each setting rules its own route`() {
        assertFalse(ConversationPolicy.enabled(headphones = true, inHeadphones = false, onSpeaker = true))
        assertTrue(ConversationPolicy.enabled(headphones = false, inHeadphones = false, onSpeaker = true))
    }

    @Test fun `silence is 8 seconds by default and only the offered values are kept`() {
        assertEquals(8, ConversationPolicy.SILENCE_DEFAULT_S)
        assertEquals(8_000L, ConversationMachine.DEFAULT_SILENCE_MS)
        assertEquals(12, ConversationPolicy.silenceSeconds(12))
        assertEquals(8, ConversationPolicy.silenceSeconds(7))
        assertEquals(8, ConversationPolicy.silenceSeconds(null))
        assertTrue(ConversationPolicy.SILENCE_OPTIONS_S.contains(ConversationPolicy.SILENCE_DEFAULT_S))
    }

    @Test fun `headphones, headsets and cars count, the phone's speaker and earpiece do not`() {
        // AudioDeviceInfo: WIRED_HEADSET 3, WIRED_HEADPHONES 4, BLUETOOTH_SCO 7, BLUETOOTH_A2DP 8, USB_HEADSET 22, BLE_HEADSET 26.
        for (t in listOf(3, 4, 7, 8, 22, 23, 26, 27)) assertTrue("type $t", ConversationPolicy.isHeadphones(t))
        // BUILTIN_EARPIECE 1, BUILTIN_SPEAKER 2, HDMI 9, BUILTIN_MIC 15.
        for (t in listOf(1, 2, 9, 15)) assertFalse("type $t", ConversationPolicy.isHeadphones(t))
    }
}

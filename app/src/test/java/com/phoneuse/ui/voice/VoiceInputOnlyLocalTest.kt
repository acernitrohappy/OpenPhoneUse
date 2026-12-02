package com.phoneuse.ui.voice

import com.phoneuse.voice.VoiceEngine
import com.phoneuse.voice.VoiceError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** GOLOS K13: the mic never opens Android's speech dialog while Settings "Only local voice" is on. */
class VoiceInputOnlyLocalTest {
    @Test fun `only local voice never opens the system dialog`() {
        assertFalse(opensSystemDialog(VoiceEngine.Dialog, onlyLocal = true))
        assertFalse(opensSystemDialog(VoiceEngine.Local, onlyLocal = true))
    }

    @Test fun `off the dialog is used as before, only without an in-app recognizer`() {
        assertTrue(opensSystemDialog(VoiceEngine.Dialog, onlyLocal = false))
        assertFalse(opensSystemDialog(VoiceEngine.Local, onlyLocal = false))
        assertFalse(opensSystemDialog(VoiceEngine.OnDevice, onlyLocal = false))
    }

    @Test fun `the missing model message stays long enough to be read`() {
        assertTrue(errorShowMs(VoiceError.NEEDS_MODEL) > errorShowMs(VoiceError.NO_MATCH))
    }
}

package com.phoneuse.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * K20, audit finding 5: with "Only local voice" on (the default now) and no voice model, Android's on-device
 * recognizer may still listen (it never sends the audio away), a named system service may not, and the system voice
 * never speaks; without the on-device recognizer nothing listens and the buttons decide.
 */
class OnDeviceLocalOnlyTest {
    private val root = Files.createTempDirectory("voice").toFile()

    @Test fun theOnDeviceRecognizerListensWhileOnlyLocalVoiceIsOn() {
        val engines = VoiceEngines(root, localOnly = { true }, onDeviceRecognizer = { true })
        assertEquals(VoiceEngines.Choice.System, engines.listening("ru-RU"))
        assertTrue(engines.onDeviceListening)
        assertNull(engines.speaking("ru-RU"))
        assertTrue(AndroidConfirmVoice.canHear(engines, "ru-RU") { true })
        assertEquals("system", engines.create(VoiceEngines.Choice.System, local = { "local" }, system = { "system" }))
    }

    @Test fun withoutItNothingListensAndTheButtonsDecide() {
        val engines = VoiceEngines(root, localOnly = { true }, onDeviceRecognizer = { false })
        assertNull(engines.listening("ru-RU"))
        assertFalse(engines.onDeviceListening)
        assertFalse(AndroidConfirmVoice.canHear(engines, "ru-RU") { true })
        assertNull(engines.create(VoiceEngines.Choice.System, local = { "local" }, system = { "system" }))
        // Off, the system recognizer listens as before.
        assertEquals(VoiceEngines.Choice.System, VoiceEngines(root, localOnly = { false }).listening("ru-RU"))
    }
}

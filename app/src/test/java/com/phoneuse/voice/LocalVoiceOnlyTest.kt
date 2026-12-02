package com.phoneuse.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** K12-3: with Settings "Only local voice" on, the system recognizer and voice are never chosen. */
class LocalVoiceOnlyTest {
    @get:Rule val tmp = TemporaryFolder()

    private var localOnly = true
    private fun engines() = VoiceEngines(tmp.root) { localOnly }

    private fun put(dir: File, vararg names: String) {
        dir.mkdirs()
        names.forEach { File(dir, it).writeBytes(byteArrayOf(1, 2, 3)) }
    }

    @Test fun withoutAModelNothingListensOrSpeaks() {
        val e = engines()
        assertTrue(e.onlyLocal)
        assertNull("no system recognizer", e.listening("ru-RU"))
        assertNull(e.listening("en-US"))
        assertNull("no system voice", e.speaking("ru-RU"))
        assertTrue(VoiceEngines.needsModelMessage().isNotBlank())
    }

    @Test fun theLocalModelIsUsedAndOtherLanguagesGetNothing() {
        put(File(tmp.root, "stt/ru"), "tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx")
        put(File(tmp.root, "tts"), *LocalVoiceModels.SUPERTONIC_FILES.toTypedArray())
        val e = engines()
        assertTrue(e.listening("ru-RU") is VoiceEngines.Choice.Local)
        assertTrue(e.speaking("ru-RU") is VoiceEngines.Choice.Local)
        // No Georgian voice and no English recognizer on the phone: still not the system ones.
        assertNull(e.listening("en-US"))
        assertNull(e.speaking("ka-GE"))
    }

    @Test fun aModelThatFailedToLoadDoesNotBringTheSystemRecognizerBack() {
        put(File(tmp.root, "stt/ru"), "tokens.txt", "model.onnx")
        val e = engines()
        val local = e.listening("ru") as VoiceEngines.Choice.Local
        e.markBroken(local.model)
        assertNull(e.listening("ru"))
    }

    @Test fun offTheSystemEnginesAreUsedAsBefore() {
        localOnly = false
        val e = engines()
        assertFalse(e.onlyLocal)
        assertEquals(VoiceEngines.Choice.System, e.listening("ru-RU"))
        assertEquals(VoiceEngines.Choice.System, e.speaking("ru-RU"))
        // The setting is read on every choice: turning it on takes effect at once.
        localOnly = true
        assertNull(e.listening("ru-RU"))
    }

    @Test fun theDefaultIsOffLikeTheSetting() {
        val e = VoiceEngines(tmp.root)
        assertFalse(e.onlyLocal)
        assertEquals(VoiceEngines.Choice.System, e.listening("ru-RU"))
    }
}

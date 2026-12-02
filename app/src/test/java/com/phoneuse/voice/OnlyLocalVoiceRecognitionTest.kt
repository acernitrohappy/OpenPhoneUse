package com.phoneuse.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * K13-1, K13-3 (listening), K13-5: with Settings "Only local voice" on, the mic never gets the system recognizer
 * (counted through stand-in factories); off, everything is as before.
 */
class OnlyLocalVoiceRecognitionTest {
    @get:Rule val tmp = TemporaryFolder()

    private var localOnly = true
    private fun engines() = VoiceEngines(tmp.root) { localOnly }

    private fun putRussianModel() {
        val dir = File(tmp.root, "stt/ru").apply { mkdirs() }
        listOf("tokens.txt", "model.onnx").forEach { File(dir, it).writeBytes(byteArrayOf(1, 2, 3)) }
    }

    private class FakeStt : SpeechToText {
        @Volatile var started = 0
        override fun start(languageTag: String, listener: SpeechToText.Listener): Boolean {
            started++
            return true
        }

        override fun stop() = Unit
        override fun cancel() = Unit
        override fun release() = Unit
    }

    private var systemMade = 0
    private var systemAsked = 0

    private fun slot(
        e: VoiceEngines,
        local: (SttModel, (() -> SpeechToText)?) -> SpeechToText = { _, _ -> FakeStt() },
    ) = RecognizerSlot(
        e,
        systemAvailable = { systemAsked++; true },
        local = local,
        system = { systemMade++; FakeStt() },
    )

    private class Errors : SpeechToText.Listener {
        val errors = LinkedBlockingQueue<VoiceError>()
        override fun onReady() = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onLevel(rmsDb: Float) = Unit
        override fun onPartial(text: String?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onResults(results: List<String>) = Unit
        override fun onError(error: VoiceError) {
            errors += error
        }
    }

    @Test fun `K13-1 without a model listening ends with NEEDS_MODEL and no system recognizer is made`() {
        val s = slot(engines())
        assertEquals(RecognizerSlot.Opened.Failed(VoiceError.NEEDS_MODEL), s.open("ru-RU"))
        assertEquals(RecognizerSlot.Opened.Failed(VoiceError.NEEDS_MODEL), s.open("en-US"))
        assertEquals(0, systemMade)
        assertEquals("not even looked for", 0, systemAsked)
        assertNull(s.current)
        // The inline message is the K12 text, translated in ru.json.
        assertEquals(VoiceEngines.needsModelMessage(), VoiceError.NEEDS_MODEL.message)
    }

    @Test fun `K13-1 the mic does not offer the system recognizer or its dialog`() {
        val engine = VoiceRecognizer.engineFor(localModel = false, onlyLocal = true) {
            throw AssertionError("system recognizer looked up")
        }
        assertEquals(VoiceEngine.Local, engine)
    }

    @Test fun `a local model is used and gets no system fallback`() {
        putRussianModel()
        var fallbackSeen: (() -> SpeechToText)? = { FakeStt() }
        val s = slot(engines(), local = { _, fallback -> fallbackSeen = fallback; FakeStt() })
        assertTrue(s.open("ru-RU") is RecognizerSlot.Opened.Ready)
        assertNull(fallbackSeen)
        // Another language has no model: still not the system recognizer.
        assertEquals(RecognizerSlot.Opened.Failed(VoiceError.NEEDS_MODEL), s.open("en-US"))
        assertEquals(0, systemMade)
    }

    @Test fun `K13-3 a local model that does not load is an error, not the system recognizer`() {
        putRussianModel()
        val s = slot(engines(), local = { _, _ -> throw IllegalStateException("does not load") })
        assertEquals(RecognizerSlot.Opened.Failed(VoiceError.NEEDS_MODEL), s.open("ru-RU"))
        // Marked broken: the next session does not try it again, and still nothing else listens.
        assertEquals(RecognizerSlot.Opened.Failed(VoiceError.NEEDS_MODEL), s.open("ru-RU"))
        assertEquals(0, systemMade)
    }

    @Test fun `K13-3 a model that fails on its own thread ends the session with NEEDS_MODEL`() {
        putRussianModel()
        val model = assertNotNullModel()
        val broken = LinkedBlockingQueue<LocalVoiceModel>()
        val stt = SherpaSpeechToText(
            micAllowed = { true },
            model = model,
            fallback = null,
            onBroken = { broken += it },
            load = { throw UnsatisfiedLinkError("no native library") },
            onMain = { it() },
        )
        val listener = Errors()
        assertTrue(stt.start("ru-RU", listener))
        assertEquals(VoiceError.NEEDS_MODEL, listener.errors.poll(5, TimeUnit.SECONDS))
        assertEquals(model, broken.poll(5, TimeUnit.SECONDS))
    }

    @Test fun `K13-5 off the system recognizer is used as before`() {
        localOnly = false
        val s = slot(engines())
        val opened = s.open("ru-RU")
        assertTrue(opened is RecognizerSlot.Opened.Ready)
        assertEquals(1, systemMade)
        // Kept for the next session of the same choice.
        assertSame((opened as RecognizerSlot.Opened.Ready).recognizer, (s.open("ru-RU") as RecognizerSlot.Opened.Ready).recognizer)
        assertEquals(1, systemMade)
        assertEquals(
            VoiceEngine.Dialog,
            VoiceRecognizer.engineFor(localModel = false, onlyLocal = false) { VoiceEngine.Dialog },
        )
    }

    @Test fun `K13-5 off a device without any recognizer is unavailable as before`() {
        localOnly = false
        val s = RecognizerSlot(engines(), systemAvailable = { false }, local = { _, _ -> FakeStt() }, system = { systemMade++; FakeStt() })
        assertEquals(RecognizerSlot.Opened.Failed(VoiceError.UNAVAILABLE), s.open("ru-RU"))
        assertEquals(0, systemMade)
    }

    @Test fun `K13-5 off a model that does not load falls back to the system recognizer as before`() {
        localOnly = false
        putRussianModel()
        var fallbackSeen: (() -> SpeechToText)? = null
        val s = slot(engines(), local = { _, fallback -> fallbackSeen = fallback; FakeStt() })
        assertTrue(s.open("ru-RU") is RecognizerSlot.Opened.Ready)
        assertNotNull(fallbackSeen)

        val failing = slot(VoiceEngines(tmp.root) { false }, local = { _, _ -> throw IllegalStateException("does not load") })
        assertTrue(failing.open("ru-RU") is RecognizerSlot.Opened.Ready)
        assertEquals(1, systemMade)
    }

    @Test fun `K13-5 off a model that fails on its thread hands the session to the fallback`() {
        putRussianModel()
        val fallback = FakeStt()
        val stt = SherpaSpeechToText(
            micAllowed = { true },
            model = assertNotNullModel(),
            fallback = { fallback },
            onBroken = {},
            load = { throw IllegalStateException("does not load") },
            onMain = { it() },
        )
        val listener = Errors()
        assertTrue(stt.start("ru-RU", listener))
        val deadline = System.currentTimeMillis() + 5_000
        while (fallback.started == 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(1, fallback.started)
        assertTrue(listener.errors.isEmpty())
    }

    @Test fun `the setting is read on every session`() {
        localOnly = false
        val s = slot(engines())
        assertTrue(s.open("ru-RU") is RecognizerSlot.Opened.Ready)
        localOnly = true
        assertEquals(RecognizerSlot.Opened.Failed(VoiceError.NEEDS_MODEL), s.open("ru-RU"))
        assertEquals(1, systemMade)
    }

    private fun assertNotNullModel(): SttModel = LocalVoiceModels.stt(tmp.root, "ru") ?: throw AssertionError("model files")
}

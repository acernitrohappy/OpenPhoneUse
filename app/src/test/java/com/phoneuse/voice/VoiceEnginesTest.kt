package com.phoneuse.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** K10-1: the system engines without a model, sherpa-onnx with a folder that has every file it needs. */
class VoiceEnginesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun root(): File = tmp.root

    private fun put(dir: File, vararg names: String) {
        dir.mkdirs()
        names.forEach { File(dir, it).writeBytes(byteArrayOf(1, 2, 3)) }
    }

    private fun voskRu() = put(
        File(root(), "stt/ru"),
        "tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "bpe.model", "README.md",
    )

    private fun supertonic() = put(File(root(), "tts"), *LocalVoiceModels.SUPERTONIC_FILES.toTypedArray())

    /** Which factory [VoiceEngines.create] used. */
    private fun made(engines: VoiceEngines, choice: VoiceEngines.Choice, local: (LocalVoiceModel) -> String = { "sherpa" }) =
        engines.create(choice, local = local, system = { "system" })

    @Test fun `no model folder gives the system engines`() {
        val engines = VoiceEngines(root())
        assertEquals(VoiceEngines.Choice.System, engines.forListening("ru-RU"))
        assertEquals(VoiceEngines.Choice.System, engines.forSpeaking("ru-RU"))
        assertFalse(engines.canListenLocally())
        assertEquals("system", made(engines, engines.forListening("ru-RU")))
        assertEquals("system", made(engines, engines.forSpeaking("ru-RU")))
    }

    @Test fun `a complete recognizer folder gives sherpa-onnx for its language only`() {
        voskRu()
        val engines = VoiceEngines(root())
        val choice = engines.forListening("ru-RU")
        assertTrue(choice is VoiceEngines.Choice.Local)
        val model = (choice as VoiceEngines.Choice.Local).model as SttModel
        assertEquals("ru", model.language)
        val kind = model.kind as SttModel.Kind.Transducer
        assertEquals("encoder.int8.onnx", kind.encoder.name)
        assertEquals("decoder.onnx", kind.decoder.name)
        assertEquals("joiner.int8.onnx", kind.joiner.name)
        assertEquals("sherpa", made(engines, choice))
        assertTrue(engines.canListenLocally())
        assertTrue(engines.canListenLocally("ru"))
        // Other languages keep the system recognizer.
        assertEquals(VoiceEngines.Choice.System, engines.forListening("en-US"))
        assertFalse(engines.canListenLocally("en-US"))
    }

    @Test fun `a folder with a missing or empty file is not used`() {
        put(File(root(), "stt/ru"), "tokens.txt", "encoder.int8.onnx", "decoder.onnx")
        assertEquals(VoiceEngines.Choice.System, VoiceEngines(root()).forListening("ru"))

        File(root(), "stt/ru/joiner.onnx").writeBytes(ByteArray(0))
        assertEquals(VoiceEngines.Choice.System, VoiceEngines(root()).forListening("ru"))

        File(root(), "stt/ru/joiner.onnx").writeBytes(byteArrayOf(7))
        assertTrue(VoiceEngines(root()).forListening("ru") is VoiceEngines.Choice.Local)

        File(root(), "stt/ru/tokens.txt").delete()
        assertEquals(VoiceEngines.Choice.System, VoiceEngines(root()).forListening("ru"))
    }

    @Test fun `the T-one layout is a recognizer too`() {
        put(File(root(), "stt/ru"), "tokens.txt", "model.onnx")
        val model = (VoiceEngines(root()).forListening("ru-RU") as VoiceEngines.Choice.Local).model as SttModel
        assertEquals("model.onnx", (model.kind as SttModel.Kind.ToneCtc).model.name)
    }

    @Test fun `the voice is used for the languages it speaks`() {
        supertonic()
        val engines = VoiceEngines(root())
        listOf("ru-RU", "uk-UA", "bg-BG", "es-CO", "en-US").forEach {
            assertTrue(it, engines.forSpeaking(it) is VoiceEngines.Choice.Local)
        }
        assertEquals(VoiceEngines.Choice.System, engines.forSpeaking("ka-GE"))
        assertEquals("sherpa", made(engines, engines.forSpeaking("ru-RU")))
        // A voice is not a recognizer.
        assertEquals(VoiceEngines.Choice.System, engines.forListening("ru-RU"))
    }

    @Test fun `a voice folder missing one file is not used`() {
        put(File(root(), "tts"), *LocalVoiceModels.SUPERTONIC_FILES.drop(1).toTypedArray())
        assertEquals(VoiceEngines.Choice.System, VoiceEngines(root()).forSpeaking("ru-RU"))
    }

    @Test fun `a model that does not load falls back to the system engine until it is reinstalled`() {
        voskRu()
        val engines = VoiceEngines(root())
        val choice = engines.forListening("ru-RU")
        assertEquals("system", made(engines, choice) { throw IllegalStateException("bad model") })
        assertEquals(VoiceEngines.Choice.System, engines.forListening("ru-RU"))
        assertFalse(engines.canListenLocally())

        // The model manager puts a new copy in place: it is tried again.
        File(root(), "stt/ru/encoder.int8.onnx").writeBytes(byteArrayOf(9, 9, 9, 9))
        assertTrue(engines.forListening("ru-RU") is VoiceEngines.Choice.Local)
    }

    @Test fun `no native library for this phone counts as not loading`() {
        supertonic()
        val engines = VoiceEngines(root())
        assertEquals("system", made(engines, engines.forSpeaking("ru")) { throw UnsatisfiedLinkError("no libsherpa-onnx-jni.so") })
        assertEquals(VoiceEngines.Choice.System, engines.forSpeaking("ru"))
    }

    @Test fun `a failure seen later on an engine thread is remembered`() {
        supertonic()
        val engines = VoiceEngines(root())
        val model = (engines.forSpeaking("ru") as VoiceEngines.Choice.Local).model
        engines.markBroken(model)
        assertEquals(VoiceEngines.Choice.System, engines.forSpeaking("ru"))
    }

    @Test fun `language tags are reduced to their language`() {
        assertEquals("ru", LocalVoiceModels.languageCode("ru-RU"))
        assertEquals("es", LocalVoiceModels.languageCode("es_CO"))
        assertNull(LocalVoiceModels.languageCode(""))
    }
}

package com.phoneuse.voice

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.ui.home.FirstRun
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * GOLOS K41: which recognizers run, by the phone's memory and Settings → Voice → Recognition. 8 GB or more: GigaAM is
 * offered (setup, model manager) and Auto uses it; less: only Vosk is offered and Auto stays fast. Fast never uses
 * GigaAM; Accurate uses it on any phone once it is downloaded. Without GigaAM on the phone nothing changes.
 */
class SpeechEngineChoiceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    @Test fun `memory decides what is offered`() {
        for (gb in listOf(2, 3, 4, 6)) assertFalse("$gb GB", SpeechPolicy.offerAccurate(gb))
        for (gb in listOf(8, 12, 16)) assertTrue("$gb GB", SpeechPolicy.offerAccurate(gb))
    }

    @Test fun `the model manager hides GigaAM on small phones unless it is already there`() {
        assertFalse(SpeechPolicy.listed(modelIsAccurate = true, ramGb = 6, onPhoneOrLoading = false))
        assertTrue(SpeechPolicy.listed(modelIsAccurate = true, ramGb = 6, onPhoneOrLoading = true))
        assertTrue(SpeechPolicy.listed(modelIsAccurate = true, ramGb = 8, onPhoneOrLoading = false))
        // Vosk, T-one and the voice are listed on every phone.
        assertTrue(SpeechPolicy.listed(modelIsAccurate = false, ramGb = 2, onPhoneOrLoading = false))
    }

    @Test fun `the setting and memory decide whether the second pass runs`() {
        val table = listOf(
            // mode, GB, installed -> second pass
            Triple(RecognitionMode.AUTO, 8, true) to true,
            Triple(RecognitionMode.AUTO, 12, true) to true,
            Triple(RecognitionMode.AUTO, 6, true) to false,
            Triple(RecognitionMode.AUTO, 4, true) to false,
            Triple(RecognitionMode.FAST, 16, true) to false,
            Triple(RecognitionMode.ACCURATE, 4, true) to true,
            Triple(RecognitionMode.ACCURATE, 16, false) to false,
            Triple(RecognitionMode.AUTO, 16, false) to false,
        )
        for ((input, expected) in table) {
            val (mode, gb, installed) = input
            assertEquals("$mode $gb GB installed=$installed", expected, SpeechPolicy.useSecondPass(mode, gb, installed))
        }
    }

    @Test fun `an unknown stored mode is Auto`() {
        assertEquals(RecognitionMode.AUTO, SpeechPolicy.parse(null))
        assertEquals(RecognitionMode.AUTO, SpeechPolicy.parse("TURBO"))
        assertEquals(RecognitionMode.FAST, SpeechPolicy.parse("FAST"))
        assertEquals(RecognitionMode.ACCURATE, SpeechPolicy.parse("ACCURATE"))
    }

    // ---- VoiceEngines.secondPass: the folder on the phone, the setting and memory together.

    private fun putVosk() = put(File(tmp.root, "stt/ru"), "tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx")

    private fun putGigaam() = put(File(tmp.root, "refine/ru"), "tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.onnx")

    private fun put(dir: File, vararg names: String) {
        dir.mkdirs()
        names.forEach { File(dir, it).writeBytes(byteArrayOf(1, 2, 3)) }
    }

    private var made = 0

    private fun engines(mode: RecognitionMode, gb: Int) = VoiceEngines(
        tmp.root,
        recognitionMode = { mode },
        ramGb = { gb },
        makeSecondPass = { _, onBroken -> made++; SecondPass(load = { SecondPass.PhraseRecognizer { _, _ -> "" } }, onBroken = onBroken) },
    )

    @Test fun `with GigaAM downloaded an 8 GB phone on Auto gets the second pass, a 6 GB one does not`() {
        putVosk()
        putGigaam()
        assertNotNull(engines(RecognitionMode.AUTO, 8).secondPass("ru-RU"))
        assertNull(engines(RecognitionMode.AUTO, 6).secondPass("ru-RU"))
        assertNull(engines(RecognitionMode.FAST, 16).secondPass("ru-RU"))
        assertNotNull(engines(RecognitionMode.ACCURATE, 4).secondPass("ru-RU"))
        // Only Russian has a GigaAM folder.
        assertNull(engines(RecognitionMode.ACCURATE, 16).secondPass("en-US"))
        // The streaming recognizer is still Vosk: GigaAM adds a pass, it does not replace it.
        assertTrue((engines(RecognitionMode.ACCURATE, 16).forListening("ru-RU") as VoiceEngines.Choice.Local).model is SttModel)
    }

    @Test fun `without GigaAM nothing changes, whatever the setting`() {
        putVosk()
        for (mode in RecognitionMode.entries) assertNull(engines(mode, 16).secondPass("ru-RU"))
        // A folder with a missing file does not count.
        put(File(tmp.root, "refine/ru"), "tokens.txt", "encoder.int8.onnx", "decoder.onnx")
        assertNull(engines(RecognitionMode.ACCURATE, 16).secondPass("ru-RU"))
    }

    @Test fun `the same second pass serves every phrase, and a broken one is not offered again`() {
        putVosk()
        putGigaam()
        val e = VoiceEngines(
            tmp.root,
            recognitionMode = { RecognitionMode.ACCURATE },
            ramGb = { 16 },
            makeSecondPass = { _, onBroken ->
                made++
                SecondPass(load = { throw UnsatisfiedLinkError("no native library") }, onBroken = onBroken)
            },
        )
        val first = e.secondPass("ru")!!
        assertSame(first, e.secondPass("ru-RU"))
        assertEquals(1, made)
        // GigaAM fails: Vosk's text stays, and the next phrases go without a second pass until it is reinstalled.
        assertEquals("позвони маме", first.refine(FloatArray(160) { 0.1f }, 16_000, "позвони маме").text)
        assertNull(e.secondPass("ru"))
        // Vosk itself is not affected.
        assertTrue(e.forListening("ru") is VoiceEngines.Choice.Local)
    }

    @Test fun `a setting that cannot be read falls back to Auto`() {
        putVosk()
        putGigaam()
        val e = VoiceEngines(tmp.root, recognitionMode = { error("prefs") }, ramGb = { 8 }, makeSecondPass = { _, b -> SecondPass(load = { error("x") }, onBroken = b) })
        assertNotNull(e.secondPass("ru"))
    }

    // ---- The setup's voice step.

    @Test fun `the setup suggests GigaAM only on phones with 8 GB or more`() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertNull(FirstRun.accurateSpeechAdvice(6, "167 МБ"))
        val advice = FirstRun.accurateSpeechAdvice(8, "167 МБ")!!
        assertTrue(advice, "GigaAM (167 МБ)" in advice)
        assertTrue(advice, "8 ГБ" in advice)
        Lang.choose(AppLanguage.ENGLISH)
        assertTrue(FirstRun.accurateSpeechAdvice(12, null)!!.startsWith("Your phone has 12 GB of memory"))
    }
}

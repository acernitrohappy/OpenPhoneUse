package com.phoneuse.diagnostics

import com.phoneuse.voice.SpeechToText
import com.phoneuse.voice.VoiceError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** K23-1: the voice part of the check on fake engines: the built-in recording, time limits, the voice's RTF. */
class VoiceDiagnosticsTest {
    private fun recording(): ByteArray {
        val rel = "src/main/res/raw/diag_ru_phrase.wav"
        val f = listOf(File(rel), File("app/$rel")).firstOrNull { it.isFile } ?: error("recording not found from ${File(".").absolutePath}")
        return f.readBytes()
    }

    private class FakeSpeech(
        private val heard: String = "голос поставь будильник на семь утра",
        private val loadMs: Long = 0,
        private val recognizeMs: Long = 0,
        private val fails: Boolean = false,
    ) : SpeechProbe {
        override val engine = "vosk"
        var samples = 0
        var rate = 0

        override fun load() {
            Thread.sleep(loadMs)
            if (fails) error("model broken")
        }

        override fun recognize(samples: FloatArray, sampleRate: Int): String {
            Thread.sleep(recognizeMs)
            this.samples = samples.size
            rate = sampleRate
            return heard
        }
    }

    @Test fun theBuiltInRecordingIsA16kHzMonoWavOfThePhrase() {
        val audio = Wav.read(recording())
        assertNotNull(audio)
        assertEquals(16_000, audio!!.sampleRate)
        assertTrue("about 3.75 s: ${audio.durationMs}", audio.durationMs in 3_000..4_500)
        assertTrue(audio.samples.any { it > 0.1f })
        assertNull(Wav.read(ByteArray(100)))
        assertNull(Wav.read("not a wav file at all, just some text that is long enough".toByteArray()))
    }

    @Test fun theRecordingIsRecognisedAndCompared() = runBlocking {
        val probe = FakeSpeech()
        val s = VoiceDiagnostics(DiagnosticLimits()).speech(probe, recording())
        assertEquals(CheckStatus.OK, s.status)
        assertEquals("vosk", s.engine)
        assertNotNull(s.loadMs)
        val sample = s.sample!!
        assertEquals(1.0, sample.wordsMatched!!, 0.0)
        assertEquals(DiagnosticInputs.SPOKEN_PHRASE, sample.expected)
        assertEquals(16_000, probe.rate)
        assertTrue(probe.samples > 40_000)
        assertNotNull(sample.realTimeFactor)
    }

    @Test fun wordsAreComparedWithoutCaseAndPunctuation() {
        assertEquals(1.0, VoiceDiagnostics.wordsMatched("Голос, поставь будильник!", "голос поставь будильник"), 0.0)
        assertEquals(0.67, VoiceDiagnostics.wordsMatched("Голос, поставь будильник", "голос будильник"), 0.0)
        assertEquals(1.0, VoiceDiagnostics.wordsMatched("Ёлка", "елка"), 0.0)
        assertEquals(0.0, VoiceDiagnostics.wordsMatched("Голос", ""), 0.0)
    }

    @Test fun withoutALocalRecognizerSpeechIsSkipped() = runBlocking {
        val s = VoiceDiagnostics().speech(null, recording())
        assertEquals(CheckStatus.SKIPPED, s.status)
        assertNull(s.sample)
    }

    @Test fun aRecognizerThatFailsOrHangsIsWrittenDown() = runBlocking {
        val v = VoiceDiagnostics(DiagnosticLimits(loadMs = 100, recognizeMs = 100))
        assertEquals(CheckStatus.FAILED, v.speech(FakeSpeech(fails = true), recording()).status)
        assertEquals(CheckStatus.TIMEOUT, v.speech(FakeSpeech(loadMs = 2_000), recording()).status)
        val slow = v.speech(FakeSpeech(recognizeMs = 2_000), recording())
        assertEquals(CheckStatus.TIMEOUT, slow.status)
        assertEquals(CheckStatus.TIMEOUT, slow.sample!!.status)
        assertEquals(CheckStatus.FAILED, v.speech(FakeSpeech(), ByteArray(10)).status)
    }

    @Test fun theVoiceReportsTimeToSoundAndRealTimeFactor() = runBlocking {
        val now = AtomicLong(0)
        val probe = object : VoiceProbe {
            override fun load() {
                now.addAndGet(800)
            }

            override fun speak(text: String, language: String, onAudio: () -> Unit): VoiceProbe.Spoken {
                assertEquals("ru", language)
                now.addAndGet(300)
                onAudio()
                now.addAndGet(700)
                // 4 s of audio at 44.1 kHz made in 1 s.
                return VoiceProbe.Spoken(44_100, 4L * 44_100, 1_000, played = true)
            }
        }
        val v = VoiceDiagnostics(DiagnosticLimits(), clock = { now.get() }).voice(probe)
        assertEquals(CheckStatus.OK, v.status)
        assertEquals(800L, v.loadMs)
        assertEquals(300L, v.timeToFirstAudioMs)
        assertEquals(4_000L, v.audioMs)
        assertEquals(0.25, v.realTimeFactor!!, 0.0)
        assertTrue(v.played)
        assertEquals(CheckStatus.SKIPPED, VoiceDiagnostics().voice(null).status)
    }

    @Test fun aVoiceThatHangsIsATimeout() = runBlocking {
        val probe = object : VoiceProbe {
            override fun load() {}
            override fun speak(text: String, language: String, onAudio: () -> Unit): VoiceProbe.Spoken {
                Thread.sleep(2_000)
                return VoiceProbe.Spoken(44_100, 1, 1, false)
            }
        }
        assertEquals(CheckStatus.TIMEOUT, VoiceDiagnostics(DiagnosticLimits(speakMs = 100)).voice(probe).status)
    }

    /** A recognizer that answers at once, or never. */
    private class FakeStt(private val answer: List<String>?, private val error: VoiceError? = null) : SpeechToText {
        var cancelled = false

        override fun start(languageTag: String, listener: SpeechToText.Listener): Boolean {
            listener.onReady()
            listener.onBeginningOfSpeech()
            listener.onEndOfSpeech()
            if (error != null) listener.onError(error) else answer?.let { listener.onResults(it) }
            return true
        }

        override fun stop() {}
        override fun cancel() {
            cancelled = true
        }
        override fun release() {}
    }

    @Test fun thePhraseTheUserSaysIsRecognisedOrTimesOut() = runBlocking {
        val v = VoiceDiagnostics(DiagnosticLimits(listenMs = 200))
        val ok = v.listen(FakeStt(listOf("Люцирион, поставь будильник на семь утра")))
        assertEquals(CheckStatus.OK, ok.status)
        assertEquals(1.0, ok.wordsMatched!!, 0.0)
        assertNotNull(ok.recognizeMs)

        val silent = FakeStt(null)
        assertEquals(CheckStatus.TIMEOUT, v.listen(silent).status)
        assertTrue(silent.cancelled)

        assertEquals(CheckStatus.FAILED, v.listen(FakeStt(null, VoiceError.NO_MATCH)).status)
        assertEquals(CheckStatus.FAILED, v.listen(FakeStt(emptyList())).status)
    }

    @Test fun aLongHeardTextIsCut() = runBlocking {
        val long = "слово ".repeat(100)
        val r = VoiceDiagnostics().listen(FakeStt(listOf(long)))
        assertEquals(VoiceDiagnostics.MAX_HEARD, r.heard!!.length)
    }
}

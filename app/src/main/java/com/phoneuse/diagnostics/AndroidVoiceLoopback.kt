package com.phoneuse.diagnostics

import android.content.Context
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.phoneuse.i18n.tr
import com.phoneuse.voice.EndPause
import com.phoneuse.voice.ListenOptions
import com.phoneuse.voice.LocalVoiceModels
import com.phoneuse.voice.RecognitionModeStore
import com.phoneuse.voice.SecondPass
import com.phoneuse.voice.SherpaAudio
import com.phoneuse.voice.SherpaModels
import com.phoneuse.voice.SherpaStream
import com.phoneuse.voice.SherpaTextToSpeech
import com.phoneuse.voice.VoiceEngines
import java.io.File

/**
 * GOLOS K77: S9 «Голос по записи» with the phone's own models: the local voice (Supertonic, as it reads the answers)
 * says the test phrases into memory and the local recognizer (the first pass, and GigaAM when downloaded) hears them
 * the microphone's way ([VoiceLoopback]). The microphone and the speaker are not used and nothing is written: the
 * audio lives in this function only. Without the recognizer or the Russian voice, S9 is skipped with the reason.
 */
object AndroidVoiceLoopback {
    suspend fun run(context: Context): ScenarioResult {
        val started = SystemClock.elapsedRealtime()
        fun skip(why: String) = ScenarioResult(Scenario.VOICE, CheckMark.SKIP, SystemClock.elapsedRealtime() - started, why)
        fun fail(why: String) = ScenarioResult(Scenario.VOICE, CheckMark.FAIL, SystemClock.elapsedRealtime() - started, why)
        val app = context.applicationContext
        val root = File(app.filesDir, LocalVoiceModels.ROOT_DIR)
        val stt = LocalVoiceModels.stt(root, "ru") ?: return skip(tr("No local Russian recognizer is downloaded: skipped", "로컬 러시아어 인식기가 없어 건너뛰었어요"))
        val ttsModel = LocalVoiceModels.tts(root)?.takeIf { "ru" in it.languages } ?: return skip(tr("No local voice is downloaded: skipped", "로컬 음성이 없어 건너뛰었어요"))
        val recognizer = runCatching { SherpaModels.recognizer(stt) }.getOrNull() ?: return fail(tr("The local recognizer did not load", "로컬 인식기를 불러오지 못했어요"))
        val tts = runCatching { SherpaModels.tts(ttsModel) }.getOrNull() ?: return fail(tr("The local voice did not load", "로컬 음성을 불러오지 못했어요"))
        // GigaAM is loaded here, before the first phrase, so the first phrase's second pass is not lost to the load.
        val whole = LocalVoiceModels.refiner(root, "ru")?.let { m -> runCatching { VoiceEngines.sherpaPhraseRecognizer(m) }.getOrNull() }
        val pass = whole?.let { w -> SecondPass(load = { w }) }
        val pause = runCatching { RecognitionModeStore(app).endPause }.getOrDefault(EndPause.NORMAL)
        try {
            pass?.prepare()
            return VoiceLoopback(
                speak = { text -> say(tts, text) },
                firstPass = { SherpaStream(recognizer) },
                release = { (it as? SherpaStream)?.release() },
                secondPass = pass,
                whole = whole,
                options = ListenOptions(endPause = pause),
                clock = { SystemClock.elapsedRealtime() },
            ).run().copy(ms = SystemClock.elapsedRealtime() - started)
        } finally {
            pass?.shutdown()
        }
    }

    /** [text] said by the local voice into memory, at 16 kHz; null when it gave nothing or failed. */
    private fun say(tts: OfflineTts, text: String): FloatArray? {
        val pieces = ArrayList<FloatArray>()
        var broken: Throwable? = null
        val config = GenerationConfig(sid = SherpaTextToSpeech.VOICE, speed = 1.0f, extra = mapOf("lang" to "ru"))
        // GOLOS K74: nothing may be thrown out of this callback (it runs inside sherpa-onnx's native generate()).
        val done = runCatching {
            tts.generateWithConfigAndCallback(text, config) { samples ->
                try {
                    pieces += samples.copyOf()
                    1
                } catch (t: Throwable) {
                    broken = t
                    0
                }
            }
        }
        if (done.isFailure || broken != null) return null
        val all = FloatArray(pieces.sumOf { it.size })
        var at = 0
        for (p in pieces) {
            p.copyInto(all, at)
            at += p.size
        }
        if (all.isEmpty()) return null
        return SherpaAudio.resample(all, tts.sampleRate(), SherpaAudio.SAMPLE_RATE)
    }
}

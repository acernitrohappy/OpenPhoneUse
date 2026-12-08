package com.phoneuse.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import android.speech.SpeechRecognizer
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.phoneuse.BuildConfig
import com.phoneuse.R
import com.phoneuse.model.local.LiteRtLmEngine
import com.phoneuse.model.local.LocalModel
import com.phoneuse.model.local.LocalModelConfig
import com.phoneuse.model.manager.ModelManager
import com.phoneuse.voice.LocalVoiceModels
import com.phoneuse.voice.SherpaAudio
import com.phoneuse.voice.SherpaModels
import com.phoneuse.voice.SherpaSpeechToText
import com.phoneuse.voice.SpeechToText
import com.phoneuse.voice.SttModel
import com.phoneuse.voice.SystemSpeechToText
import com.phoneuse.voice.TtsModel
import com.phoneuse.voice.VoiceEngine
import com.phoneuse.voice.VoiceEngines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * The check on the phone (GOLOS K23): [Diagnostics] with the real parts. Everything is read from the app's own
 * storage and the system: the model and voice files the user already installed, the recording in res/raw, the
 * phone's memory and chip. Nothing is downloaded, changed or removed; nothing is sent.
 *
 * The built-in recording res/raw/diag_ru_phrase.wav («Голос, поставь будильник на семь утра», 16 kHz mono, 3.75 s)
 * was made for this check with Supertonic 3 (Supertone, model under OpenRAIL-M, which claims no rights in its
 * output) through sherpa-onnx 2.0.3 on a PC, and is given to this project under CC0 1.0.
 */
object AndroidDiagnostics {
    fun create(context: Context, limits: DiagnosticLimits = DiagnosticLimits()): Diagnostics {
        val app = context.applicationContext
        val voiceRoot = File(app.filesDir, LocalVoiceModels.ROOT_DIR)
        return Diagnostics(
            appVersion = BuildConfig.VERSION_NAME,
            device = { device(app) },
            installed = { installed(app) },
            model = ModelDiagnostics(load = { gpu -> loadModel(app, gpu) }, limits = limits),
            voice = VoiceDiagnostics(limits),
            speechProbe = { LocalVoiceModels.stt(voiceRoot, "ru")?.let(::SherpaSpeechProbe) },
            voiceProbe = { LocalVoiceModels.tts(voiceRoot)?.takeIf { "ru" in it.languages }?.let(::SherpaVoiceProbe) },
            recording = { runCatching { app.resources.openRawResource(R.raw.diag_ru_phrase).use { it.readBytes() } }.getOrNull() },
            onDevice = { onDevice(app, limits) },
            memoryMb = ::processMemoryMb,
            beforeModel = { LocalModel.unload() },
            journal = journal(app),
        )
    }

    /** Where the running step is kept (filesDir/diagnostics_step.txt), read by the screen when it opens. */
    fun journal(context: Context): StepJournal = FileStepJournal(context.applicationContext.filesDir)

    /**
     * The recognizer for "Say: …": the local model for Russian, else the system's on-device one (never a service that
     * may send the audio away), else null. The caller releases it.
     */
    fun listener(context: Context): SpeechToText? {
        val app = context.applicationContext
        LocalVoiceModels.stt(File(app.filesDir, LocalVoiceModels.ROOT_DIR), "ru")?.let { model ->
            return SherpaSpeechToText(app, model, fallback = null, onBroken = {})
        }
        return if (VoiceEngines.onDeviceAvailable(app)) SystemSpeechToText(app, VoiceEngine.OnDevice) else null
    }

    private fun device(context: Context): DeviceSection {
        val mem = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(mem)
        val free = runCatching { StatFs(context.filesDir.absolutePath).availableBytes }.getOrDefault(0L)
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".trim() else null
        return DeviceSection(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            soc = soc?.takeIf { it.isNotEmpty() && it != "unknown unknown" },
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdk = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS.toList(),
            memoryTotalMb = mem.totalMem shr 20,
            memoryAvailableMb = mem.availMem shr 20,
            lowMemory = mem.lowMemory,
            storageFreeMb = free shr 20,
            openClLibraries = OPENCL_PATHS.filter { runCatching { File(it).exists() }.getOrDefault(false) },
            vulkan = context.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION),
        )
    }

    /** Where the GPU's OpenCL library usually is (LiteRT-LM's GPU path needs it). */
    private val OPENCL_PATHS = listOf(
        "/vendor/lib64/libOpenCL.so",
        "/system/vendor/lib64/libOpenCL.so",
        "/system/lib64/libOpenCL.so",
        "/vendor/lib64/egl/libOpenCL.so",
    )

    private fun cacheDir(context: Context) = File(context.cacheDir, "litertlm")

    private fun installed(context: Context): InstalledModel? {
        val info = LocalModel.files(context).installed() ?: return null
        val title = runCatching { ModelManager.installedLlm(context)?.title }.getOrNull()
        val warm = cacheDir(context).listFiles()?.isNotEmpty() == true
        return InstalledModel(info.name, title, info.bytes, warm)
    }

    private fun loadModel(context: Context, gpu: Boolean): LiteRtLmEngine =
        LiteRtLmEngine.loadToMeasure(LocalModel.files(context).modelFile, cacheDir(context).apply { mkdirs() }, LocalModelConfig(), gpu)

    private fun processMemoryMb(): Long? = runCatching { Diagnostics.rssMb(File("/proc/self/status").readText()) }.getOrNull()

    private suspend fun onDevice(context: Context, limits: DiagnosticLimits): OnDeviceSection {
        val sdk31 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        if (!sdk31) return OnDeviceSection(false, false, null, null)
        val available = VoiceEngines.onDeviceAvailable(context)
        if (!available) return OnDeviceSection(true, false, null, null)
        // Made and released at once on the main thread (SpeechRecognizer wants it); it never listens.
        val made = withTimeoutOrNull(limits.onDeviceMs) {
            withContext(Dispatchers.Main) {
                runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context).destroy() }
            }
        }
        return when {
            made == null -> OnDeviceSection(true, true, null, "no answer within ${limits.onDeviceMs / 1000} s")
            made.isSuccess -> OnDeviceSection(true, true, true, null)
            else -> OnDeviceSection(true, true, false, made.exceptionOrNull()?.let(::errorText))
        }
    }
}

/** The local recognizer (sherpa-onnx) on a whole recording. */
private class SherpaSpeechProbe(private val model: SttModel) : SpeechProbe {
    override val engine: String = when (model.kind) {
        is SttModel.Kind.Transducer -> "vosk"
        is SttModel.Kind.ToneCtc -> "t-one"
    }

    override fun load() {
        SherpaModels.recognizer(model)
    }

    override fun recognize(samples: FloatArray, sampleRate: Int): String {
        val recognizer = SherpaModels.recognizer(model)
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, sampleRate)
            stream.acceptWaveform(FloatArray(SherpaAudio.TAIL_PADDING), SherpaAudio.SAMPLE_RATE)
            stream.inputFinished()
            while (recognizer.isReady(stream)) recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }
}

/** The local voice (sherpa-onnx, Supertonic): made into memory, then played once. Nothing is written anywhere. */
private class SherpaVoiceProbe(private val model: TtsModel) : VoiceProbe {
    override fun load() {
        SherpaModels.tts(model)
    }

    override fun speak(text: String, language: String, onAudio: () -> Unit): VoiceProbe.Spoken {
        val tts = SherpaModels.tts(model)
        val pieces = ArrayList<FloatArray>()
        val started = SystemClock.elapsedRealtime()
        // GOLOS K78: made whole, without a callback into Kotlin, one at a time on the shared voice.
        val made = synchronized(com.phoneuse.voice.SherpaModels.TTS_LOCK) {
            tts.generateWithConfig(text, GenerationConfig(sid = 0, speed = 1.0f, extra = mapOf("lang" to language)))
        }
        if (made.samples.isNotEmpty()) {
            onAudio()
            pieces += made.samples
        }
        val synthesisMs = SystemClock.elapsedRealtime() - started
        val rate = tts.sampleRate()
        val all = FloatArray(pieces.sumOf { it.size })
        var at = 0
        for (p in pieces) {
            System.arraycopy(p, 0, all, at, p.size)
            at += p.size
        }
        return VoiceProbe.Spoken(rate, all.size.toLong(), synthesisMs, play(all, rate))
    }

    private fun play(samples: FloatArray, rate: Int): Boolean {
        if (samples.isEmpty() || rate <= 0) return false
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (min <= 0) return false
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(min, rate / 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return false
        return try {
            track.play()
            track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            val deadline = SystemClock.elapsedRealtime() + samples.size * 1000L / rate + 2_000
            while (track.playbackHeadPosition < samples.size && SystemClock.elapsedRealtime() < deadline) Thread.sleep(20)
            true
        } catch (e: RuntimeException) {
            false
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }
}

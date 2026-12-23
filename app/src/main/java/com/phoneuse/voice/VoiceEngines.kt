package com.phoneuse.voice

import android.content.Context
import android.os.Build
import android.speech.SpeechRecognizer
import com.phoneuse.app.LocalVoiceOnly
import com.phoneuse.i18n.tr
import com.phoneuse.model.manager.DeviceProfile
import java.io.File

/**
 * Which engine listens and which speaks: the on-phone sherpa-onnx model when its folder under [root] passes the
 * file check ([LocalVoiceModels]) and it loads, else the system engine (Android's SpeechRecognizer and
 * TextToSpeech, which on many phones send audio to Google's servers). A model that failed to load is skipped
 * until it is reinstalled (another fingerprint). Pure apart from [of]; the engines themselves are made by the
 * caller's factories, so this is tested on the JVM with fakes.
 *
 * [localOnly] is Settings "Only local voice" (GOLOS K12, on by default since K20): while it is on, [listening] and
 * [speaking] never give a system engine that may send audio away; without a usable local model they give null, and
 * the caller says [needsModelMessage] instead (for speaking: app/ReadAloud then takes the phone's own voice, held to those
 * that work without a network, [OfflineSystemVoice], GOLOS K92). The one system engine allowed then is Android's on-device recognizer
 * ([onDeviceRecognizer], SpeechRecognizer.createOnDeviceSpeechRecognizer, API 31+), which by its contract never
 * leaves the phone; the caller then makes that one ([VoiceEngine.OnDevice]), never a named service.
 *
 * GOLOS K41: [secondPass] gives the second pass (GigaAM over the finished phrase) for a streaming local recognizer,
 * when its model is under [root] and Settings → Voice → Recognition ([recognitionMode]) and the phone's memory
 * ([ramGb]) call for it ([SpeechPolicy.useSecondPass]).
 */
class VoiceEngines(
    private val root: File,
    // Before localOnly, which stays last: callers pass it as a trailing lambda.
    private val onDeviceRecognizer: () -> Boolean = { false },
    private val recognitionMode: () -> RecognitionMode = { RecognitionMode.FAST },
    private val ramGb: () -> Int = { 0 },
    /** Makes the second pass for a model (the app's: GigaAM through sherpa-onnx; tests give fakes). */
    private val makeSecondPass: (RefinerModel, onBroken: () -> Unit) -> SecondPass = { m, onBroken -> sherpaSecondPass(m, onBroken) },
    private val localOnly: () -> Boolean = { false },
) {
    sealed interface Choice {
        data object System : Choice
        data class Local(val model: LocalVoiceModel) : Choice
    }

    /** Fingerprints of models that failed to load. */
    private val broken = mutableSetOf<String>()

    /** The recognizer for [languageTag]: the local model for its language when usable, else the system one. */
    fun forListening(languageTag: String): Choice =
        LocalVoiceModels.stt(root, languageTag)?.let { localUnlessBroken(it) } ?: Choice.System

    /** The voice for [languageTag]: the local voice when it is usable and speaks that language, else the system one. */
    fun forSpeaking(languageTag: String): Choice {
        val code = LocalVoiceModels.languageCode(languageTag) ?: return Choice.System
        val model = LocalVoiceModels.tts(root)?.takeIf { code in it.languages } ?: return Choice.System
        return localUnlessBroken(model) ?: Choice.System
    }

    /**
     * The recognizer allowed for [languageTag]: the local model when usable, else the system one, except while "Only
     * local voice" is on: then null (nothing may listen until a voice model is downloaded, see [needsModelMessage]).
     */
    fun listening(languageTag: String): Choice? =
        forListening(languageTag).let { if (it == Choice.System && !systemListeningAllowed()) null else it }

    /** The system recognizer may listen: "Only local voice" is off, or the on-device recognizer is there (K20). */
    fun systemListeningAllowed(): Boolean = !localOnly() || onDeviceListening

    /** "Only local voice" is on and the system's on-device recognizer may listen in its place (K20). */
    val onDeviceListening: Boolean get() = localOnly() && runCatching { onDeviceRecognizer() }.getOrDefault(false)

    /** The voice allowed for [languageTag], as [listening]: null while "Only local voice" is on and none is local. */
    fun speaking(languageTag: String): Choice? = forSpeaking(languageTag).allowed()

    /** Settings "Only local voice" is on: the system recognizer and voice must not be used. */
    val onlyLocal: Boolean get() = localOnly()

    private fun Choice.allowed(): Choice? = if (this == Choice.System && localOnly()) null else this

    /** True when some language (or [languageTag]'s, when given) has a usable local recognizer. */
    fun canListenLocally(languageTag: String? = null): Boolean =
        if (languageTag != null) {
            forListening(languageTag) is Choice.Local
        } else {
            LocalVoiceModels.sttLanguages(root).any { forListening(it) is Choice.Local }
        }

    /**
     * Makes the engine for [choice]: [local] for a local model, [system] otherwise. A local factory that throws
     * (the model does not load) marks the model broken and gives the system engine. While "Only local voice" is on
     * [system] is never called (GOLOS K13), unless it is the on-device recognizer ([systemListeningAllowed], K20):
     * otherwise the answer is null. Made for recognizers only.
     */
    fun <T : Any> create(choice: Choice, local: (LocalVoiceModel) -> T, system: () -> T): T? = when (choice) {
        Choice.System -> systemUnlessLocalOnly(system)
        is Choice.Local -> try {
            local(choice.model)
        } catch (e: Exception) {
            markBroken(choice.model)
            systemUnlessLocalOnly(system)
        } catch (e: LinkageError) {
            // No native library for this phone's ABI (UnsatisfiedLinkError).
            markBroken(choice.model)
            systemUnlessLocalOnly(system)
        }
    }

    private fun <T : Any> systemUnlessLocalOnly(system: () -> T): T? = if (systemListeningAllowed()) system() else null

    /**
     * A model that failed to load later (on an engine's own thread): the system engine is used from now on, or none
     * while "Only local voice" is on.
     */
    fun markBroken(model: LocalVoiceModel) {
        synchronized(broken) { broken += key(model) }
    }

    /** The second pass in use, one per model (it keeps its worker thread and loaded recognizer). */
    private var pass: Pair<String, SecondPass>? = null

    /**
     * The second pass for a phrase in [languageTag] (GOLOS K41), or null: no GigaAM model for that language, it
     * failed before, or the setting and the phone's memory say "fast" ([SpeechPolicy.useSecondPass]).
     */
    fun secondPass(languageTag: String): SecondPass? {
        val model = LocalVoiceModels.refiner(root, languageTag)
        val mode = runCatching(recognitionMode).getOrDefault(RecognitionMode.AUTO)
        val ram = runCatching(ramGb).getOrDefault(0)
        if (model == null || !SpeechPolicy.useSecondPass(mode, ram, accurateInstalled = true)) return null
        if (localUnlessBroken(model) == null) return null
        val key = key(model)
        synchronized(this) {
            pass?.let { (k, p) -> if (k == key) return p }
            pass?.second?.shutdown()
            return makeSecondPass(model) { markBroken(model) }.also { pass = key to it }
        }
    }

    private fun localUnlessBroken(model: LocalVoiceModel): Choice.Local? =
        if (synchronized(broken) { key(model) in broken }) null else Choice.Local(model)

    private fun key(model: LocalVoiceModel) = "${model.dir.absolutePath}#${model.fingerprint}"

    companion object {
        @Volatile
        private var instance: VoiceEngines? = null

        /** The app's engines, with models under filesDir/[LocalVoiceModels.ROOT_DIR], following "Only local voice". */
        fun of(context: Context): VoiceEngines =
            instance ?: synchronized(this) {
                instance ?: context.applicationContext.let { app ->
                    val modes = RecognitionModeStore(app)
                    val ram by lazy { DeviceProfile.read(app).ramGb }
                    VoiceEngines(
                        File(app.filesDir, LocalVoiceModels.ROOT_DIR),
                        localOnly = LocalVoiceOnly::current,
                        onDeviceRecognizer = { onDeviceAvailable(app) },
                        recognitionMode = { modes.mode },
                        ramGb = { ram },
                    )
                }.also { instance = it }
            }

        /** GigaAM through sherpa-onnx (SherpaModels), within [SecondPass.BUDGET_MS]. */
        fun sherpaSecondPass(model: RefinerModel, onBroken: () -> Unit): SecondPass = SecondPass(
            load = { sherpaPhraseRecognizer(model) },
            onBroken = onBroken,
        )

        /** GigaAM through sherpa-onnx over a whole phrase: the second pass's recognizer (K41), and S9's «second pass only» (K77). */
        fun sherpaPhraseRecognizer(model: RefinerModel): SecondPass.PhraseRecognizer {
            val recognizer = SherpaModels.refiner(model)
            return SecondPass.PhraseRecognizer { samples, rate ->
                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(samples, rate)
                    recognizer.decode(stream)
                    recognizer.getResult(stream).text
                } finally {
                    stream.release()
                }
            }
        }

        /** Whether Android's on-device recognizer is there (API 31+ and SpeechRecognizer says so). */
        fun onDeviceAvailable(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

        /** What the assistant says when "Only local voice" is on and there is no voice model to use. */
        fun needsModelMessage(): String = tr(
            "Only local voice is on, and there is no voice model on this phone for this. Download one in Settings → Local model (on this phone) → Download a model.",
            "휴대폰 음성만 사용이 켜져 있는데 이 휴대폰에 쓸 음성 모델이 없어요. 설정 → 로컬 모델 (휴대폰에서) → 모델 다운로드에서 내려받아 주세요.",
        )
    }
}

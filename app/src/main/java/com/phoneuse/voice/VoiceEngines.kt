package com.phoneuse.voice

import android.content.Context
import android.os.Build
import android.speech.SpeechRecognizer
import com.phoneuse.app.LocalVoiceOnly
import com.phoneuse.i18n.tr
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
 * the caller says [needsModelMessage] instead. The one system engine allowed then is Android's on-device recognizer
 * ([onDeviceRecognizer], SpeechRecognizer.createOnDeviceSpeechRecognizer, API 31+), which by its contract never
 * leaves the phone; the caller then makes that one ([VoiceEngine.OnDevice]), never a named service.
 */
class VoiceEngines(
    private val root: File,
    // Before localOnly, which stays last: callers pass it as a trailing lambda.
    private val onDeviceRecognizer: () -> Boolean = { false },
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

    private fun localUnlessBroken(model: LocalVoiceModel): Choice.Local? =
        if (synchronized(broken) { key(model) in broken }) null else Choice.Local(model)

    private fun key(model: LocalVoiceModel) = "${model.dir.absolutePath}#${model.fingerprint}"

    companion object {
        @Volatile
        private var instance: VoiceEngines? = null

        /** The app's engines, with models under filesDir/[LocalVoiceModels.ROOT_DIR], following "Only local voice". */
        fun of(context: Context): VoiceEngines =
            instance ?: synchronized(this) {
                instance ?: VoiceEngines(
                    File(context.applicationContext.filesDir, LocalVoiceModels.ROOT_DIR),
                    localOnly = LocalVoiceOnly::current,
                    onDeviceRecognizer = { onDeviceAvailable(context.applicationContext) },
                ).also { instance = it }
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

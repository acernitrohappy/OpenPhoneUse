package com.phoneuse.voice

import android.content.Context
import java.io.File

/**
 * Which engine listens and which speaks: the on-phone sherpa-onnx model when its folder under [root] passes the
 * file check ([LocalVoiceModels]) and it loads, else the system engine (Android's SpeechRecognizer and
 * TextToSpeech, which on many phones send audio to Google's servers). A model that failed to load is skipped
 * until it is reinstalled (another fingerprint). Pure apart from [of]; the engines themselves are made by the
 * caller's factories, so this is tested on the JVM with fakes.
 */
class VoiceEngines(private val root: File) {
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

    /** True when some language (or [languageTag]'s, when given) has a usable local recognizer. */
    fun canListenLocally(languageTag: String? = null): Boolean =
        if (languageTag != null) {
            forListening(languageTag) is Choice.Local
        } else {
            LocalVoiceModels.sttLanguages(root).any { forListening(it) is Choice.Local }
        }

    /**
     * Makes the engine for [choice]: [local] for a local model, [system] otherwise. A local factory that throws
     * (the model does not load) marks the model broken and gives the system engine.
     */
    fun <T> create(choice: Choice, local: (LocalVoiceModel) -> T, system: () -> T): T = when (choice) {
        Choice.System -> system()
        is Choice.Local -> try {
            local(choice.model)
        } catch (e: Exception) {
            markBroken(choice.model)
            system()
        } catch (e: LinkageError) {
            // No native library for this phone's ABI (UnsatisfiedLinkError).
            markBroken(choice.model)
            system()
        }
    }

    /** A model that failed to load later (on an engine's own thread): the system engine is used from now on. */
    fun markBroken(model: LocalVoiceModel) {
        synchronized(broken) { broken += key(model) }
    }

    private fun localUnlessBroken(model: LocalVoiceModel): Choice.Local? =
        if (synchronized(broken) { key(model) in broken }) null else Choice.Local(model)

    private fun key(model: LocalVoiceModel) = "${model.dir.absolutePath}#${model.fingerprint}"

    companion object {
        @Volatile
        private var instance: VoiceEngines? = null

        /** The app's engines, with models under filesDir/[LocalVoiceModels.ROOT_DIR]. */
        fun of(context: Context): VoiceEngines =
            instance ?: synchronized(this) {
                instance ?: VoiceEngines(File(context.applicationContext.filesDir, LocalVoiceModels.ROOT_DIR)).also { instance = it }
            }
    }
}

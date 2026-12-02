package com.phoneuse.voice

import java.io.File
import java.util.Locale

/**
 * The on-phone voice models and how their folders must look. Models are never bundled: the model manager
 * downloads and unpacks them under [ROOT_DIR] in app-private storage. A folder counts only when every file it
 * needs is there and not empty (checked by name, see [stt] and [tts]); anything else is ignored and the system
 * engine is used. Pure (java.io only), so it is tested on the JVM.
 *
 *     voice_models/
 *       stt/<language>/   one streaming recognizer per language (ISO 639-1, e.g. ru), see [SttModel]
 *       tts/              one multilingual voice, see [TtsModel]
 */
object LocalVoiceModels {
    /** Under the app's filesDir. */
    const val ROOT_DIR = "voice_models"
    const val STT_DIR = "stt"
    const val TTS_DIR = "tts"

    const val TOKENS = "tokens.txt"

    /** Streaming transducer (e.g. Vosk small-ru zipformer): each part int8 or not, the int8 file preferred. */
    val ENCODER = listOf("encoder.int8.onnx", "encoder.onnx")
    val DECODER = listOf("decoder.int8.onnx", "decoder.onnx")
    val JOINER = listOf("joiner.int8.onnx", "joiner.onnx")

    /** Streaming T-one CTC (Russian): one model file and the tokens. */
    const val TONE_CTC_MODEL = "model.onnx"

    /** Supertonic 3 (int8), every file required. */
    val SUPERTONIC_FILES = listOf(
        "duration_predictor.int8.onnx",
        "text_encoder.int8.onnx",
        "vector_estimator.int8.onnx",
        "vocoder.int8.onnx",
        "tts.json",
        "unicode_indexer.bin",
        "voice.bin",
    )

    /** The languages Supertonic 3 speaks (ISO 639-1), as listed by sherpa-onnx. */
    val SUPERTONIC_LANGUAGES = setOf(
        "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi", "hr", "hu", "id",
        "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi",
    )

    /** The recognizer folder for [language] (a BCP-47 tag or ISO 639-1 code) under [root], or null when unusable. */
    fun stt(root: File, language: String): SttModel? {
        val code = languageCode(language) ?: return null
        return sttIn(File(File(root, STT_DIR), code), code)
    }

    /** The languages that have a usable recognizer folder. */
    fun sttLanguages(root: File): Set<String> =
        File(root, STT_DIR).listFiles { f -> f.isDirectory }.orEmpty()
            .filter { sttIn(it, it.name) != null }
            .map { it.name }
            .toSet()

    /** The voice under [root], or null when unusable. */
    fun tts(root: File): TtsModel? {
        val dir = File(root, TTS_DIR)
        val files = SUPERTONIC_FILES.map { File(dir, it) }
        if (!files.all(::usable)) return null
        return TtsModel(
            dir = dir,
            durationPredictor = files[0],
            textEncoder = files[1],
            vectorEstimator = files[2],
            vocoder = files[3],
            ttsJson = files[4],
            unicodeIndexer = files[5],
            voiceStyle = files[6],
            languages = SUPERTONIC_LANGUAGES,
        )
    }

    fun sttIn(dir: File, language: String): SttModel? {
        val tokens = File(dir, TOKENS)
        if (!usable(tokens)) return null
        val encoder = first(dir, ENCODER)
        val decoder = first(dir, DECODER)
        val joiner = first(dir, JOINER)
        if (encoder != null && decoder != null && joiner != null) {
            return SttModel(dir, language, tokens, SttModel.Kind.Transducer(encoder, decoder, joiner))
        }
        val tone = File(dir, TONE_CTC_MODEL)
        if (usable(tone)) return SttModel(dir, language, tokens, SttModel.Kind.ToneCtc(tone))
        return null
    }

    /** "ru-RU" → "ru"; null for an empty or undetermined tag. */
    fun languageCode(tag: String): String? {
        val code = Locale.forLanguageTag(tag.replace('_', '-')).language.lowercase(Locale.ROOT)
        return code.takeIf { it.isNotEmpty() && it != "und" }
    }

    /** What identifies an installed copy: a reinstalled model (other sizes or times) is tried again after a failure. */
    fun fingerprint(files: List<File>): String = files.joinToString("|") { "${it.name}:${it.length()}:${it.lastModified()}" }

    private fun first(dir: File, names: List<String>): File? = names.map { File(dir, it) }.firstOrNull(::usable)

    private fun usable(f: File): Boolean = f.isFile && f.length() > 0
}

/** A local model folder that passed the file check. */
sealed interface LocalVoiceModel {
    val dir: File

    /** Every file the engine opens. */
    val files: List<File>

    val fingerprint: String get() = LocalVoiceModels.fingerprint(files)
}

/** A streaming recognizer for one [language]. */
data class SttModel(override val dir: File, val language: String, val tokens: File, val kind: Kind) : LocalVoiceModel {
    sealed interface Kind {
        data class Transducer(val encoder: File, val decoder: File, val joiner: File) : Kind
        data class ToneCtc(val model: File) : Kind
    }

    override val files: List<File>
        get() = listOf(tokens) + when (kind) {
            is Kind.Transducer -> listOf(kind.encoder, kind.decoder, kind.joiner)
            is Kind.ToneCtc -> listOf(kind.model)
        }
}

/** A Supertonic voice that speaks [languages]. */
data class TtsModel(
    override val dir: File,
    val durationPredictor: File,
    val textEncoder: File,
    val vectorEstimator: File,
    val vocoder: File,
    val ttsJson: File,
    val unicodeIndexer: File,
    val voiceStyle: File,
    val languages: Set<String>,
) : LocalVoiceModel {
    override val files: List<File>
        get() = listOf(durationPredictor, textEncoder, vectorEstimator, vocoder, ttsJson, unicodeIndexer, voiceStyle)
}

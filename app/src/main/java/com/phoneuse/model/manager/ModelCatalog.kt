package com.phoneuse.model.manager

/** What a model file is for. */
enum class ModelPurpose { LLM, SPEECH_TO_TEXT, TEXT_TO_SPEECH }

/**
 * A model that comes as a `.tar.bz2` archive (sherpa-onnx voice models): which files to take out of the archive's
 * top folder and where they go. Only these names are written, nothing else of the archive.
 */
data class ArchiveContents(
    /** The folder under the app's filesDir the files go to; it is replaced as a whole (see LocalVoiceModels). */
    val installDir: String,
    /** The files the model needs; each must be in the archive and not empty. */
    val files: List<String>,
    /** Kept too when the archive has them (the model's own license). */
    val optional: List<String> = listOf("LICENSE"),
    /** What [files] and [optional] take on the disk together: no more is ever written (a damaged archive). */
    val unpackedBytes: Long,
)

/**
 * One model file the app can offer to download. [url] points at a fixed revision (a commit or a release asset),
 * so the file behind it cannot change under [sha256]. A model is downloadable only when [url], [sizeBytes] and a
 * well-formed [sha256] are all known: values are never guessed, and a missing one keeps the model listed but not
 * downloadable. For an [archive], [sizeBytes] and [sha256] are those of the archive file.
 */
data class CatalogModel(
    val id: String,
    val purpose: ModelPurpose,
    val title: String,
    /** ISO 639-1 codes; [ModelCatalog.ANY_LANGUAGE] for a multilingual model. */
    val languages: List<String>,
    /** The name the file is kept under once verified. */
    val fileName: String,
    val sizeBytes: Long?,
    val url: String?,
    /** Lower-case hex SHA-256 of the whole file, or null when it is not known yet. */
    val sha256: String?,
    val license: String?,
    /** The phone memory (marketing GB) the model is meant for; 0 when there is no known minimum. */
    val minRamGb: Int,
    /** Native ABIs the runtime supports for this model; empty = any. */
    val abis: List<String> = emptyList(),
    /** Lowest Android API level; 0 = the app's own minimum. */
    val minSdk: Int = 0,
    /** Where [url], [sizeBytes] and [sha256] were taken from (shown in the GOLOS report). */
    val source: String,
    /** Set for a model that comes as an archive to unpack; null for a single file (the LLMs). */
    val archive: ArchiveContents? = null,
    /**
     * The license is open but limits how the model may be used (OpenRAIL-M and the like, unlike Apache-2.0 or MIT):
     * the download dialog says so and links [licenseUrl].
     */
    val licenseRestricted: Boolean = false,
    /** Where the license text can be read (opened in the browser, never fetched by the app). */
    val licenseUrl: String? = null,
) {
    val downloadable: Boolean
        get() = url != null && sizeBytes != null && sizeBytes > 0 && sha256 != null && SHA256.matches(sha256)

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}

/**
 * The models the app offers. Gemma 4 E2B / E4B come from Google's official `litert-community` repositories on
 * Hugging Face; size and SHA-256 are the repository's Git LFS values (`lfs.size`, `lfs.oid` from the Hugging Face
 * API tree of the pinned revision, read 2026-12-02). The minimum memory is the one Google's AI Edge Gallery
 * allowlist gives (`minDeviceMemoryInGb`: 8 for E2B, 12 for E4B).
 *
 * The voice models (sherpa-onnx, GOLOS K10/K12) are `.tar.bz2` assets of the k2-fsa/sherpa-onnx GitHub releases
 * `asr-models` and `tts-models`: size and SHA-256 of each archive are the ones the K10 report gives (GitHub's
 * digest of the asset), checked again on 2026-12-02 against the downloaded files. The archive is checked, unpacked
 * into the folder voice/LocalVoiceModels reads, and deleted (ModelUnpacker).
 */
object ModelCatalog {
    const val ANY_LANGUAGE = "*"
    private const val HF = "https://huggingface.co/"

    /** LiteRT-LM ships its native library for 64-bit ARM phones. */
    private val ARM64 = listOf("arm64-v8a")

    val GEMMA4_E2B = CatalogModel(
        id = "gemma-4-e2b",
        purpose = ModelPurpose.LLM,
        title = "Gemma 4 E2B",
        languages = listOf(ANY_LANGUAGE),
        fileName = "gemma-4-E2B-it.litertlm",
        sizeBytes = 2_588_147_712L,
        url = HF + "litert-community/gemma-4-E2B-it-litert-lm/resolve/2e12bfd869b2962984f97a1f2a26807316d534cc/gemma-4-E2B-it.litertlm",
        sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
        license = "Apache-2.0",
        minRamGb = 8,
        abis = ARM64,
        source = "Hugging Face API tree of litert-community/gemma-4-E2B-it-litert-lm at 2e12bfd8 (lfs.oid, lfs.size)",
    )

    val GEMMA4_E4B = CatalogModel(
        id = "gemma-4-e4b",
        purpose = ModelPurpose.LLM,
        title = "Gemma 4 E4B",
        languages = listOf(ANY_LANGUAGE),
        fileName = "gemma-4-E4B-it.litertlm",
        sizeBytes = 3_659_530_240L,
        url = HF + "litert-community/gemma-4-E4B-it-litert-lm/resolve/f254b5ba6e36f7d89cc7892e268e9877bc20f0a0/gemma-4-E4B-it.litertlm",
        sha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
        license = "Apache-2.0",
        minRamGb = 12,
        abis = ARM64,
        source = "Hugging Face API tree of litert-community/gemma-4-E4B-it-litert-lm at f254b5ba (lfs.oid, lfs.size)",
    )

    private const val SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download/"

    /**
     * Russian speech recognition, the main one: Vosk small-ru streaming zipformer (int8), by alphacep, Apache-2.0.
     * About 29 MB on the phone; lowercase text without punctuation.
     */
    val STT_VOSK_RU = CatalogModel(
        id = "sherpa-stt-ru-vosk",
        purpose = ModelPurpose.SPEECH_TO_TEXT,
        title = "Vosk small-ru",
        languages = listOf("ru"),
        fileName = "sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16.tar.bz2",
        sizeBytes = 24_110_855L,
        url = SHERPA + "asr-models/sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16.tar.bz2",
        sha256 = "6ba68a01ff3c5445aaf2d61e9b97b026f1149dcc9049d11af3f44f55176341d8",
        license = "Apache-2.0",
        minRamGb = 0,
        abis = ARM64,
        source = "GOLOS K10 report (GitHub release asset digest), checked against the downloaded archive 2026-12-02",
        archive = ArchiveContents(
            installDir = "voice_models/stt/ru",
            files = listOf("tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx"),
            unpackedBytes = 28_572_945L,
        ),
    )

    /** Russian speech recognition, more accurate but larger: T-one streaming CTC, by T-Software, Apache-2.0. */
    val STT_TONE_RU = CatalogModel(
        id = "sherpa-stt-ru-tone",
        purpose = ModelPurpose.SPEECH_TO_TEXT,
        title = "T-one",
        languages = listOf("ru"),
        fileName = "sherpa-onnx-streaming-t-one-russian-2025-09-08.tar.bz2",
        sizeBytes = 128_468_156L,
        url = SHERPA + "asr-models/sherpa-onnx-streaming-t-one-russian-2025-09-08.tar.bz2",
        sha256 = "b9c907450e99a6e5049e279bf18368a17db0bdc5e63b7fa978943138debbe3ae",
        license = "Apache-2.0",
        minRamGb = 0,
        abis = ARM64,
        source = "GOLOS K10 report (GitHub release asset digest), checked against the downloaded archive 2026-12-02",
        archive = ArchiveContents(
            installDir = "voice_models/stt/ru",
            files = listOf("tokens.txt", "model.onnx"),
            unpackedBytes = 144_194_457L,
        ),
    )

    /**
     * GOLOS K41: accurate Russian speech recognition, the second pass: GigaAM v3 RNN-T (int8 encoder), by the
     * GigaChat team (Sber), MIT, as sherpa-onnx packs it (a NeMo transducer). It does not stream: it hears the finished
     * phrase again after Vosk (voice/SecondPass). About 229 MB on the phone and 400 MB of memory while it decodes,
     * so it is offered on phones with 8 GB or more (voice/SpeechPolicy). WER 3.9% against Vosk small's 9.3% on
     * FLEURS ru (GOLOS K32 bench); see the K41 report for the command sets. Size and SHA-256: GOLOS K32 bench
     * (bench/voice/engines.json, measured on the downloaded archive 2026-12-03), checked again 2026-12-04.
     */
    val STT_GIGAAM_RU = CatalogModel(
        id = "sherpa-stt-ru-gigaam-v3",
        purpose = ModelPurpose.SPEECH_TO_TEXT,
        title = "GigaAM v3",
        languages = listOf("ru"),
        fileName = "sherpa-onnx-nemo-transducer-giga-am-v3-russian-2025-12-16.tar.bz2",
        sizeBytes = 167_388_020L,
        url = SHERPA + "asr-models/sherpa-onnx-nemo-transducer-giga-am-v3-russian-2025-12-16.tar.bz2",
        sha256 = "20a439491904b839f35eb8efaa3d99cbfaaad0c6dcba22d06ff218bb0056772d",
        license = "MIT",
        minRamGb = 8,
        abis = ARM64,
        source = "GOLOS K32 bench (bench/voice/engines.json, SHA-256 of the downloaded archive 2026-12-03), checked again 2026-12-04",
        archive = ArchiveContents(
            installDir = "voice_models/refine/ru",
            files = listOf("tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.onnx"),
            // The four files and LICENSE, as listed in the archive.
            unpackedBytes = 229_344_179L,
        ),
        licenseUrl = "https://github.com/salute-developers/GigaAM/blob/main/LICENSE",
    )

    /**
     * The voice: Supertonic 3 (int8), by Supertone, 31 languages including ru, uk, bg, es and en. The weights are
     * under OpenRAIL-M (open, with limits on use), the sample code under MIT.
     */
    val TTS_SUPERTONIC = CatalogModel(
        id = "sherpa-tts-supertonic-3",
        purpose = ModelPurpose.TEXT_TO_SPEECH,
        title = "Supertonic 3",
        languages = listOf(ANY_LANGUAGE),
        fileName = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
        sizeBytes = 128_774_318L,
        url = SHERPA + "tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
        sha256 = "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427",
        license = "OpenRAIL-M",
        minRamGb = 0,
        abis = ARM64,
        source = "GOLOS K10 report (GitHub release asset digest), checked against the downloaded archive 2026-12-02",
        archive = ArchiveContents(
            installDir = "voice_models/tts",
            files = listOf(
                "duration_predictor.int8.onnx",
                "text_encoder.int8.onnx",
                "vector_estimator.int8.onnx",
                "vocoder.int8.onnx",
                "tts.json",
                "unicode_indexer.bin",
                "voice.bin",
            ),
            unpackedBytes = 145_296_838L,
        ),
        licenseRestricted = true,
        licenseUrl = HF + "Supertone/supertonic-3/blob/main/LICENSE",
    )

    /** The voice models; their files are laid out as voice/LocalVoiceModels reads them. */
    val voice: List<CatalogModel> = listOf(STT_VOSK_RU, STT_TONE_RU, STT_GIGAAM_RU, TTS_SUPERTONIC)

    /** The accurate recognizers of the second pass (GOLOS K41): offered by memory, see voice/SpeechPolicy. */
    val secondPass: List<CatalogModel> = listOf(STT_GIGAAM_RU)

    val all: List<CatalogModel> = listOf(GEMMA4_E2B, GEMMA4_E4B) + voice

    fun byId(id: String?): CatalogModel? = all.firstOrNull { it.id == id }
}

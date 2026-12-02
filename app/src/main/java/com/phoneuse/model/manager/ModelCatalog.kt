package com.phoneuse.model.manager

/** What a model file is for. */
enum class ModelPurpose { LLM, SPEECH_TO_TEXT, TEXT_TO_SPEECH }

/**
 * One model file the app can offer to download. [url] points at a fixed revision (a commit), so the file behind it
 * cannot change under [sha256]. A model is downloadable only when [url], [sizeBytes] and a well-formed [sha256] are
 * all known: values are never guessed, and a missing one keeps the model listed but not downloadable.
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
 * The speech models (sherpa-onnx, recognition and voice) are placeholders until the K10 report names the files:
 * no URL, size or hash, so they cannot be downloaded.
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

    // TODO(K10): fill in from the K10 report (file, revision-pinned URL, size, SHA-256, license).
    val SPEECH_TO_TEXT_RU = CatalogModel(
        id = "sherpa-stt-ru",
        purpose = ModelPurpose.SPEECH_TO_TEXT,
        title = "Speech recognition (sherpa-onnx)",
        languages = listOf("ru"),
        fileName = "sherpa-stt-ru",
        sizeBytes = null,
        url = null,
        sha256 = null,
        license = null,
        minRamGb = 0,
        source = "to be filled in from the K10 report",
    )

    // TODO(K10): fill in from the K10 report (file, revision-pinned URL, size, SHA-256, license).
    val TEXT_TO_SPEECH_RU = CatalogModel(
        id = "sherpa-tts-ru",
        purpose = ModelPurpose.TEXT_TO_SPEECH,
        title = "Voice (sherpa-onnx)",
        languages = listOf("ru"),
        fileName = "sherpa-tts-ru",
        sizeBytes = null,
        url = null,
        sha256 = null,
        license = null,
        minRamGb = 0,
        source = "to be filled in from the K10 report",
    )

    val all: List<CatalogModel> = listOf(GEMMA4_E2B, GEMMA4_E4B, SPEECH_TO_TEXT_RU, TEXT_TO_SPEECH_RU)

    fun byId(id: String?): CatalogModel? = all.firstOrNull { it.id == id }
}

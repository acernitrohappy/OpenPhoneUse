package com.phoneuse.diagnostics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * The report of Settings → "Check model and voice" (GOLOS K23). It holds only figures about the phone and the
 * on-phone engines, measured on fixed test inputs that ship with the app: no conversation, contact, message,
 * screen, account, location or identifier of the phone or its owner. DiagnosticReportSchemaTest pins every key, so
 * a new field must be added there on purpose. The report leaves the phone only when the user presses "Share the
 * report" and picks an app in Android's share sheet.
 */

/** How one check ended. */
@Serializable
enum class CheckStatus { OK, FAILED, TIMEOUT, SKIPPED }

@Serializable
data class DiagnosticReport(
    val format: Int = FORMAT,
    val appVersion: String,
    /** Seconds since the start of 1970 (UTC), rounded to the minute. */
    val createdAtMinute: Long,
    val durationMs: Long,
    val device: DeviceSection,
    val model: ModelSection,
    val speech: SpeechSection,
    val voice: VoiceSection,
    val onDeviceRecognizer: OnDeviceSection,
    /** False for "Check without the GPU". */
    val gpuTried: Boolean = true,
    /** The step (1-based) and its name where the last check stopped without finishing (the app closed), or null. */
    val previousStopStep: Int? = null,
    val previousStopAt: String? = null,
) {
    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        const val FORMAT = 1
        val JSON = Json { prettyPrint = true; encodeDefaults = true }
    }
}

@Serializable
data class DeviceSection(
    val manufacturer: String,
    val model: String,
    /** The system on a chip, e.g. "SM8635" (Android 12+), or null. */
    val soc: String?,
    val androidRelease: String,
    val sdk: Int,
    val abis: List<String>,
    val memoryTotalMb: Long,
    val memoryAvailableMb: Long,
    val lowMemory: Boolean,
    val storageFreeMb: Long,
    /** Where the OpenCL library was found (system paths only), empty when it was not. */
    val openClLibraries: List<String>,
    val vulkan: Boolean,
)

@Serializable
data class ModelSection(
    val status: CheckStatus,
    /** "E2B", "E4B" or "other" (a model file the user brought). */
    val variant: String?,
    val fileMb: Long?,
    /** The compiled GPU cache was already there (a later load is faster than the first). */
    val cacheWarm: Boolean?,
    val gpu: BackendResult?,
    val cpu: BackendResult?,
    /** Which backend chose the tools (the GPU when it loaded). */
    val toolBackend: String?,
    val tools: List<ToolCaseResult>,
    val toolsMatched: Int,
    /** Resident memory of the app's process: before the model, and the highest seen while it ran. */
    val memoryBeforeMb: Long?,
    val memoryPeakMb: Long?,
    val note: String?,
)

@Serializable
data class BackendResult(
    val backend: String,
    val status: CheckStatus,
    val loadMs: Long?,
    val error: String?,
    val prompts: List<PromptResult>,
)

@Serializable
data class PromptResult(
    /** The size the fixed text was made for (about 1000 or 4000 tokens). */
    val targetTokens: Int,
    val status: CheckStatus,
    /** Tokens read, as the engine counted them (estimated when it did not say: [measuredByEngine] false). */
    val promptTokens: Int?,
    val prefillTokensPerSecond: Double?,
    val decodeTokens: Int?,
    val decodeTokensPerSecond: Double?,
    val timeToFirstTokenMs: Long?,
    val totalMs: Long?,
    val measuredByEngine: Boolean,
    val error: String?,
)

@Serializable
data class ToolCaseResult(
    val id: String,
    /** The fixed test command, e.g. «поставь будильник на семь». */
    val command: String,
    val expected: List<String>,
    /** The first tool the model chose, or null when it answered in text. */
    val chosen: String?,
    val matched: Boolean,
    val status: CheckStatus,
    val ms: Long?,
    /** The whole prompt the model read for it (instructions + all tools + the command). */
    val promptTokens: Int?,
    val error: String?,
)

@Serializable
data class SpeechSection(
    val status: CheckStatus,
    /** "vosk" (transducer) or "t-one" (CTC), or null without a local recognizer. */
    val engine: String?,
    val loadMs: Long?,
    /** The built-in recording: what it says, what was heard, how long it took. */
    val sample: RecognitionResult?,
    /** The phrase the user said on request ("Say: …"), when they did. */
    val spoken: RecognitionResult?,
    val note: String?,
)

@Serializable
data class RecognitionResult(
    val status: CheckStatus,
    val expected: String,
    val heard: String?,
    /** Share of the expected words heard, 0..1. */
    val wordsMatched: Double?,
    val audioMs: Long?,
    /** Time to recognise: whole sample, or from the end of speech to the final text. */
    val recognizeMs: Long?,
    val realTimeFactor: Double?,
    val error: String?,
)

@Serializable
data class VoiceSection(
    val status: CheckStatus,
    val loadMs: Long?,
    val phrase: String,
    /** From the request to the first audio (what the user waits before hearing it). */
    val timeToFirstAudioMs: Long?,
    val synthesisMs: Long?,
    val audioMs: Long?,
    /** Synthesis time / audio length: below 1 is faster than real time. */
    val realTimeFactor: Double?,
    val sampleRate: Int?,
    val played: Boolean,
    val error: String?,
)

@Serializable
data class OnDeviceSection(
    val sdk31: Boolean,
    /** SpeechRecognizer.isOnDeviceRecognitionAvailable. */
    val available: Boolean,
    /** createOnDeviceSpeechRecognizer made a recognizer (it was released at once, nothing was heard). */
    val created: Boolean?,
    val error: String?,
)

package com.phoneuse.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K23-2: the report holds no field with personal data. Every key is pinned here: a new one fails this test until it
 * is added on purpose, and no key may name personal data (contacts, messages, screen, accounts, location, ids).
 */
class DiagnosticReportSchemaTest {
    private val prompt = PromptResult(1_000, CheckStatus.OK, 1_080, 950.5, 42, 21.3, 1_200, 3_200, true, null)
    private val heard = RecognitionResult(CheckStatus.OK, DiagnosticInputs.SPOKEN_PHRASE, "голос поставь будильник на семь утра", 1.0, 3_750, 400, 0.11, null)

    /** Every field filled, so every key is written. */
    private val full = DiagnosticReport(
        appVersion = "0.0.8",
        createdAtMinute = 1_764_700_020,
        durationMs = 412_000,
        device = DeviceSection("realme", "RMX3851", "QTI SM8635", "15", 35, listOf("arm64-v8a"), 15_500, 9_000, false, 200_000, listOf("/vendor/lib64/libOpenCL.so"), true),
        model = ModelSection(
            CheckStatus.OK, "E2B", 2_468, true,
            BackendResult("GPU", CheckStatus.OK, 6_000, null, listOf(prompt)),
            BackendResult("CPU", CheckStatus.OK, 9_000, "x", listOf(prompt)),
            "GPU",
            listOf(ToolCaseResult("alarm", "Поставь будильник на семь", listOf("set_alarm"), "set_alarm", true, CheckStatus.OK, 2_100, 9_800, null)),
            1, 400, 3_100, "note",
        ),
        speech = SpeechSection(CheckStatus.OK, "vosk", 900, heard, heard, null),
        voice = VoiceSection(CheckStatus.OK, 1_500, DiagnosticInputs.VOICE_PHRASE, 300, 900, 3_600, 0.25, 44_100, true, null),
        onDeviceRecognizer = OnDeviceSection(true, true, true, null),
        gpuTried = false,
        previousStopStep = 2,
        previousStopAt = "MODEL_LOAD_GPU",
    )

    private val allowed = setOf(
        "format", "appVersion", "createdAtMinute", "durationMs",
        "device", "manufacturer", "model", "soc", "androidRelease", "sdk", "abis", "memoryTotalMb", "memoryAvailableMb",
        "lowMemory", "storageFreeMb", "openClLibraries", "vulkan",
        "status", "variant", "fileMb", "cacheWarm", "gpu", "cpu", "toolBackend", "tools", "toolsMatched", "memoryBeforeMb",
        "memoryPeakMb", "note",
        "backend", "loadMs", "error", "prompts",
        "targetTokens", "promptTokens", "prefillTokensPerSecond", "decodeTokens", "decodeTokensPerSecond",
        "timeToFirstTokenMs", "totalMs", "measuredByEngine",
        "id", "command", "expected", "chosen", "matched", "ms",
        "speech", "engine", "sample", "spoken", "heard", "wordsMatched", "audioMs", "recognizeMs", "realTimeFactor",
        "voice", "phrase", "timeToFirstAudioMs", "synthesisMs", "sampleRate", "played",
        "onDeviceRecognizer", "sdk31", "available", "created",
        "gpuTried", "previousStopStep", "previousStopAt",
    )

    /** Words no key may have (keys are split into their camelCase words, compared in lower case). */
    private val personal = setOf(
        "contact", "contacts", "phone", "number", "message", "messages", "sms", "chat", "conversation", "screen", "email",
        "mail", "account", "user", "owner", "name", "location", "lat", "lng", "latitude", "longitude", "address", "imei",
        "serial", "android", "advertising", "auth", "password", "notification", "calendar", "photo", "history", "transcript",
        "person", "people", "app", "apps", "package",
    )

    private fun words(key: String): List<String> = key.split(Regex("(?<=[a-z0-9])(?=[A-Z])")).map { it.lowercase() }

    private fun keys(e: JsonElement, out: MutableSet<String> = sortedSetOf()): Set<String> {
        when (e) {
            is JsonObject -> e.forEach { (k, v) -> out += k; keys(v, out) }
            is JsonArray -> e.forEach { keys(it, out) }
            else -> {}
        }
        return out
    }

    @Test fun theReportHasExactlyThePinnedKeys() {
        val found = keys(Json.parseToJsonElement(full.toJson()))
        assertEquals("keys added or removed: pin them here on purpose", allowed.toSortedSet(), found)
    }

    @Test fun noKeyNamesPersonalData() {
        // "appVersion" is the app's own version and "androidRelease" the system's: no person's data.
        val bad = (allowed - setOf("appVersion", "androidRelease")).filter { k -> words(k).any { it in personal } }
        assertTrue("keys that name personal data: $bad", bad.isEmpty())
    }

    @Test fun theSharedTextIsTheSummaryAndTheJson() {
        val text = DiagnosticText.shareText(full)
        assertTrue(text.contains(full.toJson()))
        assertTrue(text.contains("RMX3851"))
        assertTrue(text.contains("set_alarm"))
        // Back from JSON to the same report.
        assertEquals(full, DiagnosticReport.JSON.decodeFromString(DiagnosticReport.serializer(), full.toJson()))
    }

    @Test fun theFixedInputsAreTheOnlyTextsTheModelGets() {
        // The commands and texts are constants that ship with the app, not anything read from the phone.
        assertEquals(5, DiagnosticInputs.TOOL_CASES.size)
        assertTrue(DiagnosticInputs.TOOL_CASES.all { it.expected.isNotEmpty() && it.command.isNotBlank() })
        assertEquals(listOf(1_000, 4_000), DiagnosticInputs.PROMPT_SIZES)
    }
}

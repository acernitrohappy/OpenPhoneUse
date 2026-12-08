package com.phoneuse.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K10-3: the on-phone voice engines make no network calls and write no audio to disk (checked in their sources,
 * which tests run beside, as in K07's LocalNoNetworkTest).
 */
class LocalVoiceNoNetworkTest {
    /** Everything the local engines run: the engines, their loader and audio code, the folder check and the choice. */
    private val localFiles = listOf(
        "SherpaSpeechToText.kt",
        "SherpaTextToSpeech.kt",
        "SherpaModels.kt",
        "SherpaAudio.kt",
        "LocalVoiceModels.kt",
        "VoiceEngines.kt",
        // GOLOS K41: the second pass keeps the phrase's audio in memory only.
        "SecondPass.kt",
        "RecognitionMode.kt",
        // GOLOS K77: the microphone's way to a phrase, shared with S9, and its sherpa-onnx stream.
        "PhrasePipeline.kt",
        "SherpaStream.kt",
    )

    private val network = listOf(
        Regex("""\bokhttp3?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bjava\.net\b"""),
        Regex("""\bjavax\.net\b"""),
        Regex("""\bHttpURLConnection\b"""),
        Regex("""\bHttpsURLConnection\b"""),
        Regex("""\bURL\s*\("""),
        Regex("""\bURI\s*\("""),
        Regex("""\b(Datagram)?Socket\b"""),
        Regex("""\bktor\b""", RegexOption.IGNORE_CASE),
        Regex("""\bretrofit2?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bandroid\.net\b"""),
        Regex("""https?://"""),
        Regex("""\bDownloadManager\b"""),
        Regex("""\bWebView\b"""),
    )

    /** Ways audio (or anything) could end up in a file. */
    private val diskWrites = listOf(
        Regex("""\bFileOutputStream\b"""),
        Regex("""\bRandomAccessFile\b"""),
        Regex("""\bFileWriter\b"""),
        Regex("""\bopenFileOutput\b"""),
        Regex("""\.outputStream\s*\("""),
        Regex("""\.bufferedWriter\s*\("""),
        Regex("""\.printWriter\s*\("""),
        Regex("""\.write(Bytes|Text)\s*\("""),
        Regex("""\.appendText\s*\("""),
        Regex("""\bFiles\.(write|newOutputStream|copy)\b"""),
        Regex("""\bMediaRecorder\s*\("""),
        Regex("""\bMediaMuxer\b"""),
        // sherpa-onnx's own wave writer (GeneratedAudio.save, OfflineTts.generate…save).
        Regex("""\.save\s*\("""),
    )

    private fun sources(): List<File> {
        val rel = "src/main/java/com/phoneuse/voice"
        val dir = listOf(File(rel), File("app/$rel")).firstOrNull { it.isDirectory }
            ?: error("voice sources not found from ${File(".").absolutePath}")
        return localFiles.map { File(dir, it) }
    }

    private fun hits(patterns: List<Regex>): List<String> = sources().flatMap { f ->
        f.readLines().withIndex().flatMap { (i, line) ->
            patterns.filter { it.containsMatchIn(line) }.map { "${f.name}:${i + 1}: ${line.trim()}" }
        }
    }

    @Test fun `the local engine sources are all there`() {
        val missing = sources().filterNot { it.isFile }.map { it.name }
        assertEquals(emptyList<String>(), missing)
    }

    @Test fun `the local engines have no network code`() {
        val found = hits(network)
        assertTrue("network code in the local voice engines:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test fun `the local engines write no audio to disk`() {
        val found = hits(diskWrites)
        assertTrue("disk writes in the local voice engines:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test fun `the checks catch what they look for`() {
        val bad = listOf(
            """val c = URL("https://example.com").openConnection()""",
            """import java.net.HttpURLConnection""",
            """FileOutputStream(file).use { it.write(pcm) }""",
            """audio.save(filesDir.path + "/heard.wav")""",
            """File(dir, "x.pcm").writeBytes(bytes)""",
        )
        bad.forEach { line ->
            assertTrue(line, (network + diskWrites).any { it.containsMatchIn(line) })
        }
    }

    @Test fun `the microphone is read into memory only`() {
        val stt = sources().first { it.name == "SherpaSpeechToText.kt" }.readText()
        assertTrue(stt.contains("AudioRecord("))
        assertTrue(stt.contains("record.read(pcm"))
    }
}

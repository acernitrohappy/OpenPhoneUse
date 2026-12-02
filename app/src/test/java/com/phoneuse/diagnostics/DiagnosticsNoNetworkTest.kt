package com.phoneuse.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K23-2: the check makes no network request, changes no setting and removes nothing (checked in its sources, as
 * K07 and K10 do): diagnostics/ and its screen. The report leaves the phone only through the share sheet, which only
 * the screen opens.
 */
class DiagnosticsNoNetworkTest {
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
        Regex("""\bAiPackManager\b"""),
        Regex("""\bModelDownloader\b"""),
        Regex("""\bWorkManager\b"""),
        Regex("""\bcreateSpeechRecognizer\b"""),
    )

    /** Writes to settings, model files or the disk. */
    private val changes = listOf(
        Regex("""\bSettingsStore\b"""),
        Regex("""\bsettings\.set"""),
        Regex("""\.gpu\s*="""),
        Regex("""\bdelete(Recursively)?\s*\("""),
        Regex("""\bfiles\([^)]*\)\.remove\b"""),
        Regex("""\.install\s*\("""),
        Regex("""\.adopt\s*\("""),
        Regex("""\bFileOutputStream\b"""),
        Regex("""\.writeBytes\s*\("""),
        Regex("""\.writeText\s*\("""),
        Regex("""\.outputStream\s*\("""),
        Regex("""\bMediaRecorder\s*\("""),
        Regex("""\bSharedPreferences\b"""),
        Regex("""\bdataStore\b"""),
        Regex("""\bModelManager\.(download|remove|delete|start|cancel)"""),
    )

    private fun dir(rel: String): File =
        listOf(File(rel), File("app/$rel")).firstOrNull { it.exists() } ?: error("$rel not found from ${File(".").absolutePath}")

    private fun sources(): List<File> =
        dir("src/main/java/com/phoneuse/diagnostics").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() +
            dir("src/main/java/com/phoneuse/ui/settings/DiagnosticsScreen.kt")

    private fun hits(patterns: List<Regex>, files: List<File>): List<String> = files.flatMap { f ->
        f.readLines().withIndex()
            // Comments may name what the code does not do.
            .filter { (_, line) -> !line.trimStart().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") } }
            .flatMap { (i, line) -> patterns.filter { it.containsMatchIn(line) }.map { "${f.name}:${i + 1}: ${line.trim()}" } }
    }

    @Test fun theCheckHasNoNetworkCode() {
        val files = sources()
        assertTrue("expected the check's sources", files.size >= 8)
        val found = hits(network, files)
        assertTrue("network code in the check:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test fun theCheckChangesNoSettingAndRemovesNothing() {
        // StepJournal.kt keeps the running step in its one file; checked on its own below.
        val found = hits(changes, sources().filter { it.name != "StepJournal.kt" })
        assertTrue("the check changes or writes something:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test fun theOnlyFileTheCheckWritesIsItsStepJournal() {
        val journal = sources().first { it.name == "StepJournal.kt" }
        val found = hits(changes, listOf(journal)).map { it.substringAfter(": ") }
        assertEquals(listOf("file.writeText(step.name)", "file.delete()"), found)
        assertTrue(journal.readText().contains("private val file = File(dir, FILE_NAME)"))
        assertEquals("diagnostics_step.txt", FileStepJournal.FILE_NAME)
    }

    @Test fun onlyTheScreenSharesAndOnlyThroughTheShareSheet() {
        val files = sources()
        val intents = files.filter { f -> f.readText().contains(Regex("""\bIntent\s*\(""")) }.map { it.name }
        assertEquals(listOf("DiagnosticsScreen.kt"), intents)
        val screen = files.first { it.name == "DiagnosticsScreen.kt" }.readText()
        assertTrue(screen.contains("Intent(Intent.ACTION_SEND)"))
        assertTrue(screen.contains("Intent.createChooser("))
        assertEquals(1, Regex("""\bIntent\s*\(""").findAll(screen).count())
        assertEquals(1, Regex("""startActivity\(""").findAll(screen).count())
    }

    @Test fun thePatternsCatchWhatTheyShould() {
        val bad = listOf(
            "import okhttp3.OkHttpClient", "java.net.Socket(host, 80)", "URL(\"x\").openStream()", "\"https://example.com\"",
            "LocalModel.files(context).remove()", "files.gpu = false", "File(x).delete()", "settings.setLocalVoiceOnly(true)",
        )
        val f = File.createTempFile("bad", ".kt").apply { writeText(bad.joinToString("\n")); deleteOnExit() }
        assertEquals(bad.size, (hits(network, listOf(f)) + hits(changes, listOf(f))).map { it.substringBefore(": ") }.toSet().size)
    }
}

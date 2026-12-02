package com.phoneuse.e2e

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * GOLOS K22-2: the scripted model and its adb hook live in the debug source set only. Nothing a release build
 * compiles (src/main, src/release) names them, the main manifest does not declare the hook, and the one seam in
 * main code (LocalModelSource.debugOverride) is set nowhere in it and read only behind BuildConfig.DEBUG.
 * (The release build itself, with R8, is checked in golos-agent-e2e.yml.)
 */
class ScriptedModelNotInReleaseTest {
    private fun dir(rel: String): File? = listOf(File(rel), File("app/$rel")).firstOrNull { it.isDirectory }

    private fun files(rel: String): List<File> =
        dir(rel)?.walkTopDown()?.filter { it.isFile && it.extension in setOf("kt", "java", "xml") }?.toList().orEmpty()

    private val names = listOf(
        Regex("""\bcom\.phoneuse\.e2e\.[A-Za-z]"""),
        Regex("""\bimport com\.phoneuse\.e2e\b"""),
        Regex("""\b(ScriptedModelClient|ScriptStep|ScreenLabels|E2eReceiver|E2eHarness|TimedClient)\b"""),
        Regex("""DEBUG_K22"""),
    )

    @Test fun theDebugSourceSetHasTheScriptedModel() {
        val debug = files("src/debug").map { it.name }
        assertTrue("debug sources: $debug", "ScriptedModel.kt" in debug && "E2eHarness.kt" in debug && "AndroidManifest.xml" in debug)
    }

    @Test fun nothingAReleaseBuildCompilesNamesIt() {
        val main = files("src/main")
        assertTrue("expected the main sources", main.size > 100)
        val hits = (main + files("src/release")).flatMap { f ->
            f.readLines().withIndex().flatMap { (i, line) ->
                names.filter { it.containsMatchIn(line) }.map { "${f.path}:${i + 1}: ${line.trim()}" }
            }
        }
        assertEquals("release code must not name the e2e hook", emptyList<String>(), hits)
    }

    @Test fun theSeamIsReadOnlyInDebugAndSetNowhereInMain() {
        val uses = files("src/main").flatMap { f ->
            f.readLines().withIndex().filter { (_, line) -> "debugOverride" in line }.map { (i, line) -> "${f.name}:${i + 1}: ${line.trim()}" }
        }
        assertEquals("declaration and one guarded read: $uses", 2, uses.size)
        assertTrue(uses.toString(), uses.any { Regex("""var debugOverride: LocalModelSource\? = null""").containsMatchIn(it) })
        assertTrue(uses.toString(), uses.any { "if (com.phoneuse.BuildConfig.DEBUG) debugOverride else null" in it })
        assertTrue(uses.toString(), uses.none { Regex("""debugOverride\s*=[^=]""").containsMatchIn(it.substringAfter(": ")) && "var debugOverride" !in it })
    }

    @Test fun theMainManifestDoesNotDeclareTheHook() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.isFile }.readText()
        assertTrue("E2eReceiver" !in manifest && "DEBUG_K22" !in manifest)
        val debugManifest = listOf(File("src/debug/AndroidManifest.xml"), File("app/src/debug/AndroidManifest.xml")).first { it.isFile }.readText()
        // Only adb shell (DUMP) may call the hook.
        assertTrue(debugManifest.contains("""android:permission="android.permission.DUMP""""))
    }
}

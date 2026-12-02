package com.phoneuse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** K06-3: the source manifest asks for none of the removed permissions and declares the local model's GPU libraries. */
class ManifestPermissionsTest {
    private val android = "http://schemas.android.com/apk/res/android"

    private val removed = listOf(
        "android.permission.ACCESS_BACKGROUND_LOCATION",
        "android.permission.SET_WALLPAPER",
        "android.permission.READ_MEDIA_IMAGES",
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
        "android.permission.ACCESS_MEDIA_LOCATION",
        // Read photos on Android 11 and 12; nothing else used it.
        "android.permission.READ_EXTERNAL_STORAGE",
    )

    private fun file(rel: String): File =
        listOf(File(rel), File("app/$rel")).firstOrNull { it.exists() } ?: error("$rel not found from ${File(".").absolutePath}")

    private fun parse(rel: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(file(rel)).documentElement
    }

    private fun Element.children(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test fun removedPermissionsAreNotRequested() {
        val manifest = parse("src/main/AndroidManifest.xml")
        val requested = manifest.children("uses-permission").map { it.getAttributeNS(android, "name") }
        assertTrue("the manifest still asks for its other permissions", "android.permission.RECORD_AUDIO" in requested)
        for (p in removed) assertFalse("$p is still requested", p in requested)
        // Nor any other way: no uses-permission-sdk-23 or plain mention left in the file.
        val text = file("src/main/AndroidManifest.xml").readText()
        for (p in removed) assertFalse("$p is still named", p in text)
    }

    @Test fun theLocalModelsGpuLibrariesAreOptional() {
        val manifest = parse("src/main/AndroidManifest.xml")
        val application = manifest.children("application").single()
        val libraries = application.children("uses-native-library").associate { it.getAttributeNS(android, "name") to it.getAttributeNS(android, "required") }
        assertEquals(mapOf("libOpenCL.so" to "false", "libvndksupport.so" to "false"), libraries)
    }

    @Test fun theAppLanguagesAreDeclared() {
        val manifest = parse("src/main/AndroidManifest.xml")
        assertEquals("@xml/locales_config", manifest.children("application").single().getAttributeNS(android, "localeConfig"))
        val locales = parse("src/main/res/xml/locales_config.xml").children("locale").map { it.getAttributeNS(android, "name") }
        assertEquals(listOf("en", "ko", "ru"), locales)
    }

    /**
     * No code checks or requests them either. PhotosTool.kt is left out: its tool logic stays (and is tested), but no
     * Android source backs it any more, so nothing in the app reaches its permission names.
     */
    @Test fun noCodeAsksForTheRemovedPermissions() {
        val dir = file("src/main/java")
        val comment = Regex("""^\s*(//|/\*|\*)""")
        val hits = dir.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "PhotosTool.kt" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, line) ->
                !comment.containsMatchIn(line) && removed.any { p -> p.substringAfterLast('.') in line }
            }.map { (i, line) -> "${f.name}:${i + 1}: ${line.trim()}" }
        }.toList()
        assertEquals(emptyList<String>(), hits)
        assertFalse("the Android photo source is gone", File(dir, "com/phoneuse/phone/AndroidPhotoSource.kt").exists())
    }
}

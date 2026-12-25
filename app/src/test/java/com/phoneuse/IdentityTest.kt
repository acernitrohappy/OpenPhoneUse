package com.phoneuse

import com.phoneuse.agent.RiskJudge
import com.phoneuse.routine.EngineState
import com.phoneuse.service.AccessibilityTreeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * GOLOS K25: the app's own identity. An application id of its own (so the original OpenPhoneUse, com.phoneuse,
 * installs beside it), the name on screen (K87: Lucirion Voice in every language, formerly GOLOS / ГОЛОС), its own
 * launcher icon, and test scripts that address the new id. The original's MIT notice stays (licenses screen, LICENSE).
 */
class IdentityTest {
    private val app = listOf(File("."), File("app")).first { File(it, "src/main/res").isDirectory }
    private val root = app.canonicalFile.let { if (File(it, "settings.gradle.kts").isFile) it else it.parentFile }
    private val res = File(app, "src/main/res")

    @Test fun applicationIdAndVersion() {
        assertEquals("com.golosai.app", BuildConfig.APPLICATION_ID)
        assertEquals("0.6.36", BuildConfig.VERSION_NAME)
        assertEquals(96, BuildConfig.VERSION_CODE)
    }

    @Test fun ownPackageChecksFollowTheApplicationId() {
        // Our own windows report the application id, not the Kotlin namespace com.phoneuse.
        assertEquals(BuildConfig.APPLICATION_ID, RiskJudge.OWN_PACKAGE)
        assertEquals(BuildConfig.APPLICATION_ID, AccessibilityTreeReader.OWN_PACKAGE)
        assertEquals(BuildConfig.APPLICATION_ID, EngineState().ownPackage)
        assertFalse(RiskJudge.judges("tap", "com.golosai.app"))
        assertTrue(RiskJudge.judges("tap", "com.phoneuse")) // the original app, installed beside us, is another app
        val main = File(app, "src/main/java")
        val literal = main.walkTopDown().filter { it.extension == "kt" }
            .filter { it.readText().contains("\"com.phoneuse\"") }.map { it.name }.toList()
        assertEquals("files that hard-code com.phoneuse as a package name", emptyList<String>(), literal)
    }

    private fun strings(dir: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res, "$dir/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent }
    }

    @Test fun nameOnScreen() {
        assertEquals("Lucirion Voice", strings("values")["app_name"])
        assertEquals("Lucirion Voice", strings("values-ru")["app_name"])
        assertEquals("Lucirion Voice", strings("values-ko")["app_name"])
        val manifest = File(app, "src/main/AndroidManifest.xml").readText()
        // The application and its accessibility service are both labelled with app_name.
        val service = manifest.substringAfter(".service.PhoneUseAccessibilityService").substringBefore("</service>")
        assertTrue(service.contains("android:label=\"@string/app_name\""))
        assertTrue(manifest.substringAfter("<application").substringBefore(">").contains("android:label=\"@string/app_name\""))
    }

    /** K87: every values* folder, present and future, names the app Lucirion Voice, untranslated. */
    @Test fun appNameIsLucirionVoiceInEveryLanguage() {
        val dirs = res.listFiles()!!.filter { it.name.startsWith("values") && File(it, "strings.xml").isFile }
        assertTrue(dirs.map { it.name }.toString(), dirs.map { it.name }.containsAll(listOf("values", "values-ru", "values-ko")))
        for (dir in dirs) {
            val strings = strings(dir.name)
            strings["app_name"]?.let { assertEquals(dir.name, "Lucirion Voice", it) }
            strings.forEach { (name, text) ->
                assertFalse("${dir.name}/$name: $text", text.contains("ГОЛОС") || Regex("(?<![A-Za-z0-9_-])GOLOS(?![A-Za-z0-9_-])").containsMatchIn(text))
            }
        }
    }

    /** K87: no Russian text shows the former name (the Russian values of tools/i18n/ru.json, and its English keys). */
    @Test fun ruJsonHasNoFormerName() {
        val ru = File(root, "tools/i18n/ru.json").readLines().filter { "\": \"" in it }
        assertTrue(ru.size > 1000)
        val values = ru.map { it.substringAfter("\": \"") }
        assertEquals(values.filter { "ГОЛОС" in it }.toString(), 0, values.count { "ГОЛОС" in it })
        val former = Regex("(?<![A-Za-z0-9_-])GOLOS(?![A-Za-z0-9_-])")
        assertEquals(ru.filter { former.containsMatchIn(it) }.toString(), 0, ru.count { former.containsMatchIn(it) })
        assertTrue(values.any { it.startsWith("Lucirion Voice основан на OpenPhoneUse (MIT)") })
    }

    @Test fun noOldNameInVisibleResources() {
        for (dir in res.listFiles()!!.filter { it.name.startsWith("values") && File(it, "strings.xml").isFile }) {
            strings(dir.name).forEach { (name, text) -> assertFalse("${dir.name}/$name: $text", text.contains("OpenPhoneUse")) }
        }
        val ru = File(root, "tools/i18n/ru.json").readLines().map { it.substringAfter("\": \"", "") }
        val old = ru.filter { it.contains("OpenPhoneUse") }
        // Only the MIT notice of the licenses screen still names the original.
        assertEquals(old.toString(), 1, old.size)
        assertTrue(old.single().startsWith("Lucirion Voice основан на OpenPhoneUse (MIT), © авторы OpenPhoneUse."))
        assertTrue(File(root, "LICENSE").readText().contains("MIT License"))
    }

    @Test fun launcherIconIsOurOwnVector() {
        for (name in listOf("ic_launcher.xml", "ic_launcher_round.xml")) {
            val icon = File(res, "mipmap-anydpi-v26/$name").readText()
            for (layer in listOf("background", "foreground", "monochrome")) {
                assertTrue("$name $layer", icon.contains("<$layer android:drawable=\"@drawable/ic_launcher_$layer\""))
            }
        }
        assertTrue(File(res, "drawable/ic_launcher_background.xml").readText().contains("#FF0E1A2B"))
        assertTrue(File(res, "drawable/ic_launcher_foreground.xml").readText().contains("#FF3DDC97"))
        assertTrue(File(res, "drawable/ic_launcher_monochrome.xml").readText().contains("<vector"))
        // The original's bitmaps are gone; no other qualifier can shadow the vectors.
        val bitmaps = res.walkTopDown().filter { it.name.startsWith("ic_launcher") && it.extension == "png" }.toList()
        assertEquals(emptyList<File>(), bitmaps)
    }

    @Test fun testScriptsAddressTheNewId() {
        val scripts = listOf("golos/e2e", "bench").flatMap { File(root, it).walkTopDown().filter { f -> f.isFile }.toList() }
            .filter { it.extension in setOf("yaml", "py", "sh", "json") }
        assertTrue(scripts.size > 20)
        for (f in scripts) {
            val text = f.readText()
            // Kotlin class names and broadcast actions (com.phoneuse.X) stay; the package itself must not.
            assertFalse(f.path, Regex("""appId: com\.phoneuse\s|PKG ?= ?"?com\.phoneuse\b|pm grant com\.phoneuse """).containsMatchIn(text))
        }
        assertTrue(File(root, "golos/e2e/emulator/common/start.yaml").readText().contains("appId: com.golosai.app"))
    }

    @Test fun signingDocumentHasNoSecrets() {
        val doc = File(root, "golos/PODPIS.md").readText()
        assertTrue(doc.contains("keytool"))
        for (secret in listOf("RELEASE_KEYSTORE_BASE64", "RELEASE_STORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD")) {
            assertTrue(secret, doc.contains(secret))
        }
        val keys = root.walkTopDown().onEnter { it.name !in setOf(".git", "build", ".gradle") }
            .filter { it.isFile && (it.extension in setOf("jks", "keystore", "p12") || it.name == "keystore.properties") }.toList()
        assertEquals(emptyList<File>(), keys)
    }
}

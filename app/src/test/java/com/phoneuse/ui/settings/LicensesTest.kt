package com.phoneuse.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LicensesTest {
    private val sample = """
        {"libraries":[
          {"uniqueId":"com.squareup.okhttp3:okhttp","artifactVersion":"4.12.0","name":"OkHttp",
           "developers":[{"name":"Square, Inc."}],"organization":{"name":"Square"},"licenses":["Apache-2.0"],"funding":[]},
          {"uniqueId":"androidx.compose:compose-bom","artifactVersion":"2026.06.01","name":"Jetpack Compose Libraries BOM",
           "developers":[],"licenses":["Apache-2.0"]},
          {"uniqueId":"com.google.android.gms:play-services-base","artifactVersion":"18.5.0","name":"",
           "developers":[],"licenses":["ASDKL"]},
          {"uniqueId":"org.osmdroid:osmdroid-android","artifactVersion":"6.1.20","name":"osmdroid",
           "developers":[],"organization":{"name":"osmdroid"},"licenses":["Apache-2.0"],"somethingNew":1}
        ],
        "licenses":{
          "Apache-2.0":{"name":"Apache License 2.0","url":"https://spdx.org/licenses/Apache-2.0.html","content":"  Apache text\n","hash":"x"},
          "ASDKL":{"name":"Android Software Development Kit License","url":"https://developer.android.com/studio/terms.html"},
          "MIT":{"name":"MIT License","content":"unused"}
        }}
    """.trimIndent()

    @Test
    fun `libraries are sorted by name and fall back to the artifact id`() {
        val notices = Licenses.parse(sample, bundled = emptyList())
        assertEquals(
            listOf("Jetpack Compose Libraries BOM", "OkHttp", "osmdroid", "play-services-base"),
            notices.libraries.map { it.name },
        )
    }

    @Test
    fun `author is the first developer, else the organization, else empty`() {
        val byName = Licenses.parse(sample, bundled = emptyList()).libraries.associateBy { it.name }
        assertEquals("Square, Inc.", byName.getValue("OkHttp").author)
        assertEquals("osmdroid", byName.getValue("osmdroid").author)
        assertEquals("", byName.getValue("Jetpack Compose Libraries BOM").author)
        assertEquals("18.5.0", byName.getValue("play-services-base").version)
    }

    @Test
    fun `only licences a library uses are kept, with their text trimmed`() {
        val texts = Licenses.parse(sample, bundled = emptyList()).texts
        assertEquals(listOf("Android Software Development Kit License", "Apache License 2.0"), texts.map { it.name })
        assertEquals("Apache text", texts.first { it.id == "Apache-2.0" }.text)
        assertTrue(texts.first { it.id == "ASDKL" }.text.isEmpty())
    }

    @Test
    fun `an empty list parses to nothing`() {
        val notices = Licenses.parse("""{"libraries":[],"licenses":{}}""", bundled = emptyList())
        assertTrue(notices.libraries.isEmpty() && notices.texts.isEmpty())
    }

    /** K12: sherpa-onnx comes as an AAR file, which AboutLibraries does not see; it is listed by hand. */
    @Test
    fun `sherpa-onnx is listed with its Apache licence`() {
        val notices = Licenses.parse(sample)
        val sherpa = notices.libraries.single { it.name == "sherpa-onnx" }
        assertEquals(listOf("Apache-2.0"), sherpa.licenseIds)
        assertTrue(sherpa.author.contains("k2-fsa"))
        // Sorted in with the others, and the Apache text from the file is the one it points to.
        assertEquals(listOf("Jetpack Compose Libraries BOM", "OkHttp", "osmdroid", "play-services-base", "sherpa-onnx"), notices.libraries.map { it.name })
        assertEquals("Apache text", notices.texts.single { it.id == "Apache-2.0" }.text)
    }

    @Test
    fun `the licence of a bundled library is named even when no dependency brings its text`() {
        val notices = Licenses.parse("""{"libraries":[],"licenses":{}}""")
        assertEquals(listOf("sherpa-onnx"), notices.libraries.map { it.name })
        assertEquals(listOf("Apache License 2.0"), notices.texts.map { it.name })
    }

    @Test
    fun `a bundled library the file already lists is not added twice`() {
        val raw = """{"libraries":[{"uniqueId":"x:sherpa-onnx","name":"sherpa-onnx","artifactVersion":"2.0.3","licenses":["Apache-2.0"]}],"licenses":{}}"""
        assertEquals(1, Licenses.parse(raw).libraries.count { it.name == "sherpa-onnx" })
    }

    @Test
    fun `the listed sherpa-onnx version is the one the build downloads`() {
        val toml = listOf(java.io.File("../gradle/libs.versions.toml"), java.io.File("gradle/libs.versions.toml")).first { it.isFile }.readText()
        val version = Regex("""(?m)^sherpaOnnx\s*=\s*"([^"]+)"""").find(toml)!!.groupValues[1]
        assertEquals(version, Licenses.BUNDLED.single { it.name == "sherpa-onnx" }.version)
    }
}

package com.phoneuse.voice.headset

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * K40-4: the headphone button's entry is off until Settings turns it on (android:enabled="false"), takes the voice
 * command intents, and the Bluetooth microphone's permission is declared.
 */
class HeadsetManifestTest {
    private val android = "http://schemas.android.com/apk/res/android"

    private fun manifest(): Element {
        val f = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }
        return DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(f).documentElement
    }

    private fun Element.all(tag: String): List<Element> = getElementsByTagName(tag).let { n -> (0 until n.length).map { n.item(it) as Element } }

    @Test fun `the headset entry is disabled by default and takes the voice command`() {
        val activity = manifest().all("activity").single { it.getAttributeNS(android, "name") == ".assist.HeadsetVoiceActivity" }
        assertEquals("false", activity.getAttributeNS(android, "enabled"))
        assertEquals("true", activity.getAttributeNS(android, "showWhenLocked"))
        val actions = activity.all("action").map { it.getAttributeNS(android, "name") }.toSet()
        assertEquals(setOf("android.intent.action.VOICE_COMMAND", "android.speech.action.VOICE_SEARCH_HANDS_FREE"), actions)
    }

    @Test fun `the Bluetooth microphone may be switched`() {
        val permissions = manifest().all("uses-permission").map { it.getAttributeNS(android, "name") }
        assertTrue("android.permission.MODIFY_AUDIO_SETTINGS" in permissions)
    }
}

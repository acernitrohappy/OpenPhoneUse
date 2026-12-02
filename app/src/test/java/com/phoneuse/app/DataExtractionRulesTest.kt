package com.phoneuse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * K20, audit finding 14: no backup and no device-to-device transfer takes the app's data (chats, notification
 * history, memory, routines). Before K20 the manifest had allowBackup="false" only, which does not stop a transfer
 * on Android 12+.
 */
class DataExtractionRulesTest {
    private val android = "http://schemas.android.com/apk/res/android"
    private val domains = setOf(
        "root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref",
    )

    private fun file(rel: String): File =
        listOf(File(rel), File("app/$rel")).firstOrNull { it.exists() } ?: error("$rel not found from ${File(".").absolutePath}")

    private fun parse(rel: String): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file(rel)).documentElement

    private fun Element.children(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test fun backupAndTransferExcludeEverything() {
        val application = parse("src/main/AndroidManifest.xml").children("application").single()
        assertEquals("false", application.getAttributeNS(android, "allowBackup"))
        assertEquals("false", application.getAttributeNS(android, "fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", application.getAttributeNS(android, "dataExtractionRules"))
        val rules = parse("src/main/res/xml/data_extraction_rules.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val part = rules.children(section).single()
            assertTrue(section, part.children("include").isEmpty())
            val excluded = part.children("exclude").filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }.toSet()
            assertEquals(section, domains, excluded)
        }
    }
}

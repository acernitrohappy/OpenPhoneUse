package com.phoneuse.ui.chat

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.ui.routines.ROUTINE_SENTENCE_LABEL
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * GOLOS K21 (K19 findings N1-N3): the model sheet's handle, its "Model ID" field and the routines screen's sentence
 * field have names for TalkBack. On the emulator golos/e2e/check_a11y.py checks the same on uiautomator dumps; here
 * the names and the code that sets them.
 */
class AccessibilityLabelsTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun source(path: String): String {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return File(src, "com/phoneuse/$path").readText()
    }

    /** The argument list of each call of [name] in [text] (from its "(" to the matching ")"). */
    private fun calls(text: String, name: String): List<String> {
        val out = ArrayList<String>()
        var i = text.indexOf("$name(")
        while (i >= 0) {
            var depth = 0
            var j = i + name.length
            do {
                when (text[j]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                j++
            } while (depth > 0)
            out += text.substring(i, j)
            i = text.indexOf("$name(", j)
        }
        return out
    }

    @Test fun theNamesInRussian() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Закрыть выбор модели", MODEL_SHEET_HANDLE_LABEL)
        assertEquals("ID модели", MODEL_ID_FIELD_LABEL)
        assertEquals("Новая рутина своими словами", ROUTINE_SENTENCE_LABEL)
        Lang.choose(AppLanguage.ENGLISH)
        assertEquals("Model ID", MODEL_ID_FIELD_LABEL)
    }

    @Test fun everyTextFieldOfTheseScreensNamesItself() {
        for (path in listOf("ui/chat/ModelSheet.kt", "ui/routines/RoutinesScreen.kt")) {
            val fields = calls(source(path), "BasicTextField")
            assertTrue(path, fields.isNotEmpty())
            for (field in fields) assertTrue("$path: $field", field.contains("contentDescription ="))
        }
        assertTrue(calls(source("ui/chat/ModelSheet.kt"), "BasicTextField").single().contains("MODEL_ID_FIELD_LABEL"))
        assertTrue(calls(source("ui/routines/RoutinesScreen.kt"), "BasicTextField").single().contains("ROUTINE_SENTENCE_LABEL"))
    }

    @Test fun theSheetHasNoUnnamedDragHandle() {
        val text = source("ui/chat/ModelSheet.kt")
        val args = calls(text, "ModalBottomSheet").single()
        // Material's handle wrapper is a tappable node of its own; the sheet draws a named handle instead.
        assertTrue(args.contains("dragHandle = null"))
        assertFalse(args.contains("dragHandle = {"))
        // The sheet's content (the trailing lambda, up to the next function) starts with that handle.
        val sheet = text.substring(text.indexOf("fun ModelSheet("), text.indexOf("fun ModelSettingsContent("))
        val handle = sheet.indexOf("contentDescription = MODEL_SHEET_HANDLE_LABEL")
        assertTrue(handle > 0)
        assertTrue(sheet.substring(0, handle).contains(".clickable(role = Role.Button)"))
    }
}

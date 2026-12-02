package com.phoneuse.diagnostics

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K23-3: the "Check model and voice" screen works with TalkBack: every control has a label in every app language,
 * every step has words, and the progress line is a live region (read out as it changes). The screen's Compose code
 * is checked in its source, as there is no Compose UI test runner in this project.
 */
class DiagnosticsScreenAccessibilityTest {
    private fun inEvery(block: () -> Unit) {
        try {
            for (l in AppLanguage.entries) {
                Lang.choose(l)
                block()
            }
        } finally {
            Lang.choose(null)
        }
    }

    @Test fun everyLabelAndStepHasWordsInEveryLanguage() = inEvery {
        assertTrue(DiagnosticText.labels().all { it.isNotBlank() })
        for (s in DiagnosticStep.entries) {
            assertTrue("$s in ${Lang.current}", DiagnosticText.step(s).isNotBlank())
            val p = DiagnosticText.progress(s)
            assertTrue(p, p.contains("${s.ordinal + 1}") && p.contains("${DiagnosticStep.entries.size}"))
        }
        for (s in CheckStatus.entries) assertTrue(DiagnosticText.status(s).isNotBlank())
    }

    @Test fun russianIsRussian() {
        try {
            Lang.choose(AppLanguage.RUSSIAN)
            assertEquals("Начать проверку", DiagnosticText.start)
            assertEquals("Поделиться отчётом", DiagnosticText.share)
            assertEquals("Проверка модели и голоса", DiagnosticText.title)
            assertEquals("Шаг 1 из 11: Читаю данные телефона", DiagnosticText.progress(DiagnosticStep.DEVICE))
            assertEquals("Проверить без GPU", DiagnosticText.startCpu)
            assertEquals(
                "Прошлая проверка остановилась на шаге 2 (Загружаю модель на GPU). Рекомендуем проверить без GPU",
                DiagnosticText.previousStop(DiagnosticStep.MODEL_LOAD_GPU),
            )
        } finally {
            Lang.choose(null)
        }
    }

    private fun screen(): String {
        val rel = "src/main/java/com/phoneuse/ui/settings/DiagnosticsScreen.kt"
        return (listOf(File(rel), File("app/$rel")).firstOrNull { it.isFile } ?: error("screen not found")).readText()
    }

    /** The text of each call to [name], up to its first argument's end. */
    private fun firstArguments(source: String, name: String): List<String> =
        Regex("""\b$name\(\s*([^,\n]+)""").findAll(source).map { it.groupValues[1].trim() }.toList()

    @Test fun everyButtonIsLabelledWithTheScreensWords() {
        val s = screen()
        val buttons = firstArguments(s, "PuButton")
        assertEquals("start/again, without the GPU, share, say", 4, buttons.size)
        assertTrue(buttons.toString(), buttons.all { it.contains("DiagnosticText.") })
        // The back button has its label as the second argument.
        val icons = Regex("""\bIconBtn\(([^)]*)\)""").findAll(s).map { it.groupValues[1] }.toList()
        assertEquals(1, icons.size)
        assertTrue(icons[0].contains("DiagnosticText.back"))
        // Nothing is hidden from TalkBack, and the Settings row is a button with an action label.
        assertFalse(s.contains("contentDescription = null"))
        assertFalse(s.contains("clearAndSetSemantics"))
        assertFalse(s.contains("invisibleToUser"))
        assertTrue(s.contains("clickable(role = Role.Button, onClickLabel = DiagnosticText.title"))
    }

    @Test fun progressAndNotesAreAnnounced() {
        val s = screen()
        // The progress line and the notes (listening, errors) are polite live regions.
        assertEquals(2, Regex("""liveRegion = LiveRegionMode\.Polite""").findAll(s).count())
        assertTrue(s.contains("DiagnosticText.progress(step)"))
        // The title is a heading for TalkBack's heading navigation.
        assertTrue(s.contains("heading()"))
        // The warning about a check that did not finish is shown and said on opening.
        assertTrue(s.contains("journal(context).last()?.let(DiagnosticText::previousStop)"))
        assertTrue(s.contains("announceForAccessibility"))
    }
}

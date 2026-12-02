package com.phoneuse.privacy

import com.phoneuse.app.AuthMode
import com.phoneuse.app.DailySummary
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.ui.digest.DigestText
import com.phoneuse.ui.settings.CloudPrivacyText
import com.phoneuse.understand.DigestGroups
import com.phoneuse.understand.UnderstandText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K09-3 (OTCHET-K08 item 7): the texts that still said notifications go to "your AI model" on any provider, and the
 * daily summary's log line. Since K08 notification analysis runs only on the local model.
 */
class LocalOnlyTextsTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private val source = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    private fun read(path: String) = File(source, "com/phoneuse/$path").readText()

    @Test fun theDigestSaysAnalysisIsLocalOnlyOnACloudProvider() {
        for (mode in AuthMode.entries.filter { it != AuthMode.LOCAL }) {
            // Instead of "Sorting 3", which never goes down on a cloud provider.
            assertEquals("$mode", DigestText.LOCAL_ONLY, DigestText.notice(analysisOn = true, mode = mode, limitReached = false, pending = 3))
        }
        // Analysis switched off says so first, whatever the provider.
        assertEquals(DigestGroups.notice(false, false, false, 0), DigestText.notice(analysisOn = false, mode = AuthMode.CLAUDE, limitReached = false, pending = 3))
        // On the local model, or with no model set up, as before.
        assertEquals(DigestGroups.notice(true, true, false, 3), DigestText.notice(true, AuthMode.LOCAL, false, 3))
        assertEquals(DigestGroups.notice(true, true, true, 3), DigestText.notice(true, AuthMode.LOCAL, true, 3))
        assertEquals(null, DigestText.notice(true, AuthMode.LOCAL, false, 0))
        assertEquals(DigestGroups.notice(true, false, false, 3), DigestText.notice(true, null, false, 3))
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals(
            "Разбор уведомлений работает только на локальной модели. С облачным поставщиком уведомления не разбираются и их текст не отправляется.",
            DigestText.LOCAL_ONLY,
        )
        // The screen asks with the provider chosen in Settings.
        val screen = read("ui/digest/DigestScreen.kt")
        assertTrue(screen.contains("DigestText.notice(") && screen.contains("mode = AppGraph.runner.resolveBackend()?.mode"))
        assertFalse(screen.contains("hasModel = AppGraph.runner.resolveBackend() != null"))
    }

    @Test fun theOneTimeNoticeFollowsTheNewRule() {
        assertEquals(UnderstandText.subtitle(AuthMode.LOCAL), PrivacyPolicy.understandNotice(AuthMode.LOCAL))
        for (mode in AuthMode.entries.filter { it != AuthMode.LOCAL }) {
            assertEquals("$mode", CloudPrivacyText.UNDERSTAND_LOCAL_ONLY, PrivacyPolicy.understandNotice(mode))
        }
        val main = read("ui/MainActivity.kt")
        assertTrue(main.contains("PrivacyPolicy.understandNotice(authMode ?: com.phoneuse.app.AuthMode.CHATGPT)"))
        assertFalse(main.contains("Text(UnderstandText.subtitle("))
    }

    @Test fun theDailySummaryLogsOnlyTheExceptionsClass() {
        val e = IllegalStateException("Мама: перезвони, код 4821")
        assertEquals("IllegalStateException", DailySummary.logLine(e))
        assertFalse(DailySummary.logLine(e).contains("4821"))
        // No log call of the file hands Log the exception itself (its message and stack would be printed).
        val calls = Regex("""Log\.[vdiwe]\([^\n]*""").findAll(read("app/DailySummary.kt")).map { it.value }.toList()
        assertTrue(calls.isNotEmpty())
        for (c in calls) assertFalse(c, Regex(""",\s*e\)\s*$""").containsMatchIn(c.trimEnd()))
    }
}

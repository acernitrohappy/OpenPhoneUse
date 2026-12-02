package com.phoneuse.crash

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K28-2..4 in the sources (there is no Robolectric here, as K23 checks its screen): the service's entry points and the
 * start of the app use the guards, the journal is installed first, the debug receiver survives a refusal, the
 * journal's part of the check screen shares only through the screen's share sheet, and its words exist in every
 * app language.
 */
class ServiceGuardSourceTest {
    private fun src(rel: String): String =
        (listOf(File("src/main/java/com/phoneuse/$rel"), File("app/src/main/java/com/phoneuse/$rel")).firstOrNull { it.isFile }
            ?: error("$rel not found")).readText()

    /** The body of `fun name(` up to the next member at the same indent. */
    private fun body(source: String, name: String): String {
        val start = source.indexOf("fun $name(")
        assertTrue("fun $name", start >= 0)
        val end = Regex("""\n    (override |private |internal |fun |/\*\*|companion)""").find(source, start + 1)?.range?.first ?: source.length
        return source.substring(start, end)
    }

    @Test fun theServicesEntryPointsAreGuarded() {
        val s = src("service/PhoneUseAccessibilityService.kt")
        val connect = body(s, "onServiceConnected")
        assertTrue(connect.contains("Guard.steps("))
        for (step in listOf("connect.overlay", "connect.debugReceiver", "connect.routines", "connect.windows")) {
            assertTrue(step, connect.contains("\"$step\" to {"))
        }
        assertTrue(connect.contains("rebuildOverlay()") && connect.contains("refreshIgnoredWindows()"))
        assertTrue(body(s, "onAccessibilityEvent").contains("Guard.run(\"event\")"))
        assertTrue(body(s, "onUnbind").contains("Guard.run(\"unbind\") { clear() }"))
        assertTrue(body(s, "onDestroy").contains("Guard.run(\"destroy\") { clear() }"))
        assertTrue(body(s, "rebuildOverlay").contains("Guard.run(\"overlay.destroy\")"))
        // The windows are refreshed through the guarded WindowsRefresh, the hand-off update included.
        val refresh = body(s, "refreshIgnoredWindows")
        assertTrue(refresh.contains("WindowsRefresh.run("))
        assertTrue(refresh.contains("handoff = { ws -> overlay?.onHandoffWindowsChanged(ws) }"))
        assertEquals("the hand-off update only through WindowsRefresh", 1, Regex("""onHandoffWindowsChanged\(""").findAll(s).count())
    }

    @Test fun theDebugReceiverSurvivesARefusal() {
        val r = body(src("service/PhoneUseAccessibilityService.kt"), "registerDebugReceiver")
        val at = r.indexOf("registerReceiver(receiver, filter, Manifest.permission.DUMP")
        assertTrue(at > 0)
        assertTrue(r.lastIndexOf("try {", at) > 0)
        assertTrue(r.indexOf("catch (e: SecurityException)", at) > at)
        assertTrue(r.contains("CrashJournal.record(\"connect.debugReceiver\", e)"))
    }

    @Test fun theAppInstallsTheJournalFirstAndGuardsWhatTheServiceDoesNotNeed() {
        val create = body(src("PhoneUseApp.kt"), "onCreate")
        val lines = create.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("//") }
        assertEquals("super.onCreate()", lines[1])
        assertEquals("CrashJournal.install(this)", lines[2])
        for (part in listOf("app.language", "app.osmdroid", "app.restoreLanguage", "app.understandSweep")) {
            assertTrue(part, create.contains("Guard.run(\"$part\")"))
        }
        assertTrue(create.contains("Guard.run(\"app.understandSweep\") { com.phoneuse.understand.UnderstandScheduler.ensureSweep(this) }"))
    }

    @Test fun theJournalIsSharedOnlyThroughTheScreensShareSheet() {
        val section = src("ui/settings/CrashJournalSection.kt")
        assertFalse(section.contains(Regex("""\bIntent\s*\(""")))
        assertFalse(section.contains("startActivity"))
        assertTrue(section.contains("onShare(CrashText.shareTitle, CrashText.report("))
        val screen = src("ui/settings/DiagnosticsScreen.kt")
        assertTrue(screen.contains("CrashJournalSection(onShare = ::shareText)"))
        // The journal has no network code: it lives in the app's own folder.
        for (f in listOf("crash/CrashJournal.kt", "crash/Guard.kt", "crash/CrashText.kt", "ui/settings/CrashJournalSection.kt")) {
            val text = src(f)
            for (bad in listOf("okhttp", "java.net", "HttpURLConnection", "Socket", "http://", "https://", "WorkManager")) {
                assertFalse("$f: $bad", text.contains(bad, ignoreCase = true))
            }
        }
        assertTrue(src("crash/CrashJournal.kt").contains("File(context.filesDir, DIR_NAME)"))
        assertEquals("crash", CrashJournal.DIR_NAME)
        assertEquals(20, CrashJournal.MAX_ENTRIES)
    }

    @Test fun everyButtonHasWordsAndTheNotesAreAnnounced() {
        val section = src("ui/settings/CrashJournalSection.kt")
        val buttons = Regex("""\bPuButton\(\s*([^,\n]+)""").findAll(section).map { it.groupValues[1].trim() }.toList()
        assertEquals(listOf("CrashText.copy", "CrashText.share", "CrashText.clear"), buttons)
        assertTrue(section.contains("liveRegion = LiveRegionMode.Polite"))
        assertTrue(section.contains("heading()"))
        try {
            for (l in AppLanguage.entries) {
                Lang.choose(l)
                assertTrue(CrashText.labels().all { it.isNotBlank() })
            }
            Lang.choose(AppLanguage.RUSSIAN)
            assertEquals("Журнал сбоев", CrashText.title)
            assertEquals("Скопировать журнал", CrashText.copy)
            assertEquals("Поделиться журналом", CrashText.share)
            assertEquals("Очистить журнал", CrashText.clear)
            assertEquals("Записей: 3", CrashText.count(3))
            assertEquals(
                "Служба спец. возможностей: не подключена · подключений с запуска приложения: 2 · событий ещё не было",
                CrashText.service(ServiceStatus(false, 2, 0)),
            )
        } finally {
            Lang.choose(null)
        }
    }
}

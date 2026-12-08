package com.phoneuse.diagnostics

import com.phoneuse.crash.CrashDigest
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K72: S6 (and so «Поделиться отчётом», which prints S6's lines) shows the digest of the newest native crash and of
 * the newest ANR under their lines, «↳ …»; older records and records without a digest read as before.
 */
class K72JournalDigestTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private fun stack(vararg digest: String) = "Причина — CRASH_NATIVE (5), статус 6 (SIGABRT)\n" +
        "Сводка\n" + digest.joinToString("\n") { CrashDigest.MARK + it }

    @Test fun theNewestNativeCrashAndAnrBringTheirDigest() {
        val native = JournalEntry(
            3_000, "exit", "exit.CRASH_NATIVE", "Нативный сбой (библиотека C/C++) · во время задачи · мозг: на телефоне (GPU)",
            stack("сигнал SIGABRT (SI_TKILL) · поток «DefaultDispatch»", "#00 libc.so (abort+164)", "#01 liblitertlm_jni.so (Prefill+1200)"),
        )
        val olderNative = native.copy(at = 1_000, stack = stack("сигнал SIGSEGV · поток «old»", "#00 libart.so (x+1)"))
        val anr = JournalEntry(
            4_000, "exit", "exit.ANR", "Приложение не отвечало (ANR)",
            "Сводка\n" + CrashDigest.MARK + "главный поток: Blocked\n" + CrashDigest.MARK + "at com.phoneuse.model.local.LocalModel.runtime",
        )
        val caught = JournalEntry(2_000, "caught", "selfcheck", "IllegalStateException")
        val (_, lines) = SelfCheck.journalLines(listOf(olderNative, caught, native, anr))
        val text = lines.map { it.text }
        // Newest first: the ANR with its digest, the native crash with its digest, then the rest without.
        assertTrue(text[0], text[0].endsWith("exit exit.ANR: Приложение не отвечало (ANR) · главный поток: Blocked · at com.phoneuse.model.local.LocalModel.runtime"))
        assertEquals(listOf("↳ главный поток: Blocked", "↳ at com.phoneuse.model.local.LocalModel.runtime"), text.subList(1, 3))
        assertTrue(text[3], text[3].contains("exit exit.CRASH_NATIVE: ") && text[3].endsWith("· поток «DefaultDispatch» · #01 liblitertlm_jni.so (Prefill+1200)"))
        assertEquals(
            listOf("↳ сигнал SIGABRT (SI_TKILL) · поток «DefaultDispatch»", "↳ #00 libc.so (abort+164)", "↳ #01 liblitertlm_jni.so (Prefill+1200)"),
            text.subList(4, 7),
        )
        assertTrue(text[7], text[7].contains("selfcheck"))
        // The older native crash keeps its one line (its digest's few words), no lines under it.
        assertEquals(9, text.size)
        assertFalse(text.any { it == "↳ #00 libart.so (x+1)" })
        // Digest lines carry no mark of their own: the journal stays a warning at worst.
        assertTrue(lines.filter { it.text.startsWith("↳") }.all { it.mark == null })
        // The report prints them as S6's lines.
        val report = SelfCheckReport("0.6.21", PhoneInfo("realme", "RMX3851", "16", 36), 0, listOf(ScenarioResult(Scenario.JOURNAL, CheckMark.WARN, 10, "", lines)))
        assertTrue(report.text().contains("   ↳ #01 liblitertlm_jni.so (Prefill+1200)\n"))
    }

    @Test fun aRecordWithoutADigestReadsAsBefore() {
        val bare = JournalEntry(1_000, "exit", "exit.CRASH_NATIVE", "Нативный сбой (библиотека C/C++)", "Причина — CRASH_NATIVE (5), статус 11 (SIGSEGV)\nТрасса — трасса недоступна")
        val (_, lines) = SelfCheck.journalLines(listOf(bare))
        assertEquals(1, lines.size)
        assertTrue(lines.single().text, lines.single().text.endsWith("Нативный сбой (библиотека C/C++) · трасса недоступна · SIGSEGV"))
    }
}

package com.phoneuse.crash

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * K47: the ends of the process the system remembers are chosen (new ones, not the user's own closing), worded in
 * Russian with the task they cut, and keep no screen text: a Java crash's message and a trace's abort message and
 * window title are dropped, the trace is at most 2 KB. (K53: an abort message in the native code's own words is kept,
 * cleaned — K53AbortMessageTest; the owner's text never is.)
 */
class ExitReasonsTest {
    private val secret = "ПИН 4821, сообщение маме"

    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private fun rec(at: Long, reason: Int, status: Int = 0, description: String? = null, trace: String? = null) =
        ExitRecord(at, reason, status, ExitReasons.FOREGROUND, 3 * 1024 * 1024L, 4 * 1024 * 1024L, description, "com.phoneuse", trace)

    @Test fun choosesOnlyNewEndsTheUserDidNotCause() {
        val all = listOf(
            rec(500, ExitReasons.CRASH_NATIVE, 11),
            rec(1_500, ExitReasons.USER_REQUESTED),
            rec(1_200, ExitReasons.LOW_MEMORY),
            rec(1_100, ExitReasons.EXIT_SELF, 0),
            rec(1_300, ExitReasons.EXIT_SELF, 1),
            rec(1_400, ExitReasons.SIGNALED, 9),
            rec(1_600, ExitReasons.PACKAGE_UPDATED),
            rec(1_700, ExitReasons.ANR),
            rec(1_800, ExitReasons.OTHER),
        )
        val plan = ExitReasons.plan(all, lastSeen = 1_000, mark = null, interrupted = false)
        assertEquals(listOf(1_200L, 1_300L, 1_400L, 1_700L, 1_800L), plan.map { it.first.at })
        assertTrue(plan.all { it.second == null })
        assertEquals(1_800L, ExitReasons.seenUntil(all, 1_000))
        assertEquals(2_000L, ExitReasons.seenUntil(emptyList(), 2_000))
        assertTrue(ExitReasons.isNormal(rec(1, ExitReasons.USER_STOPPED)))
        assertFalse(ExitReasons.isNormal(rec(1, ExitReasons.FREEZER)))
        assertFalse(ExitReasons.isNormal(rec(1, ExitReasons.EXCESSIVE_RESOURCE_USAGE)))
    }

    @Test fun theTaskGoesOnTheEndThatCutIt() {
        val all = listOf(rec(900, ExitReasons.LOW_MEMORY), rec(2_000, ExitReasons.CRASH_NATIVE, 6), rec(3_000, ExitReasons.SIGNALED, 9))
        val mark = TaskMark(1_500, "PHONE")
        val plan = ExitReasons.plan(all, 0, mark, interrupted = true)
        assertEquals(listOf(null, mark, null), plan.map { it.second })
        // No mark (an older version ran the task): the newest end gets the note, brain unknown.
        val fallback = ExitReasons.plan(all, 0, null, interrupted = true)
        assertEquals(listOf(null, null, TaskMark(0, null)), fallback.map { it.second })
        // ...but not when the newest end was the user's own closing.
        val closed = ExitReasons.plan(all + rec(4_000, ExitReasons.USER_REQUESTED), 0, null, interrupted = true)
        assertTrue(closed.all { it.second == null })
    }

    @Test fun wordsTheRecordInRussian() {
        val e = ExitReasons.entry(rec(2_000, ExitReasons.CRASH_NATIVE, 11), "0.6.2 (62) debug", "realme RMX3851", TaskMark(1_500, "PHONE"))
        assertEquals(CrashJournal.KIND_EXIT, e.kind)
        assertEquals("exit.CRASH_NATIVE", e.where)
        assertEquals(2_000L, e.at)
        assertEquals("Нативный сбой (библиотека C/C++) · во время задачи · мозг: на телефоне", e.error)
        assertTrue(e.stack, e.stack.contains("Причина — CRASH_NATIVE (5), статус 11 (SIGSEGV)"))
        assertTrue(e.stack, e.stack.contains("Приложение было — на экране (100)"))
        assertTrue(e.stack, e.stack.contains("Память — PSS 3072 MB, RSS 4096 MB"))
        assertTrue(e.stack, e.stack.contains("Задача — во время задачи · мозг: на телефоне"))
        assertEquals("0.6.2 (62) debug", e.app)
        assertEquals("во время задачи · мозг: облако", ExitReasons.taskText(TaskMark(1, "CLOUD")))
        assertEquals("во время задачи", ExitReasons.taskText(TaskMark(0, null)))
        assertEquals("Система завершила приложение из-за нехватки памяти", ExitReasons.reasonText(ExitReasons.LOW_MEMORY))
        assertEquals("в фоне, в кеше", ExitReasons.importanceText(ExitReasons.CACHED))
        // The journal reads its own record back, and the screen's short line shows the words whole.
        val back = CrashJournal.parse(CrashJournal.format(e))
        assertEquals(e, back)
        assertTrue(CrashText.last(back).contains(e.error))
        for (code in 0..16) assertFalse(ExitReasons.reasonText(code).contains('.'))
    }

    @Test fun keepsNoMessageOfAJavaCrashAndCutsTheDescription() {
        assertEquals("java.lang.IllegalStateException", ExitReasons.description(ExitReasons.CRASH, "java.lang.IllegalStateException: $secret"))
        assertEquals("lmk", ExitReasons.description(ExitReasons.LOW_MEMORY, "  lmk\n"))
        assertEquals(ExitReasons.MAX_DESCRIPTION, ExitReasons.description(ExitReasons.OTHER, "x".repeat(500))!!.length)
        assertNull(ExitReasons.description(ExitReasons.OTHER, null))
        val e = ExitReasons.entry(rec(1, ExitReasons.CRASH, description = "java.lang.RuntimeException: $secret"), "a", "d", null)
        assertFalse(CrashJournal.format(e).contains(secret))
    }

    @Test fun theTraceKeepsLibrariesAndFramesOnly() {
        val tombstone = """
            *** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***
            Cmdline: com.phoneuse
            pid: 1234, tid: 1300, name: DefaultDispatch  >>> com.phoneuse <<<
            signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0000000000000010
            Abort message: '$secret'
                x0  0000000000000000  x1  0000007fe2a1b2c0
            backtrace:
                  #00 pc 00000000001a2b3c  /data/app/~~a==/com.phoneuse-b==/base.apk!liblitertlm_jni.so (offset 0x4000) (litert::lm::Engine::Run()+120) (BuildId: abcd)
                  #01 pc 0000000000098765  /apex/com.android.runtime/lib64/bionic/libc.so (__pthread_start(void*)+204)
                  #02 pc 0000000000012345  /system/lib64/libart.so
        """.trimIndent()
        val head = ExitReasons.traceHead(tombstone)
        assertEquals(
            listOf(
                "signal SIGSEGV",
                "#00 liblitertlm_jni.so (litert::lm::Engine::Run()+120)",
                "#01 libc.so (__pthread_start(void*)+204)",
                "#02 libart.so",
            ),
            head.lines(),
        )
        assertFalse(head.contains(secret))
        // A binary tombstone (Android 12+): only its printable strings, of which the names are kept.
        val binary = "\u0001\u0008SIGSEGV\u0012\u0000$secret\u0003/data/app/x/lib/arm64/libonnxruntime.so\u0002\u0007"
        assertEquals(listOf("signal SIGSEGV", "libonnxruntime.so"), ExitReasons.traceHead(binary).lines())
        // An ANR dump: Java frames without their file, never the window title.
        val anr = "Subject: Input dispatching timed out (Окно: $secret)\n\"main\" prio=5 tid=1 Blocked\n" +
            "  at com.phoneuse.agent.Loop.step(Loop.kt:42)\n  - waiting to lock <0x0abc>\n  at android.os.Looper.loop(Looper.java:288)\n"
        assertEquals(listOf("at com.phoneuse.agent.Loop.step", "at android.os.Looper.loop"), ExitReasons.traceHead(anr).lines())
        // Never more than 2 KB, however long the trace.
        val long = (0 until 500).joinToString("\n") { "  #%02d pc 0000000000001000  /system/lib64/lib$it.so (f$it+4)".format(it % 100) }
        val cut = ExitReasons.traceHead(long)
        assertTrue(cut.length <= ExitReasons.MAX_TRACE)
        assertTrue(cut.lines().size in 1..40)
    }

    @Test fun theJournalAddsTheSystemsRecordInTimeOrder() {
        val dir: File = Files.createTempDirectory("exit").toFile().apply { deleteOnExit() }
        val j = CrashJournal(dir, "0.6.2 (62) debug", "realme", { 9_000L })
        j.record("later", IllegalStateException("x"))
        j.add(ExitReasons.entry(rec(5_000, ExitReasons.LOW_MEMORY), j.app, j.device, null))
        assertEquals(listOf(5_000L, 9_000L), j.entries().map { it.at })
        assertEquals(CrashJournal.KIND_EXIT, j.entries().first().kind)
        // The two small files of AppExits are not records.
        File(dir, AppExits.SEEN_FILE).writeText("5000")
        File(dir, AppExits.MARK_FILE).writeText("1\nPHONE")
        assertEquals(2, j.count())
    }
}

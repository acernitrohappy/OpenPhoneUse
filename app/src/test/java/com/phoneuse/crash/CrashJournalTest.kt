package com.phoneuse.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * K28-1: the crash journal writes, rotates and reads its records in its own folder, keeps the system's messages
 * (permission denials) and never the text of the screen or of the user's messages, and the uncaught-error handler
 * writes the crash and hands it on to the handler that was there before.
 */
class CrashJournalTest {
    private val dir: File = Files.createTempDirectory("crash").toFile().apply { deleteOnExit() }
    private var now = 1_000_000L
    private fun journal(max: Int = CrashJournal.MAX_ENTRIES) =
        CrashJournal(dir, "0.4.0 (40) debug", "realme RMX3851 (RMX3851L1); firmware RMX3851_15.0.0.800; Android 15 (API 35)", { now }, max)

    /** What the screen showed and the user said, as an exception message could carry it. */
    private val secret = "ПИН 4821, сообщение маме: забери детей"

    @Test fun writesAndReadsARecord() {
        val j = journal()
        j.record("windows.handoff", IllegalStateException("boom"), thread = "main")
        val all = j.entries()
        assertEquals(1, all.size)
        val e = all[0]
        assertEquals(now, e.at)
        assertEquals(CrashJournal.KIND_CAUGHT, e.kind)
        assertEquals("windows.handoff", e.where)
        assertEquals("main", e.thread)
        assertEquals("java.lang.IllegalStateException", e.error)
        assertTrue(e.app.startsWith("0.4.0"))
        assertTrue(e.device.contains("RMX3851") && e.device.contains("firmware"))
        assertTrue(e.stack, e.stack.contains("\tat com.phoneuse.crash.CrashJournalTest.writesAndReadsARecord"))
        // A second journal on the same folder (the next start of the app) reads the same record.
        assertEquals(all, journal().entries())
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test fun keepsTheLastTwentyRecords() {
        val j = journal()
        repeat(25) { i ->
            now += 1_000
            j.record("step$i", RuntimeException(), kind = CrashJournal.KIND_CRASH)
        }
        assertEquals(20, j.count())
        assertEquals(20, dir.listFiles()!!.size)
        val all = j.entries()
        assertEquals((5 until 25).map { "step$it" }, all.map { it.where })
        assertEquals(all.sortedBy { it.at }, all)
    }

    @Test fun neverWritesTheTextOfTheScreenOrOfMessages() {
        val j = journal()
        val nested = IllegalStateException(
            "tap failed on «$secret»",
            IllegalArgumentException(secret, NumberFormatException("For input string: \"$secret\"")),
        )
        nested.addSuppressed(RuntimeException(secret))
        j.record("agent", nested)
        now += CrashJournal.REPEAT_MS
        j.record("uncaught", RuntimeException(secret), kind = CrashJournal.KIND_CRASH)
        val files = dir.listFiles()!!.map { it.readText() }
        assertEquals(2, files.size)
        for (text in files) {
            assertFalse(text, text.contains("4821"))
            assertFalse(text, text.contains("маме"))
            assertFalse(text, text.contains("ПИН"))
        }
        // The classes and the chain of causes are still there.
        val agent = j.entries().first { it.where == "agent" }
        assertTrue(agent.stack.contains("Caused by: java.lang.IllegalArgumentException"))
        assertTrue(agent.stack.contains("Caused by: java.lang.NumberFormatException"))
        assertTrue(agent.stack.contains("Suppressed: java.lang.RuntimeException"))
        assertFalse(CrashText.report(j.entries(), ServiceStatus(true, 1, now)).contains("4821"))
    }

    @Test fun keepsTheSystemsMessages() {
        val j = journal()
        val denial = SecurityException("Permission Denial: registerReceiver requires android.permission.DUMP")
        j.record("connect.debugReceiver", denial)
        j.record("connect.overlay", NoClassDefFoundError("androidx/compose/ui/platform/ComposeView"))
        val (a, b) = j.entries()
        assertEquals("java.lang.SecurityException: Permission Denial: registerReceiver requires android.permission.DUMP", a.error)
        assertEquals("java.lang.NoClassDefFoundError: androidx/compose/ui/platform/ComposeView", b.error)
        assertEquals("SecurityException: Permission Denial: registerReceiver requires android.permission.DUMP", CrashText.short(a.error))
        // At most 300 chars on one line, even from the system.
        val long = CrashJournal.describe(SecurityException("x".repeat(1_000) + "\nsecond line"))
        assertEquals("java.lang.SecurityException: ".length + 300, long.length)
    }

    @Test fun aRepeatedCaughtErrorIsWrittenOnceAMinuteButACrashAlways() {
        val j = journal()
        repeat(50) {
            now += 10
            j.record("event", IllegalStateException())
        }
        assertEquals(1, j.count())
        j.record("windows.handoff", IllegalStateException())
        assertEquals(2, j.count())
        now += CrashJournal.REPEAT_MS
        j.record("windows.handoff", IllegalStateException())
        assertEquals(3, j.count())
        repeat(3) { j.record("uncaught", IllegalStateException(), kind = CrashJournal.KIND_CRASH) }
        assertEquals(6, j.count())
    }

    @Test fun clearsAndSkipsDamagedFiles() {
        val j = journal()
        j.record("a", RuntimeException())
        File(dir, "0000000000001-000.txt").writeText("not a record")
        assertEquals(2, j.count())
        assertEquals(listOf("a"), j.entries().map { it.where })
        j.clear()
        assertEquals(0, j.count())
        assertTrue(j.entries().isEmpty())
        // After clearing, the same error is written again.
        j.record("a", RuntimeException())
        assertEquals(1, j.count())
    }

    @Test fun theHandlerWritesTheCrashAndCallsThePreviousOne() {
        val j = journal()
        val seen = ArrayList<Pair<Thread, Throwable>>()
        val previous = Thread.UncaughtExceptionHandler { t, e -> seen += t to e }
        val handler = CrashHandler({ j }, previous)
        val error = IllegalStateException(secret)
        val thread = Thread("main")
        handler.uncaughtException(thread, error)
        assertEquals(1, seen.size)
        assertSame(thread, seen[0].first)
        assertSame(error, seen[0].second)
        val e = j.entries().single()
        assertEquals(CrashJournal.KIND_CRASH, e.kind)
        assertEquals("uncaught", e.where)
        assertEquals("main", e.thread)
        assertFalse(dir.listFiles()!!.single().readText().contains("4821"))

        // A journal that fails still lets the previous handler end the process.
        seen.clear()
        CrashHandler({ error("disk full") }, previous).uncaughtException(thread, error)
        assertEquals(1, seen.size)
    }

    @Test fun installingPutsTheHandlerInFrontOnce() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        try {
            val calls = ArrayList<Throwable>()
            Thread.setDefaultUncaughtExceptionHandler { _, e -> calls += e }
            val j = journal()
            CrashHandler.install { j }
            val second = CrashHandler.install { j }
            assertSame(second, Thread.getDefaultUncaughtExceptionHandler())
            second.uncaughtException(Thread.currentThread(), RuntimeException())
            // Written once and handed on once: the second install replaced the first instead of chaining it.
            assertEquals(1, calls.size)
            assertEquals(1, j.count())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }
}

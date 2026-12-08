package com.phoneuse.crash

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * GOLOS K72 (realme RMX3851, Android 16, 0.6.16 S6: «CRASH_NATIVE · во время задачи · мозг: на телефоне (GPU) · libc.so ·
 * SIGABRT» and an ANR a minute later, nothing more): the digest of the system's trace — the protobuf tombstone of Android
 * 12+ (debuggerd/proto/tombstone.proto), a text tombstone, an ANR dump — on prepared samples: signal, abort message,
 * thread, top frames, the main thread of an ANR and the lock it waits for; never the logs, the command line or a title.
 */
class K72CrashDigestTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    // ---- a protobuf writer for the samples ---------------------------------------------------------------------------

    private class Pb {
        val out = ByteArrayOutputStream()

        private fun varint(v: Long) {
            var x = v
            while (true) {
                if (x and 0x7fL.inv() == 0L) {
                    out.write(x.toInt())
                    return
                }
                out.write(((x and 0x7f) or 0x80).toInt())
                x = x ushr 7
            }
        }

        fun num(field: Int, v: Long) = apply { varint((field shl 3).toLong()); varint(v) }
        fun bytes(field: Int, b: ByteArray) = apply { varint(((field shl 3) or 2).toLong()); varint(b.size.toLong()); out.write(b) }
        fun str(field: Int, s: String) = bytes(field, s.toByteArray(Charsets.UTF_8))
        fun msg(field: Int, m: Pb) = bytes(field, m.out.toByteArray())
        fun done(): ByteArray = out.toByteArray()
    }

    private fun frame(lib: String, fn: String, off: Long) = Pb().num(1, 0x1234).num(2, 0x7f001234).str(4, fn).num(5, off).str(6, lib).str(8, "a1b2c3")

    private fun thread(id: Long, name: String, frames: List<Pb>) = Pb().num(1, id).str(2, name).also { t ->
        t.msg(3, Pb().str(1, "x0").num(2, 0x1122334455L))
        frames.forEach { t.msg(4, it) }
    }

    private fun entry(id: Long, t: Pb) = Pb().num(1, id).msg(2, t)

    private val abort = "F0000 00:00:1765141234.567890   12345 litert_lm_executor.cc:412] Check failed: kv_cache_size <= max_num_tokens"

    /** The tombstone of 00:56 as it may have looked: SIGABRT in the model's worker, the GPU driver's thread beside it. */
    private fun tombstone(frames: Int = 20): ByteArray {
        val crashing = buildList {
            add(frame("/apex/com.android.runtime/lib64/bionic/libc.so", "abort", 164))
            add(frame("/data/app/~~x/com.phoneuse-1/lib/arm64/liblitertlm_jni.so", "absl::log_internal::LogMessage::Die()", 40))
            add(frame("/data/app/~~x/com.phoneuse-1/lib/arm64/liblitertlm_jni.so", "litert::lm::LlmExecutor::Prefill(litert::lm::Inputs const&)", 1200))
            for (i in 3 until frames) add(frame("/data/app/~~x/com.phoneuse-1/lib/arm64/liblitertlm_jni.so", "f$i", i.toLong()))
        }
        return Pb()
            .num(1, 1).str(2, "realme/RMX3851/16:user/release-keys").num(5, 1234).num(6, 4321).num(7, 10234)
            .str(9, "com.phoneuse")
            .msg(10, Pb().num(1, 6).str(2, "SIGABRT").num(3, -6L and 0xffffffffL).str(4, "SI_TKILL"))
            .str(14, abort)
            .msg(16, entry(1234, thread(1234, "com.phoneuse", listOf(frame("/apex/com.android.runtime/lib64/bionic/libc.so", "__epoll_pwait", 8)))))
            .msg(16, entry(4321, thread(4321, "DefaultDispatch", crashing)))
            .msg(16, entry(4400, thread(4400, "mali-cmar-backe", listOf(frame("/vendor/lib64/libc.so", "syscall", 28), frame("/vendor/lib64/egl/libGLES_mali.so", "mali_worker", 96)))))
            .msg(17, Pb().num(1, 0x7000).str(7, "/data/user/0/com.phoneuse/files/local_model/model.litertlm"))
            .msg(18, Pb().str(1, "main").msg(2, Pb().str(6, "Сообщение маме: позвони ivan.petrov@mail.ru +7 916 123-45-67")))
            .done()
    }

    // ---- the protobuf tombstone ---------------------------------------------------------------------------------------

    @Test fun aProtobufTombstoneGivesItsSignalThreadAbortAndTopFrames() {
        val d = CrashDigest.read(ExitReasons.CRASH_NATIVE, tombstone())
        assertNotNull(d)
        assertEquals("сигнал SIGABRT (SI_TKILL) · поток «DefaultDispatch»", d!!.summary)
        // The abort message as K53 keeps it (the glog time's long number cut out).
        assertTrue(d.lines.toString(), d.lines.first().startsWith("Abort message: F0000 00:00:"))
        assertTrue(d.lines.first(), d.lines.first().endsWith("litert_lm_executor.cc:412] Check failed: kv_cache_size <= max_num_tokens"))
        assertFalse(d.lines.first().contains("1765141234"))
        assertTrue(d.lines.contains("#00 libc.so (abort+164)"))
        assertTrue(d.lines.contains("#02 liblitertlm_jni.so (litert::lm::LlmExecutor::Prefill(litert::lm::Inputs const&)+1200)"))
        // The top 15 frames of the crashing thread only.
        assertEquals(CrashDigest.MAX_FRAMES, d.lines.count { it.startsWith("#") })
        assertTrue(d.lines.contains("#14 liblitertlm_jni.so (f14+14)"))
        // The GPU driver's thread is named (a second piece of native work at the same time?), the main thread is not.
        val others = d.lines.single { it.startsWith("другие потоки") }
        assertEquals("другие потоки в библиотеках модели (1): «mali-cmar-backe» libGLES_mali.so (mali_worker)", others)
    }

    @Test fun nothingButCodeLeavesTheTombstone() {
        val all = CrashDigest.read(ExitReasons.CRASH_NATIVE, tombstone())!!.details().joinToString("\n")
        for (secret in listOf("Сообщение", "маме", "ivan", "@", "916", "model.litertlm", "realme/RMX3851", "1765141234", "x0", "a1b2c3")) {
            assertFalse("$secret in $all", all.contains(secret))
        }
        assertTrue(all.lines().all { it.startsWith(CrashDigest.MARK) })
    }

    @Test fun aCutOrBrokenTombstoneNeverThrows() {
        val whole = tombstone()
        // Cut after the threads (the read limit): the same digest.
        val cut = whole.copyOf(whole.size - 40)
        assertEquals(CrashDigest.read(ExitReasons.CRASH_NATIVE, whole), CrashDigest.read(ExitReasons.CRASH_NATIVE, cut))
        // Cut anywhere: no exception, at most no digest.
        for (n in listOf(0, 1, 7, 33, 100, whole.size / 2)) CrashDigest.read(ExitReasons.CRASH_NATIVE, whole.copyOf(n))
        assertNull(CrashDigest.read(ExitReasons.CRASH_NATIVE, ByteArray(64) { 0xff.toByte() }))
        assertNull(CrashDigest.read(ExitReasons.CRASH_NATIVE, null))
        // An abort message in the owner's words (Cyrillic) is not kept.
        val ru = Pb().msg(10, Pb().num(1, 6).str(2, "SIGABRT")).str(14, "Check failed: Привет").done()
        val d = CrashDigest.read(ExitReasons.CRASH_NATIVE, ru)!!
        assertEquals("сигнал SIGABRT", d.summary)
        assertTrue(d.lines.isEmpty())
    }

    @Test fun aTextTombstoneGivesTheSame() {
        val text = """
            *** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***
            Build fingerprint: 'realme/RMX3851/16:user/release-keys'
            pid: 1234, tid: 4321, name: DefaultDispatch  >>> com.phoneuse <<<
            signal 6 (SIGABRT), code -6 (SI_TKILL), fault addr --------
            Abort message: 'Check failed: status.ok() (gpu_engine.cc:88)'
            backtrace:
                  #00 pc 000000000005c3a4  /apex/com.android.runtime/lib64/bionic/libc.so (abort+164) (BuildId: 1a2b)
                  #01 pc 0000000000123456  /data/app/~~x/lib/arm64/liblitertlm_jni.so (litert::lm::Run()+40)

            --- --- --- --- --- --- --- --- --- --- --- --- --- --- --- ---
            pid: 1234, tid: 1234, name: com.phoneuse  >>> com.phoneuse <<<
                  #00 pc 0000000000001000  /apex/com.android.runtime/lib64/bionic/libc.so (__epoll_pwait+8)
        """.trimIndent()
        val d = CrashDigest.read(ExitReasons.CRASH_NATIVE, text.toByteArray())!!
        assertEquals("сигнал SIGABRT (SI_TKILL) · поток «DefaultDispatch»", d.summary)
        assertEquals(
            listOf("Abort message: Check failed: status.ok() (gpu_engine.cc:88)", "#00 libc.so (abort+164)", "#01 liblitertlm_jni.so (litert::lm::Run()+40)"),
            d.lines,
        )
    }

    // ---- the ANR dump ---------------------------------------------------------------------------------------------------

    private val anr = """
        Subject: Input dispatching timed out (Сбер Онлайн — перевод маме 5000 ₽ is not responding)
        ----- pid 1234 at 2026-12-08 00:57:10 -----
        Cmd line: com.phoneuse

        "main" prio=5 tid=1 Blocked
          | group="main" sCount=1 ucsCount=0 flags=1 obj=0x72f1 self=0xb4000
          | sysTid=1234 nice=-10 cgrp=top-app sched=0/0 handle=0x7f
          native: #00 pc 00000000000a1b2c  /apex/com.android.runtime/lib64/bionic/libc.so (syscall+28) (BuildId: 9f)
          at com.phoneuse.model.local.LocalModel.runtime(LocalModel.kt:61)
          - waiting to lock <0x0a1b2c3d> (a com.phoneuse.model.local.LocalModel) held by thread 23
          at com.phoneuse.ui.settings.LocalModelScreenKt.LocalModelScreen(LocalModelScreen.kt:79)
          at android.os.Looper.loop(Looper.java:288)

        "DefaultDispatcher-worker-3" daemon prio=5 tid=23 Native
          | group="main" sCount=1
          native: #00 pc 0000000000001234  /data/app/~~x/lib/arm64/liblitertlm_jni.so (litert::lm::Engine::Create()+12)
          at com.google.ai.edge.litertlm.Engine.initialize(Engine.kt:40)
          at com.phoneuse.model.local.LiteRtLmEngine${'$'}Companion.load(LiteRtLmEngine.kt:356)
    """.trimIndent()

    @Test fun anAnrGivesTheMainThreadItsLockAndTheThreadThatHoldsIt() {
        val d = CrashDigest.read(ExitReasons.ANR, anr.toByteArray())!!
        assertEquals("главный поток: Blocked", d.summary)
        assertEquals(
            listOf(
                "#00 libc.so (syscall+28)",
                "at com.phoneuse.model.local.LocalModel.runtime",
                "- waiting to lock (com.phoneuse.model.local.LocalModel) занят потоком 23",
                "at com.phoneuse.ui.settings.LocalModelScreenKt.LocalModelScreen",
                "at android.os.Looper.loop",
                "держит блокировку: «DefaultDispatcher-worker-3» Native",
                "  #00 liblitertlm_jni.so (litert::lm::Engine::Create()+12)",
                "  at com.google.ai.edge.litertlm.Engine.initialize",
                "  at com.phoneuse.model.local.LiteRtLmEngine\$Companion.load",
            ),
            d.lines,
        )
        val all = d.details().joinToString("\n")
        // The ANR's subject is a window title: never.
        for (secret in listOf("Сбер", "маме", "5000", "Input dispatching")) assertFalse(secret, all.contains(secret))
        assertNull(CrashDigest.read(ExitReasons.ANR, "no threads here".toByteArray()))
    }

    // ---- the journal, S6 ------------------------------------------------------------------------------------------------

    private fun record(reason: Int, bytes: ByteArray, status: Int) = ExitRecord(
        2_000, reason, status, ExitReasons.FOREGROUND, 1722 * 1024L, 1645 * 1024L, null, "com.phoneuse",
        trace = ExitReasons.traceHead(String(bytes, Charsets.ISO_8859_1)).ifEmpty { null }, digest = CrashDigest.read(reason, bytes),
    )

    @Test fun theJournalKeepsTheDigestAndItsLineNamesTheThreadAndTheFrame() {
        val native = ExitReasons.entry(record(ExitReasons.CRASH_NATIVE, tombstone(), 6), "app", "phone", TaskMark(1_000, "PHONE", "GPU"))
        assertTrue(native.stack, native.stack.contains("Сводка\n» сигнал SIGABRT (SI_TKILL) · поток «DefaultDispatch»\n» Abort message:"))
        assertEquals(CrashDigest.read(ExitReasons.CRASH_NATIVE, tombstone())!!.details(), native.stack.lines().filter { it.startsWith(CrashDigest.MARK) })
        val line = ExitReasons.journalLine(native.where, native.error, native.stack)
        // The head of a binary tombstone names no library here (its strings run into the next field): the digest's do.
        assertTrue(line, line.startsWith("Нативный сбой (библиотека C/C++) · во время задачи · мозг: на телефоне (GPU) · библиотека: liblitertlm_jni.so · SIGABRT · причина: F0000"))
        assertTrue(native.stack, native.stack.contains("Библиотека — liblitertlm_jni.so"))
        assertTrue(line, line.endsWith(" · сигнал SIGABRT (SI_TKILL) · поток «DefaultDispatch» · #01 liblitertlm_jni.so (absl::log_internal::LogMessage::Die()+40)"))

        val hung = ExitReasons.entry(record(ExitReasons.ANR, anr.toByteArray(), 0), "app", "phone", null)
        assertEquals(
            "Приложение не отвечало (ANR) · главный поток: Blocked · at com.phoneuse.model.local.LocalModel.runtime",
            ExitReasons.journalLine(hung.where, hung.error, hung.stack),
        )
        // A record of an older version (no digest) reads as before.
        val old = ExitReasons.entry(record(ExitReasons.ANR, ByteArray(0), 0).copy(trace = null, digest = null), "app", "phone", null)
        assertEquals("Приложение не отвечало (ANR)", ExitReasons.journalLine(old.where, old.error, old.stack))
    }

    @Test fun theSafeModeIsDueAfterACrashOnTheGpuWithoutVisionOnly() {
        fun due(mark: TaskMark?, reason: Int = ExitReasons.CRASH_NATIVE) =
            ExitReasons.safeModeDue(ExitReasons.plan(listOf(record(reason, ByteArray(0), 6).copy(at = 2_000)), 0, mark, interrupted = false))
        assertTrue(due(TaskMark(1_000, "PHONE", "GPU")))
        assertFalse(due(TaskMark(1_000, "PHONE", "GPU + vision")))
        assertFalse(due(TaskMark(1_000, "PHONE", "GPU", frame = ExitReasons.FRAME_NEXT)))
        assertFalse(due(TaskMark(1_000, "PHONE", "CPU")))
        assertFalse(due(TaskMark(1_000, "PHONE", null)))
        assertFalse(due(TaskMark(1_000, "CLOUD", "GPU")))
        assertFalse(due(TaskMark(1_000, "PHONE", "GPU"), ExitReasons.ANR))
        assertFalse(due(null))
    }
}

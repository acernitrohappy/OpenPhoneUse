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

/**
 * GOLOS K53 (realme RMX3851, 0.6.10: «CRASH_NATIVE · во время задачи · мозг: на телефоне (GPU + vision) · библиотека:
 * libc.so · SIGABRT»): the abort message of a native crash is kept only when it reads as the native code's own words,
 * cleaned of anything personal, and shown as «· причина: …»; a crash on a step with a picture of the screen says so
 * («· на шаге с картинкой») and gives its own verdict (vision off).
 */
class K53AbortMessageTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private val litert = "F0000 00:00:1765141234.567890   12345 litert_lm_gpu.cc:345] Check failed: status.ok() INTERNAL: " +
        "Failed to allocate the vision encoder's buffer"

    // ---- which abort messages are kept ---------------------------------------------------------------------------

    @Test fun nativeMessagesAreKept() {
        val kept = ExitReasons.abortText(litert)
        assertNotNull(kept)
        assertTrue(kept!!, kept.contains("litert_lm_gpu.cc:345] Check failed: status.ok() INTERNAL"))
        // The glog time stamp's long number is cut out (numbers of 7 digits or more).
        assertFalse(kept, kept.contains("1765141234"))
        for (m in listOf(
            "Check failed: x != nullptr",
            "CHECK(buffer) failed",
            "LOG(FATAL) in tflite::gpu::cl::Api",
            "external/litert/runtime/gpu_environment.cc:88: OpenCL error -5",
            "RESOURCE_EXHAUSTED: out of memory while allocating 512 MB",
            "INTERNAL: Failed to create the GLES context",
            "vulkan device lost",
            "'Status: UNAVAILABLE in libLiteRtGpuAccelerator.so'",
        )) assertNotNull(m, ExitReasons.abortText(m))
    }

    @Test fun userTextIsNeverKept() {
        // Cyrillic: the native code writes none, so it is the owner's text — not kept at all, even with native marks.
        assertNull(ExitReasons.abortText("Check failed: сообщение маме"))
        assertNull(ExitReasons.abortText("ПИН 4821, сообщение маме"))
        // Cyrillic as a tombstone is read (UTF-8 bytes one byte a character, ISO-8859-1).
        val bytes = String("Check failed: Привет".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        assertNull(ExitReasons.abortText(bytes))
        // No native mark at all: anything else (a title, a typed text) is not kept.
        assertNull(ExitReasons.abortText("Hello mom, call me back"))
        assertNull(ExitReasons.abortText("Bank transfer to John"))
        assertNull(ExitReasons.abortText(""))
    }

    @Test fun personalBitsAreCutOutOfAKeptMessage() {
        val kept = ExitReasons.abortText(
            "Check failed: upload to https://api.example.com/v1?token=abc123&user=7 by ivan.petrov@mail.ru, " +
                "call +7 916 123-45-67 or 8 800 555 35 35, id 123456789, gpu.cc:12",
        )!!
        assertFalse(kept, kept.contains("token="))
        assertFalse(kept, kept.contains("example.com"))
        assertFalse(kept, kept.contains("@"))
        assertFalse(kept, kept.contains("916"))
        assertFalse(kept, kept.contains("555"))
        assertFalse(kept, kept.contains("123456789"))
        assertTrue(kept, kept.startsWith("Check failed: upload to"))
        assertTrue(kept, kept.contains("gpu.cc:12"))
        // Short numbers (a line, a size, an error code) stay.
        assertEquals("Check failed: size 4096 != 512 (gpu.cc:77)", ExitReasons.abortText("Check failed: size 4096 != 512 (gpu.cc:77)"))
    }

    @Test fun aKeptMessageIsCutTo240() {
        val kept = ExitReasons.abortText("Check failed: " + "x".repeat(1000))!!
        assertEquals(ExitReasons.MAX_ABORT, kept.length)
        assertTrue(kept.endsWith("…"))
    }

    // ---- the trace head ------------------------------------------------------------------------------------------

    @Test fun aTextTombstoneKeepsALiteRtCheckFailed() {
        val tombstone = """
            signal 6 (SIGABRT), code -1 (SI_QUEUE), fault addr --------
            Abort message: '$litert'
            backtrace:
                  #00 pc 000000000005c1d4  /apex/com.android.runtime/lib64/bionic/libc.so (abort+164) (BuildId: aa)
                  #01 pc 00000000001a2b3c  /data/app/x/base.apk!liblitertlm_jni.so (offset 0x4000) (litert::lm::Vision::Encode()+80)
        """.trimIndent()
        val head = ExitReasons.traceHead(tombstone)
        val first = head.lines().first()
        assertTrue(first, first.startsWith(ExitReasons.ABORT_LABEL + " "))
        assertTrue(first, first.contains("Check failed: status.ok()"))
        assertTrue(head.lines().contains("signal SIGABRT"))
        assertTrue(head.lines().contains("#01 liblitertlm_jni.so (litert::lm::Vision::Encode()+80)"))
        assertEquals(ExitReasons.abortText(litert), ExitReasons.abortOf(head))
    }

    @Test fun aTextTombstoneDropsAnAbortMessageWithUserText() {
        for (secret in listOf("Check failed: ПИН 4821, сообщение маме", "send to ivan@mail.ru", "+7 916 123-45-67")) {
            val head = ExitReasons.traceHead("signal 6 (SIGABRT)\nAbort message: '$secret'\n    #00 pc 0000000000001000  /system/lib64/libc.so (abort+4)")
            assertNull(head, ExitReasons.abortOf(head))
            assertFalse(head, head.contains("ПИН") || head.contains("4821") || head.contains("ivan") || head.contains("916"))
            assertEquals(listOf("signal SIGABRT", "#00 libc.so (abort+4)"), head.lines())
        }
    }

    @Test fun aBinaryTombstoneKeepsTheBareCheckFailedString() {
        // Android 12+: a protobuf record. Its abort message is a bare string after a tag byte ('r') and a length byte.
        val binary = "\u0008\u0006\u0012\u0007SIGABRT\u0018\u0000r\u0074${litert}\u007a\u0002\u0001/apex/com.android.runtime/lib64/bionic/libc.so\u0000" +
            "\u0003/data/app/x/lib/arm64/liblitertlm_jni.so\u0002"
        val head = ExitReasons.traceHead(binary)
        // The next field's tag byte may stick to the end (a printable byte); the message itself is whole.
        val kept = ExitReasons.abortOf(head)!!
        assertTrue(kept, kept.startsWith(ExitReasons.abortText(litert)!!))
        assertTrue(kept, kept.length <= ExitReasons.abortText(litert)!!.length + 1)
        assertTrue(head.lines().contains("signal SIGABRT"))
        assertTrue(head.lines().contains("liblitertlm_jni.so"))
        // A binary string with Cyrillic next to the mark is not kept, nor any part of it.
        val ru = String("\u0012\u0007SIGABRT\u0000r\u0030Check failed: Привет мама\u0001".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        assertNull(ExitReasons.abortOf(ExitReasons.traceHead(ru)))
    }

    // ---- the journal's line and the S6 line ----------------------------------------------------------------------

    private fun nativeRecord(trace: String?) = ExitRecord(
        at = 1_000, reason = ExitReasons.CRASH_NATIVE, status = 6, importance = ExitReasons.FOREGROUND, pssKb = 1_531_000, rssKb = 1_600_000,
        description = null, process = "com.phoneuse", trace = trace,
    )

    @Test fun theJournalLineShowsTheCause() {
        val trace = ExitReasons.traceHead(
            "signal 6 (SIGABRT)\nAbort message: '$litert'\n    #00 pc 000000000005c1d4  /apex/com.android.runtime/lib64/bionic/libc.so (abort+164)",
        )
        val task = TaskMark(500, "PHONE", "GPU + vision", ExitReasons.FRAME_FIRST)
        val e = ExitReasons.entry(nativeRecord(trace), "0.6.11 (611)", "realme RMX3851", task)
        val line = ExitReasons.journalLine(e.where, e.error, e.stack)
        assertTrue(line, line.contains("во время задачи · мозг: на телефоне (GPU + vision) · на шаге с картинкой"))
        assertTrue(line, line.contains("библиотека: libc.so · SIGABRT · причина: F0000 00:00:…"))
        assertTrue(line, line.contains("litert_lm_gpu.cc:345] Check failed: status.ok() INTERNAL"))
        // The library is read from the frames, not from the abort message's words.
        assertTrue(e.stack, e.stack.contains("Картинка — vision: первый кадр"))
        assertTrue(e.stack, e.stack.contains("Библиотека — libc.so"))
        // Without an abort message the line is as before K53.
        val old = ExitReasons.entry(nativeRecord("signal SIGSEGV\n#00 libart.so").copy(status = 11), "a", "d", TaskMark(500, "PHONE", "GPU + vision"))
        val oldLine = ExitReasons.journalLine(old.where, old.error, old.stack)
        assertFalse(oldLine, oldLine.contains("причина"))
        assertFalse(oldLine, oldLine.contains("картинк"))
        assertTrue(oldLine, oldLine.endsWith("библиотека: libart.so · SIGSEGV"))
    }

    @Test fun theCrashJournalsLastLineShowsTheCause() {
        val trace = ExitReasons.traceHead("signal 6 (SIGABRT)\nAbort message: 'Check failed: gpu buffer (gpu.cc:9)'\n    #00 pc 0000000000001000  /system/lib64/libc.so (abort+4)")
        val e = ExitReasons.entry(nativeRecord(trace), "a", "d", TaskMark(500, "PHONE", "GPU + vision"))
        val last = CrashText.last(e)
        assertTrue(last, last.contains("· причина: Check failed: gpu buffer (gpu.cc:9)"))
    }

    // ---- the task mark's frame and the verdict -------------------------------------------------------------------

    @Test fun theFrameRoundTripsThroughTheMarkFile() {
        val mark = TaskMark(42, "PHONE", "GPU + vision", ExitReasons.FRAME_FIRST)
        assertEquals(mark, AppExits.parseMark(AppExits.format(mark)))
        assertEquals(TaskMark(42, "PHONE", "GPU + vision"), AppExits.parseMark(AppExits.format(mark.copy(frame = null))))
        // A mark of 0.6.11 (three lines) reads with no frame.
        assertEquals(TaskMark(7, "PHONE", "GPU"), AppExits.parseMark("7\nPHONE\nGPU"))
        assertEquals(ExitReasons.FRAME_FIRST, ExitReasons.frame(proven = false))
        assertEquals(ExitReasons.FRAME_NEXT, ExitReasons.frame(proven = true))
        assertEquals("vision: первый кадр", ExitReasons.frameText(ExitReasons.FRAME_FIRST))
        assertEquals("vision: кадр", ExitReasons.frameText(ExitReasons.FRAME_NEXT))
    }

    @Test fun aNativeCrashOnAPictureIsItsOwnVerdict() {
        val crash = nativeRecord(null)
        fun verdict(m: TaskMark) = ExitReasons.engineVerdict(listOf(crash to m))
        assertEquals(EngineVerdict.IMAGE_CRASH, verdict(TaskMark(1, "PHONE", "GPU + vision", ExitReasons.FRAME_FIRST)))
        assertEquals(EngineVerdict.IMAGE_CRASH, verdict(TaskMark(1, "PHONE", "GPU + vision", ExitReasons.FRAME_NEXT)))
        // Without the frame: as K51/K52.
        assertEquals(EngineVerdict.GPU_CRASH, verdict(TaskMark(1, "PHONE", "GPU + vision")))
        assertEquals(EngineVerdict.CPU_CRASH, verdict(TaskMark(1, "PHONE", "CPU")))
        // Not a native crash, or not the phone's model: nothing.
        assertEquals(EngineVerdict.NONE, ExitReasons.engineVerdict(listOf(crash.copy(reason = ExitReasons.LOW_MEMORY) to TaskMark(1, "PHONE", "GPU + vision", ExitReasons.FRAME_FIRST))))
        assertEquals(EngineVerdict.NONE, verdict(TaskMark(1, "CLOUD", "GPU + vision", ExitReasons.FRAME_FIRST)))
        // The words of a mark on another brain never speak of a picture.
        assertFalse(ExitReasons.taskText(TaskMark(1, "CLOUD", null, ExitReasons.FRAME_FIRST)).contains("картинк"))
    }
}

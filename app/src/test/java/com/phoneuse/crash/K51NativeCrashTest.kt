package com.phoneuse.crash

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.local.Accelerator
import com.phoneuse.model.local.LocalAccel
import com.phoneuse.model.local.LocalModelFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

/**
 * GOLOS K51 (realme GT 6, Android 16, Gemma 4 E4B on the GPU: three native crashes during local tasks): the journal
 * names the library and the task with its brain and engine, and the next load after a native crash on the GPU goes
 * to the CPU without vision, told once; never for a crash outside a task, in the cloud, or on the CPU.
 */
class K51NativeCrashTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private fun rec(at: Long, reason: Int, status: Int = 11, trace: String? = null) =
        ExitRecord(at, reason, status, ExitReasons.FOREGROUND, 1722 * 1024L, 1645 * 1024L, null, "com.phoneuse", trace)

    private val gpuTrace = "signal SIGSEGV\n#00 libLiteRtClGlAccelerator.so (litert::ml_drift::Run+44)\n#01 liblitertlm_jni.so\n#02 libc.so (__pthread_start(void*)+204)"

    // ---- (а) the next load goes to the CPU ------------------------------------------------------------------------

    @Test fun aNativeCrashInALocalTaskOnTheGpuMovesTheNextLoadToTheCpu() {
        val mark = TaskMark(1_000, "PHONE", "GPU + vision")
        val plan = ExitReasons.plan(listOf(rec(2_000, ExitReasons.CRASH_NATIVE)), 0, mark, interrupted = true)
        assertSame(mark, plan.single().second)
        assertEquals(EngineVerdict.TO_CPU, ExitReasons.engineVerdict(plan))
        // The vision part runs on the GPU too: a crash with it is the GPU's.
        val vision = ExitReasons.plan(listOf(rec(2_000, ExitReasons.CRASH_NATIVE)), 0, TaskMark(1_000, "PHONE", "CPU + vision"), false)
        assertEquals(EngineVerdict.TO_CPU, ExitReasons.engineVerdict(vision))

        val before = LocalAccel.State()
        assertEquals(LocalAccel.Attempt(gpu = true, vision = true), LocalAccel.attempts(before).first())
        val after = LocalAccel.after(before, EngineVerdict.TO_CPU)
        assertTrue(after.fallback)
        assertEquals(Accelerator.AUTO, after.choice)
        assertEquals(LocalAccel.Notice.TO_CPU, after.notice)
        assertEquals(listOf(LocalAccel.Attempt(gpu = false, vision = false)), LocalAccel.attempts(after))
        assertTrue(LocalAccel.onCpu(after))
        assertEquals(
            "Модель на телефоне упала в режиме GPU — переключил на процессор. Вернуть GPU можно в настройках.",
            LocalAccel.noticeText(LocalAccel.Notice.TO_CPU),
        )
        // A second report of the same kind does not tell again; the owner's choice starts over.
        assertEquals(after, LocalAccel.after(after, EngineVerdict.TO_CPU))
        val chosen = LocalAccel.chosen(after, Accelerator.AUTO)
        assertFalse(chosen.fallback)
        assertNull(chosen.notice)
        assertEquals("CPU", LocalAccel.Attempt(gpu = false, vision = false).label)
    }

    @Test fun theProtectionIsKeptInTheModelsPropertiesAndToldOnce() {
        val dir = Files.createTempDirectory("k51").toFile().apply { deleteOnExit() }
        val files = LocalModelFiles(dir)
        assertEquals(Accelerator.AUTO, files.accel().choice)
        files.saveAccel(LocalAccel.after(files.accel(), EngineVerdict.TO_CPU))
        val again = LocalModelFiles(dir)
        assertTrue(again.accel().fallback)
        assertTrue(again.gpu) // the choice stays «Авто»; only the protection holds the CPU
        assertEquals(LocalAccel.Notice.TO_CPU, again.takeNotice())
        assertNull(again.takeNotice())
        assertTrue(again.accel().fallback)
        again.setAccelerator(Accelerator.GPU)
        assertEquals(LocalAccel.State(Accelerator.GPU), again.accel())
        // An older version's "gpu=false" is «CPU».
        val old = Files.createTempDirectory("k51old").toFile().apply { deleteOnExit() }
        java.io.File(old, "model.properties").writeText("gpu=false\n")
        assertEquals(Accelerator.CPU, LocalModelFiles(old).accel().choice)
        assertEquals(listOf(LocalAccel.Attempt(gpu = false, vision = false)), LocalAccel.attempts(LocalModelFiles(old).accel()))
    }

    // ---- (б) no switch outside a task, in another brain or on the CPU -------------------------------------------

    @Test fun noSwitchForACrashOutsideATaskInTheCloudOrOnTheCpu() {
        val crash = listOf(rec(2_000, ExitReasons.CRASH_NATIVE))
        // Outside a task (no mark, no interrupted request).
        assertEquals(EngineVerdict.NONE, ExitReasons.engineVerdict(ExitReasons.plan(crash, 0, null, interrupted = false)))
        // An interrupted request of an older version: the brain is unknown.
        assertEquals(EngineVerdict.NONE, ExitReasons.engineVerdict(ExitReasons.plan(crash, 0, null, interrupted = true)))
        // The task ran in the cloud, or the engine is not known (it never loaded).
        assertEquals(EngineVerdict.NONE, ExitReasons.engineVerdict(ExitReasons.plan(crash, 0, TaskMark(1_000, "CLOUD", "GPU"), false)))
        assertEquals(EngineVerdict.NONE, ExitReasons.engineVerdict(ExitReasons.plan(crash, 0, TaskMark(1_000, "PHONE", null), false)))
        // Another reason than a native crash.
        val low = listOf(rec(2_000, ExitReasons.LOW_MEMORY))
        assertEquals(EngineVerdict.NONE, ExitReasons.engineVerdict(ExitReasons.plan(low, 0, TaskMark(1_000, "PHONE", "GPU + vision"), false)))
        // On the CPU: no switch, a count; the second one suggests the hybrid brain, never the cloud by itself.
        val cpu = ExitReasons.engineVerdict(ExitReasons.plan(crash, 0, TaskMark(1_000, "PHONE", "CPU"), false))
        assertEquals(EngineVerdict.CPU_CRASH, cpu)
        val state = LocalAccel.State(Accelerator.CPU)
        val one = LocalAccel.after(state, cpu)
        assertEquals(LocalAccel.attempts(state), LocalAccel.attempts(one))
        assertEquals(1, one.cpuCrashes)
        assertNull(one.notice)
        val two = LocalAccel.after(one, cpu)
        assertEquals(LocalAccel.Notice.HYBRID, two.notice)
        assertEquals(Accelerator.CPU, two.choice)
        assertTrue(LocalAccel.noticeText(LocalAccel.Notice.HYBRID).contains("«Авто (гибрид)»"))
        assertTrue(LocalAccel.noticeText(LocalAccel.Notice.HYBRID).contains("только с вашего разрешения"))
        // A forced «GPU» stays as the owner set it.
        val forced = LocalAccel.State(Accelerator.GPU)
        assertEquals(forced, LocalAccel.after(forced, EngineVerdict.TO_CPU))
        assertEquals(LocalAccel.State(), LocalAccel.after(LocalAccel.State(), EngineVerdict.NONE))
    }

    @Test fun aMarkWaitsForAnEndTheSystemListsLater() {
        // The process was restarted at once: its native crash was not listed yet, so the mark was not used.
        val mark = TaskMark(1_000, "PHONE", "GPU + vision")
        val early = ExitReasons.plan(emptyList(), 0, listOf(mark), interrupted = false)
        assertEquals(listOf(mark), ExitReasons.unused(early, listOf(mark)))
        // At the next start the end is there: the kept mark goes on it.
        val later = ExitReasons.plan(listOf(rec(2_000, ExitReasons.CRASH_NATIVE)), 0, listOf(mark), interrupted = false)
        assertSame(mark, later.single().second)
        assertTrue(ExitReasons.unused(later, listOf(mark)).isEmpty())
        // An end after a later task started belongs to that task, and the user's own closing takes no mark.
        val next = TaskMark(5_000, "CLOUD")
        val two = ExitReasons.plan(
            listOf(rec(4_000, ExitReasons.USER_REQUESTED), rec(6_000, ExitReasons.CRASH_NATIVE)), 0, listOf(mark, next), interrupted = false,
        )
        assertEquals(listOf<TaskMark?>(next), two.map { it.second })
        assertEquals(listOf(mark), ExitReasons.unused(two, listOf(mark, next)))
        // The mark file keeps the engine.
        assertEquals(mark, AppExits.parseMark(AppExits.format(mark)))
        assertEquals(TaskMark(7, "PHONE"), AppExits.parseMark("7\nPHONE"))
        assertNull(AppExits.parseMark("x"))
    }

    // ---- (в) the journal and S6 show the library and the task ---------------------------------------------------

    @Test fun theJournalNamesTheLibraryAndTheTaskWithItsEngine() {
        val e = ExitReasons.entry(rec(2_000, ExitReasons.CRASH_NATIVE, trace = gpuTrace), "0.6.8 (68)", "realme RMX3851", TaskMark(1_000, "PHONE", "GPU"))
        assertEquals("Нативный сбой (библиотека C/C++) · во время задачи · мозг: на телефоне (GPU)", e.error)
        assertTrue(e.stack, e.stack.contains("Библиотека — libLiteRtClGlAccelerator.so"))
        val line = ExitReasons.journalLine(e.where, e.error, e.stack)
        assertEquals(
            "Нативный сбой (библиотека C/C++) · во время задачи · мозг: на телефоне (GPU) · библиотека: libLiteRtClGlAccelerator.so · SIGSEGV",
            line,
        )
        assertTrue(CrashText.last(CrashJournal.parse(CrashJournal.format(e))).contains("библиотека: libLiteRtClGlAccelerator.so"))
        // No trace on Android 16: said honestly, with the signal from the status.
        val bare = ExitReasons.entry(rec(3_000, ExitReasons.CRASH_NATIVE), "a", "d", null)
        assertTrue(bare.stack, bare.stack.contains("Трасса — трасса недоступна"))
        assertEquals("Нативный сбой (библиотека C/C++) · трасса недоступна · SIGSEGV", ExitReasons.journalLine(bare.where, bare.error, bare.stack))
        // Other records keep their own words.
        val low = ExitReasons.entry(rec(4_000, ExitReasons.LOW_MEMORY), "a", "d", null)
        assertEquals(low.error, ExitReasons.journalLine(low.where, low.error, low.stack))
    }

    @Test fun theLibraryIsTheModelsOrTheDriversFirst() {
        assertEquals("liblitertlm_jni.so", ExitReasons.library("#00 libc.so (abort+1)\n#01 liblitertlm_jni.so (x)"))
        assertEquals("libGLES_mali.so", ExitReasons.library("#00 libGLES_mali.so\n#01 liblitertlm_jni.so"))
        assertEquals("libfoo.so", ExitReasons.library("#00 libc.so\n#01 libfoo.so"))
        assertEquals("libc.so", ExitReasons.library("#00 libc.so"))
        assertNull(ExitReasons.library("signal SIGSEGV"))
        assertNull(ExitReasons.library(null))
        // A binary tombstone: names only.
        assertEquals("libLiteRtClGlAccelerator.so", ExitReasons.library("\u0001SIGSEGV\u0002/data/app/x/lib/arm64/libLiteRtClGlAccelerator.so\u0003"))
    }
}

package com.phoneuse.model.local

import com.phoneuse.crash.EngineVerdict
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

/**
 * GOLOS K52 (realme RMX3851, Gemma 4 E4B: S5 took 11 s a step on the GPU and 99 s on the CPU, PSS 6 GB): the automatic
 * protection goes GPU → GPU without vision → a suggestion of «Авто (гибрид)», and never to the CPU by itself. The CPU
 * is only the owner's own choice, with its warning in Settings.
 */
class K52GpuPolicyTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private val gpuVision = LocalAccel.Attempt(gpu = true, vision = true)
    private val gpu = LocalAccel.Attempt(gpu = true, vision = false)

    /** Whether any try of [state] is the CPU. */
    private fun cpu(state: LocalAccel.State) = LocalAccel.attempts(state).any { !it.gpu }

    @Test fun autoTriesTheGpuWithAndWithoutVisionButNeverTheCpu() {
        assertEquals(listOf(gpuVision, gpu), LocalAccel.attempts(LocalAccel.State()))
        assertEquals(listOf(gpuVision, gpu), LocalAccel.attempts(LocalAccel.State(Accelerator.GPU)))
        assertFalse(cpu(LocalAccel.State()))
        assertFalse(cpu(LocalAccel.State(Accelerator.GPU)))
        // Only the owner's «CPU» loads on the processor.
        assertEquals(listOf(LocalAccel.Attempt(gpu = false, vision = false)), LocalAccel.attempts(LocalAccel.State(Accelerator.CPU)))
        assertTrue(LocalAccel.onCpu(LocalAccel.State(Accelerator.CPU)))
    }

    @Test fun gpuCrashThenGpuWithoutVisionThenTheHybridSuggestionAndNeverTheCpu() {
        val first = LocalAccel.after(LocalAccel.State(), EngineVerdict.GPU_CRASH)
        assertEquals(listOf(gpu), LocalAccel.attempts(first))
        assertEquals(LocalAccel.Notice.NO_VISION, first.notice)
        // The notice was told: the GPU without vision crashed too.
        val second = LocalAccel.after(first.copy(notice = null), EngineVerdict.GPU_CRASH)
        assertEquals(listOf(gpu), LocalAccel.attempts(second))
        assertEquals(LocalAccel.Notice.HYBRID, second.notice)
        assertEquals(Accelerator.AUTO, second.choice)
        val text = LocalAccel.noticeText(LocalAccel.Notice.HYBRID)
        assertTrue(text, text.contains("«Авто (гибрид)»") && text.contains("только с вашего разрешения") && text.contains("на процессор сам не переключаю"))
        // Further crashes: still the GPU without vision, the suggestion is not repeated.
        var s = second.copy(notice = null)
        repeat(5) {
            s = LocalAccel.after(s, EngineVerdict.GPU_CRASH)
            assertFalse(cpu(s))
            assertEquals(listOf(gpu), LocalAccel.attempts(s))
        }
        assertNull(s.notice)
        // A forced «GPU» keeps its tries after any crash, never the CPU either.
        val forced = LocalAccel.State(Accelerator.GPU)
        assertEquals(forced, LocalAccel.after(forced, EngineVerdict.GPU_CRASH))
        // Nothing of any verdict sequence ever reaches the CPU from «Авто» or «GPU».
        for (start in listOf(LocalAccel.State(), LocalAccel.State(Accelerator.GPU))) {
            var t = start
            for (v in listOf(EngineVerdict.GPU_CRASH, EngineVerdict.CPU_CRASH, EngineVerdict.GPU_CRASH, EngineVerdict.NONE, EngineVerdict.CPU_CRASH)) {
                t = LocalAccel.after(t, v)
                assertFalse("$start → $t", cpu(t))
            }
        }
    }

    @Test fun anOlderCpuFallbackNowMeansTheGpuWithoutVision() {
        // 0.6.9 kept «gpu_fallback=true» and «notice=TO_CPU» for the CPU: read now as the GPU without vision.
        val dir = Files.createTempDirectory("k52").toFile().apply { deleteOnExit() }
        java.io.File(dir, "model.properties").writeText("accelerator=AUTO\ngpu=true\ngpu_fallback=true\ncpu_crashes=0\nnotice=TO_CPU\n")
        val files = LocalModelFiles(dir)
        assertEquals(listOf(gpu), LocalAccel.attempts(files.accel()))
        assertEquals(LocalAccel.Notice.NO_VISION, files.takeNotice())
        // The count of crashes without vision is kept.
        files.saveAccel(LocalAccel.after(files.accel(), EngineVerdict.GPU_CRASH))
        assertEquals(1, LocalModelFiles(dir).accel().noVisionCrashes)
        assertEquals(LocalAccel.Notice.HYBRID, LocalModelFiles(dir).takeNotice())
    }

    @Test fun theCpuChoiceCarriesItsWarning() {
        assertEquals(
            "Очень медленно (~в 9 раз) и много памяти (до 6 ГБ); телефон может закрывать другие приложения.",
            LocalAccel.cpuWarning,
        )
        assertTrue(LocalAccel.stateText(LocalAccel.State(Accelerator.CPU)).contains(LocalAccel.cpuWarning))
        assertFalse(LocalAccel.stateText(LocalAccel.State()).contains(LocalAccel.cpuWarning))
        assertTrue(LocalAccel.stateText(LocalAccel.State()).contains("на процессор сам не переходит"))
        assertEquals("Авто (GPU без vision после сбоя)", LocalAccel.settingText(LocalAccel.State(fallback = true)))
        assertEquals("GPU", LocalAccel.Attempt(gpu = true, vision = false).label)
    }
}

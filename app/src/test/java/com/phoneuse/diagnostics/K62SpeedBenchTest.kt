package com.phoneuse.diagnostics

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.screen.TreeCompressor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K62, «S8 Скорость»: the code way of the sandbox task and the comparison's report. */
class K62SpeedBenchTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    private suspend fun screenOf(device: SandboxDevice): String = "# Screen\n" + TreeCompressor.compress(device.snapshot()).text

    @Test fun theCodeFindsItsWayThroughTheSandbox() = runBlocking {
        val device = SandboxDevice()
        assertEquals("get_screen", SandboxScript.next(null).first)
        // Settings → «О телефоне» → «Версия Android» → finish with the version read off the screen.
        var calls = 0
        var last: Pair<String, String>
        while (true) {
            last = SandboxScript.next(screenOf(device))
            calls++
            if (last.first != "tap") break
            val index = Regex("\\d+").find(last.second)!!.value.toInt()
            val node = TreeCompressor.compress(device.snapshot()).elements.getValue(index)
            device.click(node, long = false)
            assertTrue(calls < 5)
        }
        assertEquals("finish", last.first)
        assertTrue(last.second.contains("Версия Android: ${ModelSandbox.ANSWER}"))
        assertEquals(3, calls)
        assertEquals(listOf(SandboxDevice.MAIN, SandboxDevice.ABOUT, SandboxDevice.VERSION), device.visited)
    }

    @Test fun onGolosOwnScreenTheCodeOpensTheApp() {
        assertEquals("open_app", SandboxScript.next("# Screen\n(GOLOS)").first)
        assertNull(SandboxScript.latestScreen(listOf(InputItem.UserText("task"))))
        assertEquals("# Screen\nB", SandboxScript.latestScreen(listOf(InputItem.FunctionOutput("1", "# Screen\nA"), InputItem.UserText("# Screen\nB"))))
    }

    @Test fun theReportComparesTheWays() {
        // K69: S8's report is the table of every way (K69SpeedWaysTest); the code and the model's way, and the probe.
        val code = SpeedBench.Run(ms = 400, modelMs = 0, steps = 4, modelCalls = 0, ok = true)
        val model = SpeedBench.Run(ms = 60_000, modelMs = 54_000, steps = 6, modelCalls = 6, ok = true, prefills = 5, reused = 0)
        val probe = SpeedBench.Probe(ttftMs = 2_000, totalMs = 4_000, outChars = 60, outText = "Сегодня солнечно и тепло, ветра почти нет, дождя не будет.")
        val entries = listOf(SpeedBench.Entry(SpeedBench.Way.MODEL, model), SpeedBench.Entry(SpeedBench.Way.CODE, code))
        val text = SpeedBench.text(entries, probe, reuse = false, short = false)
        assertTrue(text, text.contains("(б) код без модели: 0,4 с · шагов 4 · обращений к модели 0"))
        assertTrue(text, text.contains("(а) модель на каждом шаге: 60,0 с · шагов 6 · обращений к модели 6 · полных prefill 5"))
        assertTrue(text, text.contains("первый токен 2,0 с"))
        assertTrue(text, text.contains("токенов/с"))
        assertTrue(probe.tokensPerSecond!! > 0)
        val none = SpeedBench.text(listOf(SpeedBench.Entry(SpeedBench.Way.MODEL, null, "на телефоне нет модели"), SpeedBench.Entry(SpeedBench.Way.CODE, code)), null, reuse = false, short = false)
        assertTrue(none.contains("пропущено — на телефоне нет модели"))
        assertFalse(none.contains("первый токен"))
        assertNull(SpeedBench.Probe(null, 1_000, 10).tokensPerSecond)
    }
}

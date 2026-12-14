package com.phoneuse.diagnostics

import com.phoneuse.agent.GlobalAction
import com.phoneuse.agent.ObserveGuard
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelTurn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang

/**
 * GOLOS K54, «S5 со старта ГОЛОС»: the sandbox phone starts with GOLOS's own chat in front (no app in the tree, as a task
 * typed in the app sees it); only opening the sandbox app leaves it. The report says whether the model opened the app
 * and whether the loop guard stopped it.
 */
class K54SandboxOwnStartTest {
    // The texts below are checked in English (the app's default language may be Russian).
    private val before = Lang.current

    @Before fun english() {
        Lang.choose(AppLanguage.ENGLISH)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    @Test fun theSandboxStartsOnGolosOwnScreenUntilTheAppIsOpened() = runBlocking {
        val device = SandboxDevice(startsOnOwnApp = true)
        val first = device.snapshot()
        assertNull(first.packageName)
        assertTrue(first.ownAppInFront)
        assertTrue(first.roots.isEmpty())
        // Back, Home and taps on GOLOS's screen do not open the sandbox app.
        device.globalAction(GlobalAction.BACK)
        device.globalAction(GlobalAction.HOME)
        device.tap(500, 500)
        assertTrue(device.snapshot().ownAppInFront)
        assertFalse(device.openedFromOwnApp)
        assertEquals(2, device.ownAppReads)
        // Another app than the sandbox's is not there.
        assertFalse(device.launchApp("com.android.settings", false))
        assertTrue(device.onOwnApp)
        // open_app «Настройки» (the sandbox's package) shows its main screen.
        assertTrue(device.launchApp(SandboxDevice.PACKAGE, false))
        assertTrue(device.openedFromOwnApp)
        assertFalse(device.onOwnApp)
        val main = device.snapshot()
        assertEquals(SandboxDevice.PACKAGE, main.packageName)
        assertFalse(main.ownAppInFront)
        assertTrue(main.roots.first().children.any { it.text == "О телефоне" })
        assertEquals(2, device.ownAppReads)
    }

    @Test fun theUsualSandboxStillStartsInItsApp() = runBlocking {
        val device = SandboxDevice()
        assertFalse(device.onOwnApp)
        assertEquals(SandboxDevice.PACKAGE, device.snapshot().packageName)
        assertEquals(0, device.ownAppReads)
    }

    private fun step(reply: ModelSandbox.Reply) = ModelSandbox.Step(1000, 500, empty = false, reply = reply, tools = 9, prompt = ModelSandbox.Prompt.LOCAL_AGENT)

    private fun outcome(answer: String?, failure: String?, steps: Int = 5, actions: Int = 4) = ModelSandbox.Outcome(
        List(steps) { step(ModelSandbox.Reply.ACTION) }, answer, failure, false, actions, 4096, 900, 700,
    )

    @Test fun theReportSaysTheModelOpenedTheAppAndReachedTheAnswer() {
        val r = ModelSandbox.ownStartResult(outcome("Версия Android 14", null), 5000, ModelSandbox.OwnStart(opened = true, reads = 1))
        assertEquals(CheckMark.OK, r.mark)
        assertTrue(r.lines.first().text.contains("Lucirion Voice's own screen"))
        assertTrue(r.lines.any { it.mark == CheckMark.OK && it.text.contains("open_app") && it.text.contains("1 reads") })
        assertTrue(r.lines.none { it.text.contains("loop guard") })
    }

    @Test fun theReportShowsTheLoopGuardStoppingAModelThatKeptReading() {
        val looping = outcome(null, ObserveGuard.stopNote(false), steps = ObserveGuard.STOP_AT, actions = 0)
        val r = ModelSandbox.ownStartResult(looping, 60_000, ModelSandbox.OwnStart(opened = false, reads = ObserveGuard.STOP_AT))
        assertEquals(CheckMark.WARN, r.mark)
        assertTrue(r.lines.any { it.mark == CheckMark.WARN && it.text.contains("did not open the app") && it.text.contains("${ObserveGuard.STOP_AT} times") })
        assertTrue(r.lines.any { it.mark == CheckMark.WARN && it.text.contains("loop guard") && it.text.contains("${ObserveGuard.STOP_AT}") })
        // Opened, then kept reading (PARTIAL: the note is in the answer).
        val partial = ModelSandbox.ownStartResult(outcome(ObserveGuard.stopNote(true), null), 60_000, ModelSandbox.OwnStart(opened = true, reads = 1))
        assertTrue(partial.lines.any { it.text.contains("loop guard") })
        assertEquals(CheckMark.WARN, partial.mark)
    }

    @Test fun bothRunsAreOneScenarioS5() {
        val main = ModelSandbox.result(outcome("Версия Android 14", null), 4000)
        val own = ModelSandbox.ownStartResult(outcome(null, ObserveGuard.stopNote(false), actions = 0), 6000, ModelSandbox.OwnStart(false, 6))
        val both = ModelSandbox.merge(main, own)
        assertEquals(Scenario.MODEL, both.scenario)
        assertEquals(10_000, both.ms)
        assertEquals(CheckMark.WARN, both.mark)
        assertEquals(main.lines, both.lines.take(main.lines.size))
        assertTrue(both.lines[main.lines.size].text.contains("from Lucirion Voice's screen"))
        assertEquals(own.lines, both.lines.drop(main.lines.size + 1))
    }

    @Test fun aReplyKindIsStillOnlyItsKind() {
        // The own-start run is measured as the usual one (K51): open_app is an action on the screen.
        val turn = ModelTurn(null, listOf(InputItem.FunctionCall("c", "open_app", """{"name":"Настройки"}""")), null)
        assertEquals(ModelSandbox.Reply.ACTION, ModelSandbox.reply(turn))
    }
}

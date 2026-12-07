package com.phoneuse.agent

import com.phoneuse.diagnostics.SandboxDevice
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers with [turns] in order (then an empty reply) and keeps each request's input. */
private class K54Model(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        inputs += input.toList()
        return queue.removeFirstOrNull() ?: ModelTurn("", emptyList(), null)
    }
}

/**
 * GOLOS K54 (D8) in the loop: a model that only reads the screen gets a hint on the third look at an unchanged screen and
 * is stopped at the sixth ([ObserveGuard], every brain), with an honest FAILED (or PARTIAL) and the fault the hybrid
 * brain offers the cloud for; an action or a changed screen starts the count again. The S5 sandbox from GOLOS's own
 * screen: open_app, then the answer; or the guard's stop.
 */
class K54LoopGuardRunTest {
    private var seq = 0
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(InputItem.FunctionCall("k54-${seq++}", name, args)), null)

    private fun row(text: String, i: Int) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(0, 100 + i * 120, 1080, 200 + i * 120), clickable = true,
    )

    private fun screen(pkg: String, vararg labels: String) = ScreenSnapshot(pkg, 1080, 2400, labels.mapIndexed { i, t -> row(t, i) })

    private val clock = UiNode(7, listOf(0), "android.widget.TextView", "12:31", null, null, null, Bounds(0, 0, 200, 80))

    /** GOLOS's own chat in front (the owner's start in D8). */
    private val own = ScreenSnapshot(null, 1080, 2400, listOf(clock), systemWindowIds = setOf(7), ownAppInFront = true)

    private val settings = screen("com.android.settings", "Сеть и интернет", "Батарея", "О телефоне")

    /** GOLOS's chat until an app was opened, then [opened]. */
    private fun device(opened: ScreenSnapshot = settings): FakeDeviceController {
        val dev = FakeDeviceController(listOf(own))
        dev.apps = listOf(AppInfo("com.android.settings", "Настройки"))
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("launchApp(") }) opened else own }
        return dev
    }

    private fun loop(model: ModelClient, ex: ToolExecutor) = AgentLoop(model, ex, SteeringQueue(), checkResults = false)

    private val task = "Открой настройки и найди сведения о телефоне"

    private fun outputs(input: List<InputItem>) = input.filterIsInstance<InputItem.FunctionOutput>().map { it.output }

    @Test fun aModelThatOnlyReadsGolosOwnScreenIsStoppedAtTheSixthLook() = runTest {
        val model = K54Model(List(30) { turn("get_screen") })
        val dev = device()
        val l = loop(model, ToolExecutor(dev, FakeUserGate()))
        val done = l.run(emptyList(), task, observeFirst = false).toList().last() as AgentEvent.Finished
        // Six model steps (six looks), far below the step limit; nothing was done: FAILED with the honest note.
        assertEquals(ObserveGuard.STOP_AT, model.inputs.size)
        assertTrue(model.inputs.size < AgentLimits.MAX_STEPS)
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals(ObserveGuard.stopNote(false), done.note)
        assertEquals(ModelFault.OBSERVE_LOOP, l.fault)
        // What the model was told: GOLOS's own screen and the way out; the hint from the third look on.
        val seen = outputs(model.inputs.last())
        assertEquals(ObserveGuard.STOP_AT - 1, seen.size)
        assertTrue(seen.last(), seen.last().contains(ToolExecutor.OWN_APP))
        assertFalse(seen[0].contains(ObserveGuard.HINT))
        assertFalse(seen[1].contains(ObserveGuard.HINT))
        for (i in 2 until seen.size) assertTrue(seen[i], seen[i].contains(ObserveGuard.HINT))
        assertTrue(seen.none { it.contains("12:31") || it.contains("app: null") })
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("launchApp(") || it.startsWith("tap(") })
    }

    @Test fun anActionInBetweenStartsTheCountAgain() = runTest {
        val model = K54Model(
            listOf(turn("get_screen"), turn("get_screen"), turn("open_app", """{"name":"Настройки"}""")) +
                List(5) { turn("get_screen") } + turn("finish", """{"summary":"Сведения о телефоне — в «О телефоне»."}"""),
        )
        val l = loop(model, ToolExecutor(device(), FakeUserGate()))
        val done = l.run(emptyList(), task, observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertNull(l.fault)
        // Two looks, the action, then five looks: the hint again from the third, never the stop.
        val seen = outputs(model.inputs.last())
        assertEquals(8, seen.size)
        assertTrue(seen.take(3).none { it.contains(ObserveGuard.HINT) })
        assertEquals(listOf(false, false, true, true, true), seen.drop(3).map { it.contains(ObserveGuard.HINT) })
    }

    @Test fun aScreenThatChangesBetweenLooksIsNotARepeat() = runTest {
        var reads = 0
        val dev = FakeDeviceController(listOf(settings))
        // Every read finds a new text (letters: digits do not count as a change, see ScreenJournal.fingerprint).
        dev.snapshotHook = { screen("com.android.settings", "Загрузка " + "а".repeat(++reads)) }
        val model = K54Model(List(8) { turn("get_screen") } + turn("finish", """{"summary":"Готово."}"""))
        val l = loop(model, ToolExecutor(dev, FakeUserGate()))
        val done = l.run(emptyList(), "Подожди, пока загрузится, и скажи, что на экране", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertNull(l.fault)
        assertTrue(outputs(model.inputs.last()).none { it.contains(ObserveGuard.HINT) })
    }

    @Test fun theStopIsPartialWhenSomethingWentThroughBefore() = runTest {
        val model = K54Model(listOf(turn("open_app", """{"name":"Настройки"}""")) + List(30) { turn("get_screen") })
        val l = loop(model, ToolExecutor(device(), FakeUserGate()))
        val done = l.run(emptyList(), task, observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(1 + ObserveGuard.STOP_AT, model.inputs.size)
        assertEquals(TaskStatus.PARTIAL, done.status)
        assertEquals(ObserveGuard.stopNote(true), done.note)
        assertEquals(ModelFault.OBSERVE_LOOP, l.fault)
    }

    // ---- S5 from GOLOS's own screen, on the sandbox ------------------------------------------------------------------

    private fun sandboxExecutor(device: SandboxDevice) = ToolExecutor(device, FakeUserGate(), null, trustUserAuthorized = false, screenshots = false)

    /** The element number of [label] on [screen] of the sandbox, as the model sees it. */
    private fun indexOf(screen: ScreenSnapshot, label: String): Int =
        TreeCompressor.compress(screen).labels.entries.first { it.value == label }.key

    @Test fun theSandboxFromGolosScreenIsReachedWithOpenAppAndThreeTaps() = runTest {
        val probe = SandboxDevice()
        val about = indexOf(probe.snapshot(), "О телефоне")
        val aboutRow = probe.snapshot().roots.first().children.first { it.text == "О телефоне" }
        probe.tap(aboutRow.bounds.centerX, aboutRow.bounds.centerY)
        val version = indexOf(probe.snapshot(), "Версия Android")
        val model = K54Model(
            listOf(
                turn("get_screen"),
                turn("open_app", """{"name":"Настройки"}"""),
                turn("tap", """{"index":$about}"""),
                turn("tap", """{"index":$version}"""),
                turn("finish", """{"summary":"Версия Android: 14."}"""),
            ),
        )
        val device = SandboxDevice(startsOnOwnApp = true)
        val l = loop(model, sandboxExecutor(device))
        val done = l.run(emptyList(), com.phoneuse.diagnostics.ModelSandbox.GOAL, observeFirst = false).toList().last() as AgentEvent.Finished
        assertTrue(com.phoneuse.diagnostics.ModelSandbox.rightAnswer(done.summary))
        assertTrue(device.openedFromOwnApp)
        assertTrue(outputs(model.inputs[1]).first().contains(ToolExecutor.OWN_APP))
        assertEquals(listOf(SandboxDevice.MAIN, SandboxDevice.ABOUT, SandboxDevice.VERSION), device.visited.distinct())
    }

    @Test fun aModelThatKeepsReadingGolosScreenInTheSandboxIsStoppedAtSixLooks() = runTest {
        val model = K54Model(List(30) { turn("get_screen") })
        val device = SandboxDevice(startsOnOwnApp = true)
        val l = loop(model, sandboxExecutor(device))
        val done = l.run(emptyList(), com.phoneuse.diagnostics.ModelSandbox.GOAL, observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(ObserveGuard.STOP_AT, model.inputs.size)
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals(ObserveGuard.stopNote(false), done.note)
        assertFalse(device.openedFromOwnApp)
        assertEquals(0, device.actions)
    }
}

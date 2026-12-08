package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers with [turns] in order (then words) and keeps each request's input. */
private class K54CompoundModel(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        inputs += input.toList()
        return queue.removeFirstOrNull() ?: ModelTurn("Ответ модели.", emptyList(), null)
    }
}

/**
 * GOLOS K54 (D8): «Открой X и …» typed in GOLOS. With quick commands on, the code opens X first (QuickPath.openFirst, the
 * same executor and checks as the quick «открой X»), then the model gets the rest with X on the screen, instead of
 * starting on GOLOS's own chat. An app that is not installed, a send, quick commands off: the model's route as before.
 * K56: the owner's own «… и найди сведения о телефоне» is now told at once, so «… и найди номер сборки» (a rest that is
 * no quick command) stands for it here.
 */
class K54CompoundRunTest {
    private var seq = 0
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(InputItem.FunctionCall("c54-${seq++}", name, args)), null)

    private fun row(text: String, i: Int) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(0, 100 + i * 120, 1080, 200 + i * 120), clickable = true,
    )

    private fun screen(pkg: String, vararg labels: String) = ScreenSnapshot(pkg, 1080, 2400, labels.mapIndexed { i, t -> row(t, i) })

    private val own = ScreenSnapshot(null, 1080, 2400, emptyList(), ownAppInFront = true)
    private val settings = screen("com.android.settings", "Сеть и интернет", "Батарея", "О телефоне")

    private fun device(opens: Boolean = true): FakeDeviceController {
        val dev = FakeDeviceController(listOf(own))
        dev.apps = listOf(AppInfo("com.android.settings", "Настройки"), AppInfo("org.telegram.messenger", "Telegram"))
        dev.snapshotHook = { if (opens && dev.calls.any { it.startsWith("launchApp(") }) settings else own }
        return dev
    }

    private fun loop(model: ModelClient, dev: FakeDeviceController, quick: Boolean = true) =
        AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue(), checkResults = false, quickCommands = quick)

    private fun texts(input: List<InputItem>) = input.filterIsInstance<InputItem.UserText>().map { it.text }

    @Test fun theOwnersRequestStartsInSettingsAndTheModelDoesTheRest() = runTest {
        val model = K54CompoundModel(listOf(turn("tap", """{"index":3}"""), turn("finish", """{"summary":"Открыл «О телефоне»."}""")))
        val dev = device()
        val l = loop(model, dev)
        val events = l.run(emptyList(), "Открой настройки и найди номер сборки", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        // Settings were opened by the code before the first model call.
        val launch = dev.calls.indexOfFirst { it.startsWith("launchApp(com.android.settings") }
        assertTrue(dev.calls.toString(), launch >= 0)
        assertTrue(events.any { it is AgentEvent.Acting && it.description.startsWith("⚡") })
        val first = texts(model.inputs.first())
        assertEquals("Открой настройки и найди номер сборки", first.first())
        val handoff = first.last()
        assertTrue(handoff, handoff.startsWith(QuickPath.handoff("Настройки", true, "найди номер сборки")))
        assertTrue(handoff, handoff.contains("О телефоне"))
        assertFalse(handoff, handoff.contains(ToolExecutor.OWN_APP))
        // The model went on from there; the run is the model's (not «⚡ without the neural network»).
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals(2, model.inputs.size)
        assertFalse(l.quick)
        assertTrue(dev.calls.any { it.startsWith("tap(") })
    }

    @Test fun anAppThatDidNotComeUpIsSaidSoAndTheModelMayOpenItAgain() = runTest {
        val model = K54CompoundModel(listOf(turn("finish", """{"summary":"x","success":false}""")))
        val dev = device(opens = false)
        loop(model, dev).run(emptyList(), "Открой настройки и найди номер сборки", observeFirst = false).toList()
        val handoff = texts(model.inputs.first()).last()
        assertTrue(handoff, handoff.startsWith(QuickPath.handoff("Настройки", false, "найди номер сборки")))
        assertTrue(handoff, handoff.contains("did not come up"))
    }

    @Test fun anUnknownAppASendOrQuickCommandsOffGoToTheModelAsBefore() = runTest {
        for ((phrase, quick) in listOf(
            "Открой фываолдж и найди отчёт" to true,
            "Открой телеграм и напиши маме привет" to true,
            "Открой настройки и найди номер сборки" to false,
        )) {
            val model = K54CompoundModel(emptyList())
            val dev = device()
            loop(model, dev, quick).run(emptyList(), phrase, observeFirst = false).toList()
            assertEquals(phrase, 1, model.inputs.size)
            assertTrue(phrase, dev.calls.none { it.startsWith("launchApp(") })
            assertEquals(phrase, listOf(phrase), texts(model.inputs.first()))
        }
    }

    @Test fun theSingleOpeningIsStillTheQuickCommand() = runTest {
        val model = K54CompoundModel(emptyList())
        val dev = device()
        val l = loop(model, dev)
        val done = l.run(emptyList(), "Открой настройки", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals(0, model.inputs.size)
        assertTrue(l.quick)
    }
}

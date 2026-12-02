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
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers with [turns] in order (then an empty reply); calls [onCall] with each request's number. */
private class RepeatModel(turns: List<ModelTurn>, val onCall: (Int) -> Unit = {}) : ModelClient {
    private val queue = ArrayDeque(turns)
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        if (tools.isNotEmpty()) inputs += input.toList()
        onCall(inputs.size)
        return queue.removeFirstOrNull() ?: ModelTurn("", emptyList(), null)
    }
}

/**
 * GOLOS K24 F2 (K24-2): one failed action is repeated at most twice, then it is not run again; a task has 30 model
 * steps without a word from the user. K22 scenario 8: the engine ran a tap on a missing element and a tap in a closed
 * app five times each, as often as the model asked.
 */
class RepeatLimitTest {
    private var seq = 0
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(InputItem.FunctionCall("r${seq++}", name, args)), null)

    private val settings = ScreenSnapshot(
        "com.android.settings", 1080, 2400,
        listOf("Сеть и интернет", "Экран").mapIndexed { i, t ->
            UiNode(
                windowId = 0, path = listOf(i), className = "android.widget.TextView", text = t, contentDescription = null,
                hint = null, viewId = null, bounds = Bounds(0, 100 + i * 100, 1080, 180 + i * 100), clickable = true,
            )
        },
    )

    private fun loop(model: ModelClient, dev: FakeDeviceController = FakeDeviceController(listOf(settings)), steering: SteeringQueue = SteeringQueue()) =
        AgentLoop(model, ToolExecutor(dev, FakeUserGate()), steering, checkResults = false)

    private fun outputs(model: RepeatModel) =
        model.inputs.last().filterIsInstance<InputItem.FunctionOutput>().map { it.output }

    @Test fun theLimitsAreTwoRepeatsAndThirtySteps() {
        assertEquals(2, AgentLimits.MAX_RETRIES)
        assertEquals(30, AgentLimits.MAX_STEPS)
        assertEquals(2, AgentLimits.MAX_REFUSED_REPEATS)
    }

    @Test fun theThirdRepeatOfAFailedTapIsNotRun() = runTest {
        // K22 8a: tap [999] five times, then finish with the failure.
        val model = RepeatModel(List(5) { turn("tap", """{"index":999}""") } + turn("finish", """{"summary":"Не нашёл пункт.","success":false}"""))
        val events = loop(model).run(emptyList(), "t", observeFirst = true).toList()
        val out = outputs(model)
        assertEquals(out.toString(), 3, out.count { it.startsWith("ERROR") })
        assertEquals(out.toString(), 2, out.count { it.startsWith("NOT RUN: this exact action already failed 3 times") })
        // The refusal tells the model to change its plan or report the failure.
        assertTrue(out.last { it.startsWith("NOT RUN") }.contains("finish with success false"))
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals("Не нашёл пункт.", done.summary)
    }

    @Test fun aTapThatChangesNothingCountsAsFailedAndRunsAtMostThreeTimes() = runTest {
        // K22 8b: the same touch again and again on a screen that does not change (the app is gone, nothing reacts).
        val dev = FakeDeviceController(listOf(settings))
        val model = RepeatModel(List(5) { turn("tap", """{"index":1}""") } + turn("finish", """{"summary":"Не вышло.","success":false}"""))
        loop(model, dev).run(emptyList(), "t", observeFirst = true).toList()
        assertEquals(dev.calls.toString(), 3, dev.calls.count { it.startsWith("tap(") })
    }

    @Test fun aModelThatKeepsInsistingEndsTheRunAsFailed() = runTest {
        val dev = FakeDeviceController(listOf(settings))
        val model = RepeatModel(List(12) { turn("batch", """{"actions":[{"tool":"tap","args":{"index":999}}]}""") })
        val events = loop(model, dev).run(emptyList(), "t", observeFirst = true).toList()
        val failed = events.last() as AgentEvent.Failed
        // Three attempts ran, two were refused, the third refusal ended the run: 6 model steps, not 12.
        assertEquals(6, model.inputs.size)
        assertTrue(failed.message, failed.message.isNotBlank())
    }

    @Test fun aSuccessClearsTheCountAndOtherArgumentsAreAnotherAction() = runTest {
        val g = RepeatGuard()
        val tap999 = InputItem.FunctionCall("a", "tap", """{"index":999}""")
        val sameOtherOrder = InputItem.FunctionCall("b", "batch", """{"b":1,"a":2}""")
        val sameBatch = InputItem.FunctionCall("c", "batch", """{"a":2,"b":1}""")
        repeat(3) { g.record(tap999, "ERROR: no element [999]", null, null) }
        assertTrue(g.refusal(tap999) != null)
        assertEquals(null, g.refusal(InputItem.FunctionCall("d", "tap", """{"index":998}""")))
        g.record(tap999, "OK", null, null)
        assertEquals(null, g.refusal(tap999))
        repeat(3) { g.record(sameOtherOrder, "STOPPED: timed out", null, null) }
        assertTrue("key order does not make another action", g.refusal(sameBatch) != null)
        // CANCELLED (the user said no) and NOT RUN count as failures too.
        assertTrue(RepeatGuard.failed("tap", "CANCELLED by user", null, null))
        assertTrue(RepeatGuard.failed("scroll", "NOT RUN: x", null, null))
        // A batch fails when one of its steps did (its output starts with the step lines).
        assertTrue(RepeatGuard.failed("batch", "1. tap: STOPPED: timed out waiting for \"Сеть и интернет\"\n\n# Screen\napp: x", null, null))
        assertTrue(!RepeatGuard.failed("batch", "1. tap: OK\n2. press_key: OK\n\n# Screen\n[1] Text \"3. tap: ERROR\"", null, null))
    }

    @Test fun aTaskStopsAfterThirtyModelSteps() = runTest {
        val model = RepeatModel(List(40) { n -> turn("list_apps", """{"query":"q$n"}""") })
        val dev = FakeDeviceController(listOf(settings))
        val events = AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue()).run(emptyList(), "t", observeFirst = false).toList()
        assertEquals(30, model.inputs.size)
        assertTrue(events.last() is AgentEvent.Failed)
    }

    @Test fun aWordFromTheUserGivesAnotherThirtySteps() = runTest {
        val steering = SteeringQueue()
        val model = RepeatModel(List(70) { n -> turn("list_apps", """{"query":"q$n"}""") }, onCall = { n -> if (n == 20) steering.post("продолжай") })
        val dev = FakeDeviceController(listOf(settings))
        val events = AgentLoop(model, ToolExecutor(dev, FakeUserGate()), steering).run(emptyList(), "t", observeFirst = false).toList()
        assertEquals(50, model.inputs.size)
        assertTrue(events.last() is AgentEvent.Failed)
    }
}

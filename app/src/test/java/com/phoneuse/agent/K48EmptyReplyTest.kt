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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K48 (D5 on the realme GT 6): the phone's model returned an empty reply on step 8 and the run failed at once.
 * Now an empty reply is asked again once on a folded input, a second one is an honest failure, and a small window is
 * budgeted before each call.
 */
class K48EmptyReplyTest {
    /** A scripted model with a small window ([window], null = a cloud model); null in the script = an empty reply. */
    private class SmallModel(script: List<ModelTurn?>, var window: Int? = 100_000, val onCall: (SmallModel) -> Unit = {}) : ModelClient {
        private val queue = ArrayDeque(script)
        val inputs = mutableListOf<List<InputItem>>()
        val instructions = mutableListOf<String>()
        val tools = mutableListOf<List<ToolSpec>>()

        override val contextTokens: Int? get() = window

        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            inputs += input.toList()
            this.instructions += instructions
            this.tools += tools.toList()
            onCall(this)
            return queue.removeFirst() ?: ModelTurn(null, emptyList(), null)
        }
    }

    private fun button(text: String, y: Int) = UiNode(
        windowId = 0, path = listOf(y), className = "android.widget.Button", text = text,
        contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(100, y, 300, y + 60), clickable = true,
    )

    private val snap = ScreenSnapshot("com.app", 1080, 2400, listOf("A", "B", "C", "D").mapIndexed { i, l -> button(l, 100 + i * 100) })

    private var seq = 0
    private fun call(name: String, args: String = "{}") = InputItem.FunctionCall("k48-${seq++}", name, args)
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(call(name, args)), null)
    private fun tap() = turn("tap", """{"index":1}""")
    private fun finish() = turn("finish", """{"summary":"완료"}""")

    private fun loop(model: ModelClient, dev: FakeDeviceController = FakeDeviceController(listOf(snap))) =
        AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue(), 60, checkResults = false)

    private fun summaryOf(input: List<InputItem>): String? =
        input.filterIsInstance<InputItem.UserText>().firstOrNull { it.text.startsWith(ContextFold.SUMMARY) }?.text

    @Test fun anEmptyReplyIsAskedAgainOnAFoldedInputAndTheRunGoesOn() = runTest {
        val model = SmallModel(listOf(tap(), turn("list_apps"), turn("list_apps"), turn("list_apps"), null, finish()))
        val events = loop(model).run(emptyList(), "t", observeFirst = true).toList()
        assertEquals(AgentEvent.Finished("완료"), events.last())
        assertTrue(events.none { it is AgentEvent.Failed })
        assertEquals(6, model.inputs.size)
        val empty = model.inputs[4]
        val retry = model.inputs[5]
        // The task stays first; the older steps are one summary; the input got smaller.
        assertEquals(InputItem.UserText("t"), retry.first())
        val summary = summaryOf(retry)
        assertNotNull(summary)
        assertTrue(summary!!, summary.contains("- tap"))
        assertTrue(retry.size < empty.size)
        assertTrue(retry.count { it is InputItem.FunctionCall } < empty.count { it is InputItem.FunctionCall })
    }

    @Test fun twoEmptyRepliesFailHonestlyWithTheMemoryNote() = runTest {
        val model = SmallModel(listOf(tap(), null, null))
        val loop = loop(model)
        val events = loop.run(emptyList(), "t", observeFirst = true).toList()
        assertEquals(3, model.inputs.size)
        val failed = events.last() as AgentEvent.Failed
        assertTrue(failed.message, failed.message.contains("메모리(컨텍스트)") && failed.message.contains("작업을 끝내지 못했어요"))
        assertTrue(events.none { it is AgentEvent.Finished })
        assertEquals(ModelFault.EMPTY_REPLY, loop.fault)
    }

    @Test fun aCloudModelsTwoEmptyRepliesKeepTheirOldWords() = runTest {
        val model = SmallModel(listOf(tap(), null, null), window = null)
        val loop = loop(model)
        val events = loop.run(emptyList(), "t", observeFirst = true).toList()
        assertEquals(AgentEvent.Failed("오류: 모델 답이 비어 있어요. 다시 시도해 주세요"), events.last())
        assertEquals(ModelFault.EMPTY_REPLY, loop.fault)
    }

    @Test fun overTheBudgetOlderStepsAreFoldedBeforeTheCallKeepingTheTaskAndTheScreen() = runTest {
        val dev = FakeDeviceController(listOf(snap)).apply { apps = listOf(AppInfo("p." + "x".repeat(3_000), "L")) }
        // The window: what the first call takes plus room for about three and a half app lists.
        val model = SmallModel(listOf(tap()) + List(10) { turn("list_apps") } + listOf(finish()), window = null) { m ->
            if (m.window == null) {
                val base = ContextBudget.tokens(m.instructions.first(), m.tools.first(), m.inputs.first())
                m.window = ((base + 3_500) / ContextBudget.SHARE).toInt() + ContextBudget.REPLY_TOKENS
            }
        }
        val events = loop(model, dev).run(emptyList(), "t", observeFirst = true).toList()
        assertEquals(AgentEvent.Finished("완료"), events.last())
        val limit = ContextBudget.limit(model.window!!)
        val last = model.inputs.last()
        assertEquals(InputItem.UserText("t"), last.first())
        assertNotNull(summaryOf(last))
        // The tap's screen (step 1, long folded) is still there in full.
        assertTrue(last.any { it is InputItem.UserText && it.text.contains("Button \"A\"") })
        assertTrue(ContextBudget.tokens(model.instructions.last(), model.tools.last(), last) <= limit)
        // Without the budget the last input would have held every app list.
        assertTrue(last.count { it is InputItem.FunctionOutput } < 10)
    }
}

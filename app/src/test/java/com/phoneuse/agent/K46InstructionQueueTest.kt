package com.phoneuse.agent

import com.phoneuse.app.InstructionText
import com.phoneuse.app.UndeliveredInstructions
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K46 (D3 of the acceptance): text typed while the agent works is queued as an instruction to the current task
 * (the «В очереди: …» chip follows the queue), reaches the model at its next step, and what the task ended before
 * taking is handed over as «Указание не успело дойти», never dropped.
 */
class K46InstructionQueueTest {
    private val snap = ScreenSnapshot(
        "com.app", 1080, 2400,
        listOf(
            UiNode(
                windowId = 0, path = listOf(0), className = "android.widget.Button", text = "A",
                contentDescription = null, hint = null, viewId = null,
                bounds = Bounds(100, 100, 300, 160), clickable = true,
            ),
        ),
    )

    /** Answers each model call with [answer] (call number from 1) and keeps what each call was sent. */
    private class ScriptModel(val answer: suspend (Int) -> ModelTurn) : ModelClient {
        val inputs = mutableListOf<List<InputItem>>()
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            inputs += input.toList()
            return answer(inputs.size)
        }
    }

    private fun plan() = ModelTurn(null, listOf(InputItem.FunctionCall("p1", "update_plan", """{"steps":[{"text":"Do","status":"in_progress"}]}""")), null)
    private fun finish() = ModelTurn(null, listOf(InputItem.FunctionCall("f1", "finish", """{"summary":"готово"}""")), null)

    @Test fun addedInstructionsShowInTheChipUntilTheNextStepTakesThem() {
        val seen = mutableListOf<List<String>>()
        val q = SteeringQueue { seen += it }
        assertTrue(q.post("короче"))
        assertTrue(q.post("и без звука"))
        assertEquals(listOf("короче", "и без звука"), seen.last())
        assertTrue(InstructionText.queued(seen.last())!!.endsWith("короче · и без звука"))
        // The model's step takes them: delivered, the chip goes.
        assertEquals(listOf("короче", "и без звука"), q.drain())
        assertEquals(emptyList<String>(), seen.last())
        assertNull(InstructionText.queued(seen.last()))
        assertEquals(emptyList<String>(), q.leftover())
        // Nothing waits: closing hands nothing over.
        q.close()
        assertEquals(emptyList<String>(), q.closeAndTake())
    }

    @Test fun anInstructionSentWhileTheModelThinksReachesItAtTheNextStep() = runTest {
        val seen = mutableListOf<List<String>>()
        lateinit var q: SteeringQueue
        val model = ScriptModel { n ->
            if (n == 1) {
                q.post("напиши Маше")
                plan()
            } else {
                finish()
            }
        }
        q = SteeringQueue { seen += it }
        val loop = AgentLoop(model, ToolExecutor(FakeDeviceController(listOf(snap)), FakeUserGate()), q, 60, checkResults = false)
        val events = loop.run(emptyList(), "задача", observeFirst = false).toList()
        assertTrue(events.last() is AgentEvent.Finished)
        // Not in the first call; in the second, as the user's instruction.
        assertTrue(model.inputs[0].none { it is InputItem.UserText && it.text.startsWith(AgentLoop.STEERING_PREFIX) })
        assertTrue(InputItem.UserText(AgentLoop.STEERING_PREFIX + "напиши Маше") in model.inputs[1])
        // The chip showed it, then cleared on delivery; nothing is left for the end's notice.
        assertEquals(listOf(listOf("напиши Маше"), emptyList()), seen)
        assertEquals(emptyList<String>(), q.closeAndTake())
    }

    @Test fun anInstructionTheTaskEndedBeforeTakingIsLeftForTheUser() = runTest {
        val seen = mutableListOf<List<String>>()
        val posted = CompletableDeferred<Unit>()
        lateinit var q: SteeringQueue
        val model = ScriptModel {
            q.post("и ещё фото")
            posted.complete(Unit)
            awaitCancellation() // the user presses Stop while the model thinks
        }
        q = SteeringQueue { seen += it }
        val loop = AgentLoop(model, ToolExecutor(FakeDeviceController(listOf(snap)), FakeUserGate()), q, 60, checkResults = false)
        val job = launch { loop.run(emptyList(), "задача", observeFirst = false).toList() }
        posted.await()
        job.cancelAndJoin()
        // The run closed the queue: no new instruction is accepted (the composer keeps it), the waiting one is kept.
        assertFalse(q.post("поздно"))
        assertEquals(listOf("и ещё фото"), q.leftover())
        val left = q.closeAndTake()
        assertEquals(listOf("и ещё фото"), left)
        assertEquals(emptyList<String>(), seen.last())
        // What the notice says and what its button sends as a new task.
        val notice = UndeliveredInstructions(7L, left + "и подпиши")
        assertEquals("и ещё фото\nи подпиши", notice.task)
        assertTrue(InstructionText.undelivered(notice.texts).contains("и ещё фото · и подпиши"))
    }
}

package com.phoneuse.agent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Calls [turns] in order; asked to check a result, it always agrees (what a careless model does). */
private class K89Model(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
        if (instructions == ResultCheck.CHECK_INSTRUCTIONS) ModelTurn("CONFIRMED", emptyList(), null) else queue.removeFirstOrNull() ?: ModelTurn("Готово.", emptyList(), null)
}

/** GOLOS K89 (S5): «отправлено» only after a confirmed send and with the new message in the chat, through the whole loop. */
class K89SentTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun node(i: Int, top: Int, text: String? = null, desc: String? = null, edit: Boolean = false, click: Boolean = false, left: Int = 0, right: Int = 1080) = UiNode(
        windowId = 0, path = listOf(i), className = if (edit) "android.widget.EditText" else "android.view.View", text = text, contentDescription = desc,
        hint = if (edit) "Сообщение" else null, viewId = null, bounds = Bounds(left, top, right, top + 100), clickable = click, editable = edit,
    )

    /** The chat with Иван: the send button is element 2, the field element 3, then the messages. */
    private fun chat(draft: String?, vararg messages: String) = ScreenSnapshot(
        "org.telegram.messenger", 1080, 2400,
        listOf(node(0, 0, "Иван", right = 700), node(1, 2200, desc = "Отправить", click = true, left = 900), node(2, 2200, draft, edit = true, click = true, right = 900)) +
            messages.mapIndexed { i, m -> node(3 + i, 300 + i * 120, m) },
        density = 2.75f,
    )

    private var calls = 0
    private fun turn(name: String, args: String) = ModelTurn(null, listOf(InputItem.FunctionCall("k${calls++}", name, args)), null)

    private suspend fun finish(vararg turns: ModelTurn, claim: String = "Сообщение «привет» отправлено Ивану.", yes: Boolean = true, screens: (FakeDeviceController) -> ScreenSnapshot): AgentEvent.Finished {
        val dev = FakeDeviceController(listOf(chat(null)))
        dev.snapshotHook = { screens(dev) }
        val loop = AgentLoop(K89Model(turns.toList() + turn("finish", """{"summary":"$claim"}""")), ToolExecutor(dev, FakeUserGate().apply { confirmResult = yes }), SteeringQueue())
        return loop.run(emptyList(), "продолжай в этом чате", observeFirst = true).toList().last() as AgentEvent.Finished
    }

    private fun FakeDeviceController.tapped() = calls.any { it.startsWith("tap(") }

    @Test fun aConfirmedSendWithTheNewMessageInTheChatIsDone() = runTest {
        // An older «привет» is there already: one more is needed.
        val done = finish(turn("tap", """{"index":2}""")) { d -> if (d.tapped()) chat(null, "привет, 12:01", "привет, 12:07") else chat("привет", "привет, 12:01") }
        assertEquals(done.note, TaskStatus.COMPLETED, done.status)
    }

    @Test fun aSendWithoutTheNewMessageIsNotDone() = runTest {
        // The button did nothing: the draft stays; or the field was emptied and nothing appeared.
        for (after in listOf(chat("привет", "привет, 12:01"), chat(null, "привет, 12:01"))) {
            val done = finish(turn("tap", """{"index":2}""")) { d -> if (d.tapped()) after else chat("привет", "привет, 12:01") }
            assertEquals(TaskStatus.PARTIAL, done.status)
            assertTrue(done.note, "нового сообщения" in done.note!! || "новое сообщение" in done.note!!)
        }
    }

    @Test fun aDraftOrARefusedSendIsNotDone() = runTest {
        val typed = finish(turn("tap", """{"index":3}""")) { chat("привет", "привет, 12:01") }
        assertEquals(TaskStatus.PARTIAL, typed.status)
        val refused = finish(turn("tap", """{"index":3}"""), turn("tap", """{"index":2}"""), yes = false) { chat("привет", "привет, 12:01") }
        assertFalse(refused.status == TaskStatus.COMPLETED)
    }

    @Test fun aReplyFromTheNotificationIsHandedOverNotSent() {
        val ev = RunEvidence().apply { tool(MessengerModule.REPLY, "${MessengerModule.HANDED} «привет» …", true) }
        val said = ResultCheck.precheck("Ответ «привет» отправлен Ивану.", true, ev).verdict!!
        assertEquals(TaskStatus.PARTIAL, said.status)
        assertTrue(said.note, "приложени" in said.note!!)
        assertEquals(TaskStatus.COMPLETED, ResultCheck.precheck("Ответ «привет» передан приложению.", true, ev).verdict?.status)
        // A tool that sends by itself answers for its own send.
        val sms = RunEvidence().apply { action("Open app", true); tool("send_sms", "OK: sent «привет»", true) }
        assertFalse(ResultCheck.precheck("СМС «привет» отправлено.", true, sms).verdict?.status == TaskStatus.PARTIAL)
    }
}

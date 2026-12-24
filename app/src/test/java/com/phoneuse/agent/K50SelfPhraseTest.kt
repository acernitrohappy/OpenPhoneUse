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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Counts the model's requests; never answers with a tool. */
private class K50Model : ModelClient {
    var calls = 0

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        return ModelTurn("", emptyList(), null)
    }
}

/**
 * GOLOS K50, defect D6 from the phone: «отправь мне в телеграм самому слово тест» was not read as a note to oneself
 * (K45 wanted «мне самому» together and the verb first), went to the model, five steps in Telegram and a stop. The
 * recipient SELF is read in any order of the head; with no text at all it asks what to send.
 */
class K50SelfPhraseTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    /** «self:<text>» for a note to oneself, else what it is read as («model» for none). */
    private fun read(phrase: String): String = when (val i = QuickIntent.parse(phrase)) {
        null -> "model"
        is QuickIntent.SendSelf -> "self:${i.text}"
        else -> "other:${i::class.simpleName}"
    }

    private val table = listOf(
        // D6, as recognized on the phone, and the other orders.
        "отправь мне в телеграм самому слово тест" to "self:тест",
        "Отправь мне в телеграм самому слово тест" to "self:тест",
        "Отправь в телеграме мне самому слово тест" to "self:тест",
        "отправь самому себе в телеграм слово тест" to "self:тест",
        "напиши себе в телеграм купить хлеб" to "self:купить хлеб",
        "скинь себе в телегу: Позвонить Ивану" to "self:Позвонить Ивану",
        "в избранное в телеграме отправь тест" to "self:тест",
        "В избранное отправь слово тест" to "self:тест",
        "telegram saved messages send test" to "self:test",
        "Telegram saved messages send the word hello" to "self:hello",
        "отправь себе в телеграмм текст «Встреча в 10»" to "self:Встреча в 10",
        "отправь себе в тг тест" to "self:тест",
        "отправь мне самому в телеге слово тест" to "self:тест",
        "напиши себе тест в телеграме" to "self:тест",
        "Слушай, отправь мне в телеграм самому слово тест, пожалуйста" to "self:тест",
        "сохрани себе в телеграм: Купить молоко." to "self:Купить молоко",
        // Self and Telegram, but no text: a question, nothing is sent.
        "отправь себе в телеграм" to "self:",
        "отправь мне в телеграм самому" to "self:",
        "напиши себе в телеграм слово" to "self:",
        // Not a note to oneself in Telegram: the model's (and its cards').
        "не отправляй себе в телеграм тест" to "model",
        "не отправляй мне в телеграм самому слово тест" to "model",
        "отправь себе в ватсап тест" to "model",
        "Отправь себе в ватсап тест" to "model",
        // K93: to Masha, never to oneself.
        "отправь Маше в телеграм привет" to "other:Message",
        "отправь Маше привет в телеграм" to "other:Message",
        "отправь мне в телеграм тест" to "model",
        "скинь мне в телеграм фото от Маши" to "model",
        "отправь в телеграме тест" to "model",
        "Отправь себе" to "model",
        "слово тест" to "model",
        "в телеграм себе тест" to "model",
        "отправь себе в телеграм в семь… нет, в восемь" to "model",
    )

    @Test fun thePhraseTable() {
        assertTrue("at least 12 phrases", table.size >= 12)
        val wrong = table.mapNotNull { (phrase, want) -> read(phrase).takeIf { it != want }?.let { "«$phrase»: $it, want $want" } }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun theGuardTakesTheSameTaskAsTheQuickRoute() {
        for (phrase in listOf("отправь мне в телеграм самому слово тест", "в избранное в телеграме отправь тест", "telegram saved messages send test")) {
            val task = MessengerGuard.parse(phrase)
            assertNotNull(phrase, task)
            assertTrue(phrase, task!!.self)
            assertEquals(MessengerGuard.App.TELEGRAM, task.app)
        }
        // Another recipient stays another recipient.
        val masha = MessengerGuard.parse("отправь Маше в телеграм привет")
        assertNotNull(masha)
        assertTrue(!masha!!.self)
    }

    private val home = ScreenSnapshot(
        "com.android.launcher3", 1080, 2400,
        listOf(
            UiNode(
                windowId = 0, path = listOf(0), className = "android.widget.TextView", text = "Telegram", contentDescription = null,
                hint = null, viewId = null, bounds = Bounds(0, 400, 300, 560), clickable = true, editable = false,
            ),
        ),
    )

    @Test fun noTextIsAQuestionAndNothingIsOpenedOrSent() = runTest {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo("org.telegram.messenger", "Telegram"))
        val model = K50Model()
        val gate = FakeUserGate()
        val events = AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false, quickCommands = true)
            .run(emptyList(), "отправь себе в телеграм", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals("Что отправить себе в «Избранное»?", done.summary)
        assertEquals(0, model.calls)
        assertTrue(gate.confirms.isEmpty())
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("launchApp(") || it.startsWith("tap(") || it.startsWith("setText(") })
    }
}

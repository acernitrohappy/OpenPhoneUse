package com.phoneuse.agent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Answers with [turns] in order (then an empty reply) and counts the requests. */
private class K45Model(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    var calls = 0

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        return queue.removeFirstOrNull() ?: ModelTurn("", emptyList(), null)
    }
}

/**
 * GOLOS K45, defect D2 of the acceptance run: «Отправь в телеграме мне самому слово тест» tapped the folder tabs
 * («Все», «SportsCamp 134 непрочитанных») instead of opening «Избранное». The recipient SELF is read by rule, a send
 * task touches only the recipient's chat, two wrong touches stop it, and «не нашёл» is never reported as done.
 */
class K45MessengerGuardTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private val tg = "org.telegram.messenger"

    private fun node(
        text: String?, left: Int, top: Int, right: Int, bottom: Int, i: Int,
        desc: String? = null, hint: String? = null, editable: Boolean = false, cls: String = "android.widget.TextView",
    ) = UiNode(
        windowId = 0, path = listOf(i), className = cls, text = text, contentDescription = desc, hint = hint, viewId = null,
        bounds = Bounds(left, top, right, bottom), clickable = true, editable = editable,
    )

    /** Telegram's chat list as the owner's phone showed it: the search button, the folder tabs, the chats. */
    private val list = ScreenSnapshot(
        tg, 1080, 2400,
        listOf(
            node(null, 940, 80, 1060, 200, 0, desc = "Поиск", cls = "android.widget.ImageButton"),
            node("Все", 0, 220, 200, 320, 1),
            node("SportsCamp 134 непрочитанных", 200, 220, 700, 320, 2),
            node("Личные", 700, 220, 1000, 320, 3),
            node("Иван Петров, привет, 12:30", 0, 400, 1080, 560, 4),
            node("Избранное, тест, 11:00", 0, 560, 1080, 720, 5),
        ),
    )

    private fun searching(typed: String?) = ScreenSnapshot(
        tg, 1080, 2400,
        listOfNotNull(
            node(typed ?: "", 100, 80, 900, 200, 0, hint = "Поиск", editable = true, cls = "android.widget.EditText"),
            typed?.let { node("Избранное", 0, 400, 1080, 560, 1) },
        ),
    )

    private fun chat(typed: String = "", sent: String? = null) = ScreenSnapshot(
        tg, 1080, 2400,
        listOfNotNull(
            node(null, 0, 80, 120, 200, 0, desc = "Назад", cls = "android.widget.ImageButton"),
            node("Избранное", 150, 80, 700, 200, 1),
            sent?.let { node(it, 400, 1800, 1000, 1900, 2) },
            node(typed, 0, 2200, 900, 2350, 3, hint = "Сообщение", editable = true, cls = "android.widget.EditText"),
            if (typed.isNotEmpty()) node(null, 940, 2200, 1060, 2350, 4, desc = "Отправить", cls = "android.widget.ImageButton") else null,
        ),
    )

    private val home = ScreenSnapshot("com.android.launcher3", 1080, 2400, listOf(node("Telegram", 0, 400, 300, 560, 0)))

    private fun index(screen: CompressedScreen, label: String): Int =
        screen.fullLabels.entries.first { it.value.contains(label) || screen.elements[it.key]?.contentDescription == label }.key

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json) as JsonObject

    // ---- 1. the recipient SELF ---------------------------------------------------------------------------------

    @Test fun selfIsReadInRussianAndEnglish() {
        val cases = mapOf(
            "Отправь в телеграме мне самому слово тест" to "тест",
            "Отправь себе в телеграм тест" to "тест",
            "отправь тест себе в телеграм" to "тест",
            "Сохрани в избранное купить хлеб" to "купить хлеб",
            "Запиши заметку себе в телеграм: Купить хлеб" to "Купить хлеб",
            "Пошли в телегу самому себе «Позвонить Ивану»" to "Позвонить Ивану",
            "Send myself test on Telegram" to "test",
            "send test to my saved messages in telegram" to "test",
            "Save to Saved Messages: call Bob" to "call Bob",
        )
        for ((phrase, text) in cases) {
            assertEquals(phrase, QuickIntent.SendSelf(text), QuickIntent.parse(phrase))
            val task = MessengerGuard.parse(phrase)
            assertNotNull(phrase, task)
            assertTrue(phrase, task!!.self)
            assertEquals(MessengerGuard.App.TELEGRAM, task.app)
        }
        // Not a note to oneself, or not Telegram's: the model's (and its cards').
        for (phrase in listOf(
            "Напиши маме привет", "Отправь в телеграме тест", "отправь себе в ватсап тест", "не отправляй себе в телеграм тест",
            "Отправь себе", "напиши Ивану в телеграм привет",
        )) {
            assertFalse(phrase, QuickIntent.parse(phrase) is QuickIntent.SendSelf)
        }
        // Another recipient in a messenger is still a guarded task, by that name.
        val ivan = MessengerGuard.parse("напиши Ивану в телеграм привет")!!
        assertFalse(ivan.self)
        assertTrue(ivan.matches("Иван Петров, привет, 12:30"))
        assertFalse(ivan.matches("SportsCamp 134 непрочитанных"))
        assertNull(MessengerGuard.parse("Открой телеграм"))
        assertEquals("Избранное", MessengerGuard.Task.self().shown)
    }

    // ---- 2. the guard ------------------------------------------------------------------------------------------

    @Test fun aTapOnTheFolderTabIsBlockedWhenTheTargetIsSavedMessages() {
        val screen = TreeCompressor.compress(list)
        val watch = MessengerGuard.Watch(MessengerGuard.Task.self())
        val v = watch.check("tap", args("""{"index":${index(screen, "SportsCamp")}}"""), screen)
        assertTrue(v.toString(), v is MessengerGuard.Verdict.Block)
        val reason = (v as MessengerGuard.Verdict.Block).reason
        assertTrue(reason, reason.startsWith("REFUSED"))
        assertTrue(reason, reason.contains("SportsCamp 134 непрочитанных"))
        assertTrue(reason, reason.contains("Избранное"))
        assertEquals(1, watch.violations)
        // The same tab by its label in a batch, and by a bare point on it, are the same touch.
        val w2 = MessengerGuard.Watch(MessengerGuard.Task.self())
        assertTrue(w2.check("batch", args("""{"actions":[{"tool":"tap","args":{"target":"SportsCamp 134 непрочитанных"}}]}"""), screen) is MessengerGuard.Verdict.Block)
        val w3 = MessengerGuard.Watch(MessengerGuard.Task.self())
        assertTrue(w3.check("tap", args("""{"x":450,"y":270}"""), screen) is MessengerGuard.Verdict.Block)
        // Another chat is not the recipient either.
        val w4 = MessengerGuard.Watch(MessengerGuard.Task.self())
        assertTrue(w4.check("tap", args("""{"index":${index(screen, "Иван Петров")}}"""), screen) is MessengerGuard.Verdict.Block)
    }

    @Test fun savedMessagesTheSearchAndOtherAppsAreAllowed() {
        val screen = TreeCompressor.compress(list)
        val watch = MessengerGuard.Watch(MessengerGuard.Task.self())
        assertEquals(MessengerGuard.Verdict.Allow, watch.check("tap", args("""{"index":${index(screen, "Избранное")}}"""), screen))
        assertEquals(MessengerGuard.Verdict.Allow, watch.check("tap", args("""{"index":${index(screen, "Поиск")}}"""), screen))
        assertEquals(MessengerGuard.Verdict.Allow, watch.check("batch", args("""{"actions":[{"tool":"tap","args":{"target":"Избранное"}}]}"""), screen))
        // Reading and scrolling are not touches of a chat.
        assertEquals(MessengerGuard.Verdict.Allow, watch.check("get_screen", null, screen))
        assertEquals(MessengerGuard.Verdict.Allow, watch.check("scroll", args("""{"direction":"down"}"""), screen))
        // Not Telegram: not this guard's.
        val launcher = TreeCompressor.compress(home)
        assertEquals(MessengerGuard.Verdict.Allow, watch.check("tap", args("""{"index":1}"""), launcher))
        // In the open chat «Избранное» the send button is RiskGuard's (its SEND card), not blocked here.
        val open = TreeCompressor.compress(chat("тест"))
        assertTrue(MessengerGuard.chatOpen(watch.task, open))
        assertEquals(MessengerGuard.Verdict.Allow, watch.check("tap", args("""{"index":${index(open, "Отправить")}}"""), open))
        assertEquals(0, watch.violations)
        // The search screen with «Избранное» typed is not the chat (the only field is the search box).
        assertFalse(MessengerGuard.chatOpen(watch.task, TreeCompressor.compress(searching("Избранное"))))
    }

    @Test fun twoViolationsInARowStopTheTaskWithTheHonestNote() {
        val screen = TreeCompressor.compress(list)
        val watch = MessengerGuard.Watch(MessengerGuard.Task.self())
        assertTrue(watch.check("tap", args("""{"index":${index(screen, "Все")}}"""), screen) is MessengerGuard.Verdict.Block)
        val stop = watch.check("tap", args("""{"index":${index(screen, "SportsCamp")}}"""), screen)
        assertEquals(MessengerGuard.Verdict.Stop("Не нашёл чат «Избранное», остановился, ничего не отправлено."), stop)
        // A touch of the recipient in between starts the count again.
        val w = MessengerGuard.Watch(MessengerGuard.Task.self())
        assertTrue(w.check("tap", args("""{"index":${index(screen, "Все")}}"""), screen) is MessengerGuard.Verdict.Block)
        assertEquals(MessengerGuard.Verdict.Allow, w.check("tap", args("""{"index":${index(screen, "Избранное")}}"""), screen))
        assertTrue(w.check("tap", args("""{"index":${index(screen, "Личные")}}"""), screen) is MessengerGuard.Verdict.Block)
    }

    // ---- 2 + 3. the owner's run replayed through the loop ---------------------------------------------------------

    private var seq = 0
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(InputItem.FunctionCall("k45-${seq++}", name, args)), null)

    private fun device(): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(tg, "Telegram"), AppInfo("com.android.settings", "Настройки"))
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("launchApp(") }) list else home }
        return dev
    }

    @Test fun theOwnersRunStopsAfterTwoTabTapsAndTouchesNothing() = runTest {
        val screen = TreeCompressor.compress(list)
        val model = K45Model(
            listOf(
                turn("open_app", """{"name":"Telegram"}"""),
                turn("tap", """{"index":${index(screen, "Все")}}"""),
                turn("tap", """{"index":${index(screen, "SportsCamp")}}"""),
                turn("tap", """{"index":${index(screen, "Личные")}}"""),
                turn("finish", """{"summary":"Готово"}"""),
            ),
        )
        val dev = device()
        val events = AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue(), checkResults = false)
            .run(emptyList(), "Отправь в телеграме мне самому слово тест", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals("Не нашёл чат «Избранное», остановился, ничего не отправлено.", done.note)
        assertEquals(3, model.calls)
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("tap(") || it.startsWith("setText(") })
    }

    @Test fun aClaimOfSuccessWithoutTheChatIsReportedAsNotFound() = runTest {
        val model = K45Model(listOf(turn("open_app", """{"name":"Telegram"}"""), turn("finish", """{"summary":"Отправил «тест» в Избранное."}""")))
        val events = AgentLoop(model, ToolExecutor(device(), FakeUserGate()), SteeringQueue(), checkResults = false)
            .run(emptyList(), "Отправь в телеграме мне самому слово тест", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals("Не нашёл чат «Избранное»: ничего не отправлено.", done.note)
    }

    // ---- 1. the quick route: search by title, the SEND card, the check of the result --------------------------------

    /** Telegram as a sequence: list → search → results → «Избранное» → typed → sent, by what was done so far. */
    private fun telegram(): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(tg, "Telegram"))
        dev.snapshotHook = {
            val taps = dev.calls.count { it.startsWith("tap(") }
            val typedTitle = dev.calls.any { it == "setText(Избранное)" || it == "setText(Saved Messages)" }
            val typedText = dev.calls.any { it == "setText(тест)" }
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps == 0 -> list
                taps == 1 && !typedTitle -> searching(null)
                taps == 1 -> searching("Избранное")
                taps == 2 && !typedText -> chat()
                taps == 2 -> chat("тест")
                else -> chat(sent = "тест")
            }
        }
        return dev
    }

    private fun quickLoop(dev: FakeDeviceController, gate: FakeUserGate, model: ModelClient) =
        AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false, quickCommands = true)

    @Test fun theQuickRouteFindsSavedMessagesBySearchAndSendsOnlyAfterTheCard() = runTest {
        val dev = telegram()
        val gate = FakeUserGate()
        val model = K45Model(emptyList())
        val events = quickLoop(dev, gate, model).run(emptyList(), "Отправь в телеграме мне самому слово тест", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals(0, model.calls)
        assertTrue(gate.confirms.toString(), gate.confirms.any { it.first == RiskCategory.SEND })
        // Search, the result «Избранное», the send button: never a tab or another chat.
        assertEquals(dev.calls.toString(), 3, dev.calls.count { it.startsWith("tap(") })
        assertTrue(dev.calls.toString(), "setText(тест)" in dev.calls)
    }

    @Test fun aNoOnTheCardSendsNothing() = runTest {
        val dev = telegram()
        val gate = FakeUserGate().apply { confirmResult = false }
        val done = quickLoop(dev, gate, K45Model(emptyList())).run(emptyList(), "Отправь в телеграме мне самому слово тест", observeFirst = false)
            .toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertTrue(gate.confirms.isNotEmpty())
        assertTrue(dev.calls.toString(), dev.calls.count { it.startsWith("tap(") } < 3)
    }

    @Test fun noSavedMessagesInTheSearchIsAnHonestNotFound() = runTest {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(tg, "Telegram"))
        dev.snapshotHook = {
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                dev.calls.none { it.startsWith("tap(") } -> list
                // The search finds nothing, whatever is typed.
                else -> searching(null)
            }
        }
        val gate = FakeUserGate()
        val done = quickLoop(dev, gate, K45Model(emptyList())).run(emptyList(), "Отправь себе в телеграм тест", observeFirst = false)
            .toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertTrue(done.note.toString(), done.note.orEmpty().startsWith("Не нашёл чат «Избранное»: ничего не отправлено."))
        assertTrue(gate.confirms.toString(), gate.confirms.none { it.first == RiskCategory.SEND })
        assertEquals(dev.calls.toString(), 1, dev.calls.count { it.startsWith("tap(") })
    }

    @Test fun theSearchBarOfNewerTelegramCountsAsSearch() {
        assertTrue(MessengerGuard.searchLabel("Поиск чатов"))
        assertTrue(MessengerGuard.searchLabel("Search chats"))
        assertTrue(MessengerGuard.searchLabel("Поиск"))
        assertFalse(MessengerGuard.searchLabel("SportsCamp 134 непрочитанных"))
        assertFalse(MessengerGuard.searchLabel("Избранное"))
    }
}

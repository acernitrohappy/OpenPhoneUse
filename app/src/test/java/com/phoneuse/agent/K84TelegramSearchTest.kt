package com.phoneuse.agent

import com.phoneuse.diagnostics.CheckMark
import com.phoneuse.diagnostics.TelegramDryRun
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

private class K84NoModel : ModelClient {
    var calls = 0

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        return ModelTurn("", emptyList(), null)
    }
}

/**
 * GOLOS K84 (D3, the self-check S4 on the owner's phone 09.12): «В результатах нет «Избранное»», while Telegram's search
 * showed «Чаты» with «Избранное» and «Глобальный поиск» with a bot «Избранное @IzdranoeBot». The result is found in the
 * newer layout (the title inside the row, a section of other people's results below), the bot of the global search is
 * never taken — not by the quick route, not by a model's tap, not by a batch's label — and the old layout still works.
 */
class K84TelegramSearchTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private val tg = "org.telegram.messenger"
    private var path = 0

    private fun node(
        text: String?, left: Int, top: Int, right: Int, bottom: Int,
        desc: String? = null, hint: String? = null, editable: Boolean = false, clickable: Boolean = true,
        cls: String = "android.widget.TextView", children: List<UiNode> = emptyList(),
    ) = UiNode(
        windowId = 0, path = listOf(path++), className = cls, text = text, contentDescription = desc, hint = hint, viewId = null,
        bounds = Bounds(left, top, right, bottom), clickable = clickable, editable = editable, children = children,
    )

    /** A text inside a row (not clickable: the row's label gathers it). */
    private fun line(text: String, top: Int) = node(text, 200, top, 900, top + 50, clickable = false)

    private val field = { typed: String -> node(typed, 100, 80, 900, 200, hint = "Поиск", editable = true, cls = "android.widget.EditText") }

    /** The newer search: tabs, «Чаты» with the user's own «Избранное», «Глобальный поиск» with a bot of the same name. */
    private fun newSearch(withOwn: Boolean = true, botFirst: Boolean = false): ScreenSnapshot {
        val own = node(null, 0, 420, 1080, 560, cls = "android.widget.FrameLayout", children = listOf(line("Избранное", 440)))
        val bot = node(null, 0, 720, 1080, 860, cls = "android.widget.FrameLayout", children = listOf(line("Избранное", 740), line("@IzdranoeBot", 800)))
        val rows = listOfNotNull(
            node("Чаты", 0, 220, 200, 320), node("Каналы", 200, 220, 400, 320), node("Приложения", 400, 220, 650, 320),
            if (withOwn) node("Чаты", 0, 360, 1080, 410, clickable = false) else null,
            if (withOwn && !botFirst) own else null,
            node("Глобальный поиск", 0, 660, 1080, 710, clickable = false),
            bot,
        )
        return ScreenSnapshot(tg, 1080, 2400, listOf(field("Избранное")) + rows + listOfNotNull(if (withOwn && botFirst) own else null))
    }

    /** The older search, whose rows carry their own text («Избранное», «Избранное, @IzdranoeBot» for a bot). */
    private fun oldSearch(vararg rows: String) = ScreenSnapshot(
        tg, 1080, 2400,
        listOf(field("Избранное")) + rows.mapIndexed { i, t -> node(t, 0, 400 + i * 160, 1080, 560 + i * 160) },
    )

    private fun chat(title: String = "Избранное", subtitle: String? = null, typed: String = "", sent: String? = null) = ScreenSnapshot(
        tg, 1080, 2400,
        listOfNotNull(
            node(null, 0, 80, 120, 200, desc = "Назад", cls = "android.widget.ImageButton"),
            node(title, 150, 80, 700, 140),
            subtitle?.let { node(it, 150, 140, 700, 200, clickable = false) },
            sent?.let { node(it, 400, 1800, 1000, 1900) },
            node(typed, 0, 2200, 900, 2350, hint = "Сообщение", editable = true, cls = "android.widget.EditText"),
            if (typed.isNotEmpty()) node(null, 940, 2200, 1060, 2350, desc = "Отправить", cls = "android.widget.ImageButton") else null,
        ),
    )

    private val list = ScreenSnapshot(
        tg, 1080, 2400,
        listOf(
            node(null, 940, 80, 1060, 200, desc = "Поиск", cls = "android.widget.ImageButton"),
            node("Все", 0, 220, 200, 320),
            node("Иван Петров, привет, 12:30", 0, 400, 1080, 560),
        ),
    )

    private val home = ScreenSnapshot("com.android.launcher3", 1080, 2400, listOf(node("Telegram", 0, 400, 300, 560)))

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json) as JsonObject

    private fun at(screen: CompressedScreen, top: Int): Int = screen.elements.entries.first { it.value.bounds.top == top }.key

    private val self = MessengerGuard.Task.self()

    // ---- the row ------------------------------------------------------------------------------------------------------

    @Test fun theNewLayoutsOwnChatIsFoundAndTheGlobalBotIsNot() {
        val screen = TreeCompressor.compress(newSearch())
        val row = MessengerGuard.row(self, screen)
        assertNotNull(screen.text, row)
        assertEquals(420, screen.elements.getValue(row!!).bounds.top)
        // The bot: the same title inside it, but under «Глобальный поиск» and with a username.
        assertFalse(MessengerGuard.isRecipient(self, screen, at(screen, 720)))
        assertEquals(1, MessengerGuard.lookalikes(self, screen))
        assertEquals(660, MessengerGuard.foreignFrom(screen))
        // The tab «Чаты» and the section title «Чаты» are not the chat.
        assertFalse(MessengerGuard.isRecipient(self, screen, at(screen, 220)))
    }

    @Test fun onlyTheGlobalBotIsNeverTaken() {
        for (s in listOf(newSearch(withOwn = false), oldSearch("Избранное, @IzdranoeBot"), oldSearch("Избранное, бот"), oldSearch("Избранное, 1 204 подписчика"), oldSearch("Избранное @IzdranoeBot"))) {
            val screen = TreeCompressor.compress(s)
            assertNull(screen.text, MessengerGuard.row(self, screen))
        }
    }

    @Test fun theBotListedFirstWithoutItsSectionIsStillSkipped() {
        // No «Глобальный поиск» title on the screen (scrolled off): the username alone tells the bot.
        val screen = TreeCompressor.compress(oldSearch("Избранное, @IzdranoeBot", "Избранное"))
        val row = MessengerGuard.row(self, screen)
        assertEquals(560, screen.elements.getValue(row!!).bounds.top)
    }

    @Test fun theOldLayoutAndADescriptionStillWork() {
        val old = TreeCompressor.compress(oldSearch("Избранное"))
        assertNotNull(MessengerGuard.row(self, old))
        val described = TreeCompressor.compress(ScreenSnapshot(tg, 1080, 2400, listOf(field("Избранное"), node(null, 0, 400, 1080, 560, desc = "Избранное. Вы: купить хлеб. 11:00"))))
        assertNotNull(described.text, MessengerGuard.row(self, described))
        // A last message that merely mentions a bot or a @name is not a mark of someone else's chat.
        val mention = TreeCompressor.compress(oldSearch("Избранное, ссылка на @durov, 11:00"))
        assertNotNull(mention.text, MessengerGuard.row(self, mention))
        // English Telegram.
        val english = TreeCompressor.compress(ScreenSnapshot(tg, 1080, 2400, listOf(field("Saved Messages"), node("Saved Messages", 0, 400, 1080, 560), node("Global search", 0, 600, 1080, 650, clickable = false), node("Saved Messages, @savedmsgbot", 0, 650, 1080, 800))))
        assertEquals(400, english.elements.getValue(MessengerGuard.row(self, english)!!).bounds.top)
    }

    // ---- the guard over a model's touches ----------------------------------------------------------------------------

    @Test fun aModelsTapOnTheBotIsRefusedAndOnItsOwnChatAllowed() {
        val screen = TreeCompressor.compress(newSearch())
        val w = MessengerGuard.Watch(self)
        val v = w.check("tap", args("""{"index":${at(screen, 720)}}"""), screen)
        assertTrue(v.toString(), v is MessengerGuard.Verdict.Block)
        assertEquals(MessengerGuard.Verdict.Allow, w.check("tap", args("""{"index":${at(screen, 420)}}"""), screen))
        // A bare point on the bot is the same touch.
        assertTrue(MessengerGuard.Watch(self).check("tap", args("""{"x":540,"y":790}"""), screen) is MessengerGuard.Verdict.Block)
        // A batch by the label «Избранное» while a bot goes by it too: refused (the model is told to tap by number).
        assertTrue(MessengerGuard.Watch(self).check("batch", args("""{"actions":[{"tool":"tap","args":{"target":"Избранное"}}]}"""), screen) is MessengerGuard.Verdict.Block)
        // Without a lookalike the batch label is as before.
        val old = TreeCompressor.compress(oldSearch("Избранное"))
        assertEquals(MessengerGuard.Verdict.Allow, MessengerGuard.Watch(self).check("batch", args("""{"actions":[{"tool":"tap","args":{"target":"Избранное"}}]}"""), old))
    }

    @Test fun aBotsChatOfTheSameNameIsNotSavedMessages() {
        assertTrue(MessengerGuard.chatOpen(self, TreeCompressor.compress(chat())))
        assertFalse(MessengerGuard.chatOpen(self, TreeCompressor.compress(chat(subtitle = "бот"))))
        assertFalse(MessengerGuard.chatOpen(self, TreeCompressor.compress(chat(subtitle = "@IzdranoeBot"))))
        assertFalse(MessengerGuard.chatOpen(self, TreeCompressor.compress(chat(subtitle = "1 204 подписчика"))))
        // Another person's chat keeps its subtitle («был(а) недавно») and is still that person's.
        val ivan = MessengerGuard.parse("напиши Ивану в телеграм привет")!!
        assertTrue(MessengerGuard.chatOpen(ivan, TreeCompressor.compress(chat(title = "Иван", subtitle = "@ivan"))))
    }

    // ---- the quick route («напиши привет в избранное») on the newer layout --------------------------------------------

    private fun telegram(search: () -> ScreenSnapshot, openedBot: Boolean = false): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(tg, "Telegram"))
        dev.snapshotHook = {
            val taps = dev.calls.filter { it.startsWith("tap(") }
            val typedTitle = dev.calls.any { it == "setText(Избранное)" || it == "setText(Saved Messages)" }
            val typedText = dev.calls.any { it == "setText(тест)" }
            val sub = if (openedBot) "бот" else null
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps.isEmpty() -> list
                taps.size == 1 && !typedTitle -> ScreenSnapshot(tg, 1080, 2400, listOf(field("")))
                taps.size == 1 -> search()
                taps.size == 2 && !typedText -> chat(subtitle = sub)
                taps.size == 2 -> chat(subtitle = sub, typed = "тест")
                else -> chat(subtitle = sub, sent = "тест")
            }
        }
        return dev
    }

    private fun quick(dev: FakeDeviceController, gate: FakeUserGate, model: ModelClient) =
        AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false, quickCommands = true)

    @Test fun theQuickRouteOpensTheOwnChatNotTheBotAndSendsAfterTheCard() = runTest {
        for (botFirst in listOf(false, true)) {
            val dev = telegram({ newSearch(botFirst = botFirst) })
            val gate = FakeUserGate()
            val model = K84NoModel()
            val done = quick(dev, gate, model).run(emptyList(), "открой телеграм и напиши тест в избранное", observeFirst = false).toList().last() as AgentEvent.Finished
            assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
            assertEquals(0, model.calls)
            val taps = dev.calls.filter { it.startsWith("tap(") }
            assertEquals(dev.calls.toString(), 3, taps.size)
            // The second touch is the own chat's row (420..560), never the bot's (720..860).
            val y = taps[1].substringAfter(',').substringBefore(')').toInt()
            assertTrue(taps.toString(), y in 420..560)
            assertTrue(gate.confirms.any { it.first == RiskCategory.SEND })
        }
    }

    @Test fun onlyTheBotInTheResultsIsAnHonestNotFoundAndNothingIsSent() = runTest {
        val dev = telegram({ newSearch(withOwn = false) })
        val gate = FakeUserGate()
        val done = quick(dev, gate, K84NoModel()).run(emptyList(), "Отправь себе в телеграм тест", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertTrue(done.note.toString(), done.note.orEmpty().startsWith("Не нашёл чат «Избранное»: ничего не отправлено."))
        assertTrue(done.note.toString(), done.note.orEmpty().contains("глобальный поиск: да, чужих с тем же именем: 1"))
        assertEquals(dev.calls.toString(), 1, dev.calls.count { it.startsWith("tap(") })
        assertTrue(gate.confirms.none { it.first == RiskCategory.SEND })
        assertTrue(dev.calls.none { it == "setText(тест)" })
    }

    // ---- the self-check S4 («Telegram, сухой прогон») -----------------------------------------------------------------

    @Test fun theDryRunReachesTheOwnChatInTheNewLayout() = runTest {
        val dev = telegram({ newSearch() })
        val (mark, _, lines) = TelegramDryRun(dev, pause = {}).run()
        assertEquals(lines.joinToString("\n") { it.text }, CheckMark.OK, mark)
        val taps = dev.calls.filter { it.startsWith("tap(") }
        assertEquals(dev.calls.toString(), 2, taps.size)
        assertTrue(taps.toString(), taps[1].substringAfter(',').substringBefore(')').toInt() in 420..560)
        // Only «Избранное» typed, into the search: nothing into the message field, the send button never touched.
        assertEquals(listOf("setText(Избранное)"), dev.calls.filter { it.startsWith("setText(") })
    }

    @Test fun theDryRunWithOnlyTheBotSaysWhatItSawAndTouchesNothingElse() = runTest {
        val dev = telegram({ newSearch(withOwn = false) })
        val (mark, _, lines) = TelegramDryRun(dev, pause = {}).run()
        assertEquals(CheckMark.FAIL, mark)
        val fail = lines.last { it.mark == CheckMark.FAIL }.text
        assertTrue(fail, fail.startsWith("В результатах нет «Избранное»"))
        assertTrue(fail, fail.contains("раздел «Глобальный поиск»: да, чужих с тем же названием: 1"))
        assertEquals(dev.calls.toString(), 1, dev.calls.count { it.startsWith("tap(") })
    }
}

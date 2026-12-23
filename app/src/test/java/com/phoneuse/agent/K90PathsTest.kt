package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.skills.DemoEvent
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.PathJournal
import com.phoneuse.agent.skills.Selector
import com.phoneuse.agent.skills.Skill
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.agent.skills.SkillStep
import com.phoneuse.agent.skills.SkillStore
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

private class K90Model : ModelClient {
    var calls = 0
    val inputs = ArrayList<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        inputs += input.toList()
        return ModelTurn("", listOf(InputItem.FunctionCall("end$calls", "finish", """{"summary":"Модель сделала","success":true}""")), null)
    }
}

/**
 * GOLOS K90 «Память путей работает надёжно»: the audit's findings, each by its number, on a phone that keeps its place:
 * an app opened again is where it was left, a touch leads on, «назад» leads back.
 */
class K90PathsTest {
    private val now = longArrayOf(1_000_000L)

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        PathDemo.clock = { now[0] }
        FuzzyAsk.clock = { now[0] }
        PathDemo.clear()
        FuzzyAsk.clear()
    }

    @After fun restore() {
        Lang.choose(null)
        PathDemo.clear()
        PathDemo.clock = { System.currentTimeMillis() }
        PathDemo.onNote = null
        FuzzyAsk.clear()
        FuzzyAsk.clock = { System.currentTimeMillis() }
    }

    private val app = "ru.school.diary"
    private var path = 0

    private fun node(
        text: String?, top: Int, desc: String? = null, hint: String? = null, editable: Boolean = false, id: String? = null,
        left: Int = 0, right: Int = 1080, children: List<UiNode> = emptyList(), clickable: Boolean = true,
    ) = UiNode(
        windowId = 0, path = listOf(path++), className = if (editable) "android.widget.EditText" else "android.widget.TextView", text = text,
        contentDescription = desc, hint = hint, viewId = id, bounds = Bounds(left, top, right, top + 120), clickable = clickable, editable = editable,
        children = children,
    )

    private fun screen(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(pkg, 1080, 2400, nodes.toList())

    /** The app: its screens by name (the first is its start) and where a touch on a label leads («экран/подпись» → экран). */
    private fun phone(screens: Map<String, ScreenSnapshot>, ways: Map<String, String> = emptyMap(), scrolled: ((Int) -> ScreenSnapshot)? = null): FakeDeviceController {
        val home = screen("com.android.launcher3", node("Дневник", 400))
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(app, "Дневник"), AppInfo("com.whatsapp", "WhatsApp"), AppInfo("ru.sberbankmobile", "СберБанк"))
        dev.snapshotHook = {
            var stack = emptyList<String>()
            var front = false
            var scrolls = 0
            for (c in dev.calls) {
                when {
                    c.startsWith("launchApp(") -> {
                        if (stack.isEmpty() || c.endsWith("fresh)")) stack = listOf(screens.keys.first())
                        front = true
                    }
                    c.startsWith("tap(") && front -> {
                        val (x, y) = c.removePrefix("tap(").removeSuffix(")").split(",").map { it.toInt() }
                        val at = stack.last()
                        val hit = screens.getValue(at).roots.firstOrNull { it.bounds.containsPoint(x, y) }
                        ways["$at/${hit?.text ?: hit?.contentDescription}"]?.let { stack = stack + it }
                    }
                    c.startsWith("scroll(") -> scrolls++
                    c == "globalAction(BACK)" -> if (stack.size > 1) stack = stack.dropLast(1) else front = false
                }
            }
            if (!front) home else scrolled?.invoke(scrolls) ?: screens.getValue(stack.last())
        }
        return dev
    }

    private fun diary(last: ScreenSnapshot = screen(app, node("Посещаемость отмечена", 200, clickable = false))) = phone(
        linkedMapOf(
            "main" to screen(app, node("Журнал", 300), node("Оценки", 600)),
            "journal" to screen(app, node("Отметить", 1800)),
            "marks" to screen(app, node("Пятёрка", 300)),
            "done" to last,
        ),
        mapOf("main/Журнал" to "journal", "main/Оценки" to "marks", "journal/Отметить" to "done"),
    )

    private fun book() = SkillBook(SkillStore(File(Files.createTempDirectory("k90").toFile(), "skills.json")))

    private val none: suspend () -> String = { "МОДЕЛЬ НЕ НАСТРОЕНА" }

    private suspend fun say(
        dev: FakeDeviceController, book: SkillBook, text: String, model: ModelClient = K90Model(), noModel: (suspend () -> String)? = none, gate: FakeUserGate = FakeUserGate(),
    ): String = when (
        val e = AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false, quickCommands = true, skills = book, noModel = noModel)
            .run(emptyList(), text, observeFirst = false).toList().last()
    ) {
        is AgentEvent.Finished -> "${e.status}: ${TaskReply.text(e.status, e.summary, e.note)}"
        is AgentEvent.Failed -> "FAILED: ${e.message}"
        else -> e.toString()
    }

    private fun tap(t: String) = SkillStep.Tap(Selector(text = listOf(t)))
    private fun taps(dev: FakeDeviceController) = dev.calls.filter { it.startsWith("tap(") }
    private val attendance get() = Skill("отметь посещаемость", listOf(SkillStep.OpenApp(app), tap("Журнал"), tap("Отметить")))

    private fun window(pkg: String) = PathDemo.feed(DemoEvent(DemoEvent.Kind.WINDOW, pkg, at = now[0]))
    private fun click(pkg: String, text: String?, desc: String? = null, id: String? = null) =
        PathDemo.feed(DemoEvent(DemoEvent.Kind.CLICK, pkg, listOfNotNull(text), desc, id, x = 5, y = 5, at = now[0]))
    private fun typed(pkg: String, text: String) =
        PathDemo.feed(DemoEvent(DemoEvent.Kind.TEXT, pkg, hint = "Сообщение", typed = text, editable = true, at = now[0]))
    private fun scroll(at: Long) = PathDemo.feed(DemoEvent(DemoEvent.Kind.SCROLL, app, direction = "down", at = at))

    // ---- C1 ----

    @Test fun c1ThePathRunsTwiceInARow() = runTest {
        val book = book().also { it.keep(attendance) }
        val dev = diary()
        repeat(2) { k -> say(dev, book, "отметь посещаемость").let { assertTrue("$k: $it", it.startsWith("COMPLETED")) } }
        assertEquals(4, taps(dev).size)
    }

    // ---- C2 ----

    @Test fun c2ALongerNameIsAnotherPersonAndIsPressedOnlyOnYes() = runTest {
        val book = book().also { it.keep(Skill("чат иван", listOf(SkillStep.OpenApp("com.whatsapp"), tap("Иван")))) }
        fun chats() = phone(
            linkedMapOf("main" to screen("com.whatsapp", node("Иван Петрович директор", 300)), "chat" to screen("com.whatsapp", node("Чат", 100))),
            mapOf("main/Иван Петрович директор" to "chat"),
        )
        val refused = chats()
        val no = FakeUserGate().also { it.askResult = "Нет" }
        val said = say(refused, book, "чат иван", gate = no)
        assertEquals("Кнопки «Иван» нет, есть «Иван Петрович директор». Нажать её?" to listOf("Да", "Нет"), no.asks.single())
        assertTrue(said, said.startsWith("FAILED"))
        assertEquals(emptyList<String>(), taps(refused))
        val agreed = chats()
        val yes = say(agreed, book, "чат иван", gate = FakeUserGate().also { it.askResult = "Да" })
        assertTrue(yes, yes.startsWith("COMPLETED"))
        assertEquals(1, taps(agreed).size)
    }

    @Test fun c2TheOppositeButtonIsNeverPressedNorOffered() = runTest {
        val book = book().also { it.keep(Skill("вход", listOf(SkillStep.OpenApp(app), tap("Войти")))) }
        val dev = phone(linkedMapOf("main" to screen(app, node("Не войти", 300))))
        val gate = FakeUserGate().also { it.askResult = "Да" }
        val said = say(dev, book, "вход", gate = gate)
        assertTrue(said, "нет кнопки «Войти»" in said)
        assertEquals(emptyList<String>(), taps(dev))
        assertTrue(gate.asks.isEmpty())
    }

    // ---- I1 ----

    @Test fun i1TheEndSaysWhereThePathStopped() = runTest {
        val book = book().also { it.keep(attendance) }
        val said = say(diary(), book, "отметь посещаемость")
        assertTrue(said, "Все шаги пройдены" in said)
        assertTrue(said, "Сейчас на экране: Дневник, Посещаемость отмечена" in said)
    }

    @Test fun i1AnErrorOrADeadButtonIsNotDone() = runTest {
        val book = book().also { it.keep(attendance) }
        val offline = say(diary(last = screen(app, node("Нет сети. Не отмечено", 200, clickable = false))), book, "отметь посещаемость")
        assertTrue(offline, offline.startsWith("PARTIAL") && "на экране написано: «Нет сети. Не отмечено»" in offline)
        val dead = phone(
            linkedMapOf("main" to screen(app, node("Журнал", 300)), "journal" to screen(app, node("Отметить", 1800))), mapOf("main/Журнал" to "journal"),
        )
        val said = say(dead, book, "отметь посещаемость")
        assertTrue(said, said.startsWith("PARTIAL") && "после кнопки «Отметить» экран не изменился" in said)
    }

    // ---- I2 ----

    @Test fun i2AWayBackTheRecordingCouldNotSeeIsFound() = runTest {
        val book = book()
        val dev = diary()
        say(dev, book, "смотри и запомни")
        window(app); click(app, "Оценки"); window(app); click(app, "Журнал"); click(app, "Отметить")
        val heard = say(dev, book, "готово")
        assertTrue(heard, "нажать «Журнал»" in heard)
        say(dev, book, "запомни как журнал класса")
        val said = say(dev, book, "журнал класса")
        assertTrue(said, said.startsWith("COMPLETED"))
        assertEquals(1, dev.calls.count { it == "globalAction(BACK)" })
    }

    // ---- I3 ----

    @Test fun i3ASystemWindowIsNotAnAppToOpen() = runTest {
        val book = book()
        val dev = diary()
        say(dev, book, "смотри и запомни")
        window(app); click(app, "Прикрепить")
        window("com.android.permissioncontroller"); click("com.android.permissioncontroller", "Разрешить")
        window("com.vendor.filechooser"); click("com.vendor.filechooser", "справка.pdf")
        window(app); click(app, "Сохранить")
        say(dev, book, "готово")
        assertEquals(listOf(SkillStep.OpenApp(app), tap("Прикрепить"), tap("справка.pdf"), tap("Сохранить")), book.lastPlan!!.steps)
    }

    // ---- I4 ----

    private suspend fun shown(dev: FakeDeviceController, book: SkillBook) {
        say(dev, book, "смотри и запомни как журнал класса")
        window(app); click(app, "Журнал")
        say(dev, book, "готово")
    }

    @Test fun i4TheShownPathWaitsForItsAnswer() = runTest {
        for (answer in listOf("да, сохрани путь", "сохрани", "Да, сохрани.", "запомни как журнал класса")) {
            val book = book()
            val dev = diary()
            shown(dev, book)
            now[0] += 3 * 3_600_000L
            say(dev, book, answer)
            assertEquals(answer, listOf("журнал класса"), book.saved().map { it.title })
        }
        // Something else said in between: the words that name the saving still mean it, a bare «да» is not its answer.
        val book = book()
        val dev = diary()
        shown(dev, book)
        say(dev, book, "напиши письмо начальнику про отпуск")
        say(dev, book, "да")
        assertTrue(book.saved().isEmpty())
        say(dev, book, "сохрани путь")
        assertEquals(1, book.saved().size)
        // «Нет» forgets it.
        val book2 = book()
        shown(dev, book2)
        say(dev, book2, "нет")
        say(dev, book2, "сохрани")
        assertTrue(book2.saved().isEmpty())
    }

    // ---- I5 ----

    @Test fun i5ABrokenPathAfterYesGoesToTheModel() = runTest {
        val book = book().also { it.keep(attendance) }
        val dev = phone(
            linkedMapOf("main" to screen(app, node("Журнал", 300)), "journal" to screen(app, node("Оценки", 1800))), mapOf("main/Журнал" to "journal"),
        )
        val model = K90Model()
        val asked = say(dev, book, "отметь быстро посещаемость класса", model, noModel = null)
        assertTrue(asked, "Повторить путь" in asked)
        say(dev, book, "да", model, noModel = null)
        assertEquals(1, model.calls)
        assertTrue(model.inputs.single().any { it is InputItem.UserText && "stopped at step 3 of 3" in it.text })
    }

    // ---- I6 ----

    @Test fun i6ACounterATimeAndATailMayChange() = runTest {
        for ((was, isNow) in listOf("Корзина (2)" to "Корзина (3)", "Чаты, 5 непрочитанных" to "Чаты, 1 непрочитанное", "Мама, привет, 12:30" to "Мама, пока, вчера")) {
            val book = book()
            val dev = phone(linkedMapOf("main" to screen(app, node(isNow, 300)), "next" to screen(app, node("Дальше", 100))), mapOf("main/$isNow" to "next"))
            say(dev, book, "смотри и запомни")
            window(app); click(app, was)
            say(dev, book, "готово")
            say(dev, book, "запомни как открой штуку мою")
            val said = say(dev, book, "открой штуку мою")
            assertTrue("$was -> $isNow: $said", said.startsWith("COMPLETED"))
            // A path saved before K90 holds the whole label.
            val old = book().also { it.keep(Skill("старый путь", listOf(SkillStep.OpenApp(app), tap(was)))) }
            val oldSaid = say(dev, old, "старый путь")
            assertTrue("$was -> $isNow: $oldSaid", oldSaid.startsWith("COMPLETED"))
        }
    }

    @Test fun i6TheViewIdIsTheSpareMark() = runTest {
        val book = book()
        fun dev(id: String, vararg more: UiNode) = phone(
            linkedMapOf("main" to screen(app, node("Классный журнал", 300, id = id), *more), "next" to screen(app, node("Дальше", 100))), mapOf("main/Классный журнал" to "next"),
        )
        say(dev("x"), book, "смотри и запомни")
        window(app); click(app, "Посещения", id = "$app:id/tab_journal")
        say(dev("x"), book, "готово")
        say(dev("x"), book, "запомни как журнал класса")
        // Read back from the file, as after a restart.
        val same = say(dev("$app:id/tab_journal"), book, "журнал класса")
        assertTrue(same, same.startsWith("COMPLETED"))
        // Two with that id: it says nothing.
        val two = dev("$app:id/tab_journal", node("Другое", 700, id = "$app:id/tab_journal"))
        assertTrue(say(two, book, "журнал класса").startsWith("FAILED"))
        assertEquals(emptyList<String>(), taps(two))
    }

    // ---- I7 ----

    @Test fun i7TheListIsScrolledToTheElementNotByTheFlings() = runTest {
        val book = book()
        val dev = phone(linkedMapOf("main" to screen(app)), scrolled = { k -> if (k >= 6) screen(app, node("Группа 7Б", 300)) else screen(app, node("Строка $k", 300)) })
        say(dev, book, "смотри и запомни")
        window(app)
        repeat(25) { scroll(100L * it) }
        click(app, "Группа 7Б")
        say(dev, book, "готово")
        say(dev, book, "запомни как моя группа")
        say(dev, book, "моя группа")
        assertEquals(6, dev.calls.count { it.startsWith("scroll(") })
        assertEquals(1, taps(dev).size)
    }

    // ---- I8 ----

    @Test fun i8WithoutAModelTheRealReasonIsSaid() = runTest {
        val book = book()
        val dev = diary()
        suspend fun hears(said: String, part: String) = say(dev, book, said).let { assertTrue("$said -> $it", part in it) }
        hears("открой вайбер", "Такого приложения на телефоне нет: «вайбер»")
        hears("открой сбербанк", "не открываю банковские приложения и никогда ими не управляю")
        hears("запомни как журнал", "Нечего запоминать: сначала покажите путь")
        hears("открой дневник и отметь посещаемость", "«Дневник» открыл, остальное без нейросети пока не умею")
        assertEquals(1, dev.calls.count { it.startsWith("launchApp(") })
        // Where only the model is missing, that is still the reason.
        hears("напиши письмо начальнику про отпуск", "МОДЕЛЬ НЕ НАСТРОЕНА")
    }

    // ---- I9 ----

    @Test fun i9OneFlingDoesNotEatTheRecordingAndABreakIsSaid() = runTest {
        val book = book()
        val dev = diary()
        say(dev, book, "смотри и запомни")
        window(app); click(app, "Журнал")
        repeat(400) { scroll(10L * it) }
        click(app, "Отметить")
        assertTrue(PathDemo.recording)
        say(dev, book, "готово").let { assertTrue(it, "нажать «Отметить»" in it) }
        // The time is over: said at once and at «готово».
        val notes = ArrayList<String>()
        PathDemo.onNote = { notes += it }
        say(dev, book, "смотри и запомни")
        window(app); click(app, "Журнал")
        now[0] += PathDemo.TTL_MS + 1
        click(app, "Отметить")
        assertEquals(1, notes.size)
        say(dev, book, "готово").let { assertTrue(it, "Запись оборвалась через 15 минут" in it) }
        // Too long a path is not «ни одного шага».
        say(dev, book, "смотри и запомни")
        window(app)
        repeat(31) { click(app, "Кнопка номер $it х") }
        say(dev, book, "готово").let { assertTrue(it, "Путь слишком длинный: больше 30 шагов" in it) }
    }

    @Test fun i9WithTheServiceOffNothingIsPromised() = runTest {
        val dev = diary().also { it.unavailable = true }
        val said = say(dev, book(), "смотри и запомни")
        assertFalse(said, "Показывайте" in said)
        assertTrue(said, "служба специальных возможностей Lucirion Voice выключена" in said)
        assertFalse(PathDemo.open)
    }

    @Test fun aForgottenRecordingDoesNotComeBackHoursLater() = runTest {
        val book = book()
        val dev = diary()
        say(dev, book, "смотри и запомни")
        window(app); click(app, "Журнал")
        now[0] += 4 * 3_600_000L
        say(dev, book, "хватит").let { assertFalse(it, "Записал" in it) }
    }

    // ---- I11, S11 ----

    @Test fun i11AnEmptiedFieldIsNotTyping() = runTest {
        val book = book()
        val dev = diary()
        say(dev, book, "смотри и запомни")
        window(app); typed(app, "п"); typed(app, "привет"); click(app, null, desc = "Отправить"); typed(app, "")
        say(dev, book, "готово")
        assertEquals(1, book.lastPlan!!.steps.count { it is SkillStep.Type })
        assertTrue(book.lastPlan!!.steps.last() is SkillStep.Tap)
    }

    @Test fun s11ADigitsKeyIsNeverRecorded() = runTest {
        // From the model's journal: a pad that does not call itself one, by its number and by its point.
        val pad = TreeCompressor.compress(screen(app, node("5", 300), node("2 ABC", 600), node("Дальше", 900)))
        for (args in listOf("""{"index":1}""", """{"index":2}""", """{"x":500,"y":350}""")) {
            val j = PathJournal()
            j.record("open_app", null, null, pad, ok = true, launched = app)
            j.record("tap", Json.parseToJsonElement(args) as JsonObject, pad, pad, ok = true)
            j.record("tap", Json.parseToJsonElement("""{"index":3}""") as JsonObject, pad, pad, ok = true)
            assertNull(args, j.skill())
        }
        // A model's whole plan with a digit.
        val planned = PathJournal()
        planned.plan(listOf(SkillStep.OpenApp(app), tap("5"), tap("Дальше")))
        assertNull(planned.skill())
        // From the owner's hands: by text, by letters under the digit, by the key's id, by bare points.
        val book = book()
        val dev = diary()
        say(dev, book, "смотри и запомни")
        window(app); click(app, "Журнал"); click(app, "5"); click(app, "2 ABC"); click(app, null, desc = "Цифра 7")
        PathDemo.feed(DemoEvent(DemoEvent.Kind.CLICK, app, viewId = "$app:id/digit_4", at = now[0]))
        repeat(4) { click(app, null) }
        click(app, "Отметить")
        say(dev, book, "готово").let { assertTrue(it, "Нажатия на цифры не записаны" in it) }
        assertEquals(attendance.steps, book.lastPlan!!.steps)
    }
}

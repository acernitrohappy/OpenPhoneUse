package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.skills.DemoEvent
import com.phoneuse.agent.skills.PathBuild
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.PathJournal
import com.phoneuse.agent.skills.PathMatch
import com.phoneuse.agent.skills.PathPhrases
import com.phoneuse.agent.skills.PathRaw
import com.phoneuse.agent.skills.Selector
import com.phoneuse.agent.skills.Skill
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.agent.skills.SkillJson
import com.phoneuse.agent.skills.SkillStep
import com.phoneuse.agent.skills.SkillStore
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Answers with [turns] in order (then a plain finish), counting its calls and keeping what each carried. */
private class K86Model(turns: List<ModelTurn> = emptyList()) : ModelClient {
    private val queue = ArrayDeque(turns)
    var calls = 0
    val inputs = ArrayList<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        inputs += input.toList()
        return queue.removeFirstOrNull() ?: ModelTurn("", listOf(InputItem.FunctionCall("end$calls", "finish", """{"summary":"Готово","success":true}""")), null)
    }
}

/**
 * GOLOS K86 «Память путей», without a model: a path gone once — a model's run that ended done, or the owner's own hands
 * («смотри и запомни» … «готово») — is kept only on the owner's words and repeated by the code by its phrase or a close
 * one; a broken step is said honestly, a send in it still asks on its card, and none of it needs a model.
 */
class K86PathMemoryTest {
    private val now = longArrayOf(1_000_000L)

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        PathDemo.clock = { now[0] }
        PathDemo.clear()
        FuzzyAsk.clear()
    }

    @After fun restore() {
        Lang.choose(null)
        PathDemo.clear()
        PathDemo.clock = { System.currentTimeMillis() }
        PathDemo.onNote = null
        FuzzyAsk.clear()
    }

    private val tg = "org.telegram.messenger"
    private val school = "ru.school.diary"
    private var path = 0

    private fun node(
        text: String?, top: Int, desc: String? = null, hint: String? = null, editable: Boolean = false, password: Boolean = false,
        cls: String = "android.widget.TextView", id: String? = null, left: Int = 0, right: Int = 1080,
    ) = UiNode(
        windowId = 0, path = listOf(path++), className = cls, text = text, contentDescription = desc, hint = hint, viewId = id,
        bounds = Bounds(left, top, right, top + 120), clickable = true, editable = editable, password = password,
    )

    private fun screen(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(pkg, 1080, 2400, nodes.toList())

    private val home = screen("com.android.launcher3", node("Дневник", 400))

    private fun book(): Pair<SkillBook, File> {
        val dir = Files.createTempDirectory("k86").toFile()
        val file = File(dir, "skills.json")
        return SkillBook(SkillStore(file)) to file
    }

    private fun loop(dev: FakeDeviceController, gate: FakeUserGate, model: ModelClient, book: SkillBook, noModel: (suspend () -> String)? = null) =
        AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false, quickCommands = true, skills = book, noModel = noModel)

    private suspend fun say(dev: FakeDeviceController, book: SkillBook, text: String, model: ModelClient = K86Model(), gate: FakeUserGate = FakeUserGate(), noModel: (suspend () -> String)? = null): AgentEvent.Finished =
        loop(dev, gate, model, book, noModel).run(emptyList(), text, observeFirst = false).toList().last() as AgentEvent.Finished

    // ---- the school diary: «отметь посещаемость» -------------------------------------------------------------------

    /** The diary: its main screen, the journal, the mark button (missing when [broken]). */
    private fun diary(broken: Boolean = false): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(school, "Дневник"), AppInfo(tg, "Telegram"), AppInfo("ru.sberbankmobile", "СберБанк"))
        dev.snapshotHook = {
            val taps = dev.calls.count { it.startsWith("tap(") }
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps == 0 -> screen(school, node("Журнал", 300, id = "$school:id/tab_journal"), node("Расписание", 500))
                taps == 1 -> screen(school, node("7 «Б» класс", 200), if (broken) node("Оценки", 1800) else node("Отметить", 1800, id = "$school:id/mark"))
                else -> screen(school, node("Посещаемость отмечена", 600, cls = "android.widget.TextView"))
            }
        }
        return dev
    }

    private val attendance = Skill(
        "отметь посещаемость",
        listOf(SkillStep.OpenApp(school), SkillStep.Tap(Selector(text = listOf("Журнал"))), SkillStep.Tap(Selector(text = listOf("Отметить")))),
    )

    // ---- 1. the demonstration -------------------------------------------------------------------------------------

    private fun click(pkg: String, text: String? = null, desc: String? = null, id: String? = null, editable: Boolean = false, x: Int? = null, y: Int? = null) =
        DemoEvent(DemoEvent.Kind.CLICK, pkg, listOfNotNull(text), desc, id, editable = editable, x = x, y = y, at = now[0])

    private fun window(pkg: String) = DemoEvent(DemoEvent.Kind.WINDOW, pkg, at = now[0])

    private fun scroll(pkg: String, dir: String, at: Long) = DemoEvent(DemoEvent.Kind.SCROLL, pkg, direction = dir, at = at)

    private fun typed(pkg: String, text: String, hint: String? = null, password: Boolean = false, id: String? = null) =
        DemoEvent(DemoEvent.Kind.TEXT, pkg, hint = hint, password = password, viewId = id, typed = text, editable = true, at = now[0])

    @Test fun aDemonstrationBecomesAPathFoundByWordsAndIsKeptOnlyOnTheOwnersWords() = runTest {
        val (book, file) = book()
        val dev = diary()
        val start = say(dev, book, "Смотри и запомни")
        assertEquals(TaskStatus.COMPLETED, start.status)
        assertEquals("Показывайте. Скажите «готово», когда закончите.", start.summary)
        assertTrue(PathDemo.recording)
        // The owner's hands: the home screen, the diary, the journal (scrolled to), «Отметить»; GOLOS itself is not recorded.
        PathDemo.feed(window("com.golosai.app"))
        PathDemo.feed(click("com.android.launcher3", "Дневник"))
        PathDemo.feed(window(school))
        PathDemo.feed(click(school, "Журнал", id = "$school:id/tab_journal", x = 540, y = 360))
        // A fling is many scroll events, and down-up cancel out.
        PathDemo.feed(scroll(school, "down", 10))
        PathDemo.feed(scroll(school, "down", 100))
        PathDemo.feed(scroll(school, "down", 1000))
        PathDemo.feed(scroll(school, "up", 1100))
        PathDemo.feed(scroll(school, "down", 3000))
        PathDemo.feed(click(school, "Отметить", x = 540, y = 1860))
        PathDemo.feed(click("com.golosai.app", "Готово"))
        val done = say(dev, book, "готово")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertTrue(done.summary, done.summary.startsWith("Записал шагов — 4: открыть «Дневник», нажать «Журнал», прокрутить до «Отметить», нажать «Отметить»."))
        assertTrue(done.summary, done.summary.endsWith("Как назвать этот путь? Скажите: запомни как <фраза>."))
        assertFalse(PathDemo.open)
        val held = book.lastPlan!!
        assertEquals(SkillStep.OpenApp(school), held.steps[0])
        // By text, never by a point, when the element has words.
        assertEquals(SkillStep.Tap(Selector(text = listOf("Журнал"))), held.steps[1])
        assertEquals(SkillStep.ScrollUntil(Selector(text = listOf("Отметить")), "down", 4), held.steps[2])
        assertEquals(SkillStep.Tap(Selector(text = listOf("Отметить"))), held.steps[3])
        assertTrue(held.steps.none { it is SkillStep.Tap && it.x != null })
        // Nothing on disk until the owner names it.
        assertFalse(file.exists())
        val saved = say(dev, book, "Запомни как отметь посещаемость")
        assertEquals(saved.toString(), TaskStatus.COMPLETED, saved.status)
        assertEquals("Запомнил путь «отметь посещаемость» (шагов: 4). Скажите «отметь посещаемость», чтобы повторить.", saved.summary)
        val kept = SkillStore(file).all().single()
        assertEquals("отметь посещаемость", kept.title)
        assertEquals(held.steps, kept.steps)
        // Through JSON and back (the store's own form), with a bare point only where it was kept.
        assertEquals(kept.steps, SkillJson.parse(SkillJson.encode(kept), maxSteps = SkillJson.MAX_PATH_STEPS, points = true).steps)
    }

    @Test fun aDemonstrationNamedAtTheStartAsksYesBeforeItIsKept() = runTest {
        val (book, file) = book()
        val dev = diary()
        say(dev, book, "смотри и запомни как журнал")
        PathDemo.feed(window(school))
        PathDemo.feed(click(school, "Журнал"))
        val asked = say(dev, book, "стоп запись")
        assertTrue(asked.summary, asked.summary.endsWith("Сохранить как «журнал»? Скажите «да» или «нет»."))
        assertFalse(file.exists())
        val no = say(dev, book, "нет")
        assertEquals("Хорошо, не сохранил.", no.summary)
        assertFalse(file.exists())
        // Again, and «да».
        say(dev, book, "смотри и запомни как журнал")
        PathDemo.feed(window(school))
        PathDemo.feed(click(school, "Журнал"))
        say(dev, book, "готово")
        val yes = say(dev, book, "да")
        assertEquals(yes.toString(), TaskStatus.COMPLETED, yes.status)
        assertEquals(listOf("журнал"), SkillStore(file).all().map { it.title })
    }

    @Test fun theStopButtonEndsTheRecordingAndItsStepsWaitForTheName() = runTest {
        val (book, file) = book()
        val dev = diary()
        say(dev, book, "запиши путь")
        PathDemo.feed(window(school))
        PathDemo.feed(click(school, "Журнал"))
        PathDemo.halt()
        assertFalse(PathDemo.recording)
        PathDemo.feed(click(school, "Расписание"))
        val saved = say(dev, book, "запомни как журнал")
        assertEquals(saved.toString(), TaskStatus.COMPLETED, saved.status)
        assertEquals(listOf(SkillStep.OpenApp(school), SkillStep.Tap(Selector(text = listOf("Журнал")))), SkillStore(file).all().single().steps)
    }

    // ---- 2. passwords, codes and banks are never recorded --------------------------------------------------------------

    @Test fun passwordsCodesAndBankAppsAreNotRecorded() = runTest {
        val (book, _) = book()
        val dev = diary()
        val notes = ArrayList<String>()
        PathDemo.onNote = { notes += it }
        say(dev, book, "научись")
        // A bank: nothing in it is taken, and the owner hears why.
        PathDemo.feed(window("ru.sberbankmobile"))
        PathDemo.feed(click("ru.sberbankmobile", "Перевести"))
        PathDemo.feed(typed("ru.sberbankmobile", "5000", hint = "Сумма"))
        assertEquals(listOf(PathDemo.BANK_NOTE), notes)
        // Telegram's sign-in: a password, a PIN pad, an SMS code.
        PathDemo.feed(window(tg))
        PathDemo.feed(click(tg, "Войти"))
        PathDemo.feed(click(tg, null, editable = true))
        PathDemo.feed(typed(tg, "Qwerty!23", password = true))
        PathDemo.feed(click(tg, "1"))
        PathDemo.feed(click(tg, "7"))
        PathDemo.feed(typed(tg, "4821", hint = "Код из SMS"))
        PathDemo.feed(typed(tg, "Ваш код: 55123", id = "$tg:id/note"))
        PathDemo.feed(click(tg, "Продолжить"))
        val done = say(dev, book, "готово")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertTrue(done.summary, "В банковском приложении не записывал: Lucirion Voice не работает с банковскими приложениями." in done.summary)
        assertTrue(done.summary, "Пароли и коды не записаны." in done.summary)
        val skill = book.lastPlan!!
        assertEquals(listOf(SkillStep.OpenApp(tg), SkillStep.Tap(Selector(text = listOf("Войти"))), SkillStep.Tap(Selector(text = listOf("Продолжить")))), skill.steps)
        val json = SkillJson.encode(skill).toString()
        for (secret in listOf("Qwerty", "4821", "55123", "5000", "sberbank", "Перевести", "\"1\"", "\"7\"")) assertFalse("$secret in $json", secret in json)
        // Typed values are never held, not even in memory: only where text was typed, as a blank.
        PathDemo.start(null, withText = true)
        PathDemo.feed(window(tg))
        PathDemo.feed(typed(tg, "привет маме", hint = "Сообщение"))
        val r = PathDemo.finish()
        assertEquals(SkillStep.Type(Selector(any = listOf("Сообщение"), role = Selector.Role.FIELD), PathBuild.TEXT_MARK), r.skill!!.steps[1])
        assertFalse("привет" in SkillJson.encode(r.skill!!).toString())
    }

    @Test fun aModelsRunInABankAppLeavesNoPathAndATypedCodeNoStep() {
        val bank = com.phoneuse.screen.TreeCompressor.compress(screen("ru.sberbankmobile", node("Перевести", 300)))
        val j = PathJournal()
        j.record("open_app", null, null, bank, ok = true, launched = "ru.sberbankmobile")
        assertNull(j.skill())
        val login = com.phoneuse.screen.TreeCompressor.compress(screen(tg, node("", 300, hint = "Пароль", editable = true, password = true, cls = "android.widget.EditText"), node("Войти", 600)))
        val k = PathJournal()
        k.record("open_app", null, null, login, ok = true, launched = tg)
        k.record("type_text", kotlinx.serialization.json.Json.parseToJsonElement("""{"index":1,"text":"Qwerty"}""") as kotlinx.serialization.json.JsonObject, login, login, ok = true)
        k.record("tap", kotlinx.serialization.json.Json.parseToJsonElement("""{"index":2}""") as kotlinx.serialization.json.JsonObject, login, login, ok = true)
        assertTrue(k.secret)
        assertEquals(listOf(SkillStep.OpenApp(tg), SkillStep.Tap(Selector(text = listOf("Войти")))), k.skill()!!.steps)
    }

    // ---- 3. the path by its phrase, and by a close one -------------------------------------------------------------------

    @Test fun aSavedPathRunsOnANewWordingWithoutTheModel() = runTest {
        val (book, _) = book()
        book.keep(attendance)
        val model = K86Model()
        // Its own phrase.
        val dev = diary()
        val own = say(dev, book, "Отметь посещаемость", model)
        assertEquals(own.toString(), TaskStatus.COMPLETED, own.status)
        assertEquals("Готово: путь «отметь посещаемость», шагов: 3.", own.summary)
        // A close wording: run at once.
        val close = say(diary(), book, "отметить посещаемость", model)
        assertEquals(close.toString(), TaskStatus.COMPLETED, close.status)
        // A looser one: asked first («да / нет»), then run on «да».
        val dev3 = diary()
        val asked = say(dev3, book, "отметь посещаемость сегодня пожалуйста", model)
        assertEquals("Повторить путь «отметь посещаемость»? Да или нет.", asked.summary)
        assertTrue(dev3.calls.none { it.startsWith("tap(") })
        val yes = say(dev3, book, "да", model)
        assertEquals(yes.toString(), TaskStatus.COMPLETED, yes.status)
        assertEquals(2, dev3.calls.count { it.startsWith("tap(") })
        // Something else is not taken for it.
        assertNull(PathMatch.best("открой посещаемость в дневнике завтра", listOf(attendance))?.takeIf { it.sure })
        assertNull(PathMatch.best("отметь", listOf(attendance)))
        assertEquals(0, model.calls)
    }

    // ---- 4. a broken step is said honestly ----------------------------------------------------------------------------

    @Test fun aBrokenStepWithoutAModelIsSaidHonestly() = runTest {
        val (book, _) = book()
        book.keep(attendance)
        val model = K86Model()
        val done = say(diary(broken = true), book, "отметь посещаемость", model, noModel = { "Модель не настроена" })
        assertEquals(done.toString(), TaskStatus.FAILED, done.status)
        assertEquals("Путь «отметь посещаемость» сломался на шаге 3: нет кнопки «Отметить». Покажите заново: смотри и запомни.", done.note)
        assertEquals(0, model.calls)
    }

    @Test fun aBrokenStepWithAModelGoesOnWithTheModel() = runTest {
        val (book, _) = book()
        book.keep(attendance)
        val model = K86Model()
        val done = say(diary(broken = true), book, "отметь посещаемость", model)
        assertEquals(1, model.calls)
        val note = model.inputs.first().filterIsInstance<InputItem.UserText>().joinToString("\n") { it.text }
        assertTrue(note, "The owner's saved path «отметь посещаемость» stopped at step 3 of 3" in note)
        assertEquals(TaskStatus.COMPLETED, done.status)
    }

    // ---- 5. a send inside a recorded path still asks on its card ------------------------------------------------------

    private fun telegram(): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(tg, "Telegram"))
        dev.snapshotHook = {
            val taps = dev.calls.count { it.startsWith("tap(") }
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps == 0 -> screen(tg, node(null, 80, desc = "Поиск", cls = "android.widget.ImageButton", left = 900), node("Мама", 400))
                taps == 1 -> screen(
                    tg,
                    node(null, 80, desc = "Назад", cls = "android.widget.ImageButton", right = 120),
                    node("Мама", 80, left = 150, right = 700),
                    node("Скоро буду", 2200, hint = "Сообщение", editable = true, cls = "android.widget.EditText", right = 900),
                    node(null, 2200, desc = "Отправить", cls = "android.widget.ImageButton", left = 940),
                )
                else -> screen(tg, node("Мама", 80, left = 150, right = 700), node("Скоро буду", 1800))
            }
        }
        return dev
    }

    private val toMom = Skill(
        "напомни маме",
        listOf(SkillStep.OpenApp(tg), SkillStep.Tap(Selector(text = listOf("Мама"))), SkillStep.Tap(Selector(desc = listOf("Отправить")))),
    )

    @Test fun aSendInARecordedPathShowsItsCardAndANoStopsIt() = runTest {
        val (book, _) = book()
        book.keep(toMom)
        val gate = FakeUserGate()
        val dev = telegram()
        val done = say(dev, book, "напомни маме", gate = gate, noModel = { "Модель не настроена" })
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertTrue(gate.confirms.toString(), gate.confirms.any { it.first == RiskCategory.SEND })
        // «Нет» on the card: the send is not made, and the path never answers the card itself.
        val no = FakeUserGate().also { it.confirmResult = false }
        val dev2 = telegram()
        val stopped = say(dev2, book, "напомни маме", gate = no, noModel = { "Модель не настроена" })
        assertEquals(TaskStatus.FAILED, stopped.status)
        assertTrue(no.confirms.any { it.first == RiskCategory.SEND })
        assertEquals(1, dev2.calls.count { it.startsWith("tap(") })
    }

    // ---- 6. no model at all -------------------------------------------------------------------------------------------

    @Test fun withoutAnyModelTheQuickWaysAndPathsRunAndTheRestSaysWhy() = runTest {
        val (book, _) = book()
        book.keep(attendance)
        val model = K86Model()
        val why = "Мозг не выбран: скачайте модель или подключите компьютер."
        val path = say(diary(), book, "отметь посещаемость", model, noModel = { why })
        assertEquals(path.toString(), TaskStatus.COMPLETED, path.status)
        val teach = say(diary(), book, "смотри и запомни", model, noModel = { why })
        assertEquals(TaskStatus.COMPLETED, teach.status)
        PathDemo.clear()
        // As before K86: the run ends with the reason (and its fix button), the stand-in never called.
        val other = loop(diary(), FakeUserGate(), model, book, noModel = { why }).run(emptyList(), "напиши письмо начальнику про отпуск", observeFirst = false).toList().last()
        assertEquals(AgentEvent.Failed(why), other)
        assertEquals(0, model.calls)
    }

    @Test fun theRunnerRunsWithoutAModelOnAStandInThatIsNeverCalled() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val runner = File(dir, "com/phoneuse/app/AgentRunner.kt").readText()
        // K85's line stays, and only when nothing answers does the stand-in come, for the user's own words.
        assertTrue(runner.contains("if (own != null && QuickRun.likely(quickOn, text)) own else pcOrOwn(st, own) }\n                ?: NoModelBackend.stub(quickOn)"))
        assertTrue(runner.contains("noModel = if (backend === NoModelBackend) noModelWhy(st, pcNotice) else null"))
        assertTrue(runner.contains("if (backend == null || refusal != null || backend === NoModelBackend) return"))
        val stand = File(dir, "com/phoneuse/app/NoModelBackend.kt").readText()
        assertTrue(stand.contains("override val mode: AuthMode get() = AuthMode.LOCAL"))
        assertTrue(stand.contains("fun stub(quickOn: Boolean): ModelBackend? = if (quickOn) this else null"))
    }

    // ---- 7. a model's done run offers its path ------------------------------------------------------------------------

    private fun call(id: String, name: String, args: String) = ModelTurn(null, listOf(InputItem.FunctionCall(id, name, args)), null)

    @Test fun aModelsDoneRunOffersItsPathAndKeepsNothingByItself() = runTest {
        val (book, file) = book()
        val dev = diary()
        // The model goes step by step: open, look, tap «Журнал», look, scroll down and up, tap «Отметить», finish.
        val model = K86Model(
            listOf(
                call("a", "open_app", """{"name":"Дневник"}"""),
                call("b", "get_screen", "{}"),
                call("c", "tap", """{"index":1}"""),
                call("d", "scroll", """{"direction":"down"}"""),
                call("e", "scroll", """{"direction":"up"}"""),
                call("f", "tap", """{"index":2}"""),
                call("g", "finish", """{"summary":"Отметил посещаемость","success":true}"""),
            ),
        )
        val done = say(dev, book, "отметь посещаемость в дневнике", model)
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals("Отметил посещаемость\nЗапомнить этот путь? Скажите: запомни как <фраза>.", done.summary)
        assertFalse(file.exists())
        val held = book.lastPlan!!
        assertEquals(
            listOf(SkillStep.OpenApp(school), SkillStep.Tap(Selector(text = listOf("Журнал"))), SkillStep.Tap(Selector(text = listOf("Отметить")))),
            held.steps,
        )
        val saved = say(diary(), book, "запомни как отметь посещаемость")
        assertEquals(saved.toString(), TaskStatus.COMPLETED, saved.status)
        assertEquals(held.steps, SkillStore(file).all().single().steps)
    }

    @Test fun typedTextIsABlankAndIsKeptOnlyWithText() {
        val raw = listOf(
            PathRaw.Open(tg),
            PathRaw.Tap(Selector(desc = listOf("Поиск"))),
            PathRaw.Tap(Selector(role = Selector.Role.FIELD), field = true),
            PathRaw.Type(Selector(any = listOf("Поиск"), role = Selector.Role.FIELD)),
            PathRaw.Type(Selector(any = listOf("Поиск"), role = Selector.Role.FIELD), submit = true),
            PathRaw.Tap(Selector(text = listOf("Файлы"))),
            PathRaw.Back,
            PathRaw.Tap(Selector(text = listOf("Мама"))),
            PathRaw.Back,
        )
        val skill = PathBuild.skill(raw)!!
        // The field's tap goes (the type step finds it), keystrokes are one step, a look and back goes, a trailing back too.
        assertEquals(
            listOf(
                SkillStep.OpenApp(tg), SkillStep.Tap(Selector(desc = listOf("Поиск"))),
                SkillStep.Type(Selector(any = listOf("Поиск"), role = Selector.Role.FIELD), PathBuild.TEXT_MARK, submit = true),
                SkillStep.Tap(Selector(text = listOf("Мама"))),
            ),
            skill.steps,
        )
        assertEquals(listOf(PathBuild.TEXT), skill.params)
        assertEquals(2, PathBuild.forSave(skill, withText = false)!!.steps.size)
        assertEquals(skill, PathBuild.forSave(skill, withText = true))
        // A send's touch then back is never dropped as a look.
        val send = PathBuild.skill(listOf(PathRaw.Open(tg), PathRaw.Tap(Selector(desc = listOf("Отправить"))), PathRaw.Back, PathRaw.Tap(Selector(text = listOf("Мама")))))!!
        assertTrue(send.steps.contains(SkillStep.Tap(Selector(desc = listOf("Отправить")))))
        // The phrase with the text: «напиши маме <текст>».
        val m = PathMatch.best("напиши маме скоро буду", listOf(skill.copy(title = "напиши маме")))!!
        assertEquals(1.0, m.score, 0.0)
        assertEquals("скоро буду", m.text)
    }

    // ---- 8. listing and forgetting --------------------------------------------------------------------------------------

    @Test fun pathsAreListedAndForgottenOnlyAfterYes() = runTest {
        val (book, file) = book()
        book.keep(attendance)
        book.keep(toMom)
        val dev = diary()
        val listed = say(dev, book, "Какие пути ты знаешь")
        assertEquals("Я знаю пути: «отметь посещаемость», «напомни маме». Скажите фразу пути, чтобы повторить его, или «забудь путь <фраза>».", listed.summary)
        assertEquals(say(dev, book, "мои навыки").status, TaskStatus.COMPLETED)
        val asked = say(dev, book, "забудь путь напомни маме")
        assertEquals("Удалить путь «напомни маме»? Скажите «да» или «нет».", asked.summary)
        assertEquals(2, SkillStore(file).all().size)
        assertEquals("Хорошо, путь «напомни маме» остаётся.", say(dev, book, "нет").summary)
        assertEquals(2, SkillStore(file).all().size)
        say(dev, book, "забудь путь напомни маме")
        val yes = say(dev, book, "да")
        assertEquals("Удалил путь «напомни маме».", yes.summary)
        assertEquals(listOf("отметь посещаемость"), SkillStore(file).all().map { it.title })
        // «Да» without a question is not taken for one.
        assertNull(PathPhrases.parse("да"))
        val unknown = say(dev, book, "забудь путь куда-то")
        assertEquals(TaskStatus.FAILED, unknown.status)
        // Settings › Skills lists the same store and deletes from it (SkillsPage: book.saved(), book.delete(title)).
        assertTrue(book.delete("отметь посещаемость"))
        assertTrue(SkillStore(file).all().isEmpty())
    }

    @Test fun thePhrasesAreReadByRule() {
        assertEquals(PathPhrases.Ask.Teach(null, false), PathPhrases.parse("Смотри и запомни"))
        assertEquals(PathPhrases.Ask.Teach("отметь посещаемость", false), PathPhrases.parse("смотри и запомни как отметь посещаемость"))
        assertEquals(PathPhrases.Ask.Teach(null, true), PathPhrases.parse("смотри и запомни с текстом"))
        assertEquals(PathPhrases.Ask.Teach(null, false), PathPhrases.parse("Запиши путь"))
        assertEquals(PathPhrases.Ask.Teach(null, false), PathPhrases.parse("научись"))
        assertEquals(PathPhrases.Ask.Save("напиши маме", true), PathPhrases.parse("запомни как напиши маме с текстом"))
        assertEquals(PathPhrases.Ask.Save("утро", false), PathPhrases.parse("Запомни это как «утро»"))
        // K59's own words stay K59's.
        assertNull(PathPhrases.parse("запомни как навык котики"))
        assertNull(PathPhrases.parse("готово"))
        assertEquals(PathPhrases.Ask.Finish, PathPhrases.parse("Готово", recording = true))
        assertEquals(PathPhrases.Ask.Finish, PathPhrases.parse("стоп запись", recording = true))
        assertEquals(PathPhrases.Ask.List, PathPhrases.parse("какие пути ты знаешь"))
        assertEquals(PathPhrases.Ask.Forget("утро"), PathPhrases.parse("забудь путь утро"))
        assertEquals(PathPhrases.Ask.Yes, PathPhrases.parse("Да", answering = true))
        assertNotNull(PathPhrases.parse("watch and learn"))
    }
}

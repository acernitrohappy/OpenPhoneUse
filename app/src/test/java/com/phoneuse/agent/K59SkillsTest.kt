package com.phoneuse.agent

import com.phoneuse.agent.skills.RunPlan
import com.phoneuse.agent.skills.Selector
import com.phoneuse.agent.skills.Skill
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.agent.skills.SkillEngine
import com.phoneuse.agent.skills.SkillJson
import com.phoneuse.agent.skills.SkillPhrases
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
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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

/** Answers with [turns] in order (then a plain finish) and keeps what each request carried. */
private class K59Model(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    var calls = 0
    val inputs = ArrayList<List<InputItem>>()
    val offered = ArrayList<List<String>>()
    var instructions = ""

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        this.instructions = instructions
        inputs += input.toList()
        offered += tools.map { it.name }
        return queue.removeFirstOrNull() ?: ModelTurn("", listOf(InputItem.FunctionCall("end$calls", "finish", """{"summary":"готово"}""")), null)
    }

    /** The output the model got back for the call [callId]. */
    fun output(callId: String): String = inputs.last().filterIsInstance<InputItem.FunctionOutput>().last { it.callId == callId }.output
}

/**
 * GOLOS K59 (FAST CORE): skills run by the code without the model between steps, and run_plan, the model's whole
 * chain in one call. Every step goes through the run's ToolExecutor: the SEND card, the bank refusal and the messenger
 * guard apply as to a model's call.
 */
class K59SkillsTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
    }

    private val yt = "com.google.android.youtube"
    private val tg = "org.telegram.messenger"
    private val wa = "com.whatsapp"

    private fun node(
        text: String?, top: Int, i: Int, desc: String? = null, hint: String? = null, editable: Boolean = false,
        cls: String = "android.widget.TextView", id: String? = null, left: Int = 0, right: Int = 1080,
    ) = UiNode(
        windowId = 0, path = listOf(i), className = cls, text = text, contentDescription = desc, hint = hint, viewId = id,
        bounds = Bounds(left, top, right, top + 120), clickable = true, editable = editable,
    )

    private fun screen(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(pkg, 1080, 2400, nodes.toList())

    private val home = screen("com.android.launcher3", node("YouTube", 400, 0))

    // ---- YouTube: the search button, the field, the results --------------------------------------------------------

    private val ytMain = screen(
        yt,
        node(null, 80, 0, desc = "Поиск", cls = "android.widget.ImageButton", id = "$yt:id/menu_item_1", left = 900),
        node("Главная", 2200, 1),
        node("Видео про море", 600, 2),
    )

    private fun ytSearch(typed: String) = screen(yt, node(typed, 80, 0, hint = "Поиск на YouTube", editable = true, cls = "android.widget.EditText", id = "$yt:id/search_edit_text"))

    private fun ytResults(q: String) = screen(yt, node(q, 80, 0, cls = "android.widget.TextView"), node("$q — лучшие видео", 400, 1))

    /** YouTube as a sequence: home → main → search field → typed → results, by what was done so far. */
    private fun youtube(withSearch: Boolean = true): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(yt, "YouTube"), AppInfo("com.android.settings", "Настройки"), AppInfo("ru.sberbankmobile", "СберБанк"))
        dev.snapshotHook = {
            val typed = dev.calls.lastOrNull { it.startsWith("setText(") }?.removePrefix("setText(")?.removeSuffix(")")
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                !withSearch -> screen(yt, node("Главная", 2200, 1))
                dev.calls.none { it.startsWith("tap(") } -> ytMain
                typed == null -> ytSearch("")
                "imeEnter()" !in dev.calls -> ytSearch(typed)
                else -> ytResults(typed)
            }
        }
        return dev
    }

    private fun loop(dev: FakeDeviceController, gate: FakeUserGate, model: ModelClient, book: SkillBook? = SkillBook(), quick: Boolean = true) =
        AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false, quickCommands = quick, skills = book)

    private fun call(id: String, name: String, args: String) = ModelTurn(null, listOf(InputItem.FunctionCall(id, name, args)), null)

    private fun finish(id: String) = call(id, "finish", """{"summary":"Нашёл котиков"}""")

    private val goodPlan = """{"steps":[
        {"do":"open_app","app":"YouTube"},
        {"do":"tap","find":{"any":["Поиск","Search"],"role":"button"}},
        {"do":"type","find":{"role":"field"},"text":"котики","submit":true},
        {"do":"expect","has":"котики — лучшие видео"}]}"""

    /** A plan whose second step names a button YouTube does not have. */
    private val badPlan = """{"steps":[
        {"do":"open_app","app":"YouTube"},
        {"do":"tap","find":"Найти видео|Find videos"},
        {"do":"type","find":{"role":"field"},"text":"котики","submit":true}]}"""

    // ---- 1. the model of a skill ---------------------------------------------------------------------------------------

    @Test fun skillsAndPlansGoToJsonAndBack() {
        for (skill in SkillBook.Builtin.all()) {
            val back = SkillJson.parse(SkillJson.encode(skill), title = skill.title, builtin = true)
            assertEquals(skill.id, skill.steps, back.steps)
            assertEquals(skill.params, back.params)
        }
        // The model's short forms: a plain-string find, and every step kind.
        val plan = SkillJson.parse(Json.parseToJsonElement(goodPlan))
        assertEquals(4, plan.steps.size)
        assertEquals(SkillStep.OpenApp("YouTube"), plan.steps[0])
        assertEquals(Selector(any = listOf("котики — лучшие видео")), (plan.steps[3] as SkillStep.Check).expect.has)
        val bad = SkillJson.parse(Json.parseToJsonElement(badPlan))
        assertEquals(Selector(any = listOf("Найти видео", "Find videos")), (bad.steps[1] as SkillStep.Tap).find)
        // A plan as a JSON string, as some models send nested objects.
        assertEquals(plan.steps, SkillJson.parse(kotlinx.serialization.json.JsonPrimitive(goodPlan)).steps)
        // Too long, unknown, no coordinates: refused with the reason.
        val long = """{"steps":[${List(13) { """{"do":"back"}""" }.joinToString(",")}]}"""
        assertTrue(runCatching { SkillJson.parse(Json.parseToJsonElement(long)) }.exceptionOrNull()?.message.orEmpty().contains("at most 12"))
        assertTrue(runCatching { SkillJson.parse(Json.parseToJsonElement("""{"steps":[{"do":"swipe","x1":1}]}""")) }.exceptionOrNull() is SkillJson.Bad)
        assertTrue(runCatching { SkillJson.parse(Json.parseToJsonElement("""{"steps":[{"do":"tap","x":100,"y":200}]}""")) }.exceptionOrNull() is SkillJson.Bad)
    }

    @Test fun theUsersWordsAreReadByRuleAndLeaveTheQuickCommandsAlone() {
        assertEquals(SkillPhrases.Ask.Save("котики"), SkillPhrases.parse("Запомни как навык котики"))
        assertEquals(SkillPhrases.Ask.Save("утро"), SkillPhrases.parse("remember this as skill утро"))
        assertEquals(SkillPhrases.Ask.List, SkillPhrases.parse("Мои навыки"))
        assertEquals(SkillPhrases.Ask.Delete("котики"), SkillPhrases.parse("удали навык «котики»"))
        assertEquals(SkillPhrases.Ask.Run("котики"), SkillPhrases.parse("Навык котики"))
        assertEquals(SkillPhrases.Ask.Settings("Bluetooth"), SkillPhrases.parse("Найди в настройках Bluetooth"))
        assertEquals(SkillPhrases.Ask.Settings("Wi-Fi"), SkillPhrases.parse("find Wi-Fi in settings"))
        assertEquals(SkillPhrases.Ask.AppSearch(listOf("ютубе", "котиков")), SkillPhrases.parse("Найди в ютубе котиков"))
        assertEquals(SkillPhrases.Ask.AppSearch(listOf("youtube", "cats")), SkillPhrases.parse("search youtube for cats"))
        val chat = SkillPhrases.parse("Открой чат с Иваном в ватсапе") as SkillPhrases.Ask.WhatsAppChat
        assertEquals("Иван", chat.name)
        assertEquals(listOf("Маша", "Машей"), (SkillPhrases.parse("открой переписку с Машей в whatsapp") as SkillPhrases.Ask.WhatsAppChat).forms.filter { it == "Маша" || it == "Машей" })
        // Not a skill's: the quick commands and the model keep them.
        for (phrase in listOf(
            "Открой телеграм", "Открой настройки и найди номер сборки", "В настройках найди раздел «Специальные возможности»",
            "Отправь в телеграме мне самому слово тест", "найди в интернете рецепт", "Позвони маме", "Напиши Ивану в ватсап привет",
        )) {
            assertNull(phrase, SkillPhrases.parse(phrase))
        }
    }

    // ---- 2. a built-in skill passes; a missing element is an honest stop at step N ----------------------------------------

    @Test fun theSearchSkillRunsWithoutTheModel() = runTest {
        val dev = youtube()
        val gate = FakeUserGate()
        val model = K59Model(emptyList())
        val done = loop(dev, gate, model).run(emptyList(), "Найди в ютубе котиков", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals(0, model.calls)
        assertEquals("Нашёл в «YouTube»: «котиков» — результаты на экране.", done.summary)
        assertTrue(dev.calls.toString(), "launchApp($yt)" in dev.calls && "setText(котиков)" in dev.calls && "imeEnter()" in dev.calls)
        // A search field takes Enter without a card.
        assertTrue(gate.confirms.toString(), gate.confirms.isEmpty())
    }

    @Test fun aMissingElementStopsTheSkillAtItsStepHonestly() = runTest {
        val dev = youtube(withSearch = false)
        val model = K59Model(emptyList())
        val done = loop(dev, FakeUserGate(), model).run(emptyList(), "Найди в ютубе котиков", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals(0, model.calls)
        assertTrue(done.note, done.note.orEmpty().startsWith("Навык «поиск в приложении» остановился на шаге 3 из 3: «поле ввода» не найден."))
        assertTrue(done.note, done.note.orEmpty().endsWith("Дальше ничего не делал."))
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("setText(") || it.startsWith("tap(") })
    }

    // ---- 3. a send in a skill asks on its card; a «no» sends nothing -----------------------------------------------------

    private val tgList = screen(tg, node(null, 80, 0, desc = "Поиск", cls = "android.widget.ImageButton", left = 940), node("Все", 220, 1), node("Иван Петров, привет", 400, 2))

    private fun tgSearching(typed: String?) = screen(
        tg,
        *listOfNotNull(node(typed ?: "", 80, 0, hint = "Поиск", editable = true, cls = "android.widget.EditText"), typed?.let { node("Избранное", 400, 1) }).toTypedArray(),
    )

    private fun tgChat(typed: String = "", sent: String? = null) = screen(
        tg,
        *listOfNotNull(
            node(null, 80, 0, desc = "Назад", cls = "android.widget.ImageButton", right = 120),
            node("Избранное", 80, 1, left = 150, right = 700),
            sent?.let { node(it, 1800, 2, left = 400, right = 1000) },
            node(typed, 2200, 3, hint = "Сообщение", editable = true, cls = "android.widget.EditText", right = 900),
            if (typed.isNotEmpty()) node(null, 2200, 4, desc = "Отправить", cls = "android.widget.ImageButton", left = 940) else null,
        ).toTypedArray(),
    )

    private fun telegram(): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(tg, "Telegram"))
        dev.snapshotHook = {
            val taps = dev.calls.count { it.startsWith("tap(") }
            val typedTitle = "setText(Избранное)" in dev.calls
            val typedText = "setText(тест)" in dev.calls
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps == 0 -> tgList
                taps == 1 && !typedTitle -> tgSearching(null)
                taps == 1 -> tgSearching("Избранное")
                taps == 2 && !typedText -> tgChat()
                taps == 2 -> tgChat("тест")
                else -> tgChat(sent = "тест")
            }
        }
        return dev
    }

    private suspend fun engine(dev: FakeDeviceController, gate: FakeUserGate, skill: Skill, params: Map<String, String>): SkillEngine.Outcome {
        val executor = ToolExecutor(dev, gate)
        val watch = MessengerGuard.Watch(MessengerGuard.Task.self())
        val events = ArrayList<AgentEvent>()
        val collector = FlowCollector<AgentEvent> { events += it }
        return with(SkillEngine(executor, RunEvidence(), watch, lookWaitMs = 0)) { collector.run(skill, params) }
    }

    @Test fun aSendInASkillAsksOnItsCardAndANoSendsNothing() = runTest {
        val params = mapOf("text" to "тест", "self" to SkillBook.Builtin.selfTitle())
        val dev = telegram()
        val gate = FakeUserGate().apply { confirmResult = false }
        val no = engine(dev, gate, SkillBook.Builtin.telegramSelf, params)
        assertFalse(no.ok)
        assertEquals(SkillEngine.Why.CANCELLED, no.why)
        assertEquals(6, no.failedAt)
        assertTrue(gate.confirms.toString(), gate.confirms.any { it.first == RiskCategory.SEND })
        // The search and the chat were tapped; the send button never.
        assertEquals(dev.calls.toString(), 2, dev.calls.count { it.startsWith("tap(") })

        val dev2 = telegram()
        val gate2 = FakeUserGate()
        val yes = engine(dev2, gate2, SkillBook.Builtin.telegramSelf, params)
        assertTrue("${yes.why} ${yes.detail}", yes.ok)
        assertTrue(yes.confirmed)
        assertEquals(1, gate2.confirms.count { it.first == RiskCategory.SEND })
        assertEquals(3, dev2.calls.count { it.startsWith("tap(") })
    }

    // ---- 4. a banking app is refused ----------------------------------------------------------------------------------------

    @Test fun aBankingAppIsNeverOpenedByAPlanOrASkill() = runTest {
        val dev = youtube()
        val model = K59Model(listOf(call("p1", RunPlan.NAME, """{"steps":[{"do":"open_app","app":"СберБанк"},{"do":"tap","find":"Платежи"}]}"""), finish("f1")))
        loop(dev, FakeUserGate(), model).run(emptyList(), "Открой сбербанк и оплати связь", observeFirst = false).toList()
        val out = model.output("p1")
        assertTrue(out, out.startsWith("STOPPED at step 1 of 2"))
        assertTrue(out, "banking" in out)
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("launchApp(") || it.startsWith("tap(") })
        // «Найди в сбербанке …» is not a search skill: it goes to the model, which is refused there by the same policy.
        val quick = K59Model(emptyList())
        loop(youtube(), FakeUserGate(), quick).run(emptyList(), "Найди в сбербанке перевод", observeFirst = false).toList()
        assertEquals(1, quick.calls)
    }

    // ---- 5. run_plan: no model call between the steps; one replanning after a stop -------------------------------------------

    @Test fun aPlanRunsWithoutTheModelBetweenItsSteps() = runTest {
        val dev = youtube()
        val book = SkillBook()
        val model = K59Model(listOf(call("p1", RunPlan.NAME, goodPlan), finish("f1")))
        val done = loop(dev, FakeUserGate(), model, book, quick = false).run(emptyList(), "Включи на ютубе котиков", observeFirst = false).toList().last() as AgentEvent.Finished
        // One call for the plan, one for the result.
        assertEquals(2, model.calls)
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertTrue(RunPlan.NAME in model.offered.first())
        val out = model.output("p1")
        assertTrue(out, out.startsWith("OK: plan done, all 4 steps passed"))
        assertTrue(out, "# Screen" in out && "котики — лучшие видео" in out)
        assertTrue(dev.calls.toString(), "setText(котики)" in dev.calls)
        // Kept in memory for «запомни как навык …», never saved by itself.
        assertNotNull(book.lastPlan)
        assertTrue(book.saved().isEmpty())
    }

    @Test fun aStopIsOneResultAndThePlanIsMadeAgainOnce() = runTest {
        val dev = youtube()
        val model = K59Model(listOf(call("p1", RunPlan.NAME, badPlan), call("p2", RunPlan.NAME, goodPlan), finish("f1")))
        loop(dev, FakeUserGate(), model, quick = false).run(emptyList(), "Включи на ютубе котиков", observeFirst = false).toList()
        assertEquals(3, model.calls)
        val first = model.inputs[1].filterIsInstance<InputItem.FunctionOutput>().last { it.callId == "p1" }.output
        assertTrue(first, first.startsWith("STOPPED at step 2 of 3 (Нажать «Найти видео»): «Найти видео» не найден."))
        assertTrue(first, "Plan again" in first && "# Screen" in first)
        assertTrue(model.output("p2").startsWith("OK: plan done"))
    }

    @Test fun afterTwoStopsThePlanToolIsOffForTheTask() = runTest {
        val dev = youtube()
        val model = K59Model(listOf(call("p1", RunPlan.NAME, badPlan), call("p2", RunPlan.NAME, badPlan), call("p3", RunPlan.NAME, goodPlan), finish("f1")))
        loop(dev, FakeUserGate(), model, quick = false).run(emptyList(), "Включи на ютубе котиков", observeFirst = false).toList()
        assertTrue(model.output("p3"), model.output("p3") == RunPlan.OFF)
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("setText(") })
    }

    @Test fun theCompactPromptTellsAboutThePlanOnlyWhenItIsOffered() {
        assertTrue(CompactPrompt.PLAN_RULE in CompactPrompt.instructions("FULL", plans = true))
        assertFalse(CompactPrompt.PLAN_RULE in CompactPrompt.instructions("FULL"))
        // The plan costs a compact run little: the rule and the short declaration together stay under 1 500 characters.
        val short = CompactPrompt.spec(RunPlan.spec)
        assertTrue(CompactPrompt.PLAN_RULE.length + short.description.length + short.parameters.toString().length <= 1_500)
    }

    // ---- 6. «запомни как навык …»: only on request, then run, listed and deleted ----------------------------------------------

    @Test fun aPassedPlanIsKeptOnlyWhenAskedAndRunsAsASkill() = runTest {
        val dir = Files.createTempDirectory("k59").toFile()
        val file = File(dir, "skills.json")
        val book = SkillBook(SkillStore(file))
        val model = K59Model(listOf(call("p1", RunPlan.NAME, goodPlan), finish("f1")))
        loop(youtube(), FakeUserGate(), model, book).run(emptyList(), "Устрой мне на ютубе показ котиков", observeFirst = false).toList()
        assertFalse(file.exists())

        val none = K59Model(emptyList())
        val saved = loop(youtube(), FakeUserGate(), none, book).run(emptyList(), "Запомни как навык котики", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, saved.status)
        assertEquals("Запомнил навык «котики» (шагов: 4). Скажите «навык котики», чтобы повторить.", saved.summary)
        assertEquals(listOf("котики"), SkillStore(file).all().map { it.title })

        val dev = youtube()
        val ran = loop(dev, FakeUserGate(), none, book).run(emptyList(), "навык котики", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(ran.toString(), TaskStatus.COMPLETED, ran.status)
        assertTrue("setText(котики)" in dev.calls)

        val listed = loop(youtube(), FakeUserGate(), none, book).run(emptyList(), "мои навыки", observeFirst = false).toList().last() as AgentEvent.Finished
        assertTrue(listed.summary, "«котики»" in listed.summary && "поиск в приложении" in listed.summary)

        val deleted = loop(youtube(), FakeUserGate(), none, book).run(emptyList(), "удали навык котики", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, deleted.status)
        assertTrue(SkillStore(file).all().isEmpty())
        // A built-in skill is not deleted.
        val builtin = loop(youtube(), FakeUserGate(), none, book).run(emptyList(), "удали навык app_search", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, builtin.status)
        assertEquals(0, none.calls)
        // Nothing to keep without a passed plan.
        val empty = loop(youtube(), FakeUserGate(), none, SkillBook(SkillStore(file))).run(emptyList(), "запомни как навык ещё", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, empty.status)
        dir.deleteRecursively()
    }

    // ---- 7. the other built-in paths -------------------------------------------------------------------------------------------

    @Test fun theWhatsAppChatOpensBySearchAndSendsNothing() = runTest {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(wa, "WhatsApp"))
        dev.snapshotHook = {
            val taps = dev.calls.count { it.startsWith("tap(") }
            val typed = "setText(Иван)" in dev.calls
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps == 0 -> screen(wa, node(null, 80, 0, desc = "Поиск", cls = "android.widget.ImageButton", left = 940), node("Чаты", 220, 1), node("Мама", 400, 2))
                taps == 1 && !typed -> screen(wa, node("", 80, 0, hint = "Поиск…", editable = true, cls = "android.widget.EditText"))
                taps == 1 -> screen(wa, node("Иван", 80, 0, hint = "Поиск…", editable = true, cls = "android.widget.EditText"), node("Иван Петров", 400, 1))
                else -> screen(wa, node("Иван Петров", 80, 0, left = 150, right = 700), node("", 2200, 1, hint = "Сообщение", editable = true, cls = "android.widget.EditText", id = "$wa:id/entry"))
            }
        }
        val gate = FakeUserGate()
        val model = K59Model(emptyList())
        val done = loop(dev, gate, model).run(emptyList(), "Открой чат с Иваном в ватсапе", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals("Открыл чат «Иван» в WhatsApp. Ничего не отправлял.", done.summary)
        assertEquals(0, model.calls)
        assertTrue(gate.confirms.isEmpty())
        assertEquals(2, dev.calls.count { it.startsWith("tap(") })
    }

    @Test fun theSettingsSectionIsFoundByTheSettingsSearch() = runTest {
        val st = "com.android.settings"
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(st, "Настройки"))
        dev.snapshotHook = {
            val taps = dev.calls.count { it.startsWith("tap(") }
            val typed = "setText(Bluetooth)" in dev.calls
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps == 0 -> screen(st, node("Поиск настроек", 80, 0), node("Сеть и интернет", 300, 1), node("Подключенные устройства", 450, 2))
                taps == 1 && !typed -> screen(st, node("", 80, 0, hint = "Поиск настроек", editable = true, cls = "android.widget.EditText"))
                taps == 1 -> screen(st, node("Bluetooth", 80, 0, hint = "Поиск настроек", editable = true, cls = "android.widget.EditText"), node("Bluetooth", 300, 1), node("Bluetooth-устройства", 450, 2))
                else -> screen(st, node("Bluetooth", 80, 0), node("Использовать Bluetooth", 300, 1))
            }
        }
        val model = K59Model(emptyList())
        val done = loop(dev, FakeUserGate(), model).run(emptyList(), "Найди в настройках Bluetooth", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals("Открыл в настройках: «Bluetooth».", done.summary)
        assertEquals(0, model.calls)
    }

    @Test fun withoutTheBookNothingChanges() = runTest {
        val model = K59Model(emptyList())
        loop(youtube(), FakeUserGate(), model, book = null).run(emptyList(), "Найди в ютубе котиков", observeFirst = false).toList()
        assertEquals(1, model.calls)
        assertFalse(RunPlan.NAME in model.offered.first())
    }
}

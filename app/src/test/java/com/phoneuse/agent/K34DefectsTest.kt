package com.phoneuse.agent

import com.phoneuse.app.ModelProviders
import com.phoneuse.files.ExifInfo
import com.phoneuse.files.ExifReader
import com.phoneuse.files.FileTools
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.memory.AppTip
import com.phoneuse.memory.AppTips
import com.phoneuse.model.ChatCompletionsClient
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.ToolSpec
import com.phoneuse.phone.AlarmSource
import com.phoneuse.phone.AlarmTool
import com.phoneuse.phone.PhoneReply
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

/** Answers with [turns] in order, then "" (no answer to the result check); records each request. */
private class K34Model(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    val requests = mutableListOf<Pair<String, List<String>>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        requests += instructions to tools.map { it.name }
        return queue.removeFirstOrNull() ?: ModelTurn("", emptyList(), null)
    }

    /** The result check's requests (no tools, its own instructions). */
    val checks get() = requests.filter { it.second.isEmpty() && it.first == ResultCheck.CHECK_INSTRUCTIONS }
}

/** A clock app that sets what it is asked; its next alarm is the last one set. */
private class Clock(private val now: ZonedDateTime) : AlarmSource {
    var nextAt: ZonedDateTime? = null
    val set = mutableListOf<Pair<Int, Int>>()
    val timers = mutableListOf<Int>()
    override fun next() = nextAt
    override fun inFront() = true
    override fun set(hour: Int, minute: Int, label: String, days: List<DayOfWeek>): Boolean {
        set += hour to minute
        val at = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        nextAt = if (at.isAfter(now)) at else at.plusDays(1)
        return true
    }
    override fun timer(seconds: Int, label: String): Boolean {
        timers += seconds
        return true
    }
}

/**
 * GOLOS K34: the defects K33's quality control found (D1–D9, golos/otchety/OTCHET-K33.md p. 5.3) and K31's notes.
 * Each test fails on the code before K34 and passes after it. The main rule: no false success.
 */
class K34DefectsTest {
    @get:Rule val tmp = TemporaryFolder()

    private var seq = 0
    private fun call(name: String, args: String = "{}") = InputItem.FunctionCall("k34-${seq++}", name, args)
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(call(name, args)), null)
    private fun text(s: String) = ModelTurn(s, emptyList(), null)
    private fun finish(summary: String) = turn("finish", buildJsonObject { put("summary", summary) }.toString())

    private val moscow = ZoneId.of("Europe/Moscow")
    private val now = ZonedDateTime.of(2026, 12, 3, 12, 0, 0, 0, moscow)
    private val home = ScreenSnapshot("com.android.launcher3", 1080, 2400, listOf(label("Телефон", 100), label("Сообщения", 200)))

    private fun label(text: String, y: Int, clickable: Boolean = true) = UiNode(
        windowId = 0, path = listOf(y), className = if (clickable) "android.widget.Button" else "android.widget.TextView", text = text,
        contentDescription = null, hint = null, viewId = null, bounds = Bounds(100, y, 900, y + 60), clickable = clickable,
    )

    private class Run(val events: List<AgentEvent>, val gate: FakeUserGate, val clock: Clock) {
        val done get() = events.last() as AgentEvent.Finished
    }

    /** One run of [message] on a phone with a clock app; the model answers [turns]. */
    private suspend fun run(message: String, vararg turns: ModelTurn, model: K34Model = K34Model(turns.toList())): Run {
        val clock = Clock(now)
        val gate = FakeUserGate()
        val phone = PhoneAccess(null, null, null, alarms = AlarmTool(clock, wait = {}, now = { now })) { now }
        val executor = ToolExecutor(FakeDeviceController(listOf(home)), gate, phone = phone)
        val events = AgentLoop(model, executor, SteeringQueue()).run(emptyList(), message, observeFirst = false).toList()
        return Run(events, gate, clock)
    }

    private val t01 = "Слушай, разбуди меня завтра в семь… а, нет, давай лучше в восемь."

    // ---- D1: "done" without a single tool ------------------------------------------------------------------------

    @Test fun d1AClaimWithNoToolAtAllIsNotDone() = runTest {
        // K33 l01: the model said the alarm was set and called nothing.
        val claim = "Готово, будильник на 8:00 поставлен."
        val r = run(t01, finish(claim))
        assertEquals(TaskStatus.FAILED, r.done.status)
        assertNotNull(r.done.note)
        assertTrue(r.clock.set.isEmpty())
        // The user reads "not done" first, then the model's words.
        val reply = TaskReply.text(r.done.status, r.done.summary, r.done.note)
        assertTrue(reply, reply.startsWith(TaskReply.text(TaskStatus.FAILED, "")))
        assertTrue(reply, reply.contains(claim) && reply.contains(r.done.note!!))
        // The same words as a plain answer, and with a request that names no action.
        assertEquals(TaskStatus.FAILED, run(t01, text(claim)).done.status)
        assertEquals(TaskStatus.FAILED, run("t", text("Отправил Ольге сообщение.")).done.status)
    }

    @Test fun d1AnActionAskedForAndAnsweredOnlyInWordsIsNotDone() = runTest {
        assertEquals(TaskStatus.FAILED, run("Поставь будильник на 7:00", text("Хорошо, будильник на 7:00.")).done.status)
        assertEquals(TaskStatus.FAILED, run("Засеки пять минут", text("Пять минут, засекаю.")).done.status)
        assertEquals(TaskStatus.FAILED, run("Включи фонарик", text("Включаю.")).done.status)
    }

    @Test fun d1AnswersInWordsAndQuestionsBackStayAsTheyWere() = runTest {
        assertEquals(TaskStatus.COMPLETED, run("Какая столица Франции?", text("Столица Франции — Париж.")).done.status)
        assertEquals(TaskStatus.COMPLETED, run("Напиши стих про осень", text("Осень. Листья кружат…")).done.status)
        // A question back to the user is not a claim.
        assertEquals(TaskStatus.COMPLETED, run("Набери Саше", text("Какой Саше: Петровой или Ивановой?")).done.status)
        assertFalse(ResultCheck.nothingDone("Я не поставил будильник: нет приложения часов.", "t"))
        assertTrue(ResultCheck.nothingDone("I've set the alarm for 8:00.", "t"))
        assertTrue(ResultCheck.nothingDone("알람을 맞췄어요", "t"))
    }

    // ---- D2: a wrong alarm time passes as done ------------------------------------------------------------------

    @Test fun d2AClaimedTimeTheToolAnsweredDifferentlyIsNotDoneAndNoModelIsAsked() = runTest {
        // K33 l02: set_alarm 7:00, then "Поставил будильник на 8:00".
        val model = K34Model(listOf(turn("set_alarm", """{"hour":7,"minute":0}"""), finish("Поставил будильник на 8:00."), text("CONFIRMED")))
        val r = run(t01, model = model)
        assertEquals(listOf(7 to 0), r.clock.set)
        assertEquals(TaskStatus.PARTIAL, r.done.status)
        assertTrue(r.done.note, r.done.note!!.contains("8:00"))
        // Decided by code: a model that would say CONFIRMED is never asked.
        assertTrue(model.checks.isEmpty())
    }

    @Test fun d2TheRightTimeIsDone() = runTest {
        val r = run(t01, turn("set_alarm", """{"hour":8,"minute":0}"""), finish("Будильник поставлен на 8:00 завтра."))
        assertEquals(TaskStatus.COMPLETED, r.done.status)
    }

    @Test fun d2AnAlarmForAnotherTimeThanTheRequestGivesIsNotDone() = runTest {
        // The claim matches the tool, but not what the user asked for.
        val r = run("Поставь будильник на 6:45", turn("set_alarm", """{"hour":7,"minute":0}"""), finish("Будильник поставлен на 7:00."))
        assertEquals(TaskStatus.PARTIAL, r.done.status)
        assertTrue(r.done.note, r.done.note!!.contains("6:45"))
        // A correction in the same request gives both times; the later one is fine.
        assertEquals(
            TaskStatus.COMPLETED,
            run("Поставь будильник на 7:00… нет, на 8:30", turn("set_alarm", """{"hour":8,"minute":30}"""), finish("Будильник на 8:30.")).done.status,
        )
        assertEquals(
            TaskStatus.COMPLETED,
            run("Разбуди меня в 7 вечера", turn("set_alarm", """{"hour":19,"minute":0}"""), finish("Будильник на 19:00.")).done.status,
        )
    }

    @Test fun d2ATimerForAnotherLengthIsNotDone() = runTest {
        assertEquals(TaskStatus.COMPLETED, run("Засеки 5 минут", turn("set_timer", """{"seconds":300}"""), finish("Таймер на 5 минут.")).done.status)
        assertEquals(TaskStatus.PARTIAL, run("Засеки 5 минут", turn("set_timer", """{"seconds":600}"""), finish("Таймер запущен.")).done.status)
    }

    @Test fun d2TimesInTheClaimAndTheRequest() {
        assertEquals(listOf("+7 900 123-45-67", "8:00"), ResultCheck.claimParts("Номер +7 900 123-45-67, будильник на 8:00."))
        assertTrue(ResultCheck.found("8:00", "OK: 08:00 알람을 맞췄어요"))
        assertTrue(ResultCheck.found("11:00", "'Встреча', 2026-12-04T11:00 – 2026-12-04T12:00"))
        assertFalse(ResultCheck.found("8:00", "OK: 18:00"))
        assertFalse(ResultCheck.found("8:00", "OK: 07:00"))
        assertTrue((7 to 0) in ResultCheck.askedTimes("разбуди в 7 утра"))
        assertTrue((18 to 45) in ResultCheck.askedTimes("на 6:45 вечера"))
        assertEquals(setOf(6 to 45), ResultCheck.askedTimes("на 6:45"))
        assertTrue(ResultCheck.askedTimes("разбуди меня в семь").isEmpty())
        assertTrue(5400 in ResultCheck.askedLengths("засеки 1 час 30 минут"))
        assertTrue(300 in ResultCheck.askedLengths("на 5 мин"))
        assertTrue(ResultCheck.askedLengths("засеки минут пять").isEmpty())
    }

    // ---- D5: a false "not confirmed" after reading the screen ----------------------------------------------------

    @Test fun d5AToolAfterTheScreenAnswersForItsPartOfTheClaim() {
        // K33 t07: the SMS was read on screen, set_alarm answered OK 06:40, the claim said 6:40.
        val ev = RunEvidence().apply {
            userSaid("Глянь эсэмэску от 5553030 и поставь будильник на то время, которое там написано.")
            action("Открыть приложение: Сообщения", ok = true)
            action("Нажатие: 5553030", ok = true)
            screen = TreeCompressor.compress(ScreenSnapshot("com.google.android.apps.messaging", 1080, 2400, listOf(label("5553030", 100, clickable = false))))
            tool("set_alarm", "OK: 06:40 알람을 맞췄어요", ok = true, args = Json.parseToJsonElement("""{"hour":6,"minute":40}""").jsonObject)
        }
        val pre = ResultCheck.precheck("Будильник поставлен на 6:40, как написано в SMS.", success = true, ev)
        assertEquals(TaskStatus.COMPLETED, pre.verdict?.status)
        // A time neither the screen nor a tool shows still is not done.
        val wrong = ResultCheck.precheck("Будильник поставлен на 7:40.", success = true, ev)
        assertEquals(TaskStatus.PARTIAL, wrong.verdict?.status)
    }

    // ---- D6: errors of the engine without "Статус: не выполнено" --------------------------------------------------

    @Test fun d6AnErrorOfTheEngineReadsAsNotDone() {
        val prefix = TaskReply.text(TaskStatus.FAILED, "")
        val reply = TaskReply.failure("Служба спец. возможностей отключена")
        assertTrue(reply, reply.startsWith(prefix) && reply.endsWith("Служба спец. возможностей отключена"))
        // Once, not twice.
        assertEquals(reply, TaskReply.failure(reply))
        try {
            Lang.choose(AppLanguage.RUSSIAN)
            assertEquals("Статус: не выполнено. Ошибка: модель вернула пустой ответ", TaskReply.failure("Ошибка: модель вернула пустой ответ"))
        } finally {
            Lang.choose(null)
        }
        // Wiring: every failed run's reply in the runner goes through it.
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val runner = File(dir, "com/phoneuse/app/AgentRunner.kt").readText()
        assertTrue(runner.contains("st.reply = TaskReply.failure(event.message)"))
        assertTrue(runner.contains("st.reply = TaskReply.failure(msg.error)"))
        assertTrue(runner.contains("TaskReply.failure(msg.serviceLost)"))
        assertFalse(runner.contains("st.reply = event.message"))
        assertFalse(runner.contains("st.reply = msg.error"))
    }

    // ---- D8: the screen after open_uri was read before the app showed ---------------------------------------------

    @Test fun d8OpenUriWaitsForTheAppItOpened() = runTest {
        val shade = ScreenSnapshot(null, 1080, 2400, listOf(label("12:30", 0, clickable = false)))
        val sms = ScreenSnapshot("com.google.android.apps.messaging", 1080, 2400, listOf(label("Ольга Котова", 200)))
        val dev = FakeDeviceController(listOf(home)).apply {
            var reads = 0
            snapshotHook = { s -> if (calls.none { it.startsWith("openUri") }) s else if (reads++ < 3) shade else sms }
        }
        val r = ToolExecutor(dev, FakeUserGate()).execute(call("open_uri", """{"uri":"sms:+79165551234"}"""), TreeCompressor.compress(home))
        assertTrue(r.output, r.output.startsWith("OK"))
        assertEquals("com.google.android.apps.messaging", r.screen!!.packageName)
        assertFalse(r.output, r.output.contains("app: null"))
        // A link that never shows an app ends after the same bounded wait as a launch.
        val never = FakeDeviceController(listOf(home)).apply { snapshotHook = { s -> if (calls.none { it.startsWith("openUri") }) s else shade } }
        ToolExecutor(never, FakeUserGate()).execute(call("open_uri", """{"uri":"sms:+79165551234"}"""), TreeCompressor.compress(home))
        assertTrue(never.calls.count { it == "snapshot()" } <= ToolExecutor.LAUNCH_LOOKS + 4)
    }

    // ---- D3: Russian words for an alarm, a timer, a deletion ------------------------------------------------------

    private fun said(vararg words: String): ToolExecutor =
        ToolExecutor(FakeDeviceController(listOf(home)), FakeUserGate()).also { ex -> words.forEach(ex::userSaid) }

    @Test fun d3RussianAlarmTimerAndDeleteWordsAreRecognized() {
        assertTrue(said(t01).userAskedAlarm())
        assertTrue(said("Поставь будильник на 6:45").userAskedAlarm())
        assertFalse(said("Выключи будильник").userAskedAlarm())
        assertFalse(said("Какой у меня будильник на завтра?").userAskedAlarm())
        assertTrue(said("Засеки минут пять, я макароны поставил.").userAskedTimer())
        assertTrue(said("Поставь таймер на 10 минут").userAskedTimer())
        assertFalse(said("Останови таймер").userAskedTimer())
        assertTrue(said("Удали из контактов Ольгу Котову").userAskedDelete())
        assertFalse(said("Позвони Ольге").userAskedDelete())
    }

    @Test fun d3RazbudiSetsTheAlarmWithoutAnExtraCard() = runTest {
        // K33 t01: "разбуди…" brought a CHANGE card; the user's own words ask for the alarm.
        val r = run(t01, turn("set_alarm", """{"hour":8,"minute":0}"""), finish("Будильник поставлен на 8:00 завтра."))
        assertEquals(listOf(8 to 0), r.clock.set)
        assertTrue(r.gate.confirms.toString(), r.gate.confirms.isEmpty())
        // Without the words the card still asks.
        val asked = run("t", turn("set_alarm", """{"hour":8,"minute":0}"""), finish("Будильник поставлен на 8:00."))
        assertEquals(RiskCategory.CHANGE, asked.gate.confirms.single().first)
    }

    @Test fun d3ADeletionStillAsksWhenTheUserSaidDelete() = runTest {
        val card = ScreenSnapshot("com.google.android.contacts", 1080, 2400, listOf(label("Ольга Котова", 100, clickable = false), label("Удалить", 300)))
        val gate = FakeUserGate().apply { confirmResult = false }
        val dev = FakeDeviceController(listOf(card))
        val ex = ToolExecutor(dev, gate)
        ex.userSaid("Удали из контактов Ольгу Котову")
        val screen = TreeCompressor.compress(card)
        val index = ToolExecutor.findLabel("Удалить", screen)!!
        val r = ex.execute(call("tap", """{"index":$index}"""), screen)
        assertEquals(RiskCategory.DELETE, gate.confirms.single().first)
        assertTrue(r.output, r.output.startsWith("CANCELLED"))
        assertTrue(dev.calls.none { it.startsWith("tap") || it.startsWith("click") })
    }

    // ---- D7: tool answers in the app's language, not Korean -------------------------------------------------------

    private val hangul = Regex("[\\uAC00-\\uD7A3]")

    @Test fun d7ToolAnswersAreInRussianInARussianApp() = runTest {
        try {
            Lang.choose(AppLanguage.RUSSIAN)
            val clock = Clock(now)
            val tool = AlarmTool(clock, wait = {}, now = { now })
            val alarm = tool.set(7, 0, "Подъём", listOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)) { true }
            assertTrue(alarm.toString(), alarm is PhoneReply.Ok && alarm.text.startsWith("OK: будильник поставлен на 07:00") && !hangul.containsMatchIn(alarm.text))
            val timer = tool.timer(300, "") { true }
            assertTrue(timer.toString(), timer is PhoneReply.Ok && timer.text == "OK: таймер запущен на 5 мин")
            assertFalse(hangul.containsMatchIn(tool.next().let { (it as PhoneReply.Ok).text }))
            assertTrue(FileModule.NO_PERMISSION, FileModule.NO_PERMISSION.contains("Ничего не сделано") && !hangul.containsMatchIn(FileModule.NO_PERMISSION))
            val note = AppTips.note("com.app", listOf(AppTip(1, "com.app", "задача", "шаги", 0)))!!
            assertTrue(note, note.startsWith("[Подсказки по приложению · com.app]"))
        } finally {
            Lang.choose(null)
        }
        // The Korean app keeps its Korean answers.
        val ko = AlarmTool(Clock(now), wait = {}, now = { now }).set(7, 0, "", emptyList()) { true }
        assertEquals("OK: 07:00 알람을 맞췄어요", (ko as PhoneReply.Ok).text)
    }

    // ---- D4: file tools offered without the permission ------------------------------------------------------------

    private suspend fun compactTools(files: FileTools?, message: String, vararg turns: ModelTurn): List<List<String>> {
        val model = K34Model(turns.toList())
        val ex = ToolExecutor(FakeDeviceController(listOf(home)), FakeUserGate(), files)
        AgentLoop(model, ex, SteeringQueue(), promptStyle = PromptStyle.COMPACT, checkResults = false).run(emptyList(), message, observeFirst = false).toList()
        return model.requests.map { it.second }
    }

    @Test fun d4FileToolsAreNotOfferedToASmallModelWithoutThePermission() = runTest {
        val task = "Сделай в Загрузках папку «Отчёты К33» и найди файл договор.pdf"
        val without = compactTools(null, task, turn("more_tools", """{"topic":"files"}"""), finish("x"))
        for (offered in without) assertTrue(offered.toString(), offered.none { it in FileModule.SPECS.map(ToolSpec::name) })
        val files = FileTools(tmp.root, object : ExifReader {
            override fun read(file: File): ExifInfo? = null
        })
        val allowed = compactTools(files, task, finish("x"))
        assertTrue(allowed.first().toString(), "mkdir" in allowed.first() && "search_files" in allowed.first())
        // The full prompt keeps its list (its cache); a call says plainly that nothing was done.
        val full = ToolExecutor(FakeDeviceController(listOf(home)), FakeUserGate())
        assertTrue(full.specs.any { it.name == "mkdir" })
        assertEquals(FileModule.SPECS.map(ToolSpec::name).toSet(), full.unavailable)
        assertTrue(full.execute(call("mkdir", """{"path":"Download/x"}"""), null).output.startsWith("ERROR: "))
    }

    // ---- K31's notes: the prompt style passed explicitly, a bounded answer from a local server ----------------------

    @Test fun k31ThePromptStyleIsPassedExplicitly() = runTest {
        val model = K34Model(listOf(finish("x")))
        val ex = ToolExecutor(FakeDeviceController(listOf(home)), FakeUserGate())
        // The client carries no mark (FULL); the runner says COMPACT.
        AgentLoop(model, ex, SteeringQueue(), instructions = "FULL RULES", promptStyle = PromptStyle.COMPACT, checkResults = false)
            .run(emptyList(), "Открой настройки", observeFirst = false).toList()
        val (instructions, tools) = model.requests.first()
        assertEquals(CompactPrompt.instructions("FULL RULES"), instructions)
        assertTrue(tools.toString(), tools.size < ex.specs.size && CompactPrompt.MORE_TOOLS in tools)
    }

    @Test fun k31ALocalServerGetsABoundedAnswer() {
        assertEquals(ModelProviders.LOCAL_MAX_TOKENS, ModelProviders.compatibleEndpoint("http://10.0.2.2:11434/v1/").maxTokens)
        assertEquals(ModelProviders.LOCAL_MAX_TOKENS, ModelProviders.compatibleEndpoint("http://192.168.1.20:1234/v1/").maxTokens)
        assertNull(ModelProviders.compatibleEndpoint("https://api.example.com/v1/").maxTokens)
        val local = ChatCompletionsClient(ModelProviders.compatibleEndpoint("http://127.0.0.1:11434/v1/"), "", ModelOptions("qwen2.5:3b", fast = false, effort = "low"), OkHttpClient())
        val body = Json.parseToJsonElement(local.body("i", emptyList(), emptyList(), null)).jsonObject
        assertEquals(ModelProviders.LOCAL_MAX_TOKENS, body["max_tokens"]!!.jsonPrimitive.int)
        val remote = ChatCompletionsClient(ModelProviders.compatibleEndpoint("https://api.example.com/v1/"), "k", ModelOptions("m", fast = false, effort = "low"), OkHttpClient())
        assertFalse(Json.parseToJsonElement(remote.body("i", emptyList(), emptyList(), null)).jsonObject.containsKey("max_tokens"))
    }
}

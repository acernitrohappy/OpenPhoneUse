package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.intent.HalfPhrase
import com.phoneuse.agent.intent.Utterance
import com.phoneuse.agent.skills.KinNames
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.SkillPhrases
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.voice.conversation.ConversationWords
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * GOLOS K93, the second round (an independent tester's 300 phrases: half of the requests missed): the classes of causes,
 * each with its general way: hesitations and repeats, talk around the request, a word taken back, names, apps, the
 * handset, a message to a person.
 */
class K93LiveSpeechTest {
    @Before fun setUp() {
        Lang.choose(AppLanguage.RUSSIAN)
        reset()
    }

    @After fun tearDown() {
        reset()
        Lang.choose(null)
    }

    private fun reset() {
        PathDemo.clear()
        FuzzyAsk.clear()
        HalfPhrase.clear()
        LastAnswer.clear()
        MediaMemory.paused(false)
    }

    private fun heard(said: String) = Utterance.resolve(said).phrase

    // ---- 1. hesitations and repeats --------------------------------------------------------------------------------

    @Test fun hesitationsAndRepeatsAreNotTheRequest() {
        assertEquals("открой телеграм", heard("открой э э телеграм"))
        assertEquals("позвони саше", heard("позвони по позвони саше"))
        assertEquals("позвони маме", heard("ммм позвони эм маме"))
        assertEquals("открой ютуб", heard("открой как его ютуб"))
        assertEquals("включи фонарик", heard("включи фонарик включи фонарик"))
        for (w in listOf("сто стоп", "э стоп", "стоп стоп")) assertTrue(w, ConversationWords.endsConversation(w))
    }

    @Test fun aRepeatedNumberAndAPrepositionAreRealWords() {
        assertEquals(QuickIntent.Call("112", number = true), QuickIntent.parse(heard("набери один один два")))
        assertNull(QuickIntent.parse(heard("позвони маме в ватсапе")))
        assertEquals("прочитай сообщения в ватсапе", heard("прочитай сообщения в ватсапе"))
    }

    @Test fun theTextOfAMessageIsNeverCleaned() {
        // K100: only the voice's stumbling («я я», «э») is not a word of it.
        assertEquals(QuickIntent.Message("маме", "Я ну приеду"), QuickIntent.parse(heard("напиши напиши маме я я ну э приеду")))
        assertEquals(QuickIntent.Message("маме", "Нет хлеба"), QuickIntent.parse(heard("напиши маме нет хлеба")))
        assertEquals(QuickIntent.SendSelf("давай давай"), QuickIntent.parse(heard("запиши в избранное давай давай")))
        assertEquals(SkillPhrases.Ask.AppSearch(listOf("ютубе", "ну", "погоди")), SkillPhrases.parse(heard("найди в ютубе ну погоди")))
    }

    // ---- 2. talk around the request ----------------------------------------------------------------------------------

    @Test fun theOnePartThatIsARequestIsFound() {
        assertEquals("сделай громче", heard("ничего не слышно сделай громче"))
        assertEquals("включи фонарик", heard("темно включи фонарик"))
        assertEquals(QuickIntent.Time, QuickIntent.parse(heard("который час милый")))
        assertEquals("помоги мне", heard("помоги мне я не знаю что говорить"))
        assertEquals("выключи эту музыку", heard("выключи эту музыку надоела"))
        // An alarm out of a part of the words is asked about first.
        assertTrue(Utterance.resolve("я устала разбуди меня в семь").ask)
    }

    @Test fun aStoryAQuoteAndARefusalHoldNoRequest() {
        val none = listOf(
            "он сказал позвони маме а я забыл", "подруга говорит поставь будильник а то проспишь", "не включай музыку я за рулём", "в фильме он кричит вызови полицию",
            "мама сказала выключи телефон и ложись спать", "только не звони в скорую", "если позвонит мама скажи что я сплю", "жена просила позвони когда доедешь",
            "открой рот закрой глаза", "мама звонит", "зачем ты открыл камеру", "я не просил включать фонарик",
        )
        for (p in none) {
            val r = Utterance.resolve(p)
            assertFalse("$p → ${r.phrase}", r.ask || Utterance.reads(r.phrase))
        }
    }

    // ---- 3. a word taken back --------------------------------------------------------------------------------------------

    @Test fun theLastValueOfTheSameKindIsMeant() {
        assertEquals(QuickIntent.Call("маме"), QuickIntent.parse(heard("позвони папе нет лучше маме")))
        assertEquals(QuickIntent.Alarm(8, 0), QuickIntent.parse(heard("поставь будильник на семь ой нет на восемь")))
        assertEquals(QuickIntent.Timer(420), QuickIntent.parse(heard("поставь таймер на пять ой на семь минут")))
        assertEquals(QuickIntent.Volume(percent = 50), QuickIntent.parse(heard("громкость на тридцать нет на пятьдесят")))
        assertEquals("открой телеграм", heard("открой ватсап нет телеграм"))
        // Called off, or something else entirely: nothing.
        for (p in listOf("включи фонарик нет не надо", "позвони маме нет никого дома")) assertFalse(p, Utterance.reads(heard(p)))
        // Whom a message is for is asked again, never guessed.
        assertEquals(QuickIntent.SayAgain, QuickIntent.parse("отправь маме, нет, папе что я еду"))
    }

    // ---- 4. names ----------------------------------------------------------------------------------------------------------

    @Test fun aShortNameHasItsFullOnes() {
        assertTrue("Сергей" in KinNames.alternates("серёге"))
        assertTrue("Дмитрий" in KinNames.alternates("димону"))
        assertTrue(KinNames.alternates("саше").containsAll(listOf("Александр", "Александра")))
        assertTrue("дочка" in KinNames.alternates("дочке") && "внучка" in KinNames.alternates("внучку"))
        assertTrue(KinNames.alternates("чайнику").isEmpty())
        // Names that are everyday words only where a person is expected.
        for (w in listOf("вера", "слава", "свет", "поле")) assertFalse(w, KinNames.known(w))
    }

    @Test fun severalPeopleOfOneNameAreAQuestion() {
        val (calls, end) = run("позвони саше", contacts = mapOf("Александр" to "+79001", "Александра" to "+79002"))
        assertTrue(calls.toString(), calls.none { it.startsWith("call{") })
        assertTrue(said(end), "Александр" in said(end) && "Александра" in said(end) && "Кому позвонить?" in said(end))
        assertEquals("""call{"to":"Сергей"}""", run("звони серёге", contacts = mapOf("Сергей" to "+79003")).first.last())
    }

    // ---- 5. apps --------------------------------------------------------------------------------------------------------------

    @Test fun aLongerNameIsNeverAShorterApp() {
        val apps = listOf(AppInfo("ru.yandex.searchplugin", "Яндекс"), AppInfo("com.heytap.music", "Музыка"), AppInfo("com.google.android.apps.maps", "Карты"))
        fun find(name: String) = QuickApps.resolve(QuickIntent.OpenApp(name), apps)
        for (n in listOf("яндекс навигатор", "яндекс такси", "яндекс музыка", "яндекс еда")) assertEquals(n, QuickApps.Found.None, find(n))
        assertEquals("Яндекс", (find("яндекс") as QuickApps.Found.One).app.label)
        val navi = apps + AppInfo("ru.yandex.yandexnavi", "Навигатор")
        assertEquals("Навигатор", (QuickApps.resolve(QuickIntent.OpenApp("яндекс навигатор"), navi) as QuickApps.Found.One).app.label)
        assertTrue(QuickApps.surelyApp("яндекс такси"))
        assertFalse(QuickApps.surelyApp("рот") || QuickApps.surelyApp("окно"))
    }

    // ---- 7. a message, the handset, a reminder -------------------------------------------------------------------------------

    @Test fun whoAndWhatOfAMessage() {
        assertEquals(QuickIntent.Message("дочке", "Я дома"), QuickIntent.parse("напиши дочке, что я дома"))
        assertEquals(QuickIntent.Message("Ивану", "Я на месте", "telegram"), QuickIntent.parse("напиши в телеграме Ивану я на месте"))
        assertEquals(QuickIntent.Message("папе", "Забери меня", "sms"), QuickIntent.parse("скинь смс папе забери меня"))
        assertEquals(QuickIntent.Message("нине петровне", "Спасибо"), QuickIntent.parse("напиши нине петровне: спасибо"))
        for (p in listOf("отправь маме фото", "скинь жене сто рублей", "напиши письмо", "напиши диктант", "отправь папе денег", "не пиши маме что я дома", "ответь честно", "ответь да или нет")) {
            assertNull(p, QuickIntent.parse(p))
        }
        assertEquals(QuickIntent.ReplyLast("Всё хорошо"), QuickIntent.parse("ответь ей что всё хорошо"))
    }

    @Test fun aPersonNotAmongTheContactsGetsNothing() {
        val (calls, end) = run("напиши дочке что я дома", contacts = emptyMap())
        assertTrue(calls.none { it.startsWith("call{") })
        assertEquals(TaskStatus.FAILED, (end as AgentEvent.Finished).status)
    }

    /**
     * Telegram as a machine of four screens: the list, the search, its results (a namesake first, then the person), the chat.
     * The tap goes by the row's own place, so a tap on another chat would show.
     */
    private fun telegram(rows: List<String>): FakeDeviceController {
        var id = 0
        fun node(text: String?, top: Int, desc: String? = null, hint: String? = null, edit: Boolean = false, left: Int = 0) = com.phoneuse.screen.UiNode(
            windowId = 0, path = listOf(id++), className = if (edit) "android.widget.EditText" else "android.widget.TextView", text = text, contentDescription = desc, hint = hint, viewId = null,
            bounds = com.phoneuse.screen.Bounds(left, top, 1080, top + 120), clickable = true, editable = edit,
        )
        fun screen(vararg n: com.phoneuse.screen.UiNode) = ScreenSnapshot("org.telegram.messenger", 1080, 2400, n.toList())
        val dev = FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList())))
        dev.apps = listOf(AppInfo("org.telegram.messenger", "Telegram"))
        dev.snapshotHook = {
            val taps = dev.calls.filter { it.startsWith("tap(") || it.startsWith("click(") }.size
            val typed = dev.calls.filter { it.startsWith("setText(") }.map { it.substringAfter('(').dropLast(1).substringAfterLast(',').trim() }
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> ScreenSnapshot("com.app", 1080, 2400, emptyList())
                taps == 0 -> screen(node(null, 60, desc = "Поиск"), node("Рабочая группа", 400))
                typed.isEmpty() -> screen(node("", 60, hint = "Поиск", edit = true))
                taps == 1 -> screen(node(typed[0], 60, hint = "Поиск", edit = true), *rows.mapIndexed { i, r -> node(r, 400 + 200 * i) }.toTypedArray())
                typed.size == 1 -> screen(node("Мама", 60), node("", 2200, hint = "Сообщение", edit = true))
                taps == 2 -> screen(node("Мама", 60), node(typed[1], 2200, hint = "Сообщение", edit = true), node(null, 2200, desc = "Отправить", left = 960))
                else -> screen(node("Мама", 60), node(typed[1], 1800), node("", 2200, hint = "Сообщение", edit = true))
            }
        }
        return dev
    }

    @Test fun aMessageGoesToThatChatOnlyAndAsksOnItsCard() {
        val people = mapOf("Мама" to "+79001")
        val yes = telegram(listOf("Мама Оля", "Мама"))
        val gate = FakeUserGate()
        val end = run("напиши маме что я дома", people, yes, gate).second
        assertEquals(said(end), TaskStatus.COMPLETED, (end as AgentEvent.Finished).status)
        // The second row is hers: the namesake above it was not touched.
        assertTrue(yes.calls.toString(), yes.calls.filter { it.startsWith("tap(") || it.startsWith("click(") }.size == 3)
        val card = gate.confirms.single().toString()
        assertTrue(card, "Мама" in card && "Я дома" in card)

        // Only a namesake, or two chats of that very name: nothing is typed to anybody.
        for (rows in listOf(listOf("Мама Оля"), listOf("Мама", "Мама"))) {
            val dev = telegram(rows)
            val cards = FakeUserGate()
            assertEquals(TaskStatus.FAILED, (run("напиши маме что я дома", people, dev, cards).second as AgentEvent.Finished).status)
            assertTrue(cards.confirms.isEmpty())
            assertTrue(dev.calls.none { "Я дома" in it })
        }
    }

    @Test fun theHandsetIsTouchedOnlyInTheRightState() {
        val ringing = Line(CallState.RINGING)
        assertEquals(TaskStatus.COMPLETED, (run("возьми трубку", device = ringing).second as AgentEvent.Finished).status)
        assertEquals(1, ringing.presses)
        assertEquals(TaskStatus.COMPLETED, (run("положи трубку", device = ringing).second as AgentEvent.Finished).status)
        // Nothing rings: the button would start the music. A ringing call cannot be turned down by it: it would be taken.
        for ((state, words) in listOf(CallState.NONE to "возьми трубку", CallState.NONE to "положи трубку", CallState.RINGING to "сбрось звонок", CallState.UNKNOWN to "возьми трубку")) {
            val line = Line(state)
            assertEquals(words, TaskStatus.FAILED, (run(words, device = line).second as AgentEvent.Finished).status)
            assertEquals(words, 0, line.presses)
        }
        assertNull(QuickIntent.parse("не отвечай на звонок"))
    }

    @Test fun aReminderHasOneTimeWhereverItIsSaid() {
        assertEquals(QuickIntent.Remind(QuickIntent.Alarm(inSeconds = 1800), "заправиться"), QuickIntent.parse("через полчаса напомни заправиться"))
        assertEquals(QuickIntent.Remind(QuickIntent.Alarm(10, 0), "к врачу", DayOfWeek.FRIDAY), QuickIntent.parse("напомни мне в пятницу к врачу в десять утра"))
        assertEquals(QuickIntent.Remind(QuickIntent.Alarm(18, 0), "лекарство"), QuickIntent.parse("не забудь мне напомнить про лекарство в шесть вечера"))
        for (p in listOf("напомни в девять и в десять выпить таблетку", "мама просила напомнить про лекарства в шесть", "напомни через час и через два")) assertNull(p, QuickIntent.parse(p))
        val cut = HalfPhrase.cut("напомни сделать уроки")!!
        assertEquals(QuickIntent.Remind(QuickIntent.Alarm(19, 0), "сделать уроки"), QuickIntent.parse(HalfPhrase.join(cut, "семь вечера")))
    }

    // ---- the run -------------------------------------------------------------------------------------------------------------

    /** A phone with a line: the headset's button takes a ringing call and ends the one that goes on. */
    private class Line(var state: CallState) : DeviceController by FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))) {
        var presses = 0
        override fun callState() = state
        override suspend fun headsetButton(): Boolean {
            presses++
            state = if (state == CallState.RINGING) CallState.ACTIVE else CallState.NONE
            return true
        }
    }

    private class Phone(val log: MutableList<String>, val contacts: Map<String, String>) : ToolModule {
        override val specs = listOf("find_contact", "call").map { ToolSpec(it, it, JsonObject(emptyMap())) }
        override val userText = specs.map { it.name }.toSet()
        override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
            log += "$name$args"
            val out = if (name == "find_contact") {
                val asked = (args["name"] as JsonPrimitive).content.lowercase()
                contacts.filter { it.key.lowercase().startsWith(asked) }.entries.joinToString(",", "[", "]") { """{"name":"${it.key}","phones":["${it.value}"]}""" }
            } else {
                "OK"
            }
            return ToolResult(out, null, null, null)
        }
    }

    private object NoModel : ModelClient {
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn = error("the model was asked")
    }

    private fun run(
        text: String,
        contacts: Map<String, String> = emptyMap(),
        device: DeviceController = FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))),
        gate: FakeUserGate = FakeUserGate(),
    ): Pair<List<String>, AgentEvent> = runBlocking {
        val log = ArrayList<String>()
        val ex = ToolExecutor(device, gate, registry = { d -> listOf(d.screen, Phone(log, contacts)) })
        val loop = AgentLoop(
            NoModel, ex, SteeringQueue(), checkResults = false, quickCommands = true,
            quickClock = { ZonedDateTime.of(2026, 12, 23, 22, 30, 0, 0, ZoneId.of("Europe/Sofia")) }, noModel = { "нет модели" },
        )
        val last = loop.run(emptyList(), text, observeFirst = false).toList().last()
        log.toList() to last
    }

    private fun said(e: AgentEvent) = (e as AgentEvent.Finished).let { it.summary.ifBlank { it.note.orEmpty() } }
}

package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.intent.HalfPhrase
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.privacy.CloudScreenGuard
import com.phoneuse.risk.RiskCategory
import com.phoneuse.risk.RiskGuard
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import com.phoneuse.voice.ConfirmSpeech
import com.phoneuse.voice.SpeechLang
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K96 «Сообщение уходит только тому, кому сказано»: groups, namesakes, drafts, the proof of a send, «кому?». */
class K96Test {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        forget()
    }

    @After fun restore() {
        forget()
        Lang.choose(null)
    }

    private fun forget() {
        FuzzyAsk.clear()
        HalfPhrase.clear()
        WhomAsk.clear()
        OwnText.clear()
        WhomAsk.clock = { System.currentTimeMillis() }
    }

    // ---- the phone ---------------------------------------------------------------------------------------------------

    private class Chat(val title: String, val sub: String? = null, val number: String = "", var draft: String = "", val said: MutableList<String> = mutableListOf(), val row: String? = null)

    /** A messenger made of screens: the chat list, its search (by name or number), a chat with its own draft. */
    private inner class Messenger(val pkg: String, val chats: List<Chat>, start: Chat? = null, val label: String = if ("whatsapp" in pkg) "WhatsApp" else "Telegram") {
        val sent = ArrayList<Pair<Chat, String>>()
        val typedIn = ArrayList<String>()
        var fails = false
        var empties = false
        var onlyFresh = false
        var otherTab = false
        var photos = false // K98: the chat's picture is described, and stands before its name
        var onCard: (() -> Unit)? = null
        private var opened = false
        private var searching = false
        private var query = ""
        private var chat: Chat? = start
        private var id = 0

        fun switchTo(c: Chat) { chat = c }

        private fun n(
            text: String?, top: Int, desc: String? = null, hint: String? = null, edit: Boolean = false, left: Int = 0, right: Int = 1080,
            h: Int = 120, ident: String? = null, click: Boolean = true, kids: List<UiNode> = emptyList(), selected: Boolean = false,
        ) = UiNode(
            windowId = 0, path = listOf(id++), className = if (edit) "android.widget.EditText" else "android.widget.TextView", text = text, contentDescription = desc, hint = hint,
            viewId = ident?.let { "$pkg:id/$it" }, bounds = Bounds(left, top, right, top + h), clickable = click, editable = edit, selected = selected, children = kids,
        )

        private fun found(): List<Chat> = when {
            query.isEmpty() -> emptyList()
            query.all { it.isDigit() || it == '+' } -> chats.filter { it.number.filter(Char::isDigit).contains(query.filter(Char::isDigit)) }
            else -> chats.filter { it.title.contains(query, ignoreCase = true) }
        }

        private fun rows(of: List<Chat>) = of.mapIndexed { i, c ->
            if (c.row != null) {
                n(c.row, 300 + 200 * i)
            } else {
                n(null, 300 + 200 * i, h = 180, kids = (if (photos) listOf(n(null, 310 + 200 * i, desc = "Фото профиля: ${c.title}", right = 150, h = 120)) else emptyList()) + listOf(n(c.title, 310 + 200 * i, left = 200, h = 60, click = false), n("Оля, Папа: привет", 390 + 200 * i, left = 200, h = 60, click = false)))
            }
        }

        private fun shot(): ScreenSnapshot {
            id = 0
            val c = chat
            val nodes = when {
                !opened -> return ScreenSnapshot("com.app", 1080, 2400, emptyList())
                c != null -> listOfNotNull(
                    n(null, 60, desc = "Назад", right = 100), n(c.title, 40, left = 120, right = 900, h = 70, ident = "conversation_contact_name"),
                    c.sub?.let { n(it, 115, left = 120, right = 900, h = 50, click = false) },
                ) + c.said.mapIndexed { i, m -> n(m, 700 + 150 * i, click = false) } +
                    n(c.draft, 2100, hint = "Сообщение", edit = true, right = 900, ident = "entry") +
                    (if (c.draft.isNotEmpty()) listOf(n(null, 2100, desc = "Отправить", left = 960, ident = "send")) else emptyList())
                searching -> listOf(n(null, 60, desc = "Назад", right = 100), n(query, 60, hint = "Поиск", left = 120, edit = true, ident = "search_input")) + (if (otherTab) emptyList() else rows(found()))
                else -> listOf(n(null, 60, desc = "Поиск", left = 900, ident = "menuitem_search")) + (if (otherTab) emptyList() else rows(chats)) +
                    n("Чаты", 2250, right = 300, selected = !otherTab) + n("Звонки", 2250, left = 700, selected = otherTab)
            }
            return ScreenSnapshot(pkg, 1080, 2400, nodes)
        }

        val device: DeviceController = object : DeviceController by FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))) {
            override suspend fun installedApps() = listOf(AppInfo(pkg, label))
            override suspend fun launchApp(packageName: String, fresh: Boolean): Boolean {
                opened = true
                if (fresh) { chat = null; searching = false }
                return true
            }
            override suspend fun launchApp(packageName: String, fresh: Boolean, copy: Int): Boolean = launchApp(packageName, fresh)
            override suspend fun snapshot() = shot()
            override suspend fun globalAction(action: GlobalAction): Boolean {
                if (onlyFresh) return true
                if (chat != null) chat = null else if (searching) { searching = false; query = "" } else opened = false
                return true
            }
            override suspend fun setText(node: UiNode, text: String): Boolean {
                val c = chat
                if (c != null) { c.draft = text; typedIn += c.title + ":" + text } else query = text
                return true
            }
            override suspend fun tap(x: Int, y: Int): Boolean {
                val c = chat
                val list = if (searching) found() else chats
                when {
                    c != null -> if (y > 2090 && x > 950 && c.draft.isNotEmpty()) {
                        if (!fails) { sent += c to c.draft; c.said += c.draft }
                        if (!fails || empties) c.draft = ""
                    }
                    y > 2240 -> otherTab = x > 600
                    y < 200 -> searching = true
                    else -> if (!otherTab) list.getOrNull((y - 300) / 200)?.let { chat = it }
                }
                return true
            }
        }
    }

    private class Phone(val log: MutableList<String>, val people: List<Pair<String, List<String>>>) : ToolModule {
        override val specs = listOf("find_contact", "call").map { ToolSpec(it, it, JsonObject(emptyMap())) }
        override val userText = specs.map { it.name }.toSet()
        override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
            log += "$name$args"
            if (name != "find_contact") return ToolResult("OK", null, null, null)
            val asked = args["name"]!!.jsonPrimitive.content.lowercase()
            val found = buildJsonArray {
                for ((who, phones) in people) if (who.lowercase().startsWith(asked) || who.lowercase().split(' ').any { it.startsWith(asked) }) {
                    add(buildJsonObject { put("name", who); put("phones", buildJsonArray { phones.forEach { add(it) } }) })
                }
            }
            return ToolResult(found.toString(), null, null, null)
        }
    }

    private object NoModel : ModelClient {
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn = error("the model was asked")
    }

    private val log = ArrayList<String>()
    private val cards = ArrayList<Pair<RiskCategory, String>>()
    private val asks = ArrayList<Pair<String, List<String>>>()

    /** [answer]: what the user says to a question asked in the run; null: the run cannot ask. */
    private fun say(text: String, people: List<Pair<String, List<String>>>, m: Messenger, yes: Boolean = true, answer: String? = null): AgentEvent = runBlocking {
        val gate = object : UserGate {
            override suspend fun confirm(category: RiskCategory, summary: String): Boolean { cards += category to summary; m.onCard?.invoke(); return yes }
            override suspend fun ask(question: String, options: List<String>): String { asks += question to options; return answer.orEmpty() }
            override suspend fun handToUser(reason: String) = Unit
        }
        val ex = ToolExecutor(m.device, gate, registry = { d -> listOfNotNull(d.screen, Phone(log, people), if (answer != null) UserModule(gate) else null) })
        AgentLoop(NoModel, ex, SteeringQueue(), checkResults = true, quickCommands = true, skills = SkillBook(), noModel = { "НЕТ МОДЕЛИ" })
            .run(emptyList(), text, observeFirst = false).toList().last()
    }

    private fun AgentEvent.words(): String = when (this) {
        is AgentEvent.Finished -> "$status: $summary ${note.orEmpty()}"
        is AgentEvent.Failed -> "FAILED-RUN: $message"
        else -> toString()
    }

    private val wa = "com.whatsapp"
    private val tg = "org.telegram.messenger"
    private val mama = listOf("Мама" to listOf("+79001112233"))
    private val ivans = listOf("Иван" to listOf("+79001112233"), "Иван" to listOf("+79004445566"))
    private val petrovs = listOf("Иван Петров" to listOf("+79001112233"), "Иван Сидоров" to listOf("+79004445566"))

    // ---- 2: a group is not a person --------------------------------------------------------------------------------------

    @Test fun aGroupOfThatNameGetsNothingAndTheReasonIsSaid() {
        for (pkg in listOf(wa, tg)) for (sub in listOf("Оля, Папа, Вы", "3 участника", "12 участников, 3 в сети", "нажмите, чтобы открыть данные группы", "Оля печатает…", "1 204 подписчика", "канал", "5 members, 2 online", "Olya, Dad, You")) {
            val m = Messenger(pkg, listOf(Chat("Мама", sub)))
            val end = say("напиши маме что я дома", mama, m).words()
            assertTrue("$pkg $sub: $end", m.sent.isEmpty() && m.typedIn.isEmpty() && end.startsWith("FAILED"))
            assertTrue("$pkg $sub: $end", "группа" in end || "канал" in end)
        }
    }

    /** K98: WhatsApp describes the picture of a chat; its row was then never found. */
    @Test fun aDescribedPictureBeforeTheNameDoesNotHideTheChat() {
        for (pkg in listOf(wa, tg)) {
            val m = Messenger(pkg, listOf(Chat("Мама"), Chat("Папа"))).apply { photos = true }
            val end = say("напиши маме что я дома", mama, m).words()
            assertEquals("$pkg: $end", listOf("Мама" to "Я дома"), m.sent.map { it.first.title to it.second.replaceFirstChar(Char::uppercase) })
            assertEquals("$pkg: one card", 1, cards.count { it.first == RiskCategory.SEND })
            cards.clear()
        }
    }

    @Test fun aPersonsStatusIsNotAGroup() {
        for (pkg in listOf(wa, tg)) for (sub in listOf(null, "в сети", "был(а) недавно", "был(а) сегодня, 12:30", "печатает…", "last seen today at 12:30", "нажмите, чтобы посмотреть данные контакта")) {
            val m = Messenger(pkg, listOf(Chat("Мама", sub)))
            val end = say("напиши маме что я дома", mama, m).words()
            assertEquals("$pkg $sub: $end", 1, m.sent.size)
            assertTrue(end, end.startsWith("COMPLETED") && "«Мама»" in end)
        }
    }

    @Test fun anOpenGroupWithALongerNameIsNotTheContact() {
        for (pkg in listOf(wa, tg)) {
            val group = Chat("Мама, папа, я")
            val own = Chat("Мама")
            val m = Messenger(pkg, listOf(own, group), start = group)
            val end = say("напиши маме что я дома", mama, m).words()
            assertEquals("$pkg: $end", listOf(own), m.sent.map { it.first })
            // Only the group is there, in a row that is one text: opened, seen by its whole title, and left alone.
            val only = Messenger(pkg, listOf(Chat("Мама, папа, я", row = "Мама, папа, я")))
            val no = say("напиши маме что я дома", mama, only).words()
            assertTrue(no, only.sent.isEmpty() && only.typedIn.isEmpty() && no.startsWith("FAILED") && "Мама, папа, я" in no)
        }
    }

    @Test fun theChatThatBecameAGroupUnderTheCardGetsNothing() {
        for (pkg in listOf(wa, tg)) {
            val group = Chat("Мама", "Оля, Папа, Вы", draft = "Я дома")
            val m = Messenger(pkg, listOf(Chat("Мама", "в сети")))
            m.onCard = { m.switchTo(group) }
            val end = say("напиши маме что я дома", mama, m).words()
            assertTrue(m.sent.toString(), m.sent.isEmpty())
            assertTrue(end, "Ничего не отправлено" in end && "STOPPED" !in end)
            assertEquals("Я дома", group.draft)
        }
    }

    @Test fun theModelsRunTakesNoGroupForAPersonEither() {
        val task = MessengerGuard.parse("напиши Маме в телеграм привет")!!
        fun open(title: String, sub: String?): Boolean {
            val m = Messenger(tg, emptyList(), start = Chat(title, sub))
            return runBlocking { m.device.launchApp(tg, false); MessengerGuard.chatOpen(task, TreeCompressor.compress(m.device.snapshot())) }
        }
        assertTrue(open("Мама", "в сети"))
        assertTrue(open("Мама Оля", "@olya"))
        assertFalse(open("Мама, папа, я", null))
        assertFalse(open("Мама", "3 участника"))
    }

    @Test fun theCardSaysThatItIsAGroup() {
        val m = Messenger(tg, emptyList(), start = Chat("Семья, дача", "Оля, Папа, Вы", draft = "привет"))
        val card = runBlocking {
            m.device.launchApp(tg, false)
            val screen = TreeCompressor.compress(m.device.snapshot())
            val gate = FakeUserGate()
            ToolExecutor(m.device, gate, registry = { d -> listOf(d.screen) })
                .execute(InputItem.FunctionCall("c", "tap", """{"index":${MessengerGuard.sendButton(screen)}}"""), screen)
            gate.confirms.single().second
        }
        assertTrue(card, "Семья, дача" in card && "группа" in card)
    }

    // ---- 3: namesakes ---------------------------------------------------------------------------------------------------------

    @Test fun twoContactsOfOneNameAreAskedAboutByTheirNumbers() {
        for (pkg in listOf(wa, tg)) {
            val first = Chat("Иван", number = "+79001112233")
            val second = Chat("Иван", number = "+79004445566")
            val m = Messenger(pkg, listOf(first, second))
            val end = say("напиши ивану что я еду", ivans, m, answer = "второй").words()
            assertTrue(asks.toString(), asks.last().second.let { "2233" in it[0].filter(Char::isDigit) && "5566" in it[1].filter(Char::isDigit) })
            assertEquals(end, listOf(second to "Я еду"), m.sent)
        }
    }

    @Test fun aClosedQuestionIsAskedOnceAndMayBeAnsweredLater() {
        val his = Chat("Иван Петров")
        val m = Messenger(wa, listOf(his, Chat("Иван Сидоров")))
        say("напиши ивану что я еду", petrovs, m, answer = "")
        assertEquals(1, asks.size)
        say("Петров", petrovs, m)
        assertEquals(listOf(his to "Я еду"), m.sent)
    }

    @Test fun theChosenNamesakeWithoutAChatIsNotReplacedByTheOther() {
        val m = Messenger(wa, listOf(Chat("Иван", number = "+79001112233")))
        val end = say("напиши ивану что я еду", ivans, m, answer = "второй").words()
        assertTrue(end, m.sent.isEmpty() && end.startsWith("FAILED"))
    }

    @Test fun twoChatsOfOneNameAreNotGuessedBetween() {
        for (pkg in listOf(wa, tg)) {
            val m = Messenger(pkg, listOf(Chat("Мама", number = "1"), Chat("Мама", number = "2")))
            val end = say("напиши маме что я дома", mama, m).words()
            assertTrue(end, m.sent.isEmpty() && "несколько" in end)
            // The contact's number tells them apart.
            val hers = Chat("Мама", number = "+7 900 111-22-33")
            val told = Messenger(pkg, listOf(Chat("Мама", "3 участника"), hers))
            say("напиши маме что я дома", mama, told)
            assertEquals(listOf(hers), told.sent.map { it.first })
        }
    }

    @Test fun anSmsAndACallAskWhichIvanToo() {
        val m = Messenger("com.x", emptyList(), label = "Икс")
        val sms = say("напиши смс ивану что я еду", ivans, m).words()
        assertTrue(sms, "несколько" in sms && cards.isEmpty())
        WhomAsk.clear()
        val call = say("позвони ивану", ivans, m).words()
        assertTrue(call, "несколько" in call && log.none { it.startsWith("call") })
        say("второй", ivans, m)
        assertTrue(log.toString(), "+79004445566" in log.last { it.startsWith("call") })
    }

    @Test fun oneContactWrittenTwiceIsOne() {
        val m = Messenger(wa, listOf(Chat("Мама")))
        say("напиши маме что я дома", listOf("Мама" to listOf("+79001112233"), "мама" to listOf("8 900 111-22-33")), m)
        assertEquals(1, m.sent.size)
    }

    @Test fun theNominativeNameWinsOverAChanceBeginning() {
        val m = Messenger(wa, listOf(Chat("Маме подарок магазин"), Chat("Мама")))
        say("напиши маме что я еду", listOf("Маме подарок магазин" to listOf("+7900"), "Мама" to listOf("+7901")), m)
        assertEquals(listOf("Мама"), m.sent.map { it.first.title })
    }

    // ---- 4: the messenger opens on another chat ----------------------------------------------------------------------------------

    @Test fun anotherChatsDraftIsNeverTouched() {
        for (pkg in listOf(wa, tg)) for (stuck in listOf(false, true)) {
            val papa = Chat("Папа", draft = "папа я тебя люблю")
            val m = Messenger(pkg, listOf(Chat("Мама"), papa), start = papa)
            m.onlyFresh = stuck
            val end = say("напиши маме что я дома", mama, m).words()
            assertEquals("$pkg $end", listOf("Мама"), m.sent.map { it.first.title })
            assertEquals("папа я тебя люблю", papa.draft)
            assertTrue(m.typedIn.toString(), m.typedIn.none { it.startsWith("Папа") })
        }
    }

    @Test fun openChatWithSomeoneLeavesTheOtherChatAlone() {
        val papa = Chat("Папа", draft = "папа я тебя люблю")
        val m = Messenger(wa, listOf(Chat("Иван"), papa), start = papa)
        val end = say("Открой чат с Иваном в ватсапе", emptyList(), m).words()
        assertTrue(end, end.startsWith("COMPLETED"))
        assertTrue(m.typedIn.toString(), m.typedIn.isEmpty())
        assertEquals("папа я тебя люблю", papa.draft)
    }

    @Test fun theCallsTabIsLeftForTheChats() {
        val m = Messenger(wa, listOf(Chat("Мама")))
        m.otherTab = true
        val end = say("напиши маме что я дома", mama, m).words()
        assertEquals(end, 1, m.sent.size)
    }

    @Test fun anyDraftInTheRightChatIsKept() {
        for (pkg in listOf(wa, tg)) for (draft in listOf("не жди", "ок", "дорогая мама, это длинный черновик")) {
            val her = Chat("Мама", draft = draft)
            val m = Messenger(pkg, listOf(her))
            val end = say("напиши маме что я дома", mama, m).words()
            assertTrue(end, m.sent.isEmpty() && "недописанное" in end)
            assertEquals(draft, her.draft)
        }
    }

    // ---- 8: sent, or only pressed --------------------------------------------------------------------------------------------------

    @Test fun anOldMessageOfTheSameWordsIsNotAProof() {
        for (pkg in listOf(wa, tg)) for ((old, text) in listOf("Привет" to "привет", "Когда придёшь? Да" to "да")) {
            val m = Messenger(pkg, listOf(Chat("Мама", said = mutableListOf(old))))
            m.fails = true
            m.empties = true
            val end = say("напиши маме $text", mama, m).words()
            assertTrue(end, end.startsWith("PARTIAL"))
        }
    }

    @Test fun theSameWordsOnceMoreAreSent() {
        val m = Messenger(wa, listOf(Chat("Мама", said = mutableListOf("Привет", "Как дела"))))
        val end = say("напиши маме привет", mama, m).words()
        assertTrue(end, end.startsWith("COMPLETED"))
    }

    // ---- 9: after a «нет» -----------------------------------------------------------------------------------------------------------

    @Test fun afterANoOurTextIsTakenBackAndTheNextRequestGoes() {
        for (pkg in listOf(wa, tg)) {
            val her = Chat("Мама")
            val m = Messenger(pkg, listOf(her))
            say("напиши маме что я приеду завтра утром", mama, m, yes = false)
            assertEquals("", her.draft)
            say("напиши маме что я приеду послезавтра", mama, m)
            assertEquals(listOf("Я приеду послезавтра"), m.sent.map { it.second })
        }
    }

    @Test fun textThatTheUserAddedToIsLeft() {
        val her = Chat("Мама")
        val m = Messenger(wa, listOf(her))
        m.onCard = { her.draft += " и ещё" }
        say("напиши маме что я дома", mama, m, yes = false)
        assertEquals("Я дома и ещё", her.draft)
    }

    @Test fun ourTextLeftByAStoppedRunDoesNotBlockTheNext() {
        val her = Chat("Мама")
        val m = Messenger(wa, listOf(her))
        m.onCard = { throw kotlinx.coroutines.CancellationException("стоп") }
        runCatching { say("напиши маме что я дома", mama, m) }
        assertEquals("Я дома", her.draft)
        m.onCard = null
        say("напиши маме что я приеду", mama, m)
        assertEquals(listOf("Я приеду"), m.sent.map { it.second })
    }

    // ---- 10: the card of an SMS -------------------------------------------------------------------------------------------------------

    @Test fun theSmsCardIsReadAsANameAndWords() {
        val m = Messenger("com.x", emptyList(), label = "Икс")
        say("напиши смс маме что я еду", mama, m)
        val (category, summary) = cards.single()
        assertEquals(RiskCategory.SEND, category)
        val spoken = ConfirmSpeech.prompt(category, summary, SpeechLang.RU)
        assertTrue(spoken, "Мама" in spoken && "Я еду" in spoken && "%D0" !in spoken && "smsto" !in spoken)
    }

    @Test fun aLinkWithMoreThanANumberAndATextIsShownWhole() {
        fun card(uri: String): String = runBlocking {
            val gate = FakeUserGate()
            ToolExecutor(FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))), gate, registry = { d -> listOf(d.screen) })
                .execute(InputItem.FunctionCall("c", "open_uri", buildJsonObject { put("uri", uri) }.toString()), null)
            gate.confirms.single().second
        }
        val plain = card("sms:+359888123456?body=a%20%D1%8F")
        assertTrue(plain, "+359888123456" in plain && "a я" in plain && "%D1" !in plain)
        for (uri in listOf("sms:+359888123456?body=a&subject=b", "sms:+359888123456?body=a&body=b", "sms:abc?body=a", "smsto:+1234?x=1&body=a")) assertTrue(uri, uri in card(uri))
    }

    // ---- 11: «Петров» ---------------------------------------------------------------------------------------------------------------------

    @Test fun theAnswerToWhomKeepsTheText() {
        for (answer in listOf("Петров", "ивану петрову", "первый", "это Петров")) {
            val his = Chat("Иван Петров")
            val m = Messenger(wa, listOf(Chat("Иван Сидоров"), his))
            assertTrue("Кому написать?" in say("напиши ивану что я еду", petrovs, m).words())
            val end = say(answer, petrovs, m).words()
            assertEquals("$answer: $end", listOf(his to "Я еду"), m.sent)
        }
    }

    @Test fun anUnclearAnswerIsAskedAgainAndANoEndsIt() {
        val m = Messenger(wa, listOf(Chat("Иван Петров"), Chat("Иван Сидоров")))
        say("напиши ивану что я еду", petrovs, m)
        assertTrue("Иван Сидоров" in say("Иван", petrovs, m).words())
        say("Сидоров", petrovs, m)
        assertEquals(listOf("Иван Сидоров"), m.sent.map { it.first.title })
        say("напиши ивану что я еду", petrovs, m)
        val no = say("отмена", petrovs, m).words()
        assertTrue(no, no.startsWith("COMPLETED"))
        assertTrue("НЕТ МОДЕЛИ" in say("Петров", petrovs, m).words())
        assertEquals(1, m.sent.size)
    }

    @Test fun anotherRequestOrALateAnswerIsNotTheAnswer() {
        val m = Messenger(wa, listOf(Chat("Иван Петров"), Chat("Иван Сидоров")))
        say("напиши ивану что я еду", petrovs, m)
        say("который час", petrovs, m)
        say("Петров", petrovs, m)
        assertTrue(m.sent.isEmpty())
        say("напиши ивану что я еду", petrovs, m)
        WhomAsk.clock = { System.currentTimeMillis() + WhomAsk.TTL_MS + 1 }
        say("Петров", petrovs, m)
        assertTrue(m.sent.isEmpty())
    }

    // ---- the cloud ----------------------------------------------------------------------------------------------------------------------------

    @Test fun textraAndImoAreClosedLikeTheRest() {
        assertTrue(CloudScreenGuard.neverToComputer("com.textra"))
        assertTrue(CloudScreenGuard.isClosed("com.textra"))
        assertTrue(CloudScreenGuard.isClosed("com.imo.android.imoim"))
        assertTrue(RiskGuard.isMessengerPackage("com.imo.android.imoim"))
        assertTrue(RiskGuard.isMessengerPackage("com.textra"))
        assertTrue(RiskGuard.isCallPackage("com.imo.android.imoim"))
    }
}

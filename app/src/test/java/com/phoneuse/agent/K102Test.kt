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

/** GOLOS K102 «Сделал то, что просили, и честно сказал итог»: another messenger, calls in messengers, a changed screen, the claims. */
class K102Test {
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
    private inner class Messenger(val pkg: String, val chats: List<Chat>, start: Chat? = null, val label: String = if ("whatsapp" in pkg) "WhatsApp" else "Telegram", val others: List<AppInfo> = emptyList()) {
        val sent = ArrayList<Pair<Chat, String>>()
        val typedIn = ArrayList<String>()
        var fails = false
        var empties = false
        var onlyFresh = false
        var otherTab = false
        var onType: (() -> Unit)? = null // K102: what comes up while the text is typed
        var locked = false
        var bare = "com.app" // in front before anything opened
        var stuck = false // the app never comes to the front
        var mark: String? = null // under the newest message
        var strict = false // the search takes only words
        var blind = false // the text never gets into the field
        val opens = ArrayList<String>()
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
            strict && ',' in query -> emptyList()
            else -> chats.filter { it.title.contains(query, ignoreCase = true) }
        }

        private fun rows(of: List<Chat>) = of.mapIndexed { i, c ->
            if (c.row != null) {
                n(c.row, 300 + 200 * i)
            } else {
                n(null, 300 + 200 * i, h = 180, kids = listOf(n(c.title, 310 + 200 * i, left = 200, h = 60, click = false), n("Оля, Папа: привет", 390 + 200 * i, left = 200, h = 60, click = false)))
            }
        }

        private fun shot(): ScreenSnapshot {
            id = 0
            val c = chat
            val nodes = when {
                locked -> return ScreenSnapshot("com.android.systemui", 1080, 2400, listOf(n("Проведите вверх, чтобы разблокировать", 2000)))
                !opened -> return ScreenSnapshot(bare, 1080, 2400, emptyList())
                c != null -> listOfNotNull(
                    n(null, 60, desc = "Назад", right = 100), n(c.title, 40, left = 120, right = 900, h = 70, ident = "conversation_contact_name"),
                    c.sub?.let { n(it, 115, left = 120, right = 900, h = 50, click = false) },
                ) + c.said.mapIndexed { i, m -> n(m, 700 + 150 * i, click = false) } +
                    listOfNotNull(mark?.takeIf { sent.isNotEmpty() }?.let { n(it, 1900, click = false, h = 40) }) +
                    n(c.draft, 2100, hint = "Сообщение", edit = true, right = 900, ident = "entry") +
                    (if (c.draft.isNotEmpty()) listOf(n(null, 2100, desc = "Отправить", left = 960, ident = "send")) else emptyList())
                searching -> listOf(n(null, 60, desc = "Назад", right = 100), n(query, 60, hint = "Поиск", left = 120, edit = true, ident = "search_input")) + (if (otherTab) emptyList() else rows(found()))
                else -> listOf(n(null, 60, desc = "Поиск", left = 900, ident = "menuitem_search")) + (if (otherTab) emptyList() else rows(chats)) +
                    n("Чаты", 2250, right = 300, selected = !otherTab) + n("Звонки", 2250, left = 700, selected = otherTab)
            }
            return ScreenSnapshot(pkg, 1080, 2400, nodes)
        }

        val device: DeviceController = object : DeviceController by FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))) {
            override suspend fun installedApps() = others + AppInfo(pkg, label)
            override suspend fun openUri(uri: String): Boolean = true.also { opens += uri }
            override suspend fun launchApp(packageName: String, fresh: Boolean): Boolean {
                opened = !stuck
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
                if (c != null) { if (!blind) c.draft = text; typedIn += c.title + ":" + text; if (text.isNotEmpty()) onType?.invoke() } else query = text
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

    private class Phone(val log: MutableList<String>, val people: List<Pair<String, List<String>>>, val answers: Map<String, String>) : ToolModule {
        override val specs = (listOf("find_contact", "call") + answers.keys).map { ToolSpec(it, it, JsonObject(emptyMap())) }
        override val userText = specs.map { it.name }.toSet()
        override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
            log += "$name$args"
            answers[name]?.let { return ToolResult(it, null, null, null) }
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
    private val answers = HashMap<String, String>()
    private val asks = ArrayList<Pair<String, List<String>>>()

    /** [answer]: what the user says to a question asked in the run; null: the run cannot ask. */
    private fun say(text: String, people: List<Pair<String, List<String>>>, m: Messenger, yes: Boolean = true, answer: String? = null, model: ModelClient = NoModel): AgentEvent = runBlocking {
        val gate = object : UserGate {
            override suspend fun confirm(category: RiskCategory, summary: String): Boolean { cards += category to summary; m.onCard?.invoke(); return yes }
            override suspend fun ask(question: String, options: List<String>): String { asks += question to options; return answer.orEmpty() }
            override suspend fun handToUser(reason: String) = Unit
        }
        val ex = ToolExecutor(m.device, gate, registry = { d -> listOfNotNull(d.screen, Phone(log, people, answers), if (answer != null) UserModule(gate) else null) })
        AgentLoop(model, ex, SteeringQueue(), checkResults = true, quickCommands = true, skills = SkillBook(), noModel = if (model === NoModel) ({ "НЕТ МОДЕЛИ" }) else null)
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

    private fun nothing(m: Messenger) = m.sent.isEmpty() && m.typedIn.isEmpty() && log.none { it.startsWith("call") } && cards.isEmpty()

    // ---- 1: the messenger that was named, or none -------------------------------------------------------------------------

    @Test fun aMessageForAnotherMessengerNeverGoesToWhatsApp() {
        for (said in listOf(
            "напиши маме в вайбере привет", "напиши в вайбере маме привет", "напиши маме привет в вайбере", "напиши маме в вайбер что я дома", "отправь маме в инстаграм привет",
            "напиши маме сообщение в вайбере привет", "напиши маме вконтакте привет в вк", "открой вайбер и напиши маме привет", "напиши маме через сигнал что я дома", "напиши маме по почте что я дома",
            "напиши маме я дома в вайбере", "напиши Ивану Петрову в вайбере привет", "Пожалуйста, напиши маме в Viber: привет", "напиши маме в максе привет",
        )) for (pkg in listOf(wa, tg)) {
            val m = Messenger(pkg, listOf(Chat("Мама"), Chat("Иван Петров")), others = listOf(AppInfo("com.viber.voip", "Viber")))
            val end = say(said, mama + petrovs, m).words()
            assertTrue("$said: $end ${m.typedIn}", nothing(m))
            assertTrue("$said: $end", end.startsWith("FAILED") && "не умею писать" in end && "Ничего не отправлено" in end)
        }
    }

    @Test fun aWordOfTheTextIsNotAMessenger() {
        for ((said, text) in listOf(
            "напиши маме: в вайбере привет" to "В вайбере привет", "напиши маме в ватсапе я дома" to "Я дома", "напиши маме меня нет в вайбере" to "Меня нет в вайбере",
            "напиши маме в ватсапе что вайбер не работает" to "Вайбер не работает", "напиши маме что я писала тебе в вайбере" to "Я писала тебе в вайбере",
            "напиши маме что максу лучше" to "Максу лучше",
        )) {
            val m = Messenger(wa, listOf(Chat("Мама")))
            val end = say(said, mama, m).words()
            assertEquals("$said: $end", listOf(text), m.sent.map { it.second })
        }
    }

    @Test fun aCallInAMessengerIsRefusedAndNoOrdinaryCallIsMade() {
        for (said in listOf("позвони маме в ватсапе", "позвони маме по ватсапу", "набери маму в телеграме", "позвони в ватсапе маме", "позвони маме через вайбер", "видеозвонок маме", "позвони маме по видео", "сделай видеозвонок маме", "позвони маме ватсап", "открой ватсап и позвони маме")) {
            val m = Messenger(wa, listOf(Chat("Мама")))
            val end = say(said, mama, m).words()
            assertTrue("$said: $end $log", nothing(m))
            assertTrue("$said: $end", end.startsWith("FAILED") && "не умею звонить" in end && Regex("«(позвони|набери) мам[еу]»").containsMatchIn(end))
        }
        assertEquals(null, OtherMessenger.parse("позвони маме и открой телеграм"))
        val plain = Messenger(wa, listOf(Chat("Мама")))
        say("позвони маме", mama, plain)
        assertTrue(log.toString(), log.any { it.startsWith("call") })
    }

    @Test fun withAModelTheRequestIsTheModels() {
        for (said in listOf("напиши маме в вайбере привет", "позвони маме в ватсапе")) {
            var asked = 0
            val model = object : ModelClient {
                override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn { asked++; error("enough") }
            }
            val m = Messenger(wa, listOf(Chat("Мама")))
            say(said, mama, m, model = model)
            assertTrue(said, asked > 0 && nothing(m))
        }
    }

    @Test fun aReplyGoesOnlyInTheMessengerNamed() {
        fun items(app: String) = """{"items":[{"id":"m1","app":"$app","from":"Мама","can_reply":true}]}"""
        answers["reply_message"] = "OK: HANDED TO THE APP"
        for ((app, goes) in listOf("WhatsApp" to false, "Viber" to true)) {
            log.clear()
            answers["read_messages"] = items(app)
            val end = say("ответь маме в вайбере ок", mama, Messenger(wa, emptyList())).words()
            assertEquals("$app: $end", goes, log.any { it.startsWith("reply_message") })
            if (goes) assertTrue(log.toString(), log.any { "\"Ок\"" in it })
        }
        answers["read_messages"] = items("WhatsApp")
        log.clear()
        say("ответь маме я в вайбере", mama, Messenger(wa, emptyList()))
        assertTrue(log.toString(), log.any { it.startsWith("reply_message") && "Я в вайбере" in it })
    }

    // ---- 2: marks in a contact's name -------------------------------------------------------------------------------------

    @Test fun aContactWithMarksInTheNameIsFound() {
        for (name in listOf("Сергей, сантехник", "Сергей (сантехник)", "Сергей 🔧", "Сергей | дача", "Сергей. Сантехник", "Сергей — сантехник, Митино"))
            for (pkg in listOf(wa, tg)) for (row in listOf(null, "$name, был(а) недавно", "$name, Привет, 12:30")) for (hard in listOf(false, true)) {
                val his = Chat(name, "был(а) недавно", row = row)
                val m = Messenger(pkg, listOf(Chat("Сергей", row = row?.let { "Сергей, сантехник приходил, 12:30" }), his)).apply { strict = hard }
                val end = say("напиши сергею что я дома", listOf(name to listOf("+79001112233")), m).words()
                assertEquals("$pkg $name $row: $end", listOf(his), m.sent.map { it.first })
            }
    }

    // ---- 3: a group with one more person ------------------------------------------------------------------------------------

    @Test fun aGroupOfOneMorePersonIsNotTheContact() {
        for (pkg in listOf(wa, tg)) for (sub in listOf("Оля", "Папа", "Оля Петрова", "+7 900 111-22-33", "~Olya", "1 участник", "Вы")) {
            val m = Messenger(pkg, listOf(Chat("Мама", sub)))
            val end = say("напиши маме что я дома", mama, m).words()
            assertTrue("$pkg $sub: $end", nothing(m) && end.startsWith("FAILED") && "группа" in end)
        }
        for (sub in listOf("Соединение…", "В сети", "Онлайн", "Business Account", "Был(а) недавно", "~Мама".drop(1))) {
            val m = Messenger(wa, listOf(Chat("Мама", sub)))
            val end = say("напиши маме что я дома", mama, m).words()
            assertEquals("$sub: $end", 1, m.sent.size)
        }
    }

    // ---- the screen changed ----------------------------------------------------------------------------------------------------

    @Test fun anotherChatThatCameUpWhileTypingIsNotSentTo() {
        for (pkg in listOf(wa, tg)) {
            val dad = Chat("Папа", draft = "купи хлеб")
            val m = Messenger(pkg, listOf(Chat("Мама"), dad))
            m.onType = { m.switchTo(dad) }
            val end = say("напиши маме что я дома", mama, m).words()
            assertTrue("$end ${m.sent} $cards", m.sent.isEmpty() && cards.isEmpty() && end.startsWith("FAILED") && "Ничего не отправлено" in end)
            assertEquals("купи хлеб", dad.draft)
        }
    }

    @Test fun theModelsTextIsNotTypedIntoAChatThatReplacedTheOneItSaw() = runBlocking {
        val dad = Chat("Папа", draft = "купи хлеб")
        val m = Messenger(wa, emptyList(), start = Chat("Мама", draft = "Я дома"))
        m.device.launchApp(wa, false)
        val ex = ToolExecutor(m.device, FakeUserGate(), registry = { d -> listOf(d.screen) })
        val seen = ex.observe().screen!!
        m.switchTo(dad)
        val typed = ex.execute(InputItem.FunctionCall("a", "type_text", """{"index":${MessengerGuard.composer(seen)},"text":"Я дома"}"""), seen)
        val sent = ex.execute(InputItem.FunctionCall("b", "tap", """{"index":${MessengerGuard.sendButton(seen)}}"""), seen)
        assertTrue(typed.output, typed.output.startsWith("STOPPED"))
        assertTrue(sent.output, sent.output.startsWith("STOPPED") && m.sent.isEmpty())
        assertEquals("купи хлеб", dad.draft)
    }

    @Test fun aTextThatDidNotGetIntoTheFieldIsNotSent() {
        val m = Messenger(wa, listOf(Chat("Мама", draft = "")))
        m.blind = true
        val end = say("напиши маме что я дома", mama, m).words()
        assertTrue(end, m.sent.isEmpty() && end.startsWith("FAILED"))
    }

    @Test fun theLockScreenIsNamed() {
        for (said in listOf("напиши маме что я дома", "открой ватсап")) {
            val m = Messenger(wa, listOf(Chat("Мама"))).apply { locked = true }
            val end = say(said, mama, m).words()
            assertTrue(end, end.startsWith("FAILED") && "заблокирован" in end && nothing(m))
        }
    }

    // ---- the claim ------------------------------------------------------------------------------------------------------------------

    @Test fun aMessageThatDidNotLeaveIsNotCalledSent() {
        for (mark in listOf("Не отправлено", "Не удалось отправить. Нажмите, чтобы повторить")) {
            val m = Messenger(wa, listOf(Chat("Мама"))).apply { this.mark = mark }
            val end = say("напиши маме что я дома", mama, m).words()
            assertTrue(end, end.startsWith("PARTIAL") && "Отправил" !in end)
        }
        answers["device_status"] = """{"network":"none"}"""
        val off = say("напиши маме что я дома", mama, Messenger(wa, listOf(Chat("Мама")))).words()
        assertTrue(off, off.startsWith("PARTIAL") && "нет интернета" in off.lowercase())
        answers["device_status"] = """{"network":"wifi"}"""
        val on = say("напиши маме что письмо не отправлено", mama, Messenger(wa, listOf(Chat("Мама")))).words()
        assertTrue(on, on.startsWith("COMPLETED"))
    }

    @Test fun theOnlyWhatsAppMayBeBusiness() {
        val m = Messenger("com.whatsapp.w4b", listOf(Chat("Мама")), label = "WhatsApp Business")
        for (said in listOf("напиши маме что я дома", "напиши маме в ватсапе я дома", "напиши маме в ватсап бизнес я дома")) say(said, mama, m)
        assertEquals(listOf("Я дома", "Я дома", "Я дома"), m.sent.map { it.second })
    }

    @Test fun aRouteWithoutAMapIsNotClaimed() {
        val m = Messenger(wa, emptyList())
        val end = say("проложи маршрут до вокзала", mama, m).words()
        assertTrue("$end ${m.opens}", m.opens.isNotEmpty() && end.startsWith("PARTIAL"))
    }

    @Test fun aTextMessageThatDidNotOpenIsNotClaimed() {
        val end = say("напиши смс маме что я дома", mama, Messenger(wa, emptyList()).apply { bare = "com.android.launcher3" }).words()
        assertTrue(end, end.startsWith("PARTIAL") && "СМС" in end && "Нажмите" !in end)
    }

    @Test fun theNotificationsThatAreLeftAreTold() {
        answers["notifications_recent"] = """{"total":45,"groups":[{"items":[{"key":"a"},{"key":"b"}]}]}"""
        answers["dismiss_notifications"] = "OK"
        val end = say("убери все уведомления", mama, Messenger(wa, emptyList())).words()
        assertTrue(end, end.startsWith("PARTIAL") && "43" in end)
    }

    @Test fun anAppThatNeverCameUpIsToldThoughTheRestWasDone() {
        answers["flashlight"] = "OK"
        val m = Messenger("com.camera", emptyList(), label = "Камера").apply { stuck = true }
        val end = say("открой камеру и включи фонарик", mama, m).words()
        assertTrue(end, end.startsWith("PARTIAL") && "«Камера»" in end && "онарик" in end)
    }
}

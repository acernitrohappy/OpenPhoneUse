package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.intent.FuzzyIntent
import com.phoneuse.agent.intent.HalfPhrase
import com.phoneuse.agent.intent.Spoken
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.PathMatch
import com.phoneuse.agent.skills.PathPhrases
import com.phoneuse.agent.skills.Skill
import com.phoneuse.agent.skills.SkillPhrases
import com.phoneuse.agent.skills.SkillStep
import com.phoneuse.digest.AppDayStats
import com.phoneuse.digest.JournalMessage
import com.phoneuse.digest.JournalQuick
import com.phoneuse.digest.JournalSource
import com.phoneuse.digest.MessageHead
import com.phoneuse.digest.NoticesQuick
import com.phoneuse.eyesfree.EyesFreeCommand
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.phone.StoredNotification
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.voice.conversation.ConversationWords
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * GOLOS K93 «Понимает живую речь без нейросети»: a table of phrases as people say them and what each must be read as, in
 * the app's own order (the conversation, the journal, the screen, the paths, the skills, the quick commands, the fuzzy
 * layer), then what is said and done for the new ones. «NONE»: nothing may be done by the rules.
 */
class K93PhrasesTest {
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

    private val apps = listOf(
        AppInfo("org.telegram.messenger", "Telegram"), AppInfo("com.whatsapp", "WhatsApp"), AppInfo("com.google.android.youtube", "YouTube"),
        AppInfo("com.oplus.camera", "Камера"), AppInfo("com.coloros.gallery3d", "Галерея"), AppInfo("com.google.android.contacts", "Контакты"),
        AppInfo("com.google.android.apps.messaging", "Сообщения"), AppInfo("com.android.settings", "Настройки"),
    )
    private val paths = listOf(
        Skill("отметь посещаемость", listOf(SkillStep.OpenApp("com.coloros.note"))),
        Skill("включи новости", listOf(SkillStep.OpenApp("com.google.android.youtube"))),
    )

    // ---- 1. the phrase table ---------------------------------------------------------------------------------------

    private fun read(said: String): String {
        val recording = said.startsWith("{rec} ")
        val text = said.removePrefix("{rec} ")
        PathDemo.clear()
        if (recording) PathDemo.start(null, false)
        if (ConversationWords.endsConversation(text)) return "END"
        JournalQuick.parse(text)?.let { return when (it.kind) { JournalQuick.Kind.FROM -> "FROM:${it.who}"; JournalQuick.Kind.NOTICES -> "NOTICES"; else -> "JRN:${it.kind}" } }
        if (LastAnswer.asked(text)) return "REPEAT"
        if (HalfPhrase.cut(text) != null) return "HALF"
        rules(text, recording)?.let { return it }
        val g = FuzzyIntent.understand(text) ?: return "NONE"
        return if (g.question != null) "ASK:${g.phrase}" else rules(g.phrase, false) ?: "NONE"
    }

    private fun rules(text: String, recording: Boolean): String? {
        when (val e = EyesFreeCommand.parse(text)) {
            null -> Unit
            is EyesFreeCommand.Scroll -> return "SCROLL:" + if (e.down) "down" else "up"
            is EyesFreeCommand.Press -> return "PRESS:${e.label}"
            is EyesFreeCommand.OpenNth -> return "NTH:${e.number}"
            is EyesFreeCommand.ReadMore -> if (!e.bare) return "MORE"
            EyesFreeCommand.Describe -> return "SCR"
            EyesFreeCommand.Home -> return "HOME"
            else -> return e.toString()
        }
        when (val p = PathPhrases.parse(text, recording)) {
            is PathPhrases.Ask.Teach -> return "TEACH"
            PathPhrases.Ask.Finish -> return "FIN"
            PathPhrases.Ask.List -> return "PATHLIST"
            null -> Unit
            else -> return p.toString()
        }
        val path = PathMatch.best(text, paths)
        if (path != null && path.score >= 1.0) return "PATH:${path.skill.title}"
        val quick = QuickIntent.parse(text)
        val skill = SkillPhrases.parse(text)
        if (skill != null && (quick == null || quick is QuickIntent.OpenApp)) return when (skill) {
            is SkillPhrases.Ask.WebSearch -> "WEB:${skill.query}"
            is SkillPhrases.Ask.Nearby -> "GEO:${skill.what}"
            is SkillPhrases.Ask.Reply -> "REPLY:${skill.who}|${skill.text}"
            is SkillPhrases.Ask.WhatsAppChat -> "WACHAT:${skill.name}"
            is SkillPhrases.Ask.AppSearch -> (if (skill.play) "PLAY:" else "FIND:") + "youtube|" + skill.words.drop(1).joinToString(" ")
            else -> skill.toString()
        }
        if (path != null && quick == null && path.sure) return "PATH:${path.skill.title}"
        if (path != null && quick == null) return "ASK:${path.skill.title}"
        return quick?.let(::describe)
    }

    private fun time(a: QuickIntent.Alarm) = a.inSeconds?.let { "+$it" } ?: "%d:%02d".format(a.hour, a.minute)

    private fun describe(q: QuickIntent): String? = when (q) {
        is QuickIntent.OpenApp -> (QuickApps.resolve(q, apps) as? QuickApps.Found.One)?.app?.label?.let { "APP:$it" }
        is QuickIntent.Alarm -> "ALARM:" + time(q)
        is QuickIntent.Timer -> "TIMER:${q.seconds}"
        is QuickIntent.ReadMessages -> "READ:${q.app}"
        is QuickIntent.Call -> if (q.number) "CALL#${q.who}" else "CALL:${q.who}"
        is QuickIntent.Volume -> q.percent?.let { "VOL:$it" } ?: q.delta?.let { "VOL:" + (if (it > 0) "+" else "") + it } ?: "RING:${q.ringer}"
        is QuickIntent.SendSelf -> "SELF:${q.text}"
        is QuickIntent.SettingsPage -> "PAGE:${q.page}"
        is QuickIntent.PhoneStatus -> q.fact.name
        is QuickIntent.DateIn -> "DATE+${q.days}"
        is QuickIntent.Help -> "HELP"
        QuickIntent.Stop -> "END"
        QuickIntent.Time -> "TIME"
        QuickIntent.Date -> "DATE"
        is QuickIntent.Media -> if (q.bare) null else "MEDIA:${q.action}"
        is QuickIntent.RecentCalls -> if (q.missed) "MISSED" else "CALLS"
        is QuickIntent.Redial -> "REDIAL"
        is QuickIntent.Remind -> "REMIND:${time(q.at)}|${q.text}"
        is QuickIntent.Maybe -> "ASK:${q.phrase}"
        QuickIntent.SayAgain -> "AGAIN"
        else -> q.toString()
    }

    private val table = listOf(
        // срок
        "поставь таймер на час сорок" to "TIMER:6000",
        "засеки два часа пятнадцать" to "TIMER:8100",
        "таймер три с половиной минуты" to "TIMER:210",
        "заведи таймер на полтора часа" to "TIMER:5400",
        "Люцирион поставь таймер на пять минут тридцать секунд" to "TIMER:330",
        "засеки минуту двадцать" to "TIMER:80",
        "таймер на сорок пять секунд пожалуйста" to "TIMER:45",
        "поставь таймер на час с половиной" to "TIMER:5400",
        "разбуди меня через два часа" to "ALARM:+7200",
        "разбуди через час сорок пять" to "ALARM:+6300",
        "разбуди минут через сорок" to "ALARM:+2400",
        "будильник на восемь ноль пять" to "ALARM:8:05",
        "поставь будильник на девять ноль ноль" to "ALARM:9:00",
        "заведи будильник на шесть десять" to "ALARM:6:10",
        "слушай разбуди меня в половине седьмого" to "ALARM:6:30",
        "поставь будильник без двадцати девять" to "ALARM:8:40",
        "поставь будильник на десять минут восьмого" to "ALARM:7:10",
        "будильник на час дня" to "ALARM:13:00",
        "мне нужно завтра встать в семь тридцать" to "ASK:поставь будильник на 7:30",
        // не команда
        "будильник прозвенел в семь" to "NONE",
        "я поставила будильник на шесть" to "NONE",
        "кто поставил будильник на пять утра" to "NONE",
        "вчера таймер на десять минут не сработал" to "NONE",
        "дочка завела будильник на восемь" to "NONE",
        "мой будильник в шесть тридцать" to "NONE",
        "передвинь будильник на девять" to "NONE",
        "измени будильник с шести на семь" to "NONE",
        "а если поставить будильник на семь" to "NONE",
        "зачем таймер на пять минут" to "NONE",
        "бабушка включила таймер на полчаса" to "NONE",
        "думала поставить будильник на семь" to "NONE",
        "поставь будильник на шесть или на семь" to "NONE",
        "разбуди в субботу в девять" to "ASK:поставь будильник на 9:00 по субботам", // K103: days only repeat, so it is asked
        // пути
        "отмечала посещаемость" to "NONE",
        "ты отметил посещаемость" to "NONE",
        "не надо отмечать посещаемость" to "NONE",
        "никогда не включай новости" to "NONE",
        "почему ты включил новости" to "NONE",
        "учись понимать меня лучше" to "NONE",
        "научись отвечать короче" to "NONE",
        "Люцирион, отметь посещаемость пожалуйста" to "PATH:отметь посещаемость",
        "давай включи новости" to "PATH:включи новости",
        "слушай смотри и запоминай" to "TEACH",
        "{rec} ну вот и всё" to "FIN",
        "{rec} я всё показал" to "FIN",
        "назови мои пути" to "PATHLIST",
        // сообщения и избранное
        "напиши в телеграме самой Оле добрый день" to "NONE",
        "отправь самому Сергею в телеграм привет" to "NONE",
        "запиши в избранное купить лампочку" to "SELF:купить лампочку",
        "сохрани в избранное давай созвонимся завтра" to "SELF:давай созвонимся завтра",
        "отправь себе в телеграм ну и дела" to "SELF:ну и дела",
        "запиши в избранное врач в пять, ой нет, в шесть" to "AGAIN",
        "ну отправь мне в избранное код от домофона сорок" to "SELF:код от домофона сорок",
        "ответь маме что люцирион умный" to "REPLY:маме|Люцирион умный",
        "что написал Сергей" to "FROM:сергей",
        "есть сообщения от Маши" to "FROM:маши",
        "прочитай последние сообщения от папы" to "FROM:папы",
        "а кто мне сегодня написал" to "JRN:WHO",
        "что мне прислали" to "READ:all",
        "почитай мне ватсап" to "READ:whatsapp",
        "озвучь уведомления" to "NOTICES",
        "что в уведомлениях" to "NOTICES",
        "есть новые уведомления" to "NOTICES",
        // звонки
        "перезвони Ивану" to "CALL:ивану",
        "соедини с бабушкой" to "CALL:бабушка",
        "сделай звонок папе пожалуйста" to "CALL:папе",
        "свяжи меня с Сергеем" to "CALL:сергей",
        "Люцирион, срочно позвони маме" to "CALL:маме",
        "набери Машу скорее" to "CALL:машу",
        "набери плюс семь девятьсот двенадцать сто двадцать три сорок пять шестьдесят семь" to "CALL#+79121234567",
        "позвони по номеру один один два" to "CALL#112",
        "позвони сто двенадцать" to "CALL#112",
        "вызови полицию" to "CALL#112",
        "срочно скорую" to "CALL#112",
        "нужна скорая помощь" to "CALL#112",
        "позвони пожарным" to "CALL#112",
        "скорая уже приехала" to "NONE",
        "я вызвал полицию вчера" to "NONE",
        "не вызывай скорую" to "NONE",
        "мне перезвонил Иван" to "NONE",
        "кто звонил" to "CALLS",
        "есть пропущенные" to "MISSED",
        "перезвони тому кто звонил" to "REDIAL",
        // карта и поиск
        "где поблизости банкомат" to "GEO:банкомат",
        "есть ли рядом кафе" to "GEO:кафе",
        "как пройти до метро" to "GEO:метро",
        "где рядом мои очки" to "NONE",
        "где рядом бабушка" to "NONE",
        "кто рядом со мной" to "NONE",
        "найди рядом Ивана" to "NONE",
        "ближайшая поликлиника" to "GEO:поликлиника",
        "загугли пожалуйста расписание электричек" to "WEB:расписание электричек",
        "найди в ютубе сказки, нет, песни" to "AGAIN",
        "вруби в ютубе музыку для сна" to "PLAY:youtube|музыку для сна",
        "поставь на ютубе утреннюю гимнастику" to "PLAY:youtube|утреннюю гимнастику",
        "найди в ютубе ну погоди" to "FIND:youtube|ну погоди",
        "найди в ютубе давай поженимся" to "FIND:youtube|давай поженимся",
        "найди рецепт оладьев" to "ASK:загугли рецепт оладьев",
        // приложения и настройки
        "контакты открой" to "APP:Контакты",
        "открывай ютуб" to "APP:YouTube",
        "вруби камеру" to "APP:Камера",
        "открой пожалуйста фотографии" to "APP:Галерея",
        "открой смс" to "APP:Сообщения",
        "вернись в ватсап" to "APP:WhatsApp",
        "выруби вайфай" to "PAGE:WIFI",
        "активируй блютуз" to "PAGE:BLUETOOTH",
        "сделай экран темнее" to "PAGE:DISPLAY",
        "прибавь яркость" to "PAGE:DISPLAY",
        "включи геолокацию" to "PAGE:LOCATION",
        "отключи режим полёта" to "PAGE:AIRPLANE",
        "поставь громкость на тридцать" to "VOL:30",
        "звук на шестьдесят процентов" to "VOL:60",
        "прибавь громкость" to "VOL:+15",
        "сделай звук тише" to "VOL:-15",
        "не трогай громкость" to "NONE",
        "я выключил вайфай" to "NONE",
        "вайфай плохо работает" to "NONE",
        // экран, стоп, помощь, прочее
        "давай вниз" to "SCROLL:down",
        "давай вверх" to "SCROLL:up",
        "ну давай домой" to "HOME",
        "листни ниже" to "SCROLL:down",
        "что там на экране написано" to "SCR",
        "открой четвёртое сообщение" to "NTH:4",
        "нажми на кнопку отмена" to "PRESS:отмена",
        "Люцирион, замолчи" to "END",
        "хватит говорить" to "END",
        "ну всё, тихо" to "END",
        "перестань" to "END",
        "остановись пожалуйста" to "END",
        "что ты умеешь делать" to "HELP",
        "Люцирион, помоги" to "HELP",
        "какие команды ты знаешь" to "HELP",
        "а как тобой управлять" to "HELP",
        "повтори ещё раз" to "REPEAT",
        "что ты сказал" to "REPEAT",
        "пауза" to "MEDIA:pause",
        "выключи музыку" to "MEDIA:pause",
        "следующая песня" to "MEDIA:next",
        "продолжи музыку" to "MEDIA:play",
        "остановка далеко" to "NONE",
        "помоги Маше с уроками" to "NONE",
        "тихо играет музыка" to "NONE",
        "какое будет завтра число" to "DATE+1",
        "сколько сейчас времени скажи" to "TIME",
        "напомни в восемь вечера выпить лекарство" to "REMIND:20:00|выпить лекарство",
        "напомни полить цветы через полчаса" to "REMIND:+1800|полить цветы",
        "напомни мне про хлеб" to "HALF",
        // the tester's list and what the second look found
        "поставь таймер на час двадцать" to "TIMER:4800",
        "засеки час десять" to "TIMER:4200",
        "таймер на минуту тридцать" to "TIMER:90",
        "поставь таймер на два часа тридцать" to "TIMER:9000",
        "таймер на две с половиной минуты" to "TIMER:150",
        "разбуди меня через час двадцать" to "ALARM:+4800",
        "поставь будильник на семь ноль пять" to "ALARM:7:05",
        "поставь таймер на сто минут" to "TIMER:6000",
        "перенеси будильник с семи на восемь" to "NONE",
        "поставь будильник на семь вечера и на восемь" to "NONE",
        "научись говорить быстрее" to "NONE",
        "сохрани в избранное хлеб, нет, молоко" to "AGAIN",
        "где рядом мой телефон" to "NONE",
        "где рядом со мной дети" to "NONE",
        "поставь музыку на будильник" to "NONE",
        "напомни в девять и в десять выпить таблетку" to "NONE",
        "открой переписку с Машей в ватсапе" to "WACHAT:Маша",
        "громкость пятьдесят процентов" to "VOL:50",
        "телефон заряжается или нет" to "BATTERY",
        "поставь будильник" to "HALF",
        "дальше" to "NONE",
    )

    @Test fun everyPhraseOfTheTableIsReadAsExpected() {
        assertTrue("${table.size} phrases", table.size >= 150)
        assertTrue("negatives too", table.count { it.second == "NONE" } >= 40)
        val wrong = table.mapNotNull { (phrase, want) -> read(phrase).takeIf { it != want }?.let { "«$phrase»: $it, want $want" } }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    // ---- 2. the cleaning -------------------------------------------------------------------------------------------

    @Test fun onlyTheEdgesAreCleanedAndNeverAMessageOrAQuery() {
        assertEquals("открой Телеграм", Spoken.core("Люцирион, ну слушай, открой Телеграм, пожалуйста"))
        assertEquals("давай", Spoken.core("давай"))
        assertEquals("скажи маме: ну, пожалуйста, давай", Spoken.lead("ну скажи маме: ну, пожалуйста, давай"))
        assertEquals("найди в ютубе песню давай", Spoken.search("слушай, найди в ютубе песню давай, пожалуйста"))
        assertEquals(SkillPhrases.Ask.Reply("маме", "Ну давай"), SkillPhrases.parse("Люцирион ответь маме что ну давай"))
    }

    // ---- 3. an alarm only on an order ------------------------------------------------------------------------------

    @Test fun theExecutorsOwnCheckAsksOnTheCardForAStoryAboutAnAlarm() {
        fun asked(text: String): Pair<Boolean, Boolean> {
            val ex = ToolExecutor(FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))), FakeUserGate())
            ex.userSaid(text)
            return ex.userAskedAlarm() to ex.userAskedTimer()
        }
        assertTrue(asked("поставь будильник на семь").first)
        assertTrue(asked("разбуди меня завтра в семь").first)
        assertTrue(asked("будильник на семь утра").first)
        assertTrue(asked("таймер на пять минут").second)
        for (p in listOf("я вчера поставил будильник на семь", "у меня будильник в шесть", "зачем мне будильник на пять", "перенеси будильник с семи на восемь")) assertFalse(p, asked(p).first)
        assertFalse(asked("таймер на пять минут уже сработал").second)
    }

    // ---- 4. what is done and said ----------------------------------------------------------------------------------

    private class Phone(val log: MutableList<String>, val out: Map<String, String>) : ToolModule {
        override val specs = listOf("set_timer", "set_alarm", "media_control", "recent_calls", "call", "remind_at", "device_status", "find_contact").map { ToolSpec(it, it, JsonObject(emptyMap())) }
        override val userText = specs.map { it.name }.toSet()
        override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
            log += "$name$args"
            return ToolResult(out[name] ?: "OK", null, null, null)
        }
    }

    private object NoModel : ModelClient {
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn = error("the model was asked")
    }

    /** One phrase through the loop with no model set up: what the phone was asked, and the end. */
    private fun run(text: String, out: Map<String, String> = emptyMap()): Pair<List<String>, AgentEvent> = runBlocking {
        val log = ArrayList<String>()
        val device = FakeDeviceController(listOf(ScreenSnapshot("com.android.settings", 1080, 2400, emptyList())))
        val ex = ToolExecutor(device, FakeUserGate(), registry = { d -> listOf(d.screen, Phone(log, out)) })
        val loop = AgentLoop(
            NoModel, ex, SteeringQueue(), checkResults = false, quickCommands = true,
            quickClock = { ZonedDateTime.of(2026, 12, 23, 22, 30, 0, 0, ZoneId.of("Europe/Sofia")) }, noModel = { "нет модели" },
        )
        val last = loop.run(emptyList(), text, observeFirst = false).toList().last()
        log.toList() to last
    }

    private fun said(e: AgentEvent) = (e as AgentEvent.Finished).let { it.summary.ifBlank { it.note.orEmpty() } }

    @Test fun theLengthUnderstoodIsSaidInFull() {
        val (calls, end) = run("поставь таймер на час двадцать")
        assertEquals(listOf("""set_timer{"seconds":4800}"""), calls)
        assertTrue(said(end), "1 час 20 минут" in said(end))
        assertTrue(said(run("таймер на минуту тридцать").second).contains("1 минуту 30 секунд"))
        // Digits, as a recogniser may write them: the same length, and not taken for a mismatch.
        assertTrue(said(run("таймер на 1 час 20").second).contains("1 час 20 минут"))
        val alarm = said(run("разбуди меня через час двадцать").second)
        assertTrue(alarm, "23:50" in alarm && "1 час 20 минут" in alarm)
        assertTrue(said(run("поставь будильник на семь ноль пять").second).contains("7:05"))
    }

    @Test fun aRescueCallGoesToTheCallToolByNumberAndSaysWhatIsLeftToTheUser() {
        val (calls, end) = run("вызови скорую", mapOf("call" to "확인 못 함"))
        assertEquals(listOf("""call{"to":"112"}"""), calls)
        assertTrue(said(end), "зелёную кнопку" in said(end))
        // The card's «нет» calls nobody.
        assertEquals(TaskStatus.FAILED, (run("позвони в полицию", mapOf("call" to "CANCELLED by user")).second as AgentEvent.Finished).status)
    }

    @Test fun callingBackTakesTheLastCallersNumber() {
        val log = """[{"name":"Сергей","number":"+7 900 111-22-33","type":"missed","at":"2026-12-23T18:30","duration_sec":0}]"""
        assertEquals("""call{"to":"+79001112233"}""", run("перезвони", mapOf("recent_calls" to log)).first.last())
        assertEquals("Вам звонили: Сергей — 18:30.", said(run("кто мне звонил", mapOf("recent_calls" to log)).second))
        val hidden = """[{"number":"발신번호 표시제한","type":"missed","at":"2026-12-23T18:30","duration_sec":0}]"""
        assertTrue(run("перезвони", mapOf("recent_calls" to hidden)).first.none { it.startsWith("call{") })
    }

    @Test fun aLoneNextMeansTheMusicOnlyAfterAPause() {
        assertTrue(run("дальше").second is AgentEvent.Failed)
        assertEquals(listOf("""media_control{"action":"pause"}"""), run("поставь на паузу").first)
        assertEquals(listOf("""media_control{"action":"play"}"""), run("дальше").first)
        assertTrue(run("дальше").second is AgentEvent.Failed)
        // The player goes on: said so, never «done».
        val still = run("пауза", mapOf("media_control" to "OK: 아직 소리가 나고 있어요")).second as AgentEvent.Finished
        assertEquals(TaskStatus.PARTIAL, still.status)
    }

    @Test fun aReminderSaysItsTimeAndKeepsItsText() {
        val (calls, end) = run("Напомни мне завтра в девять принять Таблетку")
        assertTrue(calls.toString(), calls.single().startsWith("""remind_at{"time":"2026-12-24T09:00:00+02:00"""") && "принять Таблетку" in calls.single())
        assertEquals("Напомню завтра в 9:00: «принять Таблетку».", said(end))
    }

    @Test fun helpIsShortAndEveryExampleOfItWorks() {
        val text = said(run("что ты умеешь").second)
        val examples = Regex("«([^»]+)»").findAll(text).map { it.groupValues[1] }.toList()
        assertTrue(text, examples.size in 6..7)
        for (e in examples) assertTrue(e, read(e) != "NONE")
    }

    @Test fun aHalfSaidAlarmIsAskedForItsTime() {
        val cut = HalfPhrase.cut("Поставь будильник")!!
        assertEquals("Поставь будильник на семь утра", HalfPhrase.join(cut, "семь утра"))
        assertEquals("Поставь будильник через час", HalfPhrase.join(cut, "через час"))
        assertNull(HalfPhrase.cut("выключи будильник"))
    }

    // ---- 5. stop, the recording, the repeat --------------------------------------------------------------------------

    @Test fun stopWordsStopTheTaskAndTheRecordingKeepsItsOwnEnd() {
        for (w in listOf("стоп", "хватит", "замолчи", "тихо", "остановись", "Люцирион, стоп", "замолчи пожалуйста")) {
            assertTrue(w, ConversationWords.stopsNow(w))
            assertTrue(w, ConversationWords.stopsTask(w))
            assertTrue(w, ConversationWords.endsConversation(w))
            assertEquals(w, QuickIntent.Stop, QuickIntent.parse(w))
        }
        for (p in listOf("останови таймер", "напиши стоп маме", "тихо играет музыка", "спасибо")) assertFalse(p, ConversationWords.stopsNow(p))
        PathDemo.start(null, false)
        for (w in listOf("всё", "хватит", "ну всё")) assertFalse(w, ConversationWords.endsConversation(w))
        PathDemo.clear()
        assertTrue(ConversationWords.endsConversation("всё"))
    }

    @Test fun theLastAnswerIsRepeatedForAWhile() {
        var now = 1_000L
        LastAnswer.clock = { now }
        try {
            assertNull(LastAnswer.reply("какая погода"))
            assertEquals("Я пока ничего не говорил.", LastAnswer.reply("повтори"))
            LastAnswer.said("Заряд 78%.")
            assertEquals("Заряд 78%.", LastAnswer.reply("Повтори, что ты сказал"))
            now += LastAnswer.TTL_MS + 1
            assertEquals("Я пока ничего не говорил.", LastAnswer.reply("повтори"))
        } finally {
            LastAnswer.clock = { System.currentTimeMillis() }
        }
    }

    // ---- 6. one person's messages, the notifications -----------------------------------------------------------------

    private val evening = ZonedDateTime.of(2026, 12, 23, 21, 0, 0, 0, ZoneId.of("Europe/Sofia"))

    private fun message(id: String, from: String, text: String, hour: Int) = JournalMessage(
        id, "c$from", "com.whatsapp", "WhatsApp", from, from, text, evening.withHour(hour).toInstant().toEpochMilli(), group = false, fromOwner = false,
    )

    @Test fun onlyThatPersonsMessagesAreRead() = runBlocking {
        val all = listOf(message("1", "Мама", "Купи хлеб", 10), message("2", "Маша", "Привет", 11), message("3", "Мама", "И молоко", 12), message("4", "Иван Петров", "Буду", 13))
        val source = object : JournalSource {
            override fun accessEnabled() = true
            override suspend fun heads(from: Long, to: Long) = all.map { MessageHead(it.id, it.chatId, it.packageName, it.appLabel, it.at, it.group, it.fromOwner, it.channel) }
            override suspend fun open(ids: Collection<String>) = all.filter { it.id in ids }
            override suspend fun stats(since: Long) = emptyList<AppDayStats>()
        }
        val mom = JournalQuick.answer(JournalQuick.parse("Прочитай сообщения от мамы")!!, source, evening)
        assertTrue(mom, "Купи хлеб" in mom && "И молоко" in mom && "Привет" !in mom && "Буду" !in mom)
        assertTrue(mom, mom.indexOf("Купи хлеб") < mom.indexOf("И молоко"))
        assertTrue(JournalQuick.answer(JournalQuick.parse("что пишет Иван")!!, source, evening).contains("Буду"))
        assertTrue(JournalQuick.answer(JournalQuick.parse("сообщения от Ивана")!!, source, evening).contains("Буду"))
        assertTrue(JournalQuick.answer(JournalQuick.parse("что написал Сергей")!!, source, evening).contains("нет"))
    }

    @Test fun notificationsAreReadWithoutTheBankAndTheCodes() {
        fun n(key: String, pkg: String, app: String, title: String, text: String, gone: Boolean = false) =
            StoredNotification(key, pkg, app, title, text, evening.minusMinutes(5).toInstant().toEpochMilli(), removedAt = if (gone) 1L else null)
        val text = NoticesQuick.speak(
            listOf(
                n("1", "com.google.android.calendar", "Календарь", "Врач", "Завтра в 10:00"),
                n("2", "ru.sberbankmobile", "СберБанк Онлайн", "Списание", "500 рублей"),
                n("3", "com.shop", "Магазин", "Код подтверждения", "Ваш код 482913"),
                n("4", "com.shop", "Магазин", "Старое", "Убрано", gone = true),
            ),
            evening, accessOn = true,
        )
        assertTrue(text, "Врач" in text && "Завтра в 10:00" in text)
        assertFalse(text, "500" in text || "482913" in text || "Старое" in text)
        assertTrue(text, "От банков: 1" in text)
        assertEquals("Уведомлений нет.", NoticesQuick.speak(emptyList(), evening, accessOn = true))
    }
}

package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.intent.FuzzyIntent
import com.phoneuse.agent.intent.HalfPhrase
import com.phoneuse.agent.intent.NotHeard
import com.phoneuse.agent.intent.SlowSpeech
import com.phoneuse.agent.intent.Utterance
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.voice.SpeechPace
import com.phoneuse.voice.headset.LockedHandsFree
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * GOLOS K100: slow and broken speech, the text without the voice's stumbling, the nearest sensible hour of a reminder, the
 * speech rate, repeating and cancelled alarms, notes, the weather, and a useful question instead of a dead end.
 */
class K100Test {
    private val zone = ZoneId.of("Europe/Sofia")
    private var now = ZonedDateTime.of(2026, 12, 23, 22, 30, 0, 0, zone)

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
        LockedHandsFree.end()
        QuickExtras.device = null
        SpeechPace.save = {}
        SpeechPace.restore(1f)
    }

    /** What the quick ways would do at once with [said], the fuzzy layer's sure readings among it. */
    private fun heard(said: String): QuickIntent? = Utterance.resolve(said).phrase.let { p ->
        QuickIntent.parse(p) ?: FuzzyIntent.understand(p)?.takeIf { it.question == null }?.let { QuickIntent.parse(it.phrase) }
    }

    // ---- 1. slow and broken speech -----------------------------------------------------------------------------------------

    @Test fun theSameRequestIsReadHoweverSlowlyItIsSaid() {
        val on = QuickIntent.Flashlight(true)
        for (p in listOf("мне это ну фонарик бы", "включи включи этот фонарик фонарик", "фонарик ну фонарик включи")) assertEquals(p, on, heard(p))
        val nine = QuickIntent.Alarm(9, 0)
        for (p in listOf("на девять утра на девять поставь мне будильник", "будильник ээ на девять на девять утра", "мне будильник бы на девять утра")) assertEquals(p, nine, heard(p))
        assertEquals(QuickIntent.Timer(900), heard("мне таймер на пятнадцать минут надо"))
        assertEquals(QuickIntent.ReadMessages(), heard("сообщения мне ну прочитай новые"))
        assertEquals(QuickIntent.Call("сергея"), heard("набери ну набери мне сергея"))
        assertEquals(QuickIntent.Call("андрею сергеевичу"), heard("позвони андрею сергеевичу ну позвони"))
        assertEquals(Utterance.Reading("открой калькулятор", ask = true), Utterance.resolve("калькулятор мне бы"))
        assertEquals(QuickIntent.Call("внуку"), heard("хочу позвонить ну этому внуку"))
    }

    @Test fun aWordTakenBackGivesPlaceToTheLastOne() {
        assertEquals(QuickIntent.Timer(600), heard("таймер на пять нет на десять минут"))
        assertEquals(QuickIntent.Volume(delta = -15), heard("громче ой то есть тише"))
        assertEquals(QuickIntent.Flashlight(false), heard("включи фонарик ой то есть выключи"))
        assertEquals(QuickIntent.Call("внуку"), heard("позвони дочке нет стоп внуку позвони"))
        assertEquals(QuickIntent.OpenApp("ватсап"), heard("открой телеграм тьфу ватсап"))
        assertEquals(QuickIntent.Remind(QuickIntent.Alarm(18, 0), "позвонить врачу"), heard("напомни в пять ой в шесть вечера позвонить врачу"))
    }

    @Test fun aStoryARefusalAndSomebodyElsesWordsStayUnread() {
        for (p in listOf(
            "муж говорит поставь таймер на десять минут", "мама просит включи музыку", "это мой фонарик", "фонарик ну не включай пока", "по будням у меня будильник на семь",
            "домой хочу", "это таймер на пять минут", "вот и скажи ему сколько времени", "научись говорить быстрее", "мне вчера надо было позвонить маме", "каждый день в семь утра я встаю", "у соседа будильник на семь утра каждый день звенит", "сестра просила напомнить в четыре",
            "ты говоришь быстрее чем дочка", "она говорит быстрее", "почему ты говоришь быстрее", "дождь идет", "вчера погода была хорошая", "запиши меня к врачу", "как отменить будильник", "не отменяй будильник", "не буди меня завтра",
        )) {
            assertNull(p, heard(p))
            assertNull(p, SlowSpeech.read(p) { Utterance.reads(it) })
        }
    }

    @Test fun nothingIsSentOrAnsweredFromWordsPutTogether() {
        for (p in listOf("маме папе позвони мне", "трубку мне возьми бы эту", "звонок мне сбрось ну", "уведомления мне убери все ну")) {
            val q = SlowSpeech.read(p) { Utterance.reads(it) }?.let(QuickIntent::parse)
            assertFalse("$p: $q", q is QuickIntent.Call || q is QuickIntent.PhoneCall || q == QuickIntent.ClearNotices)
        }
    }

    // ---- 2. the user's own text ----------------------------------------------------------------------------------------------

    private fun text(said: String) = (heard(said) as? QuickIntent.Message)?.text

    @Test fun theStumblingOfTheVoiceIsNotSent() {
        assertEquals("Я приеду завтра", text("напиши маме я я приеду завтра"))
        assertEquals("Я в магазине", text("напиши дочке что я ээ в магазине"))
        assertEquals("Купи хлеба", text("напиши маме эм купи ммм хлеба"))
        assertEquals("Я дома", text("отправь дочке ээ сообщение что что я дома"))
        assertEquals("Приезжай в субботу", text("напиши внуку приезжай ээ приезжай в субботу"))
        assertEquals("Я в больнице", text("напиши маме это самое ээ я в больнице"))
        assertEquals("Я опоздаю", text("сергею напиши что я опоздаю"))
        assertEquals("выключить плиту", (heard("напомни ээ через час ээ выключить выключить плиту") as QuickIntent.Remind).text)
    }

    @Test fun whatMayBeMeantIsSentAsSaid() {
        for ((said, want) in listOf(
            "напиши внуку очень очень скучаю" to "Очень очень скучаю", "напиши маме да да конечно" to "Да да конечно", "напиши оле привет привет" to "Привет привет", "напиши маме люблю тебя люблю тебя" to "Люблю тебя люблю тебя",
            "напиши маме что что купить" to "Что купить", "напиши маме мне мне плохо" to "Мне мне плохо",
            "напиши сергею ну ты даешь" to "Ну ты даешь", "напиши маме как его зовут" to "Как его зовут", "напиши сергею код пять пять два" to "Код пять пять два", "напиши маме это самое главное" to "Это самое главное",
            "напиши дочке не не приезжай" to "Не не приезжай", "напиши сергею буква эм потом эл" to "Буква эм потом эл",
        )) assertEquals(said, want, text(said))
    }

    // ---- 3. the hour of a reminder ----------------------------------------------------------------------------------------------

    private fun at(said: String): String? = NearHour.at(heard(said) as QuickIntent.Remind, now)?.let { "%d.%d %d:%02d".format(it.dayOfMonth, it.monthValue, it.hour, it.minute) }

    @Test fun aBareHourIsTheNearestOnePeopleAreAwakeAt() {
        assertEquals("24.12 16:00", at("напомни в четыре позвонить врачу"))
        assertEquals("24.12 16:30", at("напомни в полпятого полить цветы"))
        assertEquals("24.12 9:00", at("напомни в девять принять лекарство"))
        assertEquals("23.12 23:00", at("напомни в одиннадцать выключить утюг"))
        assertEquals("24.12 12:00", at("напомни в двенадцать пообедать"))
        assertEquals("24.12 12:30", at("напомни в полпервого поставить суп"))
        assertEquals("24.12 14:00", at("напомни завтра в два сходить в аптеку"))
        assertEquals("25.12 17:00", at("напомни в пятницу в пять купить хлеб"))
        assertEquals("25.12 10:00", at("напомни послезавтра в десять сходить к врачу"))
        now = now.withHour(14).withMinute(0)
        assertEquals("23.12 16:00", at("напомни в четыре позвонить врачу"))
        assertEquals("23.12 21:00", at("напомни сегодня в девять принять лекарство"))
    }

    @Test fun theHalfOfTheDaySaidIsKept() {
        assertEquals("24.12 4:00", at("напомни в четыре утра выключить насос"))
        assertEquals("24.12 3:00", at("напомни в три часа ночи проверить духовку"))
        assertEquals("24.12 16:00", at("напомни в четыре дня позвонить"))
        assertEquals("24.12 0:00", at("напомни в полночь закрыть дверь"))
        assertEquals("24.12 16:30", at("напомни в шестнадцать тридцать встретить дочку"))
        assertEquals("24.12 4:00", at("напомни в 04:00 проверить насос"))
        // Awake in the night: the hour that is about to come.
        now = now.withHour(0).withMinute(30)
        assertEquals("23.12 1:00", at("напомни в час выключить свет"))
        // Named today and gone: nothing is guessed.
        now = now.withHour(22)
        assertNull(at("напомни сегодня в четыре позвонить"))
    }

    // ---- 4. what is done and said --------------------------------------------------------------------------------------------------

    private object NoModel : ModelClient {
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn = error("the model was asked")
    }

    private class Phone(val log: MutableList<String>) : ToolModule {
        override val specs = listOf("set_alarm", "remind_at").map { ToolSpec(it, it, JsonObject(emptyMap())) }
        override val userText = specs.map { it.name }.toSet()
        override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
            log += "$name$args"
            return ToolResult("OK", null, null, null)
        }
    }

    private fun run(text: String): Pair<List<String>, AgentEvent> = runBlocking {
        val log = ArrayList<String>()
        val device = FakeDeviceController(listOf(ScreenSnapshot("com.android.settings", 1080, 2400, emptyList())))
        val ex = ToolExecutor(device, FakeUserGate(), registry = { d -> listOf(d.screen, Phone(log)) })
        val loop = AgentLoop(NoModel, ex, SteeringQueue(), checkResults = false, quickCommands = true, quickClock = { now }, noModel = { "нет модели" })
        val last = loop.run(emptyList(), text, observeFirst = false).toList().last()
        log.toList() to last
    }

    private fun said(e: AgentEvent) = when (e) {
        is AgentEvent.Finished -> e.summary.ifBlank { e.note.orEmpty() }
        is AgentEvent.Failed -> e.message
        else -> e.toString()
    }

    @Test fun theMomentTakenIsSaidAloud() {
        assertEquals("Напомню завтра в 16:00: «позвонить врачу».", said(run("напомни в четыре позвонить врачу").second))
        val (calls, end) = run("напомни сегодня в четыре позвонить врачу")
        assertEquals(emptyList<String>(), calls)
        assertTrue(said(end), "уже прошло" in said(end))
    }

    @Test fun theSpeechRateMovesByStepsAndSaysWhenItCannot() {
        val kept = ArrayList<Float>()
        SpeechPace.save = { kept += it }
        assertEquals("Буду говорить медленнее.", said(run("говори медленнее").second))
        assertEquals(0.8f, SpeechPace.rate)
        run("ты слишком быстро говоришь")
        run("не так быстро говори")
        assertEquals("Медленнее говорить уже не могу.", said(run("говори помедленнее пожалуйста").second))
        assertEquals("Снова говорю с обычной скоростью.", said(run("говори с обычной скоростью").second))
        assertEquals("Буду говорить быстрее.", said(run("скорость речи побольше").second))
        assertEquals(listOf(0.8f, 0.65f, 0.5f, 1f, 1.2f), kept)
        SpeechPace.restore(7f)
        assertEquals(1f, SpeechPace.rate)
    }

    @Test fun aRepeatingAlarmGetsItsDays() {
        val (calls, end) = run("поставь будильник на семь утра каждый день")
        assertEquals(listOf("""set_alarm{"hour":7,"minute":0,"days":["mon","tue","wed","thu","fri","sat","sun"]}"""), calls)
        assertEquals("Будильник поставлен на 7:00. Повтор: каждый день.", said(end))
        fun days(p: String) = (heard(p) as? QuickIntent.Alarm)?.days
        val week = DayOfWeek.values().toList()
        assertEquals(week.take(5), days("будильник по будням на шесть тридцать"))
        assertEquals(week.take(5), days("поставь будильник на шесть утра по рабочим дням"))
        assertEquals(week.drop(5), days("разбуди меня по выходным в девять утра"))
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), days("поставь будильник на восемь утра по понедельникам и средам"))
        assertEquals(emptyList<DayOfWeek>(), days("поставь будильник на семь"))
        // One Friday is not every Friday: the clock app cannot take it.
        assertNull(days("поставь будильник на семь в пятницу"))
    }

    private inner class Clock(var next: ZonedDateTime?, val ours: Boolean = true, val obeys: Boolean = true, var rings: Boolean = false, val notes: String? = null) : ExtraDevice {
        val asked = ArrayList<String>()
        override fun nextAlarm() = next?.let { ExtraDevice.NextAlarm(it, ours) }
        override fun alarmRings() = rings
        override fun dismissAlarm(at: ZonedDateTime?): Boolean {
            asked += "dismiss ${at?.hour}"
            if (obeys) { if (at == null) rings = false else next = null }
            return true
        }
        override fun openNote(text: String): String? = notes?.also { asked += "note $text" }
    }

    private fun extra(p: String, d: ExtraDevice?): AgentEvent.Finished? = runBlocking {
        QuickExtras.device = d
        QuickExtras.run((heard(p) as QuickIntent.Extra).what) { }
    }

    @Test fun anAlarmIsCalledOffOnlyWhenThePhoneShowsIt() {
        val seven = now.plusDays(1).withHour(7).withMinute(0)
        val ok = extra("отмени будильник", Clock(seven))!!
        assertTrue(ok.summary, "Будильник на 7:00 отменён" in ok.summary && ok.status == TaskStatus.COMPLETED)
        // The clock app did nothing, another app's alarm, another time, all of them: the clock's own screen, never «done».
        assertNull(extra("отмени будильник", Clock(seven, obeys = false)))
        val foreign = Clock(seven, ours = false)
        assertNull(extra("отключи будильник", foreign))
        val other = Clock(seven)
        assertNull(extra("отключи будильник на восемь утра", other))
        assertEquals(emptyList<String>(), foreign.asked + other.asked)
        assertNull(heard("отключи все будильники"))
        assertTrue("нечего" in extra("убери мой будильник", Clock(null))!!.summary)
        // «на семь» of an alarm at 19:00.
        assertNotNull(extra("убери будильник на семь", Clock(now.plusDays(1).withHour(19).withMinute(0))))
        val ringing = Clock(seven, rings = true)
        assertEquals("Будильник выключен.", extra("выключи будильник", ringing)!!.summary)
        assertEquals(listOf("dismiss null"), ringing.asked)
        assertTrue(QuickParser.clockPage("будильник отмени пожалуйста"))
    }

    @Test fun onALockedPhoneOnlyTheSpeechRateChanges() {
        LockedHandsFree.begin()
        val clock = Clock(now.plusDays(1), notes = "Keep")
        assertEquals(TaskStatus.FAILED, extra("отмени будильник", clock)!!.status)
        assertEquals(TaskStatus.FAILED, extra("запиши заметку купить хлеб", clock)!!.status)
        assertEquals(emptyList<String>(), clock.asked)
        assertEquals(TaskStatus.COMPLETED, extra("говори медленнее", clock)!!.status)
    }

    @Test fun aNoteIsNeverSaidToBeSaved() {
        val keep = Clock(null, notes = "Keep")
        val end = extra("запиши мне заметку ну ээ купить батарейки", keep)!!
        assertEquals(listOf("note Купить батарейки"), keep.asked)
        assertEquals(TaskStatus.PARTIAL, end.status)
        assertTrue(end.note!!, "проверьте" in end.note!!)
        assertNull(extra("запиши заметку купить молоко", Clock(null)))
        QuickExtras.device = null
        val none = run("запиши заметку купить молоко").second as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, none.status)
        assertTrue(none.note!!, "не записана" in none.note!!)
        assertEquals(QuickIntent.Extra(QuickExtra.Note("")), heard("сделай заметку"))
        for (p in listOf("запиши видео", "запиши меня к врачу", "не записывай заметку", "запиши маму к врачу")) assertFalse(p, heard(p) is QuickIntent.Extra)
    }

    @Test fun theWeatherIsOnlyOfferedAsASearch() {
        val end = run("какая завтра погода в софии")
        assertTrue(said(end.second), "погода в софии завтра" in said(end.second))
        assertEquals(FuzzyAsk.Answer.Yes("загугли погода в софии завтра"), FuzzyAsk.answer("да"))
        for (p in listOf("будет ли завтра дождь", "сколько градусов на улице", "прогноз погоды")) assertTrue(p, (heard(p) as? QuickIntent.Extra)?.what is QuickExtra.Weather)
        assertNull(heard("сколько градусов в духовке"))
    }

    // ---- 5. not understood ---------------------------------------------------------------------------------------------------------

    @Test fun aDeadEndIsAShortQuestionWithTheNearestThing() {
        val end = run("будильник сделай там как всегда")
        assertEquals(emptyList<String>(), end.first)
        assertTrue(said(end.second), "поставь будильник на семь утра" in said(end.second))
        assertTrue("позвони маме" in NotHeard.hint("набрать бы маме как-нибудь там", true)!!)
        // Nothing is waiting for a «да», and a story or a long task keeps the caller's own reason.
        assertNull(FuzzyAsk.answer("да"))
        for (p in listOf("муж говорит позвони маме", "я вчера звонил маме", "не звони маме", "лена, позвони маме", "расскажи про космос")) assertNull(p, NotHeard.hint(p, true))
    }

    /** What the hints tell to say is understood when it is said. */
    @Test fun everyExampleOfTheHintsWorks() {
        for (p in listOf("напомни", "будильник", "таймер", "напиши", "позвонить", "громкость", "фонарик", "музыка", "прочитать", "экран", "найти", "открыть")) {
            val hint = NotHeard.hint("$p там чего-нибудь", true)!!
            val examples = Regex("«([^»]+)»").findAll(hint).map { it.groupValues[1] }.toList()
            assertTrue(hint, examples.isNotEmpty() && hint.length < 140)
            for (e in examples) assertTrue(e, Utterance.reads(e))
        }
    }
}

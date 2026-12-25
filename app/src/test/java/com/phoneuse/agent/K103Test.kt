package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.intent.FuzzyIntent
import com.phoneuse.agent.intent.HalfPhrase
import com.phoneuse.agent.intent.Utterance
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.routine.Reminder
import com.phoneuse.voice.SpeechPace
import com.phoneuse.voice.headset.LockedHandsFree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZonedDateTime

/**
 * GOLOS K103, after the independent check of K100: the messenger named goes with the person, a word taken back never stays in a
 * note, and the everyday requests that were not read.
 */
class K103Test {
    @Before fun setUp() {
        Lang.choose(AppLanguage.RUSSIAN)
        reset()
    }

    @After fun tearDown() {
        reset()
        Lang.choose(null)
    }

    private fun reset() {
        FuzzyAsk.clear()
        HalfPhrase.clear()
        LastAnswer.clear()
        LockedHandsFree.end()
        QuickExtras.device = null
        SpeechPace.save = {}
        SpeechPace.restore(1f)
    }

    private fun heard(said: String): QuickIntent? = Utterance.resolve(said).phrase.let { p ->
        QuickIntent.parse(p) ?: FuzzyIntent.understand(p)?.takeIf { it.question == null }?.let { QuickIntent.parse(it.phrase) }
    }

    private fun extra(said: String): QuickExtra? = (heard(said) as? QuickIntent.Extra)?.what

    private fun sent(said: String): String = when (val q = heard(said)) {
        is QuickIntent.Message -> "${q.app}|${q.who}|${q.text}"
        is QuickIntent.Maybe -> "?${q.phrase}"
        else -> q.toString()
    }

    // ---- 1. where a message goes -----------------------------------------------------------------------------------------------

    @Test fun theMessengerNamedAfterThePersonIsWhereItGoes() {
        for ((said, want) in listOf(
            "напиши Оле в телеграм не звони мне сегодня" to "telegram|Оле|Не звони мне сегодня",
            "напиши Тамаре в ватсап у меня всё хорошо а у тебя" to "whatsapp|Тамаре|У меня всё хорошо а у тебя",
            "скинь Оле сообщение в вотсап перезвони мне" to "whatsapp|Оле|Перезвони мне",
            "напиши маме сообщение в телеграм нас не жди" to "telegram|маме|Нас не жди",
            "напиши маме в телеграм нет денег" to "telegram|маме|Нет денег",
            "напиши маме в телеграме приезжай" to "telegram|маме|Приезжай",
            "в телеграме напиши Косте привет как дела" to "telegram|Косте|Привет как дела",
            "в ватсапе Оле напиши ээ что я приехала" to "whatsapp|Оле|Я приехала",
        )) assertEquals(said, want, sent(said))
    }

    @Test fun whereItIsNotClearItIsAskedOrStaysTheText() {
        assertEquals("null|маме|Я сижу в телеграме", sent("напиши маме, что я сижу в телеграме"))
        assertEquals("null|маме|Я писала тебе в ватсапе", sent("напиши маме я писала тебе в ватсапе"))
        assertEquals("null|Маше|Не пиши мне в телеграм", sent("напиши Маше не пиши мне в телеграм"))
        assertEquals("?напиши в телеграм маме: я дома", sent("напиши маме я дома в телеграме"))
        assertEquals("?напиши в телеграм маме: никого нет", sent("напиши маме в телеграме никого нет"))
        // The «да» does what was asked.
        assertEquals("telegram|маме|Я дома", sent("напиши в телеграм маме: я дома"))
        // A messenger that cannot be done here is refused, not replaced.
        assertEquals("Viber", OtherMessenger.parse("напиши Оле в вайбер не звони мне")?.app)
        assertNull(OtherMessenger.parse("напиши маме в вайбере никого нет"))
        for (p in listOf("в телеграме мне Костя написал привет", "в телеграме напишет Костя", "не пиши Оле в телеграм", "он написал Оле в телеграм не звони мне")) assertFalse(p, heard(p) is QuickIntent.Message)
    }

    // ---- 2. a note without what was taken back ------------------------------------------------------------------------------------

    @Test fun aDayTakenBackLeavesNothingInTheReminder() {
        val now = ZonedDateTime.of(2026, 12, 23, 22, 30, 0, 0, java.time.ZoneId.of("Europe/Sofia"))
        for ((said, want) in listOf(
            "напомни завтра нет послезавтра в двенадцать полить цветы" to "25 12:00 полить цветы",
            "напомни завтра в пять нет послезавтра полить грядки" to "25 17:00 полить грядки",
            "напомни в пятницу ой в субботу в девять утра на рынок" to "26 9:00 на рынок",
            "поставь напоминание на завтра в девять сдать кровь" to "24 9:00 сдать кровь",
            "не дай мне забыть про врача в среду в одиннадцать" to "30 11:00 врача",
        )) {
            val r = heard(said) as QuickIntent.Remind
            assertEquals(said, want, NearHour.at(r, now)!!.let { "%d %d:%02d ".format(it.dayOfMonth, it.hour, it.minute) } + r.text)
        }
        // What cannot be sorted out is asked again, never written down.
        assertEquals(QuickIntent.SayAgain, heard("напомни в пять нет позвонить маме"))
    }

    @Test fun anOrderBegunAgainIsNotTheText() {
        assertEquals(QuickExtra.Note("Купить картошку"), extra("запиши мне ээ запиши купить картошку"))
        assertEquals(QuickExtra.Note("Оплатить газ"), extra("запиши заметку ну запиши заметку оплатить газ"))
        assertEquals("null|маме|Напиши мне вечером", sent("напиши маме напиши мне вечером"))
    }

    @Test fun whoRepeatsOnPurposeIsNotCorrected() {
        assertEquals("whatsapp|Наташе|Я я тебя очень очень люблю", sent("напиши Наташе в ватсап я я тебя очень очень люблю"))
        assertEquals("null|маме|Я приеду", sent("напиши маме я я приеду"))
    }

    // ---- 3. reminders and the call ---------------------------------------------------------------------------------------------------

    private class Phone(var all: List<Reminder>, val name: String? = null, val rings: Boolean = false) : ExtraDevice {
        override fun nextAlarm(): ExtraDevice.NextAlarm? = null
        override fun alarmRings() = false
        override fun dismissAlarm(at: ZonedDateTime?) = false
        override fun openNote(text: String): String? = null
        override fun reminders() = all
        override fun removeReminders(ids: Set<Long>) { all = all.filter { it.id !in ids } }
        override fun caller() = name
        override fun phoneRings() = rings
    }

    private fun say(said: String, d: ExtraDevice): String = runBlocking {
        QuickExtras.device = d
        QuickExtras.run(extra(said)!!)!!.let { it.summary.ifBlank { it.note.orEmpty() } }
    }

    @Test fun aReminderIsDeletedOnlyAfterYesAndOnlyTheOneNamed() {
        val later = System.currentTimeMillis() + 3_600_000
        val d = Phone(listOf(Reminder(1, later, "выпить таблетки"), Reminder(2, later, "к врачу")))
        assertTrue(say("какие у меня напоминания", d).let { "таблетки" in it && "врачу" in it })
        assertTrue("Какое удалить" in say("удали напоминание", d))
        assertNull(FuzzyAsk.answer("да"))
        assertTrue(say("удали напоминание про таблетки", d).let { "Удалить" in it && "врачу" !in it })
        assertEquals(2, d.all.size)
        val yes = (FuzzyAsk.answer("да") as FuzzyAsk.Answer.Yes).phrase
        assertTrue("Удалено" in say(yes, d))
        assertEquals(listOf(2L), d.all.map { it.id })
        assertTrue("нет" in say("удали напоминание про собаку", d))
        LockedHandsFree.begin()
        assertTrue("заблокирован" in say("какие у меня напоминания", d))
    }

    /** K106: the question names every reminder a «да» would delete, a long list says how many are left out. */
    @Test fun whatWouldBeDeletedIsNamedWhole() {
        val later = System.currentTimeMillis() + 3_600_000
        val d = Phone((1L..8L).map { Reminder(it, later, "дело$it") })
        assertTrue(say("какие у меня напоминания", d).let { "дело5" in it && "дело6" !in it && "ещё 3" in it })
        val asked = say("удали все напоминания", d)
        for (i in 1..8) assertTrue(asked, "дело$i" in asked)
        assertEquals(8, d.all.size)
        FuzzyAsk.answer("нет")
    }

    @Test fun aRepeatingReminderIsOfferedAsAnAlarm() {
        assertEquals(QuickExtra.RepeatReminder("поставь будильник на 9:00 каждый день"), extra("напоминай каждый день в девять пить таблетки"))
        assertEquals(QuickExtra.RepeatReminder("поставь будильник на 17:00 по вторникам"), extra("напоминай мне по вторникам в пять ходить на процедуры"))
        assertEquals(java.time.DayOfWeek.values().toList(), (QuickIntent.parse("поставь будильник на 9:00 каждый день") as QuickIntent.Alarm).days)
        assertEquals(QuickIntent.Maybe("поставь будильник на 10:00 по субботам и воскресеньям"), heard("поставь будильник на субботу и воскресенье на десять утра"))
        assertEquals(2, (QuickIntent.parse("поставь будильник на 10:00 по субботам и воскресеньям") as QuickIntent.Alarm).days.size)
    }

    @Test fun whoCallsIsSaidOnlyWhenItIsSeen() {
        assertEquals("Звонок: Мама.", say("кто звонит", Phone(emptyList(), name = "Мама")))
        assertTrue("не видно" in say("кто это звонит", Phone(emptyList(), rings = true)))
        assertTrue("не вижу" in say("кто мне сейчас звонит", Phone(emptyList())))
    }

    // ---- 4. the rest of what was not read -----------------------------------------------------------------------------------------------

    @Test fun everydayWordsAreRead() {
        LastAnswer.said("Сейчас 10:00.")
        assertEquals("Сейчас 10:00.", LastAnswer.reply("скажи ещё разочек"))
        assertEquals("Сейчас 10:00.", LastAnswer.reply("чего-чего? повтори помедленнее"))
        assertEquals(0.8f, SpeechPace.rate)
        assertEquals(QuickIntent.Call("галина"), heard("дозвонись до Галины"))
        assertEquals(QuickIntent.Call("маме"), heard("маме это набери маме"))
        assertEquals(QuickIntent.Call("коле"), heard("надо позвонить Коле, набирай"))
        for (p in listOf("ты слишком быстро говоришь, помедленней", "тараторишь, давай медленней")) assertEquals(p, QuickExtra.SpeechRate(-1), extra(p))
        for (p in listOf("хватит, помолчи", "тихо, остановись")) assertEquals(p, QuickIntent.Stop, heard(p))
        assertEquals(QuickIntent.Route("домой"), heard("построй дорогу домой"))
        assertEquals(QuickIntent.Route("больницы", transit = true), heard("как доехать до больницы на автобусе"))
        assertEquals(QuickIntent.Route("рынка", walk = true), heard("как дойти до рынка пешком"))
        assertEquals(QuickIntent.OpenApp("сбербанк"), heard("мне нужен сбербанк, открой"))
        assertTrue(QuickParser.clockPage("сколько осталось") && QuickParser.clockPage("отмени таймер"))
        assertEquals(QuickIntent.SettingsPage(QuickSettings.ACCESSIBILITY), heard("открой настройки специальных возможностей"))
    }

    @Test fun storiesWithTheSameWordsDoNothing() {
        for (p in listOf(
            "он мне напоминает каждый день про таблетки", "не напоминай каждый день", "я не дам тебе забыть", "он удалил напоминание", "напоминание сработало", "мне кажется кто-то звонит в дверь", "сколько осталось жить",
            "как дойти до него", "дорогу домой я знаю", "в субботу и воскресенье я отдыхаю", "у внука будильник на субботу", "тихо в доме", "до мамы не дозвониться", "сбербанк закрыт сегодня", "он очень быстро говорит помедленнее бы",
        )) assertNull(p, heard(p))
    }
}

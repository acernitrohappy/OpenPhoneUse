package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.intent.Utterance
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * GOLOS K104, the safety check's findings: only the alarm surely meant is called off, the user's text keeps its sizes and units,
 * days left out are left out, and a message about another messenger is not refused.
 */
class K104Test {
    @Before fun setUp() {
        Lang.choose(AppLanguage.RUSSIAN)
        FuzzyAsk.clear()
        QuickExtras.device = null
    }

    @After fun tearDown() {
        FuzzyAsk.clear()
        QuickExtras.device = null
        Lang.choose(null)
    }

    private fun heard(said: String): QuickIntent? = QuickIntent.parse(Utterance.resolve(said).phrase)

    // ---- 1. an alarm called off ------------------------------------------------------------------------------------------------

    private fun day(days: Long, h: Int, m: Int = 0): ZonedDateTime = LocalDate.now().plusDays(days).atTime(h, m).atZone(ZoneId.systemDefault())

    private class Clock(val alarms: MutableList<ZonedDateTime>, val rings: Boolean = false) : ExtraDevice {
        val asked = ArrayList<ZonedDateTime?>()
        override fun nextAlarm() = alarms.minOrNull()?.let { ExtraDevice.NextAlarm(it, true) }
        override fun alarmRings() = rings
        override fun dismissAlarm(at: ZonedDateTime?): Boolean {
            asked += at
            alarms -= at ?: alarms.min()
            return true
        }
        override fun openNote(text: String): String? = null
    }

    private fun say(said: String, d: ExtraDevice): AgentEvent.Finished? = runBlocking {
        QuickExtras.device = d
        QuickExtras.run((heard(said) as QuickIntent.Extra).what) { }
    }

    private fun two(rings: Boolean = false) = Clock(mutableListOf(day(0, 23, 59), day(1, 7)), rings)

    @Test fun tomorrowsAlarmIsNeverTheOneOfTonight() {
        for (p in listOf("отмени будильник на завтра", "отмени завтрашний будильник", "отключи утренний будильник", "отмени будильник на завтра на семь", "отмени будильник на семь утра", "убери будильник на послезавтра")) {
            val d = two()
            assertNull(p, say(p, d))
            assertNull(p, FuzzyAsk.answer("да"))
            assertEquals(p, emptyList<ZonedDateTime?>(), d.asked)
            assertTrue(p, QuickParser.clockPage(p))
        }
    }

    @Test fun whatIsNotNamedExactlyIsSaidAndAsked() {
        for (p in listOf("отмени будильник", "отключи сегодняшний будильник", "убери вечерний будильник", "отмени будильник на 23:59")) {
            val d = two()
            val end = say(p, d)!!
            assertTrue(end.summary, "сегодня в 23:59" in end.summary && "Да или нет" in end.summary)
            assertEquals(p, emptyList<ZonedDateTime?>(), d.asked)
            val yes = (FuzzyAsk.answer("да") as FuzzyAsk.Answer.Yes).phrase
            assertTrue("отменён" in say(yes, d)!!.summary)
            assertEquals(p, listOf<ZonedDateTime?>(day(0, 23, 59)), d.asked)
        }
        // «На семь» is the morning's or the evening's: asked. Named in full: done.
        val seven = Clock(mutableListOf(day(1, 7)))
        assertTrue("завтра в 7:00" in say("отмени будильник на завтра на семь", seven)!!.summary)
        assertEquals(0, seven.asked.size)
        FuzzyAsk.clear()
        assertTrue("отменён" in say("отмени будильник на завтра на семь утра", seven)!!.summary)
        assertEquals(1, seven.asked.size)
    }

    @Test fun aYesIsForThatAlarmOnly() {
        val d = two()
        say("отмени будильник", d)
        val yes = (FuzzyAsk.answer("да") as FuzzyAsk.Answer.Yes).phrase
        d.alarms.removeAt(0)
        assertNull(say(yes, d))
        assertEquals(0, d.asked.size)
    }

    @Test fun whatRingsNowNeverCostsTomorrowsAlarm() {
        for (p in listOf("выключи будильник", "останови будильник", "выключи будильник который звонит")) {
            val d = Clock(mutableListOf(day(1, 7)), rings = true)
            assertNull(p, say(p, d))
            assertEquals(p, 0, d.asked.size)
        }
    }

    // ---- 2. the user's own text -----------------------------------------------------------------------------------------------------

    @Test fun sizesUnitsAndLettersStayInTheText() {
        for ((said, want) in listOf(
            "напиши маме купи футболку размер эм красную" to "Купи футболку размер эм красную",
            "напиши маме купи доску толщина десять мм" to "Купи доску толщина десять мм",
            "напиши маме группа крови эм плюс" to "Группа крови эм плюс",
            "напиши маме купи доску ширина десять мм длина два м" to "Купи доску ширина десять мм длина два м",
            "напиши маме эм размер" to "Эм размер",
            "напиши маме купи витамин в в аптеке" to "Купи витамин в в аптеке",
            "напиши маме я живу корпус э вход со двора" to "Я живу корпус э вход со двора",
            "напиши маме ну ты даешь а я жду" to "Ну ты даешь а я жду",
            "напиши маме у меня болит ээ рука" to "У меня болит рука",
            "напиши эм маме я дома" to "Я дома", "напиши маме ммм что я дома" to "Я дома",
        )) assertEquals(said, want, (heard(said) as? QuickIntent.Message)?.text)
        for ((said, want) in listOf("запиши размер эм красную" to "Размер эм красную", "запиши заметку толщина десять мм" to "Толщина десять мм", "сделай заметку группа крови эм плюс" to "Группа крови эм плюс", "добавь заметку эм или эль" to "Эм или эль"))
            assertEquals(said, QuickExtra.Note(want), (heard(said) as? QuickIntent.Extra)?.what)
        assertEquals("купить болт десять мм", (heard("напомни в шесть вечера купить болт десять мм") as? QuickIntent.Remind)?.text)
        assertEquals("мм бумагу купить", (heard("напомни в шесть вечера мм бумагу купить") as? QuickIntent.Remind)?.text)
    }

    // ---- 3. the days left out ------------------------------------------------------------------------------------------------------------

    private fun days(said: String): List<Int>? = (heard(said) as? QuickIntent.Alarm)?.days?.map(DayOfWeek::getValue)

    @Test fun daysLeftOutAreLeftOut() {
        assertEquals((1..6).toList(), days("разбуди каждый день кроме воскресенья в семь"))
        assertEquals((1..5).toList(), days("разбуди каждый день кроме субботы и воскресенья в семь"))
        assertEquals((1..5).toList(), days("поставь будильник на семь каждый день кроме выходных"))
        assertEquals((1..5).toList(), days("будильник на семь кроме выходных"))
        assertEquals((1..5).toList(), days("разбуди в семь только по будням"))
        assertEquals((1..4).toList(), days("будильник по будням кроме пятницы на семь"))
        assertEquals(listOf(1, 3), days("заводи будильник по понедельникам и средам на восемь"))
        assertEquals((1..7).toList(), days("разбуди каждый день без выходных в семь"))
        // Another limit is not dropped in silence.
        for (p in listOf("разбуди каждый день кроме праздников в семь", "разбуди каждый день пока я в отпуске в семь", "разбуди через день в семь", "каждое утро будильник на семь вечера", "завтра на семь сегодня поставь будильник", "маме на семь поставь будильник позвони"))
            assertNull(p, heard(p) as? QuickIntent.Alarm)
    }

    // ---- 4. other messengers ----------------------------------------------------------------------------------------------------------------

    @Test fun aMessageAboutAMessengerIsNotRefused() {
        for (p in listOf(
            "напиши маме, что нашла рецепт в инстаграме", "напиши маме что я в инстаграме", "напиши маме, что фото лежит в контакте", "напиши Ивану Петрову что я теперь в вайбере", "напиши маме меня взломали в вк",
            "напиши маме я выложила фото в инстаграм", "напиши маме на почту сходи", "напиши маме на почту пришло письмо", "напиши маме позвони мне в вайбере", "напиши маме урок будет в зуме", "напиши маме в макс зайди",
        )) assertNull(p, OtherMessenger.parse(p))
        for (p in listOf("напиши маме в вайбере привет", "напиши маме привет в вайбере", "напиши маме в вайбер что я дома", "напиши маме в вайбер не звони мне", "напиши маме на почту что я дома", "напиши маме по электронной почте привет")) assertTrue(p, OtherMessenger.parse(p) != null)
        // The app is opened by nobody and nobody is called another way: it is said how to ask for an ordinary call.
        assertTrue("«позвони маме»" in OtherMessenger.parse("открой телеграм и позвони маме")!!.refusal())
    }
}

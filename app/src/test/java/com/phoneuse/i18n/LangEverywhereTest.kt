package com.phoneuse.i18n

import com.phoneuse.proactive.BriefingText
import com.phoneuse.ui.chat.conversationTime
import com.phoneuse.ui.chat.homeDateLine
import com.phoneuse.ui.chat.relativeDay
import com.phoneuse.understand.Money
import com.phoneuse.widget.BriefPrompt
import com.phoneuse.widget.WidgetText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.ZonedDateTime

/** K06-4: dates, weekdays, money and the model's language follow the app language, Russian included. */
class LangEverywhereTest {
    private val before = Lang.current
    private val zone = ZoneId.of("Europe/Moscow")
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) = ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()
    private val now = at(2026, 11, 1, 19, 40) // a Sunday

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    @Test fun russianDatesFollowRussianRules() {
        Lang.current = AppLanguage.RUSSIAN
        assertEquals("Вс, 1 ноября · 19:40", homeDateLine(now, zone))
        assertEquals("Сб", conversationTime(at(2026, 10, 31, 9, 0), now, zone))
        // Day before month, two digits each.
        assertEquals("25.10", conversationTime(at(2026, 10, 25, 9, 0), now, zone))
        assertEquals("25.10", relativeDay(at(2026, 10, 25, 9, 0), now, zone))
        assertEquals("Ср, 11 ноября", WidgetText.date(ZonedDateTime.of(2026, 11, 11, 8, 0, 0, 0, zone)))
        assertEquals("5 марта", LangFormat.dayMonth(LocalDate.of(2026, 3, 5)))
        assertEquals("май", LangFormat.monthShort(Month.MAY))
        assertEquals("четверг", LangFormat.weekdayFull(DayOfWeek.THURSDAY))
    }

    @Test fun koreanAndEnglishStayAsTheyWere() {
        Lang.current = AppLanguage.KOREAN
        assertEquals("11월 11일 수", WidgetText.date(ZonedDateTime.of(2026, 11, 11, 8, 0, 0, 0, zone)))
        assertEquals("11월", LangFormat.monthShort(Month.NOVEMBER))
        assertEquals("목요일", LangFormat.weekdayFull(DayOfWeek.THURSDAY))
        Lang.current = AppLanguage.ENGLISH
        assertEquals("Wed, Nov 11", WidgetText.date(ZonedDateTime.of(2026, 11, 11, 8, 0, 0, 0, zone)))
        assertEquals("Sun, Nov 1 · 7:40 PM", homeDateLine(now, zone))
        assertEquals("Nov", LangFormat.monthShort(Month.NOVEMBER))
    }

    @Test fun moneyIsWrittenTheRussianWay() {
        Lang.current = AppLanguage.RUSSIAN
        val rub = Money.format(450_000, "RUB")
        // "4 500,00 ₽": a space between thousands (any kind of space), a decimal comma.
        assertTrue(rub, Regex("""^4[\s\u00A0\u202F]500,00[\s\u00A0\u202F]?(₽|руб\.?|RUB)$""").matches(rub))
        Lang.current = AppLanguage.KOREAN
        assertEquals("₩4,500", Money.format(4500, "KRW"))
    }

    @Test fun theModelIsToldTheAppLanguage() {
        Lang.current = AppLanguage.RUSSIAN
        assertTrue(BriefPrompt.INSTRUCTIONS.contains("in Russian."))
        assertTrue(BriefingText.WEATHER_INSTRUCTIONS.contains("one short Russian line"))
        Lang.current = AppLanguage.KOREAN
        assertTrue(BriefPrompt.INSTRUCTIONS.contains("in Korean."))
        assertTrue(BriefingText.WEATHER_INSTRUCTIONS.contains("one short Korean line"))
        Lang.current = AppLanguage.ENGLISH
        assertTrue(BriefPrompt.INSTRUCTIONS.contains("in English."))
    }

    @Test fun noCodeOutsideI18nChecksLangKorean() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val hits = dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.parentFile?.name != "i18n" }
            .flatMap { f -> f.readLines().withIndex().filter { "Lang.korean" in it.value }.map { "${f.name}:${it.index + 1}" } }
            .toList()
        assertEquals(emptyList<String>(), hits)
    }
}

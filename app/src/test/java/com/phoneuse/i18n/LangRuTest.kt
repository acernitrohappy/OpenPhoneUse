package com.phoneuse.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class LangRuTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    @Test fun russianDeviceGetsRussian() {
        assertEquals(AppLanguage.RUSSIAN, Lang.detect(Locale("ru", "RU")))
        assertEquals(AppLanguage.KOREAN, Lang.detect(Locale.KOREA))
        assertEquals(AppLanguage.ENGLISH, Lang.detect(Locale.US))
        assertEquals(AppLanguage.ENGLISH, Lang.detect(Locale.JAPAN))
        assertFalse(Lang.isKorean(Locale("ru")))
    }

    @Test fun plainStringInRussianAndEnglish() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertTrue(Lang.russian)
        assertFalse(Lang.korean)
        assertEquals("Поиск", tr("Search", "검색"))
        assertEquals("Russian", Lang.name)
        assertEquals("ru", Lang.tag)

        Lang.choose(AppLanguage.ENGLISH)
        assertEquals("Search", tr("Search", "검색"))
        Lang.choose(AppLanguage.KOREAN)
        assertEquals("검색", tr("Search", "검색"))
    }

    @Test fun templateKeepsTheValue() {
        Lang.choose(AppLanguage.RUSSIAN)
        val n = 3
        assertEquals("Удалить чаты (3)?", tr("Delete $n chats?", "대화 ${n}개를 지울까요?"))
        val place = "Офис"
        assertEquals("Когда я приду в «Офис»", tr("When I arrive at $place", "${place}에 도착하면"))
        // values may come back in another order
        assertEquals("С 12.3", tr("Since %d/%d".format(3, 12), "%d월 %d일부터".format(3, 12)))
        // a choice inside the template ("site" / "sites") is its own string
        assertEquals("Проверено сайтов: 5", tr("Checked 5 site${if (5 == 1) "" else "s"}", "웹 5곳 확인"))
    }

    @Test fun shortTemplateMatchesNumbersOnly() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Включено: 2", tr("2 on", "2개 켜짐"))
        assertEquals("Wi-Fi on", tr("Wi-Fi on", "Wi-Fi 켜짐"))
    }

    @Test fun unknownTextStaysEnglish() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Something nobody wrote", tr("Something nobody wrote", "아무도"))
        assertFalse(Russian.has("Something nobody wrote"))
    }

    @Test fun chosenLanguageWinsOverDevice() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals(AppLanguage.RUSSIAN, Lang.chosen)
        Lang.choose(null)
        assertEquals(null, Lang.chosen)
        assertEquals(Lang.detect(Locale.getDefault()), Lang.current)
    }

    @Test fun koreanFlagStillWorks() {
        Lang.korean = false
        assertEquals(AppLanguage.ENGLISH, Lang.current)
        Lang.korean = true
        assertEquals(AppLanguage.KOREAN, Lang.current)
    }

    @Test fun templateParsing() {
        assertEquals(listOf<Any>(0, " of ", 1), Russian.parse("{0} of {1}"))
        assertEquals(listOf<Any>("{x} ", 0), Russian.parse("{{x}} {0}"))
        assertEquals(listOf<Any>("{a}"), Russian.parse("{a}"))
    }
}

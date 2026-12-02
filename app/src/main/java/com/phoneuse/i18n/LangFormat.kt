package com.phoneuse.i18n

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.util.Locale

/**
 * Weekdays, months, dates and the number locale in the app language ([Lang.current]). Korean and English are as the
 * app always wrote them; Russian follows Russian rules: day before month ("5 ноября"), the month in the genitive, a
 * 24-hour clock, numeric dates as dd.MM. The names are written out here, so they do not depend on the locale data
 * of the phone (or of the JVM running the tests).
 */
object LangFormat {
    val RUSSIAN: Locale = Locale.forLanguageTag("ru-RU")

    /** For numbers and currency: Korea, Russia or the US. */
    fun locale(lang: AppLanguage = Lang.current): Locale = when (lang) {
        AppLanguage.KOREAN -> Locale.KOREA
        AppLanguage.RUSSIAN -> RUSSIAN
        AppLanguage.ENGLISH -> Locale.US
    }

    /** "월", "Mon", "Пн". */
    fun weekdayShort(day: DayOfWeek, lang: AppLanguage = Lang.current): String {
        val names = when (lang) {
            AppLanguage.KOREAN -> WEEKDAYS_KO
            AppLanguage.RUSSIAN -> WEEKDAYS_RU
            AppLanguage.ENGLISH -> WEEKDAYS_EN
        }
        return names[day.value - 1]
    }

    /** "월요일", "Monday", "понедельник". */
    fun weekdayFull(day: DayOfWeek, lang: AppLanguage = Lang.current): String = when (lang) {
        AppLanguage.KOREAN -> WEEKDAYS_KO[day.value - 1] + "요일"
        AppLanguage.RUSSIAN -> WEEKDAYS_RU_FULL[day.value - 1]
        AppLanguage.ENGLISH -> WEEKDAYS_EN_FULL[day.value - 1]
    }

    /** Under a day number on a card: "11월", "Nov", "нояб". */
    fun monthShort(month: Month, lang: AppLanguage = Lang.current): String = when (lang) {
        AppLanguage.KOREAN -> "${month.value}월"
        AppLanguage.RUSSIAN -> MONTHS_RU_SHORT[month.value - 1]
        AppLanguage.ENGLISH -> MONTHS_EN[month.value - 1]
    }

    /** "11월 5일", "Nov 5", "5 ноября". */
    fun dayMonth(date: LocalDate, lang: AppLanguage = Lang.current): String = when (lang) {
        AppLanguage.KOREAN -> "${date.monthValue}월 ${date.dayOfMonth}일"
        AppLanguage.RUSSIAN -> "${date.dayOfMonth} ${MONTHS_RU_GENITIVE[date.monthValue - 1]}"
        AppLanguage.ENGLISH -> "${MONTHS_EN[date.monthValue - 1]} ${date.dayOfMonth}"
    }

    private val WEEKDAYS_KO = listOf("월", "화", "수", "목", "금", "토", "일")
    private val WEEKDAYS_EN = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    private val WEEKDAYS_EN_FULL = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    private val WEEKDAYS_RU = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
    private val WEEKDAYS_RU_FULL = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")
    private val MONTHS_EN = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private val MONTHS_RU_SHORT = listOf("янв", "февр", "март", "апр", "май", "июнь", "июль", "авг", "сент", "окт", "нояб", "дек")
    private val MONTHS_RU_GENITIVE = listOf(
        "января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря",
    )
}

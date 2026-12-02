package com.phoneuse.i18n

import android.os.LocaleList
import java.util.Locale

/** The languages the app shows. [tag] is the language tag the model and web services are told. */
enum class AppLanguage(val tag: String, val englishName: String) {
    ENGLISH("en", "English"),
    KOREAN("ko", "Korean"),
    RUSSIAN("ru", "Russian"),
}

/**
 * The app's language: Korean or Russian when the device language is Korean or Russian, English otherwise,
 * unless one is set with [choose].
 *
 * User-facing text is written in place as [tr]("English", "한국어"), so both languages stay next to each other
 * and plain JVM code (routines, nudges, cards) can be localized without a Context. Russian is looked up from
 * the English text in a generated dictionary (LangRu.kt, checked by tools/check_tr.py). Unit tests run in
 * Korean (`user.language=ko` in app/build.gradle.kts), so existing assertions keep their Korean text.
 */
object Lang {
    /** The language set with [choose], or null to follow the device. */
    @Volatile
    var chosen: AppLanguage? = null
        private set

    @Volatile
    var current: AppLanguage = detect(Locale.getDefault())

    /** Kept for existing callers and tests: true means Korean; setting false means English. */
    var korean: Boolean
        get() = current == AppLanguage.KOREAN
        set(value) {
            current = if (value) AppLanguage.KOREAN else AppLanguage.ENGLISH
        }

    val russian: Boolean get() = current == AppLanguage.RUSSIAN

    /** Follows [locales]' first language unless a language was chosen; called at startup and on configuration changes. */
    fun update(locales: LocaleList) {
        val locale = locales.takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()
        current = chosen ?: detect(locale)
    }

    /** Sets the language explicitly, or with null goes back to following the device ([Locale.getDefault]). */
    fun choose(language: AppLanguage?) {
        chosen = language
        current = language ?: detect(Locale.getDefault())
    }

    fun detect(locale: Locale): AppLanguage = when (locale.language) {
        "ko" -> AppLanguage.KOREAN
        "ru" -> AppLanguage.RUSSIAN
        else -> AppLanguage.ENGLISH
    }

    fun isKorean(locale: Locale): Boolean = detect(locale) == AppLanguage.KOREAN

    /** The language's English name, for instructions to the model. */
    val name: String get() = current.englishName

    /** The language tag the model is told to answer in when the user's own words do not settle it. */
    val tag: String get() = current.tag
}

/** [en], or [ko] when the app runs in Korean, or the Russian for [en] when it runs in Russian. */
fun tr(en: String, ko: String): String = when (Lang.current) {
    AppLanguage.KOREAN -> ko
    AppLanguage.RUSSIAN -> Russian.translate(en)
    AppLanguage.ENGLISH -> en
}

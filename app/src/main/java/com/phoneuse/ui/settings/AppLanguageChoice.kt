package com.phoneuse.ui.settings

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr

/**
 * Settings "App language": follow the device, or Russian, English or Korean whatever the device says.
 *
 * Android 13+ keeps the choice itself as the app's own language (LocaleManager, the same setting as Settings ›
 * Apps › Language, listed from res/xml/locales_config.xml): the app's screens are recreated in it and
 * PhoneUseApp.updateLanguage follows it. Android 11 and 12 have no per-app language: the choice is set on [Lang]
 * for this process and the screen is recreated; it is kept in SettingsStore.appLanguage, but nothing applies it
 * again after the app is restarted (that would be PhoneUseApp's job).
 */
object AppLanguageChoice {
    /** Settings' options, the device language first. */
    val OPTIONS: List<Pair<AppLanguage?, String>>
        get() = listOf(
            null to tr("Device language", "기기 언어"),
            AppLanguage.RUSSIAN to "Русский",
            AppLanguage.ENGLISH to "English",
            AppLanguage.KOREAN to "한국어",
        )

    /** The language chosen for the app, or null while it follows the device. */
    fun current(context: Context): AppLanguage? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = runCatching { context.getSystemService(LocaleManager::class.java)?.applicationLocales }.getOrNull()
            if (locales == null || locales.isEmpty) null else Lang.detect(locales.get(0))
        } else {
            Lang.chosen
        }

    /** Switches the app to [language] (null = the device's). */
    fun apply(context: Context, language: AppLanguage?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = context.getSystemService(LocaleManager::class.java)
            manager?.applicationLocales = language?.let { LocaleList.forLanguageTags(it.tag) } ?: LocaleList.getEmptyLocaleList()
            // Plain code (routines, notifications) follows at once; the screens when the system recreates them.
            Lang.current = language ?: Lang.detect(Resources.getSystem().configuration.locales.get(0))
        } else {
            Lang.choose(language)
            context.activity()?.recreate()
        }
    }

    private tailrec fun Context.activity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.activity()
        else -> null
    }
}

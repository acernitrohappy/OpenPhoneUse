package com.phoneuse.voice

import com.phoneuse.PhoneUseApp
import com.phoneuse.i18n.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** K08 tails of K06: the confirmation voice speaks the app's chosen language; Android 11–12 restore that choice. */
class SpokenLanguageTest {
    @Test fun theVoiceSpeaksTheLanguageChosenInTheApp() {
        val bulgarian = Locale("bg", "BG")
        // Chosen Russian on a Bulgarian phone: Russian.
        val ru = AndroidConfirmVoice.spokenLocale(AppLanguage.RUSSIAN, bulgarian)
        assertEquals("ru", ru.language)
        assertEquals(SpeechLang.RU, SpeechLang.of(ru))
        // Chosen English on a Russian phone: English.
        assertEquals(SpeechLang.EN, SpeechLang.of(AndroidConfirmVoice.spokenLocale(AppLanguage.ENGLISH, Locale("ru", "RU"))))
        // Nothing chosen: the device's own language, region and all.
        assertEquals(bulgarian, AndroidConfirmVoice.spokenLocale(null, bulgarian))
        assertEquals(Locale("es", "CO"), AndroidConfirmVoice.spokenLocale(null, Locale("es", "CO")))
        // The chosen language the device speaks too keeps the device's region.
        assertEquals(Locale("ru", "BY"), AndroidConfirmVoice.spokenLocale(AppLanguage.RUSSIAN, Locale("ru", "BY")))
    }

    @Test fun onlyAndroid11And12RestoreTheChosenLanguageThemselves() {
        assertTrue(PhoneUseApp.restoresLanguage(30))
        assertTrue(PhoneUseApp.restoresLanguage(31))
        assertTrue(PhoneUseApp.restoresLanguage(32))
        assertFalse(PhoneUseApp.restoresLanguage(33))
        assertFalse(PhoneUseApp.restoresLanguage(35))
    }
}

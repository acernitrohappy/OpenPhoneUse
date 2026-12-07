package com.phoneuse.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsDefaultsTest {
    @Test
    fun defaultModelIsTerra() {
        assertEquals("gpt-6.1-terra", SettingsStore.DEFAULT_MODEL)
        assertEquals(SettingsStore.DEFAULT_MODEL, MODEL_PRESETS.first())
    }

    /** GOLOS K55: the free Gemini gets no screenshot unless the owner turns it on; other providers as before. */
    @Test
    fun geminiScreenImageIsOffByDefault() {
        org.junit.Assert.assertFalse(SettingsStore.GEMINI_SCREEN_IMAGE_DEFAULT)
        org.junit.Assert.assertFalse(SettingsStore.screenshotsFor(AuthMode.GEMINI, ScreenContent.ALL, SettingsStore.GEMINI_SCREEN_IMAGE_DEFAULT))
        org.junit.Assert.assertTrue(SettingsStore.screenshotsFor(AuthMode.GEMINI, ScreenContent.ALL, true))
        org.junit.Assert.assertFalse(SettingsStore.screenshotsFor(AuthMode.GEMINI, ScreenContent.TEXT_ONLY, true))
        org.junit.Assert.assertTrue(SettingsStore.screenshotsFor(AuthMode.CLAUDE, ScreenContent.ALL, false))
        org.junit.Assert.assertTrue(SettingsStore.screenshotsFor(AuthMode.LOCAL, ScreenContent.ALL, false))
        assertEquals("gemini-3.5-flash-lite", ModelProviders.GEMINI_DEFAULT)
    }

    @Test
    fun dailySummaryDoesNotLandOnTheSpendingNudge() {
        // Two proactive notifications in the same minute; the summary keeps an hour away by default.
        val spending = com.phoneuse.proactive.ProactiveEngine.SPENDING_AT.let { it.hour * 60 + it.minute }
        org.junit.Assert.assertTrue(kotlin.math.abs(SettingsStore.DEFAULT_SUMMARY_MINUTE - spending) >= 60)
        org.junit.Assert.assertTrue(SettingsStore.DEFAULT_SUMMARY_MINUTE in com.phoneuse.ui.settings.SUMMARY_OPTIONS)
    }
}

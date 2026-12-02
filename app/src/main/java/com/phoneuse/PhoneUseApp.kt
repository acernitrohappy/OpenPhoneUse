package com.phoneuse

import android.app.Application
import com.phoneuse.app.AppGraph
import com.phoneuse.i18n.Lang
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.osmdroid.config.Configuration
import java.io.File

class PhoneUseApp : Application() {
    override fun onCreate() {
        super.onCreate()
        updateLanguage(resources.configuration)
        // OSM tile policy: identify the app; keep tiles in the cache dir (no storage permission needed).
        Configuration.getInstance().apply {
            userAgentValue = "PhoneUse/${BuildConfig.VERSION_NAME}"
            osmdroidBasePath = File(cacheDir, "osmdroid")
            osmdroidTileCache = File(cacheDir, "osmdroid/tiles")
        }
        AppGraph.init(this)
        restoreLanguage()
        com.phoneuse.understand.UnderstandScheduler.ensureSweep(this)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        updateLanguage(newConfig)
    }

    /**
     * Android 11 and 12 have no per-app language: the one chosen in Settings (SettingsStore.appLanguage) is set
     * again at every start, before any screen shows. Android 13+ keeps it itself (LocaleManager).
     */
    private fun restoreLanguage() {
        if (!restoresLanguage(android.os.Build.VERSION.SDK_INT)) return
        val saved = try {
            runBlocking { withTimeoutOrNull(LANGUAGE_READ_MS) { AppGraph.settings.appLanguage.first() } }
        } catch (e: Exception) {
            null
        }
        if (saved != null) Lang.choose(saved)
    }

    /** A per-app language (Android 13+) wins: a configuration change can carry the system's languages instead. */
    private fun updateLanguage(config: android.content.res.Configuration) {
        val perApp = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            getSystemService(android.app.LocaleManager::class.java).applicationLocales
        } else {
            android.os.LocaleList.getEmptyLocaleList()
        }
        Lang.update(if (perApp.isEmpty) config.locales else perApp)
        com.phoneuse.i18n.Region.update(android.content.res.Resources.getSystem().configuration.locales)
    }

    companion object {
        /** The settings file is small; a start never waits longer than this for it. */
        private const val LANGUAGE_READ_MS = 500L

        /** Whether the app sets the saved language itself at start: only below Android 13 (TIRAMISU, 33). */
        fun restoresLanguage(sdk: Int): Boolean = sdk < android.os.Build.VERSION_CODES.TIRAMISU
    }
}

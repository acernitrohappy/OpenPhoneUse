package com.phoneuse

import android.app.Application
import com.phoneuse.app.AppGraph
import com.phoneuse.crash.CrashJournal
import com.phoneuse.crash.Guard
import com.phoneuse.i18n.Lang
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.osmdroid.config.Configuration
import java.io.File

class PhoneUseApp : Application() {
    /**
     * The accessibility service lives in this process, so every start of it after the system ended the process
     * comes through here (GOLOS K28). The crash journal comes first, so that whatever fails after it is written down;
     * what the service does not need to connect (language, map tiles, the understanding sweep) is guarded and only
     * recorded when it fails. AppGraph is needed by the service and the screens alike: a failure there still ends
     * the process, and the journal has it.
     */
    override fun onCreate() {
        super.onCreate()
        CrashJournal.install(this)
        Guard.run("app.language") { updateLanguage(resources.configuration) }
        // OSM tile policy: identify the app; keep tiles in the cache dir (no storage permission needed).
        Guard.run("app.osmdroid") {
            Configuration.getInstance().apply {
                userAgentValue = "PhoneUse/${BuildConfig.VERSION_NAME}"
                osmdroidBasePath = File(cacheDir, "osmdroid")
                osmdroidTileCache = File(cacheDir, "osmdroid/tiles")
            }
        }
        AppGraph.init(this)
        Guard.run("app.quickExtras") { com.phoneuse.phone.AndroidExtras.install(this) } // K100
        Guard.run("app.restoreLanguage") { restoreLanguage() }
        // GOLOS K92: a phone that turned the accessibility service off together with the process is noticed at the next start.
        Guard.run("app.serviceWatch") { com.phoneuse.service.ServiceWatch.processStarted(this) }
        Guard.run("app.understandSweep") { com.phoneuse.understand.UnderstandScheduler.ensureSweep(this) }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        Guard.run("app.configuration") { updateLanguage(newConfig) }
    }

    /**
     * Android 11 and 12 have no per-app language: the one chosen in Settings (SettingsStore.appLanguage) is set
     * again at every start, before any screen shows. Android 13+ keeps it itself (LocaleManager).
     * The one wait on the main thread at start: only on Android 11 and 12, at most [LANGUAGE_READ_MS], so the first
     * screen is drawn in the chosen language (K28 keeps it; the owner's Android 15/16 never runs it).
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

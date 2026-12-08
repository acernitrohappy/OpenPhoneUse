package com.phoneuse.voice

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.util.Log

/**
 * GOLOS K73: the launcher's app names (WhatsApp Business, Instagram, Telegram, …), which the system recognizer is
 * told to expect (RecognizerIntent.EXTRA_BIASING_STRINGS, Android 13+; [ListenTuning.systemExtras]). Read once off
 * the main thread by [warm]; a session that starts before that gets only the common commands. The names never leave
 * the phone through this: they go to the same recognizer the speech goes to.
 */
object BiasingWords {
    @Volatile
    private var labels: List<String>? = null

    @Volatile
    private var warming = false

    /** Reads the app names in the background, once per process (no-op below Android 13, where nothing takes them). */
    fun warm(context: Context) {
        if (Build.VERSION.SDK_INT < ListenTuning.BIASING_MIN_SDK || labels != null || warming) return
        warming = true
        val app = context.applicationContext
        Thread({
            labels = runCatching {
                val launcher = app.getSystemService(LauncherApps::class.java)
                launcher?.getActivityList(null, Process.myUserHandle()).orEmpty().map { it.label.toString() }.distinct()
            }.onFailure { runCatching { Log.w(TAG, "app names not read", it) } }.getOrNull().orEmpty()
            warming = false
        }, "golos-biasing").apply { isDaemon = true }.start()
    }

    /** The biasing strings for a session in [languageTag] (empty below Android 13). */
    fun now(context: Context, languageTag: String): List<String> {
        if (Build.VERSION.SDK_INT < ListenTuning.BIASING_MIN_SDK) return emptyList()
        warm(context)
        return ListenTuning.biasing(languageTag, labels.orEmpty())
    }

    private const val TAG = "BiasingWords"
}

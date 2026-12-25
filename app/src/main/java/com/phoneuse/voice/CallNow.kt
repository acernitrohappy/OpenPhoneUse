package com.phoneuse.voice

import android.content.Context
import android.media.AudioManager

/**
 * K101: a phone or messenger call rings or goes on. The app then opens no microphone by itself: a word to the other
 * person must not become a request, let alone the «да» to a confirmation.
 */
object CallNow {
    fun on(context: Context): Boolean = runCatching {
        context.applicationContext.getSystemService(AudioManager::class.java)?.let { isCall(it.mode) }
    }.getOrNull() ?: false

    /** AudioManager.MODE_RINGTONE 1, IN_CALL 2, IN_COMMUNICATION 3, CALL_SCREENING 4, *_REDIRECT 5 and 6; NORMAL is 0. Pure. */
    fun isCall(mode: Int): Boolean = mode in 1..6
}

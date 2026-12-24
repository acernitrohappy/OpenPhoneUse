package com.phoneuse.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import com.phoneuse.i18n.Lang
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Who says a line of the app: its own voice, the phone's screen reader (TalkBack), or nobody. Never two at once. */
enum class SpeechChannel { APP, SCREEN_READER, NONE }

/** GOLOS K92 (UX-08): one speech channel at a time. Pure. */
object SpeechRules {
    /** A line of the app's own: TalkBack when it is on, else the app's voice when speech is [wanted]. */
    fun line(screenReader: Boolean, wanted: Boolean): SpeechChannel = when {
        screenReader -> SpeechChannel.SCREEN_READER
        wanted -> SpeechChannel.APP
        else -> SpeechChannel.NONE
    }

    /** A task's answer: the app's voice when the user turned reading on (it reads already), else TalkBack. */
    fun answer(screenReader: Boolean, readsAloud: Boolean): SpeechChannel = when {
        readsAloud -> SpeechChannel.APP
        screenReader -> SpeechChannel.SCREEN_READER
        else -> SpeechChannel.NONE
    }

    /**
     * A question of a running task. Nothing on a [locked] phone (nobody near it may hear, K20). [voiceAsks]: the spoken
     * confirmation reads this card out itself and listens, so nobody else may speak over the open microphone.
     */
    fun question(screenReader: Boolean, wanted: Boolean, locked: Boolean, voiceAsks: Boolean): SpeechChannel =
        if (locked || voiceAsks) SpeechChannel.NONE else line(screenReader, wanted)

    /**
     * K95: how long the microphone still waits at [now] for a screen reader that was given [last] to read: its end cannot
     * be known, so it is reckoned from the length. Never under [READER_MIN_MS] (it also names what was just pressed).
     */
    fun readerPause(last: Announcement?, now: Long): Long {
        val need = last?.let { READER_MIN_MS + it.text.length * READER_CHAR_MS - (now - it.at) } ?: 0L
        return need.coerceIn(READER_MIN_MS, READER_MAX_MS)
    }

    const val READER_MIN_MS = 700L
    const val READER_CHAR_MS = 65L
    const val READER_MAX_MS = 8_000L
}

/** Whether a screen reader reads the screen by touch (TalkBack and the like). */
object ScreenReader {
    fun on(context: Context): Boolean = runCatching {
        val am = context.applicationContext.getSystemService(AccessibilityManager::class.java)
        am != null && am.isEnabled && am.isTouchExplorationEnabled
    }.getOrDefault(false)
}

/** A line for the screen reader; [seq] makes the same words said twice two lines. */
data class Announcement(val text: String, val seq: Long, val at: Long)

/**
 * GOLOS K92: the app's own words (the setup, refusals, questions, a lost service), said once and by one voice
 * ([SpeechRules]). The app's voice is [ReadAloud] (local, or the phone's own voice that needs no network); for TalkBack
 * the line goes to [announcements], which the live region of the window on screen shows (ui/home/NoticeHost, OverlayUi).
 */
object AppVoice {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, e -> Log.w("AppVoice", "not said: ${e.javaClass.simpleName}") },
    )
    private val _announcements = MutableStateFlow<Announcement?>(null)
    val announcements: StateFlow<Announcement?> = _announcements.asStateFlow()

    /** The user asked for speech: Settings "Read answers aloud" or "Without the screen". */
    suspend fun wanted(): Boolean = AppGraph.settings.eyesFree.first() || AppGraph.settings.readAloud.first()

    /** Says [text] unless a screen reader is on: for screens whose words TalkBack reads by itself. */
    fun speak(context: Context, text: String) {
        val app = context.applicationContext
        scope.launch { if (!ScreenReader.on(app)) ReadAloud.speak(app, text, Lang.tag) }
    }

    /** Says [text] by the one channel that is due; [always]: also when reading aloud is off (the user spoke, or may not see). */
    fun say(context: Context, text: String, always: Boolean = false) {
        val app = context.applicationContext
        scope.launch {
            when (SpeechRules.line(ScreenReader.on(app), always || wanted())) {
                SpeechChannel.APP -> ReadAloud.speak(app, text, Lang.tag)
                SpeechChannel.SCREEN_READER -> announce(text)
                SpeechChannel.NONE -> Unit
            }
        }
    }

    /**
     * K95: before a microphone opens: with a screen reader on, its voice would be heard as the user's. [cut]: the user
     * pressed to speak, so the reader is asked to fall silent instead of being waited for.
     */
    suspend fun awaitReader(context: Context, cut: Boolean = false) {
        if (!ScreenReader.on(context)) return
        if (cut) runCatching { context.applicationContext.getSystemService(AccessibilityManager::class.java)?.interrupt() }
        delay(SpeechRules.readerPause(_announcements.value.takeUnless { cut }, System.currentTimeMillis()))
    }

    /** Gives [text] to the live region (a screen reader reads it). */
    @Synchronized
    fun announce(text: String) {
        val seq = (_announcements.value?.seq ?: 0L) + 1
        _announcements.value = Announcement(text, seq, System.currentTimeMillis())
    }
}

/**
 * GOLOS K92 (UX-10): why something the user asked for did not start. On the app's own screen it stays readable in a line
 * with a "Close" button ([shown]); elsewhere it is the system's pop-up message. Either way it is said.
 */
object Refusals {
    private val _shown = MutableStateFlow<String?>(null)
    val shown: StateFlow<String?> = _shown.asStateFlow()

    /** [byVoice]: the user spoke, so the answer is spoken whatever the reading settings say. Any thread. */
    fun tell(context: Context, text: String, byVoice: Boolean = false) {
        val app = context.applicationContext
        if (AppGraph.uiVisible.value) {
            _shown.value = text
            AppVoice.say(app, text, always = byVoice)
        } else {
            Handler(Looper.getMainLooper()).post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
            // TalkBack reads a pop-up message by itself.
            if (!ScreenReader.on(app)) AppVoice.say(app, text, always = byVoice)
        }
    }

    fun clear() {
        _shown.value = null
    }
}

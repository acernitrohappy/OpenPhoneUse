package com.phoneuse.voice.headset

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import com.phoneuse.app.ReadAloud
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** GOLOS K91: why an open microphone is closed from outside. */
enum class MicLoss {
    /** A call or another app took the sound. */
    TAKEN,

    /** GOLOS itself is about to speak: the microphone must not hear it (V5). */
    OWN_SPEECH,

    /** K105: the user opened a microphone of their own ([ListenHandle.yields]). */
    GIVEN_WAY,
}

/** What the headset button, a lost focus and the app's own speech can do to an open microphone. */
class ListenHandle(
    val stop: () -> Unit,
    val close: (MicLoss) -> Unit,
    /** K101: opened by the app itself (a task's question): it gives way to a microphone the user opens. */
    val yields: Boolean = false,
)

/**
 * GOLOS K91 (V5): the open microphones beside [focus]: any speech of GOLOS's own closes them first, so a question or an
 * answer is never heard as the user's words. Pure; [HandsFree] carries the focus actions out.
 */
class OpenMicrophones(val focus: FocusMachine = FocusMachine()) {
    /** By owner (one per VoiceRecognizer). */
    private val open = LinkedHashMap<Any, ListenHandle>()

    fun listening(owner: Any, on: Boolean, handle: ListenHandle): List<FocusAction> {
        // K101: never two microphones for one phrase: the user's own press wins over the one a question opened.
        if (on) open.entries.filter { it.key != owner && it.value.yields }.forEach { e -> runCatching { e.value.close(MicLoss.GIVEN_WAY) } }
        if (on) open[owner] = handle else open.remove(owner)
        return focus.listen(open.isNotEmpty())
    }

    /** GOLOS's own speech starts ([on]) or is over. */
    fun speech(on: Boolean): List<FocusAction> {
        if (on) closeAll(MicLoss.OWN_SPEECH)
        return focus.answer(on)
    }

    /** Ends every phrase, keeping what was heard. */
    fun stopAll() = open.values.toList().forEach { runCatching { it.stop() } }

    fun closeAll(loss: MicLoss) = open.values.toList().forEach { runCatching { it.close(loss) } }
}

/**
 * GOLOS K66: the voice conversation ([com.phoneuse.assist.ConversationLoop]) while one is on. It keeps GOLOS's media
 * session active (also while a task runs) and gets the presses before the hands-free window.
 */
interface ConversationButton {
    /** A press with nothing being said or heard: open the microphone (a new instruction while a task runs). */
    fun press()

    /** A press has just stopped what GOLOS was saying: listen right away. */
    fun speechStopped()
}

/** The hands-free window ([com.phoneuse.assist.HeadsetVoiceActivity]): the headset button asks it to listen again. */
fun interface HeadsetVoiceHost {
    fun listenAgain()
}

/**
 * GOLOS K40: GOLOS in headphones, the Android side. [FocusMachine] decides; this carries it out on the main thread:
 * - audio focus: an answer read aloud ([ReadAloud.speaking]) holds AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK (music lowered),
 *   an open microphone ([listening], from [com.phoneuse.voice.VoiceRecognizer]) AUDIOFOCUS_GAIN_TRANSIENT (music
 *   paused); both are given back when done, and the music comes back by itself;
 * - its own speech (an answer, a question) closes an open microphone first ([OpenMicrophones], K91);
 * - barge-in: opening the microphone (the mic button, the headset button) while an answer is heard stops it;
 * - the headset button: a MediaSession that is active only while GOLOS answers, listens, shows the hands-free window
 *   or holds a conversation (K66, [ConversationButton]) ([HeadsetButton]): a press stops the answer, ends the phrase,
 *   or listens again. Otherwise the player keeps it.
 * Nothing here runs before [install]; JVM tests reach only the pure parts.
 */
object HandsFree {
    private const val TAG = "HandsFree"

    private val microphones = OpenMicrophones()
    private val machine: FocusMachine get() = microphones.focus
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var app: Context? = null
    private var audio: AudioManager? = null
    private var request: AudioFocusRequest? = null
    private var session: MediaSession? = null

    private var host: HeadsetVoiceHost? = null
    private var conversation: ConversationButton? = null

    /** Starts following [ReadAloud.speaking]; called by ReadAloud and VoiceRecognizer, once is enough. */
    fun install(context: Context) {
        if (app != null) return
        synchronized(this) {
            if (app != null) return
            val c = context.applicationContext
            HeadsetSettings.load(c)
            audio = c.getSystemService(AudioManager::class.java)
            app = c
        }
        scope.launch { ReadAloud.speaking.collect { onMain { apply(microphones.speech(it)) } } }
    }

    /** A recognizer's microphone opened or closed. */
    fun listening(owner: Any, on: Boolean, handle: ListenHandle) = onMain {
        apply(microphones.listening(owner, on, handle))
    }

    /** The hands-free window opened ([host]) or closed (null). */
    fun setHost(host: HeadsetVoiceHost?) = onMain {
        this.host = host
        updateSession()
    }

    /** GOLOS K66: the conversation started ([button]) or ended (null). */
    fun setConversation(button: ConversationButton?) = onMain {
        conversation = button
        updateSession()
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun apply(actions: List<FocusAction>) {
        for (a in actions) {
            when (a) {
                is FocusAction.Request -> request(a.kind)
                FocusAction.Abandon -> abandon()
                FocusAction.StopAnswer -> ReadAloud.stop()
                FocusAction.StopListening -> microphones.closeAll(MicLoss.TAKEN)
            }
        }
        updateSession()
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val loss = when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> FocusLoss.CAN_DUCK
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> FocusLoss.TRANSIENT
            AudioManager.AUDIOFOCUS_LOSS -> FocusLoss.PERMANENT
            else -> null
        }
        if (loss != null) onMain { apply(machine.lost(loss)) }
    }

    private fun request(kind: FocusKind) {
        val am = audio ?: return
        abandon()
        val gain = if (kind == FocusKind.LISTEN) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        val r = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener(focusListener, main)
            .build()
        val result = runCatching { am.requestAudioFocus(r) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        // Refused (a call is on): GOLOS speaks or listens anyway, as before K40; nothing to give back.
        request = r.takeIf { result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
    }

    private fun abandon() {
        val r = request ?: return
        request = null
        runCatching { audio?.abandonAudioFocusRequest(r) }
    }

    /** Active only while GOLOS answers, listens or shows the hands-free window; released otherwise. */
    private fun updateSession() {
        val c = app ?: return
        val active = HeadsetButton.sessionActive(machine.answering, machine.listening, host != null || conversation != null)
        if (!active) {
            session?.let { s -> runCatching { s.isActive = false; s.release() } }
            session = null
            return
        }
        if (session != null) return
        session = runCatching {
            MediaSession(c, "GOLOS").apply {
                setCallback(
                    object : MediaSession.Callback() {
                        @Suppress("DEPRECATION") // The typed getParcelableExtra is Android 13+.
                        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                            val e = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                            return onButton(e.keyCode, e.action == KeyEvent.ACTION_DOWN, e.repeatCount)
                        }
                    },
                    main,
                )
                setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP)
                        .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                        .build(),
                )
                isActive = true
            }
        }.onFailure { warn("media session", it) }.getOrNull()
    }

    /** One media button press; true when GOLOS took it (also its key-up, so the player does not see half a press). */
    private fun onButton(keyCode: Int, down: Boolean, repeat: Int): Boolean {
        if (keyCode !in HeadsetButton.KEYS) return false
        val conv = conversation
        when (HeadsetButton.decide(keyCode, down, repeat, machine.answering, machine.listening, host != null || conv != null)) {
            ButtonAction.STOP_ANSWER -> {
                ReadAloud.stop()
                // K66: in a conversation the press that stops the answer also opens the microphone (barge-in by button).
                conv?.speechStopped()
            }
            ButtonAction.STOP_LISTENING -> microphones.stopAll()
            ButtonAction.LISTEN -> if (conv != null) conv.press() else host?.listenAgain()
            ButtonAction.NONE -> Unit
        }
        return true
    }

    private fun warn(message: String, t: Throwable) {
        runCatching { Log.w(TAG, message, t) }
    }
}

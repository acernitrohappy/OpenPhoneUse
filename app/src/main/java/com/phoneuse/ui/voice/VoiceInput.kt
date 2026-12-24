package com.phoneuse.ui.voice

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.phoneuse.app.AppGraph
import com.phoneuse.app.ReadAloud
import com.phoneuse.app.voiceLanguageNow
import com.phoneuse.assist.ConversationLoop
import com.phoneuse.i18n.tr
import com.phoneuse.voice.VoiceCue
import com.phoneuse.voice.VoiceCues
import com.phoneuse.voice.VoiceEngine
import com.phoneuse.voice.VoiceEngines
import com.phoneuse.voice.VoiceError
import com.phoneuse.voice.VoicePhase
import com.phoneuse.voice.VoiceRecognizer
import com.phoneuse.voice.VoiceState
import com.phoneuse.voice.conversation.KeptWords
import com.phoneuse.voice.headset.MicLoss
import com.phoneuse.voice.speechLanguageTag
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/** How long an inline voice error stays before the input comes back. */
private const val ERROR_SHOW_MS = 2_600L

/** [VoiceError.NEEDS_MODEL] says where to download a model: long enough to be read (or heard from TalkBack). */
private const val NEEDS_MODEL_SHOW_MS = 8_000L

/**
 * Whether the mic opens Android's speech dialog, which records in Google's app: only when this device has no
 * in-app recognizer, and never while Settings "Only local voice" is on (GOLOS K13).
 */
internal fun opensSystemDialog(engine: VoiceEngine, onlyLocal: Boolean): Boolean = engine == VoiceEngine.Dialog && !onlyLocal

/** How long [error] stays on screen. */
internal fun errorShowMs(error: VoiceError): Long = if (error == VoiceError.NEEDS_MODEL) NEEDS_MODEL_SHOW_MS else ERROR_SHOW_MS

/**
 * One in-app voice input: the mic button calls [toggle], the listening UI draws [state] and offers [done] and
 * [cancel]. Made by [rememberVoiceInput].
 */
@Stable
class VoiceInput internal constructor(
    private val recognizer: VoiceRecognizer,
    stateHolder: State<VoiceState>,
    /** Starts a session; true: push to talk (GOLOS K73). */
    private val begin: (Boolean) -> Unit,
    private val ended: () -> Unit,
    /** Drops a start still waiting for the dictation language; true when there was one. */
    private val cancelPending: () -> Boolean = { false },
    /** GOLOS K91: gives the words kept while the app itself spoke to the owner; true when there were some. */
    private val giveKept: () -> Boolean = { false },
    private val dropKept: () -> Unit = {},
) {
    val state: VoiceState by stateHolder

    /** The mic: starts listening, or finishes when already listening (tap the mic again to stop). */
    fun toggle() {
        when (state.phase) {
            VoicePhase.IDLE, VoicePhase.ERROR -> if (cancelPending()) finishPending() else begin(false)
            VoicePhase.STARTING, VoicePhase.LISTENING -> recognizer.stop()
            VoicePhase.PROCESSING -> Unit
        }
    }

    /**
     * GOLOS K73, push to talk: the mic is pressed and held. It listens while held, whatever the pause between words;
     * [holdEnd] (let go) ends the phrase. A hold while already listening keeps that session.
     */
    fun holdStart() {
        when (state.phase) {
            VoicePhase.IDLE, VoicePhase.ERROR -> if (!cancelPending()) begin(true)
            else -> Unit
        }
    }

    /** The held mic is let go: the phrase is done (as [done]). */
    fun holdEnd() {
        if (state.listening || state.phase == VoicePhase.IDLE) done()
    }

    /** Done: keep what was said. */
    fun done() {
        if (cancelPending()) finishPending() else recognizer.stop()
    }

    private fun finishPending() {
        if (!giveKept()) ended()
    }

    /** The input is being hidden: return anything heard to its draft. */
    fun interrupt() {
        cancelPending()
        giveKept()
        recognizer.interrupt()
    }

    /** Cancel (X): drop what was heard and go back to the input. */
    fun cancel() {
        val wasPending = cancelPending()
        val wasActive = state.active
        dropKept()
        recognizer.cancel()
        if (wasActive || wasPending) ended()
    }
}

/**
 * Speech input that runs inside the app (no Google dialog): asks for the microphone when needed, ticks on
 * start and stop, clears error messages after a moment, and falls back to the system speech dialog only on a
 * device without any usable recognizer and never while Settings "Only local voice" is on: without a voice model the
 * mic then says [VoiceError.NEEDS_MODEL] (on screen, and aloud when a local voice can say it). [onText] gets the recognised text. [onPartial] receives live
 * revisions. [onInterrupted] receives the last words when the recognizer fails, a call takes the microphone or its
 * host goes away (null: the owner keeps none).
 * [onEnd] reports cancellation, a dismissed dialog, or the end of an error message.
 *
 * GOLOS K91: the microphone's opening, closing and every failure are signalled by sound ([VoiceCues]) and the failure is
 * said (TalkBack, when it is on, reads it from the screen itself). When the app has to speak, the microphone closes, the
 * words are kept, and it opens again after ([KeptWords]).
 */
@Composable
fun rememberVoiceInput(
    onText: (String) -> Unit,
    onEnd: () -> Unit = {},
    onPartial: (String) -> Unit = {},
    onInterrupted: ((String) -> Unit)? = null,
    onExternalUi: (Boolean) -> Unit = {},
    onAudioActivity: () -> Unit = {},
    canStart: () -> Boolean = { true },
): VoiceInput {
    val context = LocalContext.current
    val view = LocalView.current
    val latestText by rememberUpdatedState(onText)
    val latestEnd by rememberUpdatedState(onEnd)
    val latestPartial by rememberUpdatedState(onPartial)
    val latestInterrupted by rememberUpdatedState(onInterrupted)
    val latestExternalUi by rememberUpdatedState(onExternalUi)
    val latestAudioActivity by rememberUpdatedState(onAudioActivity)
    val latestCanStart by rememberUpdatedState(canStart)
    val scope = rememberCoroutineScope()
    val kept = remember { KeptWords() }
    // K91 (V5, V9): what to do when the microphone is closed from outside; set below, once [listen] is there.
    val taken = remember { arrayOf<(MicLoss, String) -> Unit>({ _, _ -> }) }
    val recognizer = remember(context) {
        VoiceRecognizer(
            context,
            onText = { latestText(kept.join(it)) },
            onPartial = { latestPartial(it) },
            onInterrupted = { latestInterrupted?.invoke(kept.join(it)) },
            onAudioActivity = { latestAudioActivity() },
            onTaken = { loss, heard -> taken[0](loss, heard) },
        )
    }
    // The words kept while the app spoke, to whoever keeps a draft, else as the request itself.
    val giveKept = {
        val words = kept.take()
        if (words != null) latestInterrupted?.invoke(words) ?: latestText(words)
        words != null
    }
    DisposableEffect(recognizer) {
        onDispose {
            kept.take()?.let { latestInterrupted?.invoke(it) }
            recognizer.destroy()
        }
    }
    val state = recognizer.state.collectAsState()

    val dialog = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        latestExternalUi(false)
        val text = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        if (text != null) latestText(text) else latestEnd()
    }
    // The start that is still resolving the dictation language; a stop or cancel meanwhile drops it.
    val pending = remember { arrayOfNulls<Job>(1) }
    val cancelPending = {
        val job = pending[0]
        pending[0] = null
        job?.cancel()
        job != null
    }
    DisposableEffect(recognizer) { onDispose { pending[0]?.cancel(); pending[0] = null } }
    val listen = { hold: Boolean ->
        pending[0]?.cancel()
        pending[0] = scope.launch {
            val language = speechLanguageTag(AppGraph.voiceLanguageNow(), Locale.getDefault())
            // K95: TalkBack is asked to fall silent first; a held mic is spoken into at once.
            if (!hold) com.phoneuse.app.AppVoice.awaitReader(context, cut = true)
            pending[0] = null
            // A permission dialog or language read can outlive its input or its dock session.
            if (!latestCanStart()) return@launch
            if (opensSystemDialog(recognizer.engine, VoiceEngines.of(context).onlyLocal)) {
                try {
                    latestExternalUi(true)
                    dialog.launch(dialogIntent(language))
                } catch (e: RuntimeException) {
                    latestExternalUi(false)
                    recognizer.fail(VoiceError.UNAVAILABLE)
                }
            } else {
                recognizer.start(language, hold)
            }
        }
    }
    taken[0] = { loss, heard ->
        if (loss == MicLoss.OWN_SPEECH) {
            // The app speaks: what was said is kept, and the microphone opens again once it is silent.
            kept.add(heard)
            pending[0]?.cancel()
            pending[0] = scope.launch {
                ConversationLoop.awaitQuiet()
                listen(false)
            }
        } else {
            val words = kept.join(heard)
            val saves = latestInterrupted
            if (words.isNotBlank()) saves?.invoke(words)
            VoiceCues.tell(context, VoiceCue.ERROR, if (words.isNotBlank() && saves != null) INTERRUPTED_KEPT else INTERRUPTED)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        latestExternalUi(false)
        // A confirmation can hide the mic while Android is showing the permission prompt.
        if (latestCanStart()) {
            if (granted) listen(false) else recognizer.fail(VoiceError.PERMISSION)
        }
    }
    val begin = { hold: Boolean ->
        // K91 (V5): the user speaks over an answer, also one whose voice is still loading.
        ReadAloud.stop()
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (recognizer.needsModel) {
            // "Only local voice" without any model: say so before asking for a microphone nothing would use.
            recognizer.fail(VoiceError.NEEDS_MODEL)
        } else if (granted || opensSystemDialog(recognizer.engine, VoiceEngines.of(context).onlyLocal)) {
            // The system dialog records in its own app; only the in-app recognizer needs our microphone permission.
            listen(hold)
        } else {
            latestExternalUi(true)
            try {
                permission.launch(Manifest.permission.RECORD_AUDIO)
            } catch (e: RuntimeException) {
                latestExternalUi(false)
                recognizer.fail(VoiceError.PERMISSION)
            }
        }
    }

    // A tick when the mic opens and when it closes, however it closed. GOLOS K73: "opens" is when the microphone is
    // really open (LISTENING), not when it was asked to start: a word said at the tick is heard.
    val listening = state.value.phase == VoicePhase.LISTENING
    val seen = remember { booleanArrayOf(false) }
    LaunchedEffect(listening) {
        if (seen[0]) {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            // K91 (V10): by ear too; a failure has its own signal below.
            if (listening) VoiceCues.play(VoiceCue.START) else if (state.value.phase != VoicePhase.ERROR) VoiceCues.play(VoiceCue.END)
        }
        seen[0] = true
    }
    val error = state.value.error
    LaunchedEffect(error) {
        if (error != null) {
            if (error == VoiceError.NO_MATCH) giveKept()
            // Said by whatever voice may speak ("Only local voice" is ReadAloud's to follow); TalkBack reads the screen.
            VoiceCues.tell(context, VoiceCue.ERROR, error.message.takeUnless { talkBackOn(context) })
            delay(errorShowMs(error))
            recognizer.clearError()
            latestEnd()
        }
    }
    return remember(recognizer) { VoiceInput(recognizer, state, begin, { latestEnd() }, cancelPending, giveKept, { kept.take() }) }
}

private val INTERRUPTED: String get() = tr("Recording was interrupted. Press the mic and say it again.", "녹음이 중단됐어요. 마이크를 누르고 다시 말해 주세요.")
private val INTERRUPTED_KEPT: String get() = tr("Recording was interrupted. What you said is saved.", "녹음이 중단됐어요. 말한 내용은 저장했어요.")

/** A screen reader is on: it reads the inline message itself, so ours would be said twice. */
private fun talkBackOn(context: Context): Boolean =
    runCatching { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }.getOrDefault(false)

/** Chat dictation commits one segment on completion or when the input goes offscreen. */
@Composable
fun rememberDraftVoiceInput(onAppendSpeech: (String) -> Unit, enabled: Boolean = true): VoiceInput {
    val voice = rememberVoiceInput(onText = onAppendSpeech, onInterrupted = onAppendSpeech, canStart = { enabled })
    val lifecycle = (LocalActivity.current as? LifecycleOwner)?.lifecycle
    DisposableEffect(voice, lifecycle) {
        // Preserve recognised words before the activity saves its draft, including on rotation.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) voice.interrupt()
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    return voice
}

private fun dialogIntent(language: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
    .putExtra(RecognizerIntent.EXTRA_PROMPT, tr("Speak now", "말해 주세요"))

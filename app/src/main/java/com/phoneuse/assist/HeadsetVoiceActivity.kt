package com.phoneuse.assist

import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.app.AppGraph
import com.phoneuse.app.AppVoice
import com.phoneuse.app.FontSize
import com.phoneuse.app.ReadAloud
import com.phoneuse.app.Source
import com.phoneuse.app.ThemeMode
import com.phoneuse.chat.MessageRole
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import com.phoneuse.ui.theme.PhoneUseTheme
import com.phoneuse.ui.theme.isDark
import com.phoneuse.ui.theme.pu
import com.phoneuse.ui.voice.ConversationBar
import com.phoneuse.ui.voice.VoiceSheet
import com.phoneuse.ui.voice.rememberVoiceInput
import com.phoneuse.voice.ConfirmVoiceBusy
import com.phoneuse.voice.TaskWords
import com.phoneuse.voice.VoiceCue
import com.phoneuse.voice.VoiceCues
import com.phoneuse.voice.VoicePhase
import com.phoneuse.voice.conversation.AnswerWait
import com.phoneuse.voice.conversation.ConversationPhase
import com.phoneuse.voice.headset.HandsFree
import com.phoneuse.voice.headset.HeadsetSettings
import com.phoneuse.voice.headset.HeadsetVoiceHost
import com.phoneuse.voice.headset.LockedHandsFree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * GOLOS K40: GOLOS from the headphone button (Android's "voice command": a headset's long press or its voice-dial
 * request, ACTION_VOICE_COMMAND / VOICE_SEARCH_HANDS_FREE). Disabled in the manifest; Settings → Voice → Headphones →
 * "Call with the headphone button" (off by default) enables it ([HeadsetSettings.setButtonCall]).
 *
 * It listens at once, then hands the words to the agent ([HandsFreeRun]) and reads the answer aloud. Unlocked, the
 * words go as a side-button request (Source.ASSIST: the run works on the app on screen, every send still asks). On a
 * locked phone it is shown over the lock screen and only answers questions: [LockedHandsFree] refuses every tool that
 * would open, read or change anything on the phone, and the model tells the user to unlock (security decision K40).
 * While open, the headset button listens again, ends the phrase or stops the answer ([HandsFree]).
 */
class HeadsetVoiceActivity : ComponentActivity() {
    private var locked = true

    /** K66: the window is in front, so the conversation may open the microphone. */
    @Volatile private var shown = false

    override fun onResume() {
        super.onResume()
        shown = true
    }

    override fun onPause() {
        shown = false
        super.onPause()
    }

    override fun onDestroy() {
        // K66: closing the window ends its conversation (a running task goes on, as before).
        if (isFinishing && conversationHere) ConversationLoop.close()
        super.onDestroy()
    }

    /** K66: this window started the conversation that is on. */
    private var conversationHere by mutableStateOf(false)

    /** K66: its conversation ended; the window is closing (nothing listens any more). */
    private var leaving by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        HeadsetSettings.load(this)
        if (!HeadsetSettings.buttonCall.value) {
            finish()
            return
        }
        locked = isLocked(this)
        // Over the lock screen and with the screen on, or the microphone may not be used (Android 11+ while-in-use).
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val autoStart = savedInstanceState == null && HandsFreeRun.state.value !is HandsFreeRun.State.Working
        setContent {
            val mode by AppGraph.themeMode.collectAsState()
            val fontSize by AppGraph.fontSize.collectAsState()
            PhoneUseTheme(isDark(mode ?: ThemeMode.SYSTEM), (fontSize ?: FontSize.DEFAULT).scale) {
                val run by HandsFreeRun.state.collectAsState()
                val voice = rememberVoiceInput(
                    onText = { text ->
                        if (HandsFreeRun.state.value is HandsFreeRun.State.Working) {
                            // K95: said during the task: an answer to its question, a stop, or nothing it can take.
                            if (!AssistSession.saidToTask(applicationContext, text)) {
                                VoiceCues.tell(this@HeadsetVoiceActivity, VoiceCue.ERROR, HandsFreeText.STILL_WORKING)
                            }
                            return@rememberVoiceInput
                        }
                        HandsFreeRun.ask(applicationContext, text, locked)
                        // K66: the answer is read, then GOLOS listens again (Settings → Headphones → Conversation).
                        if (HandsFreeRun.state.value is HandsFreeRun.State.Working && ConversationLoop.wanted(this@HeadsetVoiceActivity)) {
                            conversationHere = true
                            ConversationLoop.follow(this@HeadsetVoiceActivity, HeadsetConversationPort(applicationContext, locked) { shown })
                        }
                    },
                    onEnd = { if (HandsFreeRun.state.value is HandsFreeRun.State.Idle) finish() },
                )
                DisposableEffect(voice) {
                    HandsFree.setHost(
                        HeadsetVoiceHost {
                            val s = voice.state.phase
                            if (HandsFreeRun.state.value is HandsFreeRun.State.Working && !ConfirmVoiceBusy.busy) {
                                // K95: the task may be told «стоп» or answered; a confirmation keeps the microphone (K66).
                                voice.toggle()
                            } else if (HandsFreeRun.state.value is HandsFreeRun.State.Working) {
                                // K91 (V10): the press is answered, not swallowed.
                                VoiceCues.tell(this@HeadsetVoiceActivity, VoiceCue.ERROR, HandsFreeText.STILL_WORKING)
                            } else if (s == VoicePhase.IDLE || s == VoicePhase.ERROR) {
                                HandsFreeRun.reset()
                                voice.toggle()
                            }
                        },
                    )
                    onDispose { HandsFree.setHost(null) }
                }
                val close = {
                    voice.cancel()
                    if (conversationHere) ConversationLoop.close()
                    ReadAloud.stop()
                    finish()
                }
                BackHandler(onBack = close)
                val conversation by ConversationLoop.ui.collectAsState()
                val talking = conversationHere && conversation.phase != ConversationPhase.OFF
                // K66: the conversation is over (a stop phrase, silence, closed): the window goes.
                LaunchedEffect(talking) {
                    if (!talking && conversationHere) {
                        conversationHere = false
                        leaving = true
                        delay(LINGER_MS)
                        HandsFreeRun.reset()
                        finish()
                    }
                }
                val s = run
                when {
                    leaving -> Box(Modifier.fillMaxSize())
                    talking -> ConversationCard(locked, onDismiss = close)
                    s == HandsFreeRun.State.Idle -> VoiceSheet(voice, autoStart = autoStart, onDismiss = close)
                    else -> {
                        LaunchedEffect(s) {
                            // Done: once the answer has been read (or at once when there is nothing to read), close.
                            if (s is HandsFreeRun.State.Done && !conversationHere) {
                                // K95: a microphone opened during the task does not hear its answer.
                                voice.cancel()
                                AnswerWait.untilRead(ReadAloud.speaking, expect = true)
                                delay(LINGER_MS)
                                HandsFreeRun.reset()
                                finish()
                            }
                        }
                        StatusCard(s, locked, onDismiss = close)
                    }
                }
            }
        }
    }

    private companion object {
        const val LINGER_MS = 1_500L

        /** KeyguardManager.isDeviceLocked; true when it cannot be read. */
        fun isLocked(context: Context): Boolean = deviceLocked(context)
    }
}

/** KeyguardManager.isDeviceLocked; true when it cannot be read. */
internal fun deviceLocked(context: Context): Boolean = runCatching {
    context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked
}.getOrNull() ?: true

/** K66: the hands-free window during a conversation: its panel (status, interrupt, end) at the bottom. */
@Composable
private fun ConversationCard(locked: Boolean, onDismiss: () -> Unit) {
    val c = pu
    Box(
        Modifier.fillMaxSize().background(c.scrim).navigationBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.padding(8.dp).widthIn(max = 560.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ConversationBar(onEnd = onDismiss)
            if (locked) Text(HandsFreeText.LOCKED_NOTE, Modifier.padding(horizontal = 8.dp), color = c.textSub, fontSize = 13.sp)
        }
    }
}

@Composable
private fun StatusCard(state: HandsFreeRun.State, locked: Boolean, onDismiss: () -> Unit) {
    val c = pu
    val text = when (state) {
        HandsFreeRun.State.Idle -> ""
        HandsFreeRun.State.Working -> if (locked) HandsFreeText.LOCKED_WORKING else HandsFreeText.WORKING
        is HandsFreeRun.State.Done -> state.answer ?: HandsFreeText.NO_ANSWER
    }
    Box(
        Modifier.fillMaxSize().background(c.scrim).clickable(onClick = onDismiss).navigationBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .padding(8.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(c.surface)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text,
                Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                color = c.text,
                fontSize = 16.sp,
                textAlign = TextAlign.Start,
            )
            if (locked) Text(HandsFreeText.LOCKED_NOTE, color = c.textSub, fontSize = 13.sp)
        }
    }
}

/** The hands-free window's words. */
internal object HandsFreeText {
    val WORKING: String get() = tr("Working on it…", "처리하고 있어요…")
    val LOCKED_WORKING: String get() = tr("Thinking about your question…", "질문에 답을 찾고 있어요…")
    val LOCKED_NOTE: String get() = tr("The phone is locked: I only answer questions. Unlock it for anything else.", "휴대폰이 잠겨 있어요. 질문에만 답해요. 다른 일은 잠금을 풀어 주세요.")
    val STILL_WORKING: String get() = tr("I'm still working on it.", "아직 처리하고 있어요.")
    val NOT_STARTED: String get() = tr("The task did not start. Try again.", "작업이 시작되지 않았어요. 다시 해 보세요.")
    val TOO_LONG: String get() = tr("The task took more than five minutes, so I stopped it.", "작업이 5분을 넘어서 멈췄어요.")
    val NO_ANSWER: String get() = tr("No answer this time.", "이번에는 답이 없어요.")
}

/**
 * One request from the headset button, in a process scope so it outlives its window: sends [ask]'s words to the
 * agent, waits for the run to end and reads the answer aloud (unless Settings "Read answers aloud" already does).
 * On a locked phone the run is marked [LockedHandsFree] from just before it starts until it ends.
 */
internal object HandsFreeRun {
    sealed interface State {
        data object Idle : State
        data object Working : State
        data class Done(val answer: String?) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    fun reset() {
        if (_state.value !is State.Working) _state.value = State.Idle
    }

    fun ask(context: Context, text: String, locked: Boolean) {
        val words = text.trim()
        if (words.isEmpty() || _state.value is State.Working) return
        val app = context.applicationContext
        // K95: another task (from the screen) runs: its answer or its stop, not a new request.
        AssistSession.forTask(words)?.let { t ->
            val said = when (t) {
                TaskWords.Taken.Answered -> HandsFreeText.WORKING
                TaskWords.Taken.Stopped -> TaskWords.STOPPED
                is TaskWords.Taken.Unclear -> t.say
            }
            VoiceCues.tell(app, VoiceCue.END, said)
            _state.value = State.Done(said)
            return
        }
        _state.value = State.Working
        scope.launch {
            val startedAt = System.currentTimeMillis()
            // K91 (V10): why it could not start or that there is no answer is said too; before, a refusal was shown for
            // an instant and never heard.
            var problem: String? = null
            val answer = try {
                problem = send(words, locked)
                if (problem == null) awaitAnswer(startedAt) { problem = HandsFreeText.TOO_LONG } else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } finally {
                if (locked) LockedHandsFree.end()
            }
            if (answer != null) {
                if (!AppVoice.wanted()) { // K101: the runner reads it with «Без экрана» too
                    ReadAloud.speak(app, answer, AppGraph.settings.voiceLanguage.first().tag ?: Lang.tag)
                }
                _state.value = State.Done(answer)
            } else {
                val said = problem ?: HandsFreeText.NO_ANSWER
                if (!ConversationLoop.stoppedByUser) VoiceCues.tell(app, VoiceCue.ERROR, said)
                _state.value = State.Done(said)
            }
        }
    }

    /** Starts the run; null when it did, else why it cannot. */
    private suspend fun send(words: String, locked: Boolean): String? {
        if (locked) {
            LockedHandsFree.begin()
            // A new conversation, no screen read first: the run may only answer.
            return if (AppGraph.runner.send(null, words, Source.APP)) null else HandsFreeText.NOT_STARTED
        }
        val result = AssistSession.sender.submit(words, null) {}
        if (result is SubmitResult.Blocked) return result.reason
        // The sender starts the run after the screen settles.
        return if (withTimeoutOrNull(START_WAIT_MS) { AppGraph.runner.running.first { it } } != null) null else HandsFreeText.NOT_STARTED
    }

    /** Waits for the run to end and returns its answer, the newest assistant message since [startedAt]. */
    private suspend fun awaitAnswer(startedAt: Long, tooLong: () -> Unit): String? {
        withTimeoutOrNull(MAX_RUN_MS) { AppGraph.runner.running.first { !it } } ?: run {
            AppGraph.runner.stop()
            tooLong()
            return null
        }
        return answerSince(startedAt)
    }

    /** K66 too: the newest assistant message since [startedAt] in the latest conversation, read-aloud text; null without one. */
    suspend fun answerSince(startedAt: Long): String? {
        val conversation = recentConversation(AppGraph.chats.conversations().first()) ?: return null
        val message = AppGraph.chats.messages(conversation.id).first()
            .lastOrNull { it.role == MessageRole.ASSISTANT && it.createdAt >= startedAt - CLOCK_SLACK_MS }
        return message?.text?.takeIf { it.isNotBlank() }?.let { ReadAloud.plain(it) }
    }

    private const val START_WAIT_MS = 5_000L
    private const val MAX_RUN_MS = 5 * 60_000L
    private const val CLOCK_SLACK_MS = 2_000L
}

package com.phoneuse.app

import android.content.Context
import com.phoneuse.agent.UserGate
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import com.phoneuse.risk.RiskCategory
import com.phoneuse.voice.AndroidConfirmVoice
import com.phoneuse.voice.CallNow
import com.phoneuse.voice.ConfirmVoiceBusy
import com.phoneuse.voice.OpenQuestion
import com.phoneuse.voice.QuestionEar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Says a question of a running task; [begin] decides by whom ([SpeechRules.question]). */
interface QuestionVoice {
    /** [confirm]: a confirmation card, which the spoken confirmation may read out itself. */
    suspend fun begin(text: String, confirm: Boolean)

    /**
     * K101: a choice: says [text] and, where a spoken confirmation would listen too, hears the answer. [heard] gets the
     * words (null: silence) and returns what to say next, or null when nothing more is to be said.
     */
    suspend fun converse(text: String, heard: (String?) -> QuestionTurn?) = begin(text, confirm = false)

    /** K105: the task was stopped by «стоп» said in place of an answer: told, once. */
    fun stopped() = Unit

    /** The question is answered or given up: silences what [begin] started, and only that. */
    fun end()
}

/** The words of a question as they are said. Pure. */
object QuestionWords {
    fun ask(question: String, options: List<String>): String {
        val shown = options.map { it.trim() }.filter { it.isNotEmpty() }
        val q = tr("Question: ", "질문: ") + sentence(question)
        return if (shown.isEmpty()) q else q + " " + tr("Answers: ", "답: ") + shown.joinToString(", ") + "."
    }

    fun confirm(summary: String): String =
        tr("Your OK is needed: ", "확인이 필요해요: ") + sentence(summary) + " " + tr("Choose with the buttons on the screen.", "화면의 버튼으로 골라 주세요.")

    fun handOff(reason: String): String =
        tr("Please do this yourself: ", "직접 해 주세요: ") + sentence(reason) + " " + tr("When you finish, press the button on the screen.", "끝나면 화면의 버튼을 눌러 주세요.")

    /** K105: after a question no microphone opens for by itself. */
    val TOUCH: String get() = tr("Touch the microphone and say the answer.", "마이크를 누르고 답을 말해 주세요.")

    private fun sentence(text: String): String {
        val t = text.replace(Regex("\\s+"), " ").trim()
        return if (t.isEmpty() || t.last() in ".!?…") t else "$t."
    }
}

/** K105: what is said next in a question's talk, and whether the microphone opens after it. */
data class QuestionTurn(val say: String, val listen: Boolean)

/**
 * K101: what is said after the words heard by the microphone that opened by itself. K105: that microphone takes only a
 * short exact answer ([OpenQuestion.sayUnasked]); after anything else, and after a second silence, it closes, and the user
 * is told that the question still waits and how to answer it. Pure.
 */
class QuestionDialog(private val question: String, private val onStop: () -> Unit) {
    private var silent = 0

    fun next(words: String?): QuestionTurn? = when {
        !OpenQuestion.open -> null
        words.isNullOrBlank() -> if (++silent <= 1) QuestionTurn(question, listen = true) else QuestionTurn(OpenQuestion.WAITS, listen = false)
        else -> when (OpenQuestion.sayUnasked(words)) {
            OpenQuestion.Said.UNCLEAR -> QuestionTurn(OpenQuestion.NOT_AN_ANSWER, listen = false)
            OpenQuestion.Said.CANCEL -> {
                onStop()
                null
            }
            OpenQuestion.Said.ANSWERED, OpenQuestion.Said.NONE -> null
        }
    }
}

/**
 * GOLOS K92 (UX-06): the questions a task asks (a choice, "do it yourself") are said, not only shown; so is a
 * confirmation the spoken confirmation cannot read out (no recognizer yet). The card itself is untouched: it shows at
 * once, only it decides, and an answer silences the voice. Nothing here approves anything; a choice may be answered
 * aloud ([OpenQuestion]), and K101: the microphone opens for it by itself once the question has been said
 * ([QuestionVoice.converse]).
 */
class SpokenQuestionGate(
    private val inner: UserGate,
    private val voice: QuestionVoice,
    /** K95: on a locked phone only the card answers a question. */
    private val locked: () -> Boolean = { false },
    /** K95: «стоп» in place of an answer ends the task. */
    private val onStop: () -> Unit = {},
) : UserGate {
    override suspend fun confirm(category: RiskCategory, summary: String): Boolean =
        spoken({ voice.begin(QuestionWords.confirm(summary), confirm = true) }) { inner.confirm(category, summary) }

    override suspend fun ask(question: String, options: List<String>): String =
        // K95: the words said to any microphone answer it too ([OpenQuestion]); a confirmation above never goes there.
        OpenQuestion.ask(question, options, locked, onStop) {
            val text = QuestionWords.ask(question, options)
            val dialog = QuestionDialog(text) {
                onStop()
                voice.stopped()
            }
            spoken({
                // K105: with nothing to choose from the answer is free words, which only the user's own microphone may take.
                if (options.all { it.isBlank() }) voice.begin(text + " " + QuestionWords.TOUCH, confirm = false) else voice.converse(text, dialog::next)
            }) { inner.ask(question, options) }
        }

    override suspend fun handToUser(reason: String) =
        spoken({ voice.begin(QuestionWords.handOff(reason), confirm = false) }) { inner.handToUser(reason) }

    private suspend fun <T> spoken(say: suspend () -> Unit, card: suspend () -> T): T = coroutineScope {
        // Beside the card, never before it: a voice engine may take seconds to start.
        val saying = launch {
            try {
                say()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The card is on the screen; a voice that failed changes nothing.
            }
        }
        try {
            card()
        } finally {
            saying.cancel()
            voice.end()
        }
    }
}

/** [QuestionVoice] on the phone. */
internal class AndroidQuestionVoice(
    context: Context,
    private val settings: SettingsStore,
    private val source: Source,
    private val someoneCanHear: () -> Boolean,
    private val locked: () -> Boolean,
) : QuestionVoice {
    private val app = context.applicationContext
    @Volatile private var speaking = false

    override suspend fun begin(text: String, confirm: Boolean) {
        when (channel(confirm)) {
            SpeechChannel.APP -> withContext(Dispatchers.Main) {
                speaking = true
                ReadAloud.speak(app, text, Lang.tag)
            }
            SpeechChannel.SCREEN_READER -> AppVoice.announce(text)
            SpeechChannel.NONE -> Unit
        }
    }

    private suspend fun channel(confirm: Boolean): SpeechChannel {
        if (source == Source.ROUTINE && !someoneCanHear()) return SpeechChannel.NONE
        val confirmOn = settings.voiceConfirm.first()
        val wanted = confirmOn || settings.readAloud.first() || settings.eyesFree.first()
        val voiceAsks = confirm && confirmOn && AndroidConfirmVoice(app).language() != null
        return SpeechRules.question(ScreenReader.on(app), wanted, locked(), voiceAsks)
    }

    /**
     * K101: the microphone opens only under the rules of the spoken confirmation: Settings "Voice confirmation" (or a voice
     * conversation) on, a voice and a recognizer there, no call, an unlocked phone; and only after the question has been
     * said, so the app never hears itself. [ConfirmVoiceBusy] keeps the conversation's microphone closed meanwhile.
     */
    override suspend fun converse(text: String, heard: (String?) -> QuestionTurn?) {
        val by = channel(confirm = false)
        val listens = by != SpeechChannel.NONE && (settings.voiceConfirm.first() || com.phoneuse.assist.ConversationLoop.active)
        val lang = if (listens) AndroidConfirmVoice(app).language() else null
        // The question is in the app's language, so the answer is heard in it or not at all.
        if (lang == null || lang.code != Lang.tag) return begin(text, confirm = false)
        val ear = QuestionEar(app)
        var interrupted = false
        ConfirmVoiceBusy.during {
            var next: QuestionTurn? = QuestionTurn(text, listen = true)
            while (next != null) {
                say(next.say, by)
                if (!next.listen || locked()) return@during
                next = when (val h = ear.hear(lang)) {
                    QuestionEar.Heard.Closed -> null
                    QuestionEar.Heard.Broken -> QuestionTurn(OpenQuestion.WAITS, listen = false).takeIf { OpenQuestion.open }
                    QuestionEar.Heard.Interrupted -> null.also { interrupted = true }
                    is QuestionEar.Heard.Words -> heard(h.text)
                }
            }
        }
        if (!interrupted) return
        // K105: nothing is said into the call; after it the user hears that the question still waits.
        do delay(CALL_OVER_CHECK_MS) while (CallNow.on(app))
        if (OpenQuestion.open) say(OpenQuestion.WAITS, by)
    }

    override fun stopped() = StopTold.tell(app, byVoice = true)

    /** Says [text] to its end (a press of the headset button ends it sooner: the microphone then opens at once). */
    private suspend fun say(text: String, by: SpeechChannel) {
        if (by == SpeechChannel.SCREEN_READER) return AppVoice.announce(text)
        withContext(Dispatchers.Main) { ReadAloud.speakAndWait(app, text, Locale.forLanguageTag(Lang.tag)) }
    }

    override fun end() {
        if (!speaking) return
        speaking = false
        ReadAloud.stop()
    }

    private companion object {
        const val CALL_OVER_CHECK_MS = 1_500L
    }
}

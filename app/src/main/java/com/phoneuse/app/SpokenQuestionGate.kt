package com.phoneuse.app

import android.content.Context
import com.phoneuse.agent.UserGate
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import com.phoneuse.risk.RiskCategory
import com.phoneuse.voice.AndroidConfirmVoice
import com.phoneuse.voice.ConfirmVoiceBusy
import com.phoneuse.voice.OpenQuestion
import com.phoneuse.voice.QuestionEar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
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
     * words (null: silence) and returns what to say before listening again, or null when there is nothing more to hear.
     */
    suspend fun converse(text: String, heard: (String?) -> String?) = begin(text, confirm = false)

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

    private fun sentence(text: String): String {
        val t = text.replace(Regex("\\s+"), " ").trim()
        return if (t.isEmpty() || t.last() in ".!?…") t else "$t."
    }
}

/**
 * K101: what is said after the user's words to an open question: the question once more after a silence, «which one?»
 * after an unclear answer, then nothing: the card and every microphone still answer it. Pure.
 */
class QuestionDialog(private val question: String, private val onStop: () -> Unit) {
    private var silent = 0
    private var unclear = 0

    fun next(words: String?): String? = when {
        !OpenQuestion.open -> null
        words.isNullOrBlank() -> if (++silent <= 1) question else null
        else -> when (OpenQuestion.say(words)) {
            OpenQuestion.Said.UNCLEAR -> if (++unclear <= MAX_UNCLEAR) OpenQuestion.again() else null
            OpenQuestion.Said.CANCEL -> {
                onStop()
                null
            }
            OpenQuestion.Said.ANSWERED, OpenQuestion.Said.NONE -> null
        }
    }

    private companion object {
        const val MAX_UNCLEAR = 2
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
            spoken({ voice.converse(text, QuestionDialog(text, onStop)::next) }) { inner.ask(question, options) }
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
    override suspend fun converse(text: String, heard: (String?) -> String?) {
        val by = channel(confirm = false)
        val listens = by != SpeechChannel.NONE && (settings.voiceConfirm.first() || com.phoneuse.assist.ConversationLoop.active)
        val lang = if (listens) AndroidConfirmVoice(app).language() else null
        // The question is in the app's language, so the answer is heard in it or not at all.
        if (lang == null || lang.code != Lang.tag) return begin(text, confirm = false)
        val ear = QuestionEar(app)
        ConfirmVoiceBusy.during {
            var next: String? = text
            while (next != null) {
                say(next, by)
                if (locked()) return@during
                next = when (val h = ear.hear(lang)) {
                    QuestionEar.Heard.Closed -> null
                    is QuestionEar.Heard.Words -> heard(h.text)
                }
            }
        }
    }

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
}

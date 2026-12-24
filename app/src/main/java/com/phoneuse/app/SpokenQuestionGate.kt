package com.phoneuse.app

import android.content.Context
import com.phoneuse.agent.UserGate
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import com.phoneuse.risk.RiskCategory
import com.phoneuse.voice.AndroidConfirmVoice
import com.phoneuse.voice.OpenQuestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Says a question of a running task; [begin] decides by whom ([SpeechRules.question]). */
interface QuestionVoice {
    /** [confirm]: a confirmation card, which the spoken confirmation may read out itself. */
    suspend fun begin(text: String, confirm: Boolean)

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
 * GOLOS K92 (UX-06): the questions a task asks (a choice, "do it yourself") are said, not only shown; so is a
 * confirmation the spoken confirmation cannot read out (no recognizer yet). The card itself is untouched: it shows at
 * once, only it decides, and an answer silences the voice. Nothing here approves or listens; a choice may be answered
 * aloud ([OpenQuestion]).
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
        spoken(QuestionWords.confirm(summary), confirm = true) { inner.confirm(category, summary) }

    override suspend fun ask(question: String, options: List<String>): String =
        spoken(QuestionWords.ask(question, options), confirm = false) {
            // K95: the words said to any microphone answer it too ([OpenQuestion]); a confirmation above never goes there.
            OpenQuestion.ask(question, options, locked, onStop) { inner.ask(question, options) }
        }

    override suspend fun handToUser(reason: String) =
        spoken(QuestionWords.handOff(reason), confirm = false) { inner.handToUser(reason) }

    private suspend fun <T> spoken(text: String, confirm: Boolean, card: suspend () -> T): T = coroutineScope {
        // Beside the card, never before it: a voice engine may take seconds to start.
        val saying = launch {
            try {
                voice.begin(text, confirm)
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
        if (source == Source.ROUTINE && !someoneCanHear()) return
        val confirmOn = settings.voiceConfirm.first()
        val wanted = confirmOn || settings.readAloud.first() || settings.eyesFree.first()
        val voiceAsks = confirm && confirmOn && AndroidConfirmVoice(app).language() != null
        when (SpeechRules.question(ScreenReader.on(app), wanted, locked(), voiceAsks)) {
            SpeechChannel.APP -> withContext(Dispatchers.Main) {
                speaking = true
                ReadAloud.speak(app, text, Lang.tag)
            }
            SpeechChannel.SCREEN_READER -> AppVoice.announce(text)
            SpeechChannel.NONE -> Unit
        }
    }

    override fun end() {
        if (!speaking) return
        speaking = false
        ReadAloud.stop()
    }
}

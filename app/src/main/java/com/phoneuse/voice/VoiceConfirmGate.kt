package com.phoneuse.voice

import com.phoneuse.agent.UserGate
import com.phoneuse.risk.RiskCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/** The speaker and the microphone, as the spoken confirmation uses them; [AndroidConfirmVoice] on the phone. */
interface ConfirmVoice {
    /** The language to speak and listen in now, or null when voice cannot be used (no speech engine, no mic). */
    suspend fun language(): SpeechLang?

    /** Speaks [text] and returns once it has been said; false when it could not be spoken. */
    suspend fun say(text: String, lang: SpeechLang): Boolean

    /** Listens for one answer: what was heard, or null on silence or a recognition error. */
    suspend fun listen(lang: SpeechLang): String?

    /** Speaks [text] without waiting for it. */
    fun announce(text: String, lang: SpeechLang)
}

/**
 * Asks aloud, then listens: the answer, or null when voice could not be used (the buttons still decide).
 * An answer not understood gets the question once more; a second one counts as [ConfirmAnswer.NO].
 */
suspend fun askAloud(voice: ConfirmVoice, lang: SpeechLang, prompt: String): ConfirmAnswer? {
    if (!voice.say(prompt, lang)) return null
    var answer = ConfirmAnswerParser.parse(voice.listen(lang), lang)
    if (answer == ConfirmAnswer.UNKNOWN) {
        if (!voice.say(ConfirmSpeech.repeat(lang), lang)) return null
        answer = ConfirmAnswerParser.parse(voice.listen(lang), lang)
    }
    return if (answer == ConfirmAnswer.UNKNOWN) ConfirmAnswer.NO else answer
}

/**
 * Adds a spoken path to every confirmation of [inner]: the card is shown as before and, while it waits, the
 * assistant reads the action out and listens for "yes", "no" or "stop". Whichever answers first decides; the
 * other is cancelled (a tap on the card silences the voice, a spoken answer removes the card).
 *
 * "Stop" refuses this step and calls [onStop], which ends the whole task. Nothing is spoken when [enabled] is
 * false (the user turned the assistant's voice off) or [ConfirmVoice.language] finds no way to talk.
 * [ask] and [handToUser] pass through unchanged.
 *
 * K20 (audit finding 12): while the phone is [locked] (or that cannot be told) nothing is read out or heard, so
 * nobody near a locked phone hears what is asked or answers it: only the card decides. A spoken "yes" never approves
 * what [ConfirmSpeech.buttonOnly] names (a payment, a security step, a deletion, a call, a text too long to read out
 * whole); there the voice reads the action and takes "no" or "stop", and "yes" waits for the button.
 */
class VoiceConfirmGate(
    private val inner: UserGate,
    private val voice: ConfirmVoice,
    private val enabled: suspend () -> Boolean,
    private val onStop: () -> Unit,
    private val locked: () -> Boolean = { false },
) : UserGate {
    private sealed interface First {
        data class Button(val allowed: Boolean) : First
        data class Voice(val answer: ConfirmAnswer?) : First
    }

    override suspend fun confirm(category: RiskCategory, summary: String): Boolean {
        val unlocked = runCatching { !locked() }.getOrDefault(false)
        val lang = if (unlocked && orNull { enabled() } == true) orNull { voice.language() } else null
        if (lang == null) return inner.confirm(category, summary)
        val buttonOnly = ConfirmSpeech.buttonOnly(category, summary)
        return coroutineScope {
            val button = async { inner.confirm(category, summary) }
            val spoken = async {
                // A failing speaker or microphone must not take the card down with it.
                orNull { askAloud(voice, lang, ConfirmSpeech.prompt(category, summary, lang)) }
            }
            val first = select<First> {
                button.onAwait { First.Button(it) }
                spoken.onAwait { First.Voice(it) }
            }
            when (first) {
                is First.Button -> {
                    spoken.cancel()
                    first.allowed
                }
                is First.Voice -> {
                    val answer = first.answer
                    when {
                        // Voice could not be used after all: the card still waits for a tap.
                        answer == null -> button.await()
                        // A spoken "yes" does not approve this one: the button still decides.
                        answer == ConfirmAnswer.YES && buttonOnly -> {
                            runCatching { voice.announce(ConfirmSpeech.buttonOnlyReply(lang), lang) }
                            button.await()
                        }
                        else -> {
                            button.cancel()
                            runCatching { voice.announce(ConfirmSpeech.outcome(answer, lang), lang) }
                            if (answer == ConfirmAnswer.STOP) onStop()
                            answer == ConfirmAnswer.YES
                        }
                    }
                }
            }
        }
    }

    /** A failed settings read or device check means no voice, never a failed confirmation. */
    private suspend fun <T> orNull(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun ask(question: String, options: List<String>): String = inner.ask(question, options)

    override suspend fun handToUser(reason: String) = inner.handToUser(reason)
}

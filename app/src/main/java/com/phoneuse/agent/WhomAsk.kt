package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.voice.AnswerPick

/**
 * GOLOS K96: «Нашёл несколько: Иван Петров, Иван Сидоров. Кому написать?» waits for its answer in the next message, with the
 * request it belongs to: «Петров», «второй», «на 45 67» finish it with no model, and the message's text is not said again.
 * Memory only, for [TTL_MS].
 */
internal object WhomAsk {
    /** One person of the question: [label] as it is said («Иван, номер на 45 67»). */
    class Choice(val label: String, val person: QuickPath.Person)

    sealed interface Answer {
        class Chosen(val intent: QuickIntent, val person: QuickPath.Person) : Answer

        /** «Отмена», «никому»: nothing is done. */
        data object Cancelled : Answer

        /** It could be several of them: [question] once more. */
        class Unclear(val question: String) : Answer
    }

    private class Pending(val intent: QuickIntent, val choices: List<Choice>, val question: String, val at: Long)

    @Volatile private var pending: Pending? = null

    /** The clock (tests set their own). */
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    fun ask(intent: QuickIntent, choices: List<Choice>, question: String) {
        pending = Pending(intent, choices, question, clock())
    }

    /** [message] as the answer, or null: no question waits, it is too old, or this is another request. */
    fun answer(message: String): Answer? {
        val p = pending ?: return null
        pending = null
        if (clock() - p.at > TTL_MS) return null
        // A whole request of its own («позвони маме») is not an answer; «стоп» is a refusal.
        if (QuickIntent.parse(message).let { it != null && it != QuickIntent.Stop }) return null
        return when (val a = pick(message, p.choices)) {
            is Pick.One -> Answer.Chosen(p.intent, a.choice.person)
            Pick.Cancel -> Answer.Cancelled
            Pick.Doubt -> Answer.Unclear(p.question).also { pending = Pending(p.intent, p.choices, p.question, clock()) }
            Pick.Other -> null
        }
    }

    sealed interface Pick {
        class One(val choice: Choice) : Pick
        data object Cancel : Pick
        data object Doubt : Pick
        data object Other : Pick
    }

    fun pick(said: String, choices: List<Choice>): Pick {
        // The end of a number: «45 67», «на 4567».
        val digits = said.filter(Char::isDigit)
        if (digits.length >= 2) {
            val by = choices.filter { c -> c.person.phones.any { it.filter(Char::isDigit).endsWith(digits) } }
            return by.singleOrNull()?.let { Pick.One(it) } ?: if (by.isEmpty()) Pick.Other else Pick.Doubt
        }
        val names = choices.map { it.label }
        return when (val a = AnswerPick.pick(said, names)) {
            is AnswerPick.Pick.Option -> choices.filter { it.label == a.text }.let { if (it.size == 1) Pick.One(it[0]) else Pick.Doubt }
            AnswerPick.Pick.Cancel -> Pick.Cancel
            AnswerPick.Pick.Doubt -> Pick.Doubt
            AnswerPick.Pick.Other -> if (said.lowercase().trim(' ', '.', '!') in NOBODY) Pick.Cancel else Pick.Other
        }
    }

    private val NOBODY = setOf("нет", "никому", "не надо", "отмена", "no", "nobody", "cancel")

    fun clear() {
        pending = null
    }

    val NOT_DONE: String get() = tr("OK, I did nothing.", "알겠어요. 아무것도 하지 않았어요.")

    const val TTL_MS = 120_000L
}

/**
 * GOLOS K96: the text this app itself put in a chat's message field and has not sent: after a «нет» on the card it is taken
 * back, and what a stopped run left is not taken for the user's draft. Memory only.
 */
internal object OwnText {
    private class Left(val pkg: String?, val chat: String?, val text: String)

    @Volatile private var left: Left? = null

    fun typed(pkg: String?, chat: String?, text: String) {
        left = Left(pkg, chat, text.trim())
    }

    /** Whether [draft] in [chat] is what was typed here, not a letter more. */
    fun isOurs(pkg: String?, chat: String?, draft: String): Boolean = left?.let { it.pkg == pkg && it.chat == chat && it.text == draft.trim() } == true

    fun clear() {
        left = null
    }
}

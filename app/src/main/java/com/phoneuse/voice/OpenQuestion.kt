package com.phoneuse.voice

import com.phoneuse.agent.intent.Fuzzy
import com.phoneuse.i18n.tr
import com.phoneuse.voice.conversation.ConversationWords
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/**
 * GOLOS K95: which of a question's options the user's words mean: by its place («первый», «номер два»), by its name (a
 * word of it, a slip or another ending is fine), or a refusal («отмена», «стоп»). In doubt never a guess: [Pick.Doubt]
 * is asked again. Pure.
 */
object AnswerPick {
    sealed interface Pick {
        /** [byOrder]: named by an ordinal («второй»), not by its words. */
        data class Option(val text: String, val byOrder: Boolean = false) : Pick

        data object Cancel : Pick

        /** It could be several of the options, or something close to one. */
        data object Doubt : Pick

        /** None of the options: perhaps an answer of the user's own. */
        data object Other : Pick
    }

    private fun words(s: String): List<String> = ConfirmAnswerParser.tokens(s)

    private val ORDER: Map<String, Int> = buildMap {
        listOf(
            "первый первая первое первую первого первому first uno primero primera 첫번째",
            "второй вторая второе вторую второго второму second segundo segunda 두번째",
            "третий третья третье третью третьего третьему third tercero tercera 세번째",
            "четвертый четвертая четвертое четвертую четвертого fourth cuarto cuarta 네번째",
            "пятый пятая пятое пятую пятого fifth",
            "шестой шестая шестое шестую шестого sixth",
        ).forEachIndexed { i, forms -> words(forms).forEach { put(it, i) } }
        words("последний последняя последнее последнюю последнего last último última 마지막").forEach { put(it, LAST) }
    }
    private val COUNT: Map<String, String> = buildMap {
        listOf("один одна одно одну раз one", "два две two", "три three", "четыре four", "пять five", "шесть six")
            .forEachIndexed { i, forms -> words(forms).forEach { put(it, (i + 1).toString()) } }
    }

    /** Words around an answer that change nothing in it. */
    private val AROUND = words(
        "пожалуйста давай ну вот это эту этот тот ту та самый самая номер вариант пункт под на я хочу выбираю выбери пусть будет " +
            "люцирион луцирион lucirion the one number option please",
    ).toSet()
    private val NOT = words("не нет ни no not dont never 아니 아니요").toSet()
    private val REFUSALS = listOf("не надо", "не нужно", "никакой", "никого", "ни один", "ни одного", "ничего не надо", "nevermind", "never mind").map(::words)
    private val PLAIN_NO = listOf("нет", "no", "아니요").map(::words)
    private val HOW_MANY = Regex("сколько|количеств|во сколько|како[ей] (?:число|время|номер|час)|how (?:many|much)|what (?:time|number)|몇|얼마", RegexOption.IGNORE_CASE)

    private fun counted(tokens: List<String>) = tokens.map { COUNT[it] ?: it }

    fun pick(text: String, options: List<String>, question: String = ""): Pick {
        val shown = options.map { it.trim() }.filter { it.isNotEmpty() }
        val names = shown.map { counted(words(it)) }
        val whole = counted(words(text))
        if (whole.isEmpty()) return Pick.Doubt
        val said = whole.filter { it !in AROUND }.ifEmpty { whole }

        val same = names.indices.filter { names[it] == whole || names[it] == said }
        if (same.isNotEmpty()) {
            // «Петрова» is also «выбери Петрова» of «Петров».
            val other = said.size == 1 && names.indices.any { it !in same && names[it].any { w -> w.length >= 3 && said[0] != w && said[0].startsWith(w) } }
            return if (same.size == 1 && !other) Pick.Option(shown[same[0]]) else Pick.Doubt
        }
        val refused = said in REFUSALS || whole in REFUSALS
        if (refused || ConversationWords.stopsNow(text)) {
            shown.firstOrNull { ConversationWords.stopsNow(it) }?.let { return Pick.Option(it) }
            val no = names.indexOfFirst { it in PLAIN_NO }
            return if (refused && no >= 0) Pick.Option(shown[no]) else Pick.Cancel
        }
        val negated = whole.any { it in NOT }
        if (!negated && shown.isNotEmpty()) place(said, shown, names, question)?.let { return it }

        // «Не отправлять» and «отправлять» are never taken for each other.
        val scores = names.map { if (it.any { w -> w in NOT } == negated) score(said, it) else 0.0 }
        val best = scores.maxOrNull() ?: return Pick.Other
        if (best < DOUBT) return Pick.Other
        if (best < SURE || scores.count { it > best - MARGIN } > 1) return Pick.Doubt
        return Pick.Option(shown[scores.indexOf(best)])
    }

    /** Only these may go with an answer to a microphone nobody pressed ([exact]). */
    private val POLITE = words("пожалуйста давай выбираю выбери номер вариант пункт люцирион луцирион lucirion please number option").toSet()
    private val PLAIN_YES = listOf("да", "yes", "네", "예").map(::words)

    /**
     * K105: the same for a microphone the app opened by itself, which hears the room as well (a TV, a talk): the whole
     * phrase must be the answer: an option word for word, its number, «да» or «нет», a stop; [POLITE] words may go along.
     * Null for anything else: never a guess and never an answer of one's own words.
     */
    fun exact(text: String, options: List<String>, question: String = ""): Pick? {
        if (text.any { it == '?' || it == '？' }) return null
        val shown = options.map { it.trim() }.filter { it.isNotEmpty() }
        val names = shown.map { words(it) }
        val whole = words(text)
        val said = whole.filter { it !in POLITE }
        if (whole.isEmpty()) return null
        fun only(at: List<Int>): Pick? = at.singleOrNull()?.let { Pick.Option(shown[it]) }
        val same = names.indices.filter { names[it] == whole || names[it].isNotEmpty() && names[it] == said }
        if (same.isNotEmpty()) return only(same)
        if (ConversationWords.stopsNow(text)) return shown.firstOrNull { ConversationWords.stopsNow(it) }?.let { Pick.Option(it) } ?: Pick.Cancel
        for (plain in listOf(PLAIN_YES, PLAIN_NO)) {
            // «Да» for «Да, удалить», when only one option begins so.
            if (said in plain) return only(names.indices.filter { names[it].take(1) in plain })
        }
        // «Раз» is a count of the room's, not a number.
        if (said.size != 1 || said[0] == "раз") return null
        return place(counted(said), shown, names.map(::counted), question) as? Pick.Option
    }

    private fun place(said: List<String>, shown: List<String>, names: List<List<String>>, question: String): Pick? {
        val orders = said.filter { it in ORDER }
        if (orders.isNotEmpty() && names.none { n -> n.any { it in ORDER } }) {
            if (orders.size > 1) return Pick.Doubt
            val at = ORDER.getValue(orders[0]).let { if (it == LAST) shown.lastIndex else it }
            val rest = said - orders[0]
            // «Второй Иван»: the other words must be that option's own.
            if (at !in shown.indices || rest.isNotEmpty() && score(rest, names[at]) < SURE) return Pick.Doubt
            return Pick.Option(shown[at], byOrder = true)
        }
        val n = said.singleOrNull()?.toIntOrNull() ?: return null
        if (HOW_MANY.containsMatchIn(question) || names.any { o -> o.any { w -> w.any(Char::isDigit) } }) return null
        return if (n - 1 in shown.indices) Pick.Option(shown[n - 1]) else Pick.Doubt
    }

    /** How surely [said] names [option]: every word said is in it, or the whole of it is in what was said. */
    private fun score(said: List<String>, option: List<String>): Double {
        if (option.isEmpty()) return 0.0
        fun all(of: List<String>, within: List<String>) = of.minOf { a -> within.maxOf { b -> word(a, b) } }
        val part = all(said, option)
        val whole = if (said.size <= option.size + EXTRA) all(option, said) else 0.0
        return maxOf(part, whole)
    }

    private fun word(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.any(Char::isDigit) || b.any(Char::isDigit) || a.length < 3 || b.length < 3) return 0.0
        if (Fuzzy.stem(a) == Fuzzy.stem(b)) return 0.95
        val near = Fuzzy.similarity(a, b)
        // «Марина» is not a slip of «Карина».
        return if (a[0] == b[0]) near else minOf(near, SURE - 0.05)
    }

    private const val LAST = -1
    private const val EXTRA = 3
    private const val SURE = 0.8
    private const val DOUBT = 0.7
    private const val MARGIN = 0.1
}

/**
 * GOLOS K95: the question a running task has put on its card («Какой Иван?»), so that words said to any microphone are its
 * answer: in the conversation, on the home screen, from the side button and the headset. Only a choice is ever here: a
 * confirmation (a send, a call, a payment, a deletion) never is, so nothing said here can approve one. On a locked phone
 * the card alone decides (K20).
 */
object OpenQuestion {
    enum class Said {
        /** No question waits for a voice: the words mean what they always did. */
        NONE,

        /** The task has its answer. */
        ANSWERED,

        /** «Отмена», «стоп»: the caller stops the task. */
        CANCEL,

        /** Not clear which option: [again] is to be said. */
        UNCLEAR,
    }

    private class Asked(val question: String, val options: List<String>, val locked: () -> Boolean) {
        val answer = CompletableDeferred<String>()
        var others = 0
        val waits: Boolean get() = !answer.isCompleted && !(runCatching(locked).getOrDefault(true))
    }

    @Volatile private var asked: Asked? = null

    val open: Boolean get() = asked?.waits == true

    /** The user said [text]. */
    @Synchronized
    fun say(text: String): Said {
        val a = asked?.takeIf { it.waits } ?: return Said.NONE
        if (text.isBlank()) return Said.UNCLEAR
        return when (val p = AnswerPick.pick(text, a.options, a.question)) {
            is AnswerPick.Pick.Option -> give(a, p.text)
            AnswerPick.Pick.Cancel -> Said.CANCEL
            AnswerPick.Pick.Doubt -> Said.UNCLEAR
            AnswerPick.Pick.Other -> {
                // Nothing real to choose from («что поставить?»): the words are the answer. Else once more, then as said.
                val choices = a.options.count { it.isNotBlank() && !ConversationWords.stopsNow(it) }
                if (choices <= 1 || ++a.others > 1) give(a, text.trim()) else Said.UNCLEAR
            }
        }
    }

    /** K105: [text] came through a microphone the app opened by itself: only [AnswerPick.exact] counts, all else is [Said.UNCLEAR]. */
    @Synchronized
    fun sayUnasked(text: String): Said {
        val a = asked?.takeIf { it.waits } ?: return Said.NONE
        return when (val p = AnswerPick.exact(text, a.options, a.question)) {
            is AnswerPick.Pick.Option -> give(a, p.text)
            AnswerPick.Pick.Cancel -> Said.CANCEL
            else -> Said.UNCLEAR
        }
    }

    /** K105: the microphone has closed, the question has not: how to answer it. */
    val WAITS: String
        get() = tr(
            "The question is still waiting. Touch the microphone and say the answer, or choose it on the screen.",
            "질문이 아직 기다리고 있어요. 마이크를 누르고 답을 말하거나 화면에서 골라 주세요.",
        )

    /** K105: [WAITS] after words that were no answer. */
    val NOT_AN_ANSWER: String get() = tr("I did not catch an answer.", "답을 알아듣지 못했어요.") + " " + WAITS

    private fun give(a: Asked, text: String): Said = if (a.answer.complete(text)) Said.ANSWERED else Said.NONE

    /** What is said after [Said.UNCLEAR]. */
    fun again(): String {
        val list = asked?.options.orEmpty().filter { it.isNotBlank() }.mapIndexed { i, o -> "${i + 1} — $o" }.joinToString(", ")
        return if (list.isEmpty()) {
            tr("I did not understand. Say it again.", "이해하지 못했어요. 다시 말해 주세요.")
        } else {
            tr("I did not understand which one. Say the number or the name: $list.", "어느 것인지 모르겠어요. 번호나 이름을 말해 주세요: $list.")
        }
    }

    /**
     * Shows [card] and waits for its answer or for one said aloud, whichever comes first. A typed «второй» is the second
     * option too, and a typed «стоп» calls [onCancel], as it does for a running task.
     */
    suspend fun ask(
        question: String,
        options: List<String>,
        locked: () -> Boolean = { false },
        onCancel: () -> Unit = {},
        card: suspend () -> String,
    ): String = coroutineScope {
        val mine = Asked(question, options, locked)
        asked = mine
        val shown = async { card() }
        try {
            select<String> {
                mine.answer.onAwait { it }
                shown.onAwait { typed ->
                    when (val p = AnswerPick.pick(typed, options, question)) {
                        is AnswerPick.Pick.Option -> if (p.byOrder) p.text else typed
                        AnswerPick.Pick.Cancel -> typed.also { if (ConversationWords.stopsNow(it)) onCancel() }
                        else -> typed
                    }
                }
            }
        } finally {
            shown.cancel()
            if (asked === mine) asked = null
        }
    }
}

/**
 * GOLOS K95: what the user's words mean to the task that is running, asked by every way in (the side button, the headset,
 * the home screen, a notification's reply) before «Уже выполняется»: an answer to its question, or a stop.
 */
object TaskWords {
    sealed interface Taken {
        data object Answered : Taken

        data object Stopped : Taken

        /** The question is asked again with [say]. */
        data class Unclear(val say: String) : Taken
    }

    /** Null: the words are not for the running task. [stop] is called for a stop phrase only. */
    fun take(text: String, running: Boolean, stop: () -> Unit): Taken? = when (OpenQuestion.say(text)) {
        OpenQuestion.Said.ANSWERED -> Taken.Answered
        OpenQuestion.Said.UNCLEAR -> Taken.Unclear(OpenQuestion.again())
        OpenQuestion.Said.CANCEL -> stopped(stop)
        OpenQuestion.Said.NONE -> if (running && ConversationWords.stopsNow(text)) stopped(stop) else null
    }

    private fun stopped(stop: () -> Unit): Taken {
        stop()
        return Taken.Stopped
    }

    val STOPPED: String get() = tr("Stopped.", "멈췄어요.")
}

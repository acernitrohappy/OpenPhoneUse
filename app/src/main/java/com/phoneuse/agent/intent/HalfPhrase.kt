package com.phoneuse.agent.intent

import com.phoneuse.i18n.tr

/**
 * GOLOS K75 «Недоговорённая фраза». From Dima's phone (0.6.21, «Только локальный голос», Sherpa): the recognizer gave
 * «открой пожалуйста мой инстаграм копия и поставь» (he said «…и поставь лайки», the tail was cut), the like skill (K70)
 * had no object, the phrase went to the model, and the model tapped about ten times at random («5111 репостов»).
 *
 * A phrase that ends with an action verb and nothing after it in its part («…и поставь», «напиши», «открой инсту и
 * сделай») or with a hanging conjunction or preposition («…и», «…в», «…на», «…что») is not given to anyone: a short
 * question is asked first («Не расслышал до конца: «…и поставь» — что поставить?»), and the answer is joined to the phrase
 * ([join]), which then goes its usual way as one («…и поставь» + «лайки» → «…и поставь лайки»). A call without a name is
 * K71's own question («позвони» stays there). Pure, tested on the JVM.
 */
object HalfPhrase {
    /** What was cut: [tail] the last words as said («…и поставь»), [question] the question to ask. */
    data class Cut(val phrase: String, val tail: String, val question: String, val hint: String? = null)

    private val FILLERS = setOf(
        "пожалуйста", "плиз", "пожалуйста-ка", "ка", "ну", "давай", "ладно", "срочно", "быстро", "быстренько", "мне", "ещё", "еще",
        "please", "now", "just",
    )

    /** A conjunction or preposition that cannot end a request. */
    private val DANGLING = setOf(
        "и", "а", "но", "или", "либо", "в", "во", "на", "с", "со", "к", "ко", "по", "для", "что", "чтобы", "про", "о", "об", "обо",
        "у", "из", "от", "до", "за", "под", "над", "через", "без", "около", "потом", "затем",
        "and", "or", "to", "in", "on", "with", "for", "the", "a", "an", "that", "of", "into", "at", "about", "then",
    )

    /** Where a request's parts meet: the last part is the one checked for a verb without an object. */
    private val JOINS = setOf("и", "а", "потом", "затем", "and", "then")

    /** Action verbs that need an object (a call is K71's: «позвони» asks «кому?» there). */
    private enum class Verb(val words: Set<String>) {
        PUT(setOf("поставь", "поставьте", "ставь", "put", "set")),
        WRITE(setOf("напиши", "напишите", "write", "type")),
        SEND(setOf("отправь", "отправьте", "пошли", "скинь", "скиньте", "send")),
        REPLY(setOf("ответь", "ответьте", "reply", "answer")),
        FIND(setOf("найди", "найдите", "поищи", "поищите", "find", "search")),
        TURN_ON(setOf("включи", "включите")),
        DO(setOf("сделай", "сделайте", "do", "make")),
        OPEN(setOf("открой", "откройте", "запусти", "запустите", "open", "launch")),
        FORWARD(setOf("перешли", "перешлите", "forward")),
        LIKE(setOf("лайкни", "лайкните", "like")),
        ;

        /** A likely rest of the phrase for the answer's button, or null. */
        fun hint(): String? = when (this) {
            PUT -> tr("likes", "좋아요")
            LIKE -> tr("5 posts", "게시물 5개")
            else -> null
        }

        fun question(): String = when (this) {
            PUT -> tr("what should I put?", "무엇을 할까요?")
            WRITE -> tr("what should I write?", "무엇을 쓸까요?")
            SEND -> tr("what should I send?", "무엇을 보낼까요?")
            REPLY -> tr("whom should I reply to, and what?", "누구에게 뭐라고 답할까요?")
            FIND -> tr("what should I find?", "무엇을 찾을까요?")
            TURN_ON -> tr("what should I turn on?", "무엇을 켤까요?")
            DO -> tr("what should I do?", "무엇을 할까요?")
            OPEN -> tr("what should I open?", "무엇을 열까요?")
            FORWARD -> tr("what should I forward?", "무엇을 전달할까요?")
            LIKE -> tr("what should I like?", "무엇에 좋아요를 누를까요?")
        }
    }

    /** Verbs that, after a search in the same phrase, act on what was found. */
    private val AFTER_FIND = setOf(Verb.PUT, Verb.TURN_ON, Verb.OPEN, Verb.LIKE, Verb.SEND, Verb.FORWARD)

    private fun verbOf(word: String): Verb? = Verb.entries.firstOrNull { word in it.words }

    private fun words(s: String): List<String> =
        s.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}-]+")).map { it.trim('-') }.filter { it.isNotEmpty() }

    /**
     * The cut in [message], or null when the phrase is whole (or is a question, or an ellipsis the user typed on
     * purpose). Only the end of the phrase is read: «фонарик включи», «будильник на семь поставь» are whole.
     */
    fun cut(message: String): Cut? {
        val raw = message.trim()
        if (raw.isEmpty() || raw.length > MAX_CHARS || raw.endsWith("?") || raw.endsWith("…") || raw.endsWith("...")) return null
        val all = words(raw)
        // The fillers at the end are not the end of the request («…и поставь пожалуйста»).
        var end = all.size
        while (end > 0 && all[end - 1] in FILLERS) end--
        val w = all.subList(0, end)
        if (w.isEmpty()) return null
        val last = w.last()
        // K93: «напомни сделать уроки» (when?), «напиши маме» (what?).
        if (com.phoneuse.agent.QuickParser.remindWhen(Spoken.core(raw))) return Cut(raw, tail(w, 4), tr("when should I remind you?", "언제 알려 드릴까요?"))
        if (com.phoneuse.agent.QuickParser.messageTo(raw) && com.phoneuse.agent.QuickParser.message(raw) == null) return Cut(raw, w.joinToString(" "), Verb.WRITE.question())
        if (w.size == 2 && verbOf(w[0]) in setOf(Verb.WRITE, Verb.SEND) && w[1] in setOf("сообщение", "смс", "письмо")) return Cut(raw, w.joinToString(" "), tr("to whom, and what?", "누구에게, 뭐라고 할까요?"))
        clockless(w)?.let { return Cut(raw, w.joinToString(" ").takeLast(60), it) }
        if (w.size >= 2 && last in DANGLING) return Cut(raw, tail(w, 1), tr("please say the rest.", "나머지를 말해 주세요."))
        val verb = verbOf(last) ?: return null
        // The last part of the request: after the last «и/потом», without its fillers.
        val from = w.indexOfLast { it in JOINS }.let { if (it < 0) 0 else it + 1 }
        val part = w.subList(from, w.size).filter { it !in FILLERS }
        if (part.size != 1) return null
        // «найди в ютубе кофе и включи», «найди песню и поставь»: «it», the thing just found (K71's play).
        if (verb in AFTER_FIND && w.subList(0, from).any { verbOf(it) == Verb.FIND }) return null
        // «открой» alone at the start of a one-word phrase is asked too; «и открой» after an app is as well.
        return Cut(raw, tail(w, if (from > 0) 2 else 1), verb.question(), verb.hint())
    }

    /** GOLOS K93: «поставь будильник», «заведи таймер» with no time: the question for it. */
    private fun clockless(w: List<String>): String? {
        val said = w.filter { it !in FILLERS && it != "новый" && it != "меня" }
        if (said.size !in 1..2 || said.size == 2 && said[0] !in SET_CLOCK) return null
        return when (said.last()) {
            "будильник" -> if (said.size == 2) tr("for what time?", "몇 시로 할까요?") else null
            "таймер" -> if (said.size == 2) tr("for how long?", "얼마 동안 할까요?") else null
            "разбуди", "разбудите" -> tr("at what time?", "몇 시에 할까요?")
            else -> null
        }
    }

    private val SET_CLOCK = setOf("поставь", "поставьте", "ставь", "заведи", "заведите", "установи", "включи", "запусти", "сделай", "добавь")

    /** The words the user sees in the question: «…и поставь» (the last [n] words; «…» when there were more). */
    private fun tail(w: List<String>, n: Int): String {
        val shown = w.takeLast(minOf(n, w.size)).joinToString(" ")
        return if (w.size > n) "…$shown" else shown
    }

    /** The question said and shown: «Не расслышал до конца: «…и поставь» — что поставить?». */
    fun question(cut: Cut): String = tr("I did not catch the end: «${cut.tail}» — ${cut.question}", "끝까지 듣지 못했어요: «${cut.tail}» — ${cut.question}")

    /** The answer's buttons: a likely rest of the phrase where there is one («лайки» for «поставь»), and «Отмена». */
    fun options(cut: Cut): List<String> = listOfNotNull(cut.hint, tr("Cancel", "취소"))

    /** «Отмена», «нет», «не надо» (or nothing said): nothing is done. */
    fun cancels(answer: String): Boolean {
        val t = words(answer).joinToString(" ")
        return t.isEmpty() || t in CANCEL || t == words(tr("Cancel", "취소")).joinToString(" ")
    }

    private val CANCEL = setOf("отмена", "отмени", "нет", "не надо", "не нужно", "неа", "стоп", "забудь", "ничего", "cancel", "no", "stop", "nothing")

    /**
     * The phrase with [answer] joined: «…и поставь» + «лайки» → «…и поставь лайки». An answer that repeats the verb
     * («поставь лайки») replaces it; an answer that is a whole request of its own («открой инстаграм и поставь лайки»)
     * is taken as it is.
     */
    fun join(cut: Cut, answer: String): String {
        val a = answer.trim().trimEnd('.', '!')
        val head = cut.phrase.trim().trimEnd('.', '!', ',')
        val aw = words(a)
        if (aw.isEmpty()) return head
        val hw = words(head)
        // «напомни сделать уроки» + «семь вечера» → «напомни сделать уроки в семь вечера».
        if (com.phoneuse.agent.QuickParser.remindWhen(head)) return if (aw.first() in setOf("в", "во", "через", "завтра", "сегодня", "на", "к")) "$head $a" else "$head в $a"
        // «поставь будильник» + «семь утра» → «поставь будильник на семь утра».
        if (clockless(hw) != null) return if (aw.first() in setOf("на", "в", "к", "через")) "$head $a" else "$head на $a"
        // A whole request of its own: it starts with an opening verb and names more than the missing part.
        if (aw.size >= 3 && verbOf(aw.first()) == Verb.OPEN) return a
        // The answer repeats the dangling verb or word: the phrase without it, then the answer.
        var end = hw.size
        while (end > 0 && hw[end - 1] in FILLERS) end--
        val lastWord = hw.getOrNull(end - 1)
        if (lastWord != null && (lastWord == aw.first() || verbOf(lastWord) != null && verbOf(lastWord) == verbOf(aw.first()))) {
            val cutAt = lastIndexOfWord(head, lastWord)
            if (cutAt > 0) return head.substring(0, cutAt).trimEnd() + " " + a
        }
        return "$head $a"
    }

    /** Where the last whole word [word] starts in [text] (any case), or -1. */
    private fun lastIndexOfWord(text: String, word: String): Int {
        val t = text.lowercase().replace('ё', 'е')
        var i = t.lastIndexOf(word)
        while (i >= 0) {
            val before = i == 0 || !t[i - 1].isLetterOrDigit()
            val after = i + word.length >= t.length || !t[i + word.length].isLetterOrDigit()
            if (before && after) return i
            i = t.lastIndexOf(word, i - 1)
        }
        return -1
    }

    // ---- the question across two messages (when the run cannot wait on the user: no ask_user) -------------------------

    private class Pending(val cut: Cut, val at: Long)

    @Volatile
    private var pending: Pending? = null

    /** The clock (tests set their own). */
    @Volatile
    var clock: () -> Long = { System.currentTimeMillis() }

    /** Keeps [cut] for the next message ([answer]). */
    fun ask(cut: Cut) {
        pending = Pending(cut, clock())
    }

    /** The next message, read as the answer to the question asked last. */
    sealed interface Answer {
        /** The phrase with the answer joined ([join]). */
        data class Joined(val phrase: String) : Answer

        /** «Отмена», «нет»: nothing is done. */
        data object Cancelled : Answer
    }

    /**
     * [message] as the answer to the question asked last, or null (no question waiting, or too old: the message goes
     * its usual way). The question is forgotten either way.
     */
    fun answer(message: String): Answer? {
        val p = pending ?: return null
        pending = null
        if (clock() - p.at > TTL_MS) return null
        return if (cancels(message)) Answer.Cancelled else Answer.Joined(join(p.cut, message))
    }

    /** Forgets the question (tests). */
    fun clear() {
        pending = null
    }

    val NOT_DONE: String get() = tr("OK, I did nothing. Say the whole phrase again when you are ready.", "알겠어요, 아무것도 하지 않았어요. 준비되면 문장 전체를 다시 말해 주세요.")

    const val TTL_MS = 60_000L
    private const val MAX_CHARS = 300
}

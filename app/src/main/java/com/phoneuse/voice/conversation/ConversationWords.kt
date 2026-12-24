package com.phoneuse.voice.conversation

import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.PathPhrases
import com.phoneuse.voice.ConfirmAnswerParser

/** The answer to «A task is still running: finish it first, cancel it for the new one, or add this to it?». */
enum class NewTaskChoice {
    /** Stop the running task and start the new one. */
    CANCEL,

    /** Let the running task finish (its answer is heard), then start the new one. */
    FINISH,

    /** Give the new words to the running task (the K46 instruction queue). */
    ADD,

    /** Forget the new words; the running task goes on. */
    NEVERMIND,

    /** Stop the running task and forget the new words too. */
    STOP,

    /** Not understood, or nothing heard. */
    UNKNOWN,
}

/**
 * GOLOS K66: what the user's words mean to the conversation itself, before they go to the agent. Only short phrases
 * made of these words count ("спасибо, всё", "стоп", "хватит"), so a task that merely contains one ("останови
 * таймер", "напиши «всё в порядке»") still goes to the agent. Russian, Ukrainian, Bulgarian, Spanish, English and
 * Korean; case, accents and punctuation are ignored ([ConfirmAnswerParser.tokens]). Pure.
 */
object ConversationWords {
    /** A phrase longer than this is a task, never a command to the conversation. */
    const val MAX_WORDS = 6

    /** GOLOS K93: «замолчи», «тихо», «остановись»: they silence the voice and stop the task wherever they are said. */
    private val SILENCE = words(
        "замолчи", "замолкни", "заткнись", "помолчи", "молчи", "тихо", "остановись", "останавливайся", "прекрати", "перестань", "отстань", "стой",
        "quiet", "silence",
    )

    /** Words that end the conversation when the whole phrase is made of them (with [FILLERS]). */
    private val END = words(
        // ru
        "хватит", "стоп", "всё", "спасибо", "пока", "отбой", "достаточно", "закончили", "конец", "свободен", "закончим", "прощай",
        // uk
        "досить", "дякую", "все", "бувай", "кінець",
        // bg
        "стига", "благодаря", "чао", "край",
        // es
        "basta", "gracias", "adiós", "listo",
        // en
        "stop", "enough", "thanks", "thank", "bye", "goodbye", "done", "thats", "all",
        // ko
        "그만", "고마워", "고마워요", "됐어", "됐어요", "끝", "끝내자", "감사합니다",
    )

    /** Words that stop a running task when the whole phrase is made of them (with [END] and [FILLERS]). */
    private val STOP_TASK = words(
        // ru
        "стоп", "отмена", "отмени", "отменить", "хватит", "прекрати", "остановись", "останови", "стой",
        // uk
        "стій", "скасуй", "зупинись", "зупини",
        // bg
        "спри", "откажи",
        // es
        "para", "detente", "cancela",
        // en
        "stop", "cancel", "halt", "abort",
        // ko
        "그만", "멈춰", "취소", "중지",
    )

    /** Words that may go with the others without changing what the phrase means. */
    private val FILLERS = words(
        "ну", "пожалуйста", "голос", "golos", "люцирион", "луцирион", "лусирион", "lucirion", "слушай", "говорить", "читать", "болтать", "сейчас", "войс", "voice", "на", "сегодня", "этом", "это", "ок", "окей", "ладно", "хорошо",
        "большое", "тебе", "вам", "уже", "же", "всё", "все", "так", "просто", "давай",
        "ok", "okay", "you", "it", "for", "now", "that", "is", "very", "much", "please", "for", "today",
        "por", "hoy", "es", "todo", "muchas", "vale", "ya",
        "дуже", "на", "днес", "това", "е", "много",
        "이제", "오늘은", "여기까지",
    )

    private val CANCEL = words(
        "отмени", "отменить", "отмена", "отменяй", "новое", "новую", "новая", "замени", "вместо", "брось",
        "скасуй", "скасувати", "нове", "нову",
        "откажи", "отмени", "новата",
        "cancela", "cancelar", "nueva", "nuevo",
        "cancel", "new", "replace", "instead", "drop",
        "취소", "새", "새로",
    )

    private val ADD = words(
        "добавь", "добавить", "добавляй", "дополни", "дополнить", "вместе", "тоже", "также",
        "додай", "додати",
        "добави",
        "añade", "agrega", "añadir", "también",
        "add", "also", "both", "include",
        "추가", "추가해", "같이",
    )

    private val FINISH = words(
        "закончи", "закончить", "заканчивай", "доделай", "сначала", "потом", "после", "дождись", "очередь", "подожди",
        "закінчи", "спочатку", "потім",
        "завърши", "първо", "после",
        "termina", "terminar", "primero", "después", "luego", "espera",
        "finish", "first", "later", "after", "wait", "queue",
        "끝내", "먼저", "나중에", "다음에",
    )

    private val NEVERMIND = words(
        "ничего", "забудь", "неважно", "ненадо", "проехали",
        "нічого", "забудь",
        "нищо", "забрави",
        "nada", "olvídalo", "olvida",
        "nothing", "nevermind", "forget",
        "아니야", "됐어", "괜찮아",
    )

    private val NEVERMIND_PAIRS = listOf(listOf("не", "надо"), listOf("never", "mind"), listOf("не", "нужно"))

    /** «Хватит», «спасибо, всё», «на сегодня всё», "that's all, thanks": the conversation ends. */
    fun endsConversation(said: String?): Boolean {
        // «сто стоп», «э… хватит»: the word that was meant.
        val text = said?.let { com.phoneuse.agent.intent.Utterance.word(it) }
        // K93: while a path is being shown («смотри и запомни»), «всё» and «хватит» end the recording, not the conversation.
        if (text != null && PathDemo.open && PathPhrases.parse(text, recording = true) == PathPhrases.Ask.Finish) return false
        // K95: «тихо», «стой» while it is recorded: the recording is answered about, not left running behind «пока».
        if (PathDemo.recording && onlyOf(text, SILENCE)) return false
        return onlyOf(text, END + SILENCE) || goodbye(text)
    }

    /** «До свидания», «до встречи», «спокойной ночи»: two words that say one thing. */
    private fun goodbye(text: String?): Boolean {
        val said = ConfirmAnswerParser.tokens(text ?: return false).filter { it !in FILLERS && it !in END }
        return said in GOODBYES
    }

    private val GOODBYES = listOf("до свидания", "до свиданья", "до встречи", "до завтра", "спокойной ночи").map { ConfirmAnswerParser.tokens(it) }

    /** K93: a plain order to stop now («стоп», «замолчи», «хватит»), typed or said to a running task: never an instruction for it. */
    fun stopsNow(text: String?): Boolean = onlyOf(text?.let { com.phoneuse.agent.intent.Utterance.word(it) }, STOP_TASK + SILENCE)

    /** «Стоп», «отмена», «хватит», «подожди»: the running task stops. An ending phrase stops it too. */
    fun stopsTask(text: String?): Boolean = onlyOf(text?.let { com.phoneuse.agent.intent.Utterance.word(it) }, STOP_TASK + END + SILENCE)

    /** The answer to the question about a new task while one runs. */
    fun choice(text: String?): NewTaskChoice {
        val tokens = withoutNegated(ConfirmAnswerParser.tokens(text ?: return NewTaskChoice.UNKNOWN))
        if (tokens.isEmpty()) return NewTaskChoice.UNKNOWN
        val pairs = tokens.zipWithNext().map { listOf(it.first, it.second) }
        return when {
            tokens.any { it in NEVERMIND } || pairs.any { it in NEVERMIND_PAIRS } -> NewTaskChoice.NEVERMIND
            tokens.any { it in CANCEL } -> NewTaskChoice.CANCEL
            tokens.any { it in ADD } -> NewTaskChoice.ADD
            tokens.any { it in FINISH } -> NewTaskChoice.FINISH
            stopsTask(text) -> NewTaskChoice.STOP
            else -> NewTaskChoice.UNKNOWN
        }
    }

    private val NOT = words("не", "ни", "dont", "not", "never")
    private val NEED = words("надо", "нужно", "стоит", "хочу", "треба", "трябва")
    private val SPANISH = words("cancela", "cancelar", "añade", "agrega", "añadir", "termina", "terminar", "olvida", "olvídalo")

    /** K95: «не отменяй», «не надо отменять», «не забудь»: the refused word goes with its «не» and orders nothing. */
    private fun withoutNegated(tokens: List<String>): List<String> {
        val orders = CANCEL + ADD + FINISH + NEVERMIND + CANCEL_FORMS
        val drop = HashSet<Int>()
        for ((i, w) in tokens.withIndex()) {
            val at = when {
                w in NOT -> if (tokens.getOrNull(i + 1) in NEED) i + 2 else i + 1
                w == "no" && tokens.getOrNull(i + 1) in SPANISH -> i + 1
                else -> continue
            }
            if (tokens.getOrNull(at) in orders) drop += i..at
        }
        // «Ничего не отменяй»: its «ничего» is not «забудь».
        return tokens.filterIndexed { i, w -> i !in drop && !(drop.isNotEmpty() && w == "ничего") }
    }

    private val CANCEL_FORMS = words("отменять", "отменяйте", "заменяй", "заменять", "бросай", "бросать", "добавлять", "заканчивать", "забывай")

    /** At most [MAX_WORDS] words, every one in [set] or [FILLERS], and at least one in [set]. */
    private fun onlyOf(text: String?, set: Set<String>): Boolean {
        val tokens = ConfirmAnswerParser.tokens(text ?: return false)
        if (tokens.isEmpty() || tokens.size > MAX_WORDS) return false
        return tokens.any { it in set } && tokens.all { it in set || it in FILLERS }
    }

    private fun words(vararg w: String): Set<String> = w.flatMap { ConfirmAnswerParser.tokens(it) }.toSet()
}

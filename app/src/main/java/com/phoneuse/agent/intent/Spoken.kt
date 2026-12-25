package com.phoneuse.agent.intent

import com.phoneuse.agent.QuickParser
import com.phoneuse.agent.skills.KinNames

/**
 * GOLOS K93: the one cleaning of a spoken phrase for every reader of the user's words (the quick commands, the screen
 * commands, the skills, the paths, the journal). People say «Люцирион, ну слушай, открой …, пожалуйста»: the address and
 * the fillers at the start and at the end are not the request. Only the edges are touched and the words keep their case;
 * what stands inside (a message's text, a search query) is never changed. A phrase made of fillers alone («давай»)
 * stays as it is: it may be an answer.
 */
object Spoken {
    private val O = setOf(RegexOption.IGNORE_CASE)
    private const val NAME = "(?:л[юу]цирион|лусирион|л[юу]церион|lucirion)(?:\\s+(?:войс|voice))?|голос|golos"
    private const val POLITE = "пожалуйста|пожалуйсто|пожалста|плиз|please|будь\\s+добр[аы]?|будьте\\s+добры|будь\\s+любез(?:ен|на)|" +
        "будьте\\s+любезны|если\\s+не\\s+трудно"

    /** What people call the one they talk to: beside a request, never in it. */
    private const val DEAR = "мил(?:ый|ая|енький|енькая)|дорог(?:ой|ая|уша)|родн(?:ой|ая|енький)|солнышко|дружок|дружище|голубчик|голубушка|братан|бро|чувак|красавчик|умница|зайка|хороший\\s+мой"
    private const val DEAR_FIRST = "$DEAR|йо|слышь|друг"

    /** K107: «привет, какой заряд батареи»: a greeting to the app before the request; «привет передай маме» is what to pass on. */
    private const val HELLO = "(?:привет(?:ик|ствую)?|здравствуй(?:те)?|добр(?:ый\\s+(?:день|вечер)|ое\\s+утро)|доброго\\s+(?:дня|вечера|утра|времени\\s+суток))(?!\\s+(?:от|всем|переда[а-я]*))"

    private val LEAD = Regex(
        "^[\\s,.!:;—–-]*(?:(?:эй|хей|hey)[\\s,]+)?(?:$NAME|$POLITE|$HELLO|эй|хей|hey|ну|а|так|вот|слушай(?:те)?|послушай(?:те)?|слышь|окей|ок|ok|okay|алло|" +
            "давай(?:те)?(?:-ка)?|быстр(?:о|енько)|$DEAR_FIRST)(?:[\\s,.!:;]+|\\s+[—–-]\\s+)(?=\\S)",
        O,
    )
    private val TAIL = Regex(
        "(?:[\\s,.!;]+)(?:$NAME|$POLITE|спасибо|thanks|thank\\s+you|давай(?:те)?|ну|блин|скорее|побыстрее|вообще|$DEAR|будь\\s+другом)[\\s,.!?;]*$",
        O,
    )
    private val TAIL_POLITE = Regex("(?:[\\s,.!;]+)(?:$POLITE)[\\s,.!?;]*$", O)

    // ---- K97: words said to another person ------------------------------------------------------------------------------

    private val BEFORE_NAME = setOf("эй", "хей", "ну", "а", "так", "вот", "слушай", "послушай", "слышь", "ой", "ага", "да", "алло", "пожалуйста", "окей", "ок", "милая", "милый", "дорогая", "дорогой")
    private val AFTER_NAME = setOf("ну", "ты", "вы", "пожалуйста", "давай", "давайте", "а", "же", "быстро", "скорее", "срочно", "милая", "милый", "дорогая", "дорогой", "слушай", "сейчас", "уже", ",")
    private val PEOPLE = setOf(
        "девушка", "женщина", "мужчина", "ребята", "дети", "ребенок", "коллега", "коллеги", "товарищ", "сосед", "соседка", "начальник", "шеф", "доктор", "врач", "водитель", "друзья", "подруга",
        "учитель", "учительница", "девочки", "девочка", "мальчики", "мальчик", "мужики", "любимый", "любимая", "бабуль", "дедуль", "мамуль", "папуль", "сынуль", "доч", "зая", "зай", "котик", "диктор",
    )
    private val NOT_CALLED = setOf("свет", "тем", "пол", "лев", "роз", "вер", "поля", "поле", "мил")

    /** Whether [word] is a person's name or a family word in the nominative («мама», «Лена»): who is spoken to, or who does it. */
    fun nominative(word: String): Boolean {
        val w = word.lowercase().replace('ё', 'е')
        return w !in NOT_CALLED && KinNames.person(w) && KinNames.alternates(w).any { it.lowercase().replace('ё', 'е') == w }
    }

    /** «Лен», «Вань», «мам»: the short form of a name that is only ever said to that person. */
    private fun calledShort(w: String): Boolean = w.length in 3..7 && w !in NOT_CALLED && !nominative(w) &&
        (w.last() !in "аеиоуыэюяь" && (nominative(w + "а") || nominative(w + "я")) || w.endsWith("ь") && nominative(w.dropLast(1) + "я"))

    /**
     * «Лена, ну ответь на звонок», «мам, положи трубку», «жена, убери уведомления»: an order said to somebody else in the room,
     * not to the phone. Every reader of the user's words leaves it alone. «Люцирион, …» is the phone's whatever follows.
     */
    fun toOther(message: String): Boolean {
        val w = message.lowercase().replace('ё', 'е').replace(",", " , ").split(Regex("\\s+")).map { it.trim('.', '!', '?', ':', ';', '«', '»', '-', '—', '…') }.filter { it.isNotEmpty() }
        var i = 0
        while (i < w.size && (w[i] in BEFORE_NAME || w[i] == ",")) i++
        val who = w.getOrNull(i) ?: return false
        val short = calledShort(who)
        if (!short && who !in PEOPLE && !nominative(who)) return false
        i++
        // «Марья Ивановна, …».
        if (w.getOrNull(i)?.let { nominative(it) || KinNames.patronymic(it) } == true) i++
        val comma = w.getOrNull(i) == ","
        while (i < w.size && w[i] in AFTER_NAME) i++
        val next = w.getOrNull(i)?.replace(Regex("-ка$"), "") ?: return false
        if (short || comma) return true
        return next in Utterance.ORDER || next == "не" || next.length > 4 && Regex("(?:ите|йте|ьте)$").containsMatchIn(next) || next in OTHER_ORDERS || w.drop(i).size <= 4 && w.last() in Utterance.ORDER
    }

    private val TENDER = Regex("^(?:(?:ну|а|эй|слушай)[\\s,]+)*(?:доченька|дочка|дочь|внученька|внучка|сынок|сыночек|внучек)[\\s,]+(?=\\S)", O)

    /** «Доченька, …»: an old person may call the phone so; what follows, or null for any other address. */
    fun afterTender(message: String): String? = TENDER.find(message.trim())?.let { message.trim().substring(it.range.last + 1) }

    private val OTHER_ORDERS = setOf("возьми", "бери", "положи", "сними", "подними", "повесь", "брось", "удали", "сотри", "очисти", "сбрось", "отбей", "прими", "пиши", "звони", "ответь", "потише", "тише", "громче", "погромче", "вруби", "выруби")

    /** Whether [message] opens with a tender word («дорогая, …»): as likely said to somebody at home. */
    fun dear(message: String): Boolean = DEAR_AT.containsMatchIn(message.trim())

    private val DEAR_AT = Regex("^(?:(?:ну|а|эй|слушай)[\\s,]+)*(?:$DEAR)(?![а-яё])", O)

    /** [message] without the address and the fillers at its start; the rest exactly as said (for a text, a query). */
    fun lead(message: String): String {
        var t = message.trim()
        while (true) {
            val next = LEAD.replace(t, "").trim()
            if (next == t || next.isEmpty()) return t
            t = next
        }
    }

    /** [message] without the address and the fillers at both ends. Not for a phrase that carries a text or a query. */
    fun core(message: String): String = tail(lead(message), TAIL)

    /** [lead], and the polite words at the very end («…, пожалуйста») gone: for a search, whose query may end in «давай». */
    fun search(message: String): String = tail(lead(message), TAIL_POLITE)

    private fun tail(message: String, re: Regex): String {
        var t = message
        while (true) {
            val next = re.replace(t, "").trim()
            if (next == t || next.isEmpty()) return t
            t = next
        }
    }

    /**
     * A Russian verb in the past («отметил», «поставила», «сработал»): a story, never a command. «Или», «если» and the
     * commands «пришли», «пошли» are not.
     */
    fun past(word: String): Boolean = word.length >= 3 && word !in NOT_PAST && PAST.matches(word)

    private val PAST = Regex("^[а-я]*(?:[аяиеыоу]л|[аяиеыоу]л[аои]|лся|лась|лось|лись|ше?л|[а-я]*шл[аои]|мог|могл[аои])$")
    private val NOT_PAST = setOf(
        "или", "если", "ли", "пришли", "пошли", "вышли", "дела", "сила", "школа", "стол", "зал", "вокзал", "михаил", "павел", "данила",
        "канал", "журнал", "сериал", "кафель", "начало", "одеяло", "зеркало", "видеозал", "мала", "мало", "было", "была",
        "материал", "терминал", "филиал", "футбол", "протокол", "пол", "шкала", "скала", "пила", "мыло", "сало", "тело", "дело", "село",
        "оли", "гали", "коли", "толи", "юли", "отдела", "отдел", "раздела", "раздел", "узел", "отели", "недели", "модели", "мели", "цели", 
    )
    private val ASKS = setOf("почему", "зачем", "отчего", "надо ли", "разве", "неужели")

    /** K100: «муж говорит поставь таймер»: somebody else's words, whoever it is. */
    private val SAYS = setOf(
        "говорит", "говорят", "просит", "просят", "велит", "велят", "кричит", "кричат", "требует", "требуют", "приказывает", "командует", "советует", "советуют", "предлагает", "твердит", "повторяет", "спрашивает", "шепчет",
        "уговаривает", "умоляет", "напоминает", "пишет", "пишут", "отвечает", "объясняет",
    )
    private val TOLD_BEFORE = setOf("было", "была", "был", "были")

    /** Whether [words] (lower case, ё as е) tell or wonder about something done instead of asking to do it. */
    fun told(words: List<String>): Boolean =
        words.any { past(it) || it in ASKS || it in TOLD_BEFORE || it in SAYS } || words.zipWithNext().any { (a, b) -> b == "ли" && a in setOf("надо", "нужно", "стоит", "можно") }
}

/**
 * GOLOS K93: whether the words ask to set an alarm or a timer now. «Поставь будильник на семь», «будильник на семь» do;
 * «я вчера поставил будильник на семь», «у меня будильник в шесть», «зачем мне будильник на пять», «перенеси будильник с
 * семи на восемь» do not: a wrong alarm is worse than a request not understood.
 */
object ClockWords {
    private const val B = "(?<![а-яёa-z0-9])"
    private const val E = "(?![а-яёa-z0-9])"
    private val SET = Regex(
        "$B(?:по)?став(?:ь|ьте|ить|им)$E|$B(?:заведи|заводи|установи|включи|запусти|сделай|создай|добавь|назначь|засеки|отсчитай|разбуди|буди|подними|вруби)(?:те)?$E|" +
            "$B(?:завести|установить|включить|запустить|сделать|создать|засечь|разбудить|поднять)$E|$B(?:set|start|wake|put|make|create|give|need)$E",
    )
    private val CHANGE = Regex(
        "$B(?:перенеси|перенести|передвинь|сдвинь|подвинь|измени|изменить|поменяй|переставь|смени|отложи|продли|перезапусти|сними|убери|" +
            "move|change|reschedule|snooze)(?:те)?$E",
    )
    private val ASK = Regex("$B(?:почему|зачем|отчего|когда|как|какой|какие|какая|кто|сколько|разве|что|где|если|спасибо|чей|ли|why|when|what|which|how|if)$E")

    /** The words a phrase that only names the alarm («будильник на семь утра») or the timer may hold. */
    private val NAMED = Regex(
        "^(?:будил(?:ьн|н)(?:и[кгч]|ек|ег|ичек)|та[ийе]?м[а-я]р|отсчет|подъем|alarm|timer|на|в|во|к|через|завтра|сегодня|утром|вечером|днем|ночью|" +
            "утра|вечера|дня|ночи|мне|без|четверти|четверть|с|половиной|полдень|полночь|пол[а-я]*|час[а-я]*|минут[а-я]*|мин|секунд[а-я]*|сек|" +
            "перв|втор|третьего|четвертого|пятого|шестого|седьмого|восьмого|девятого|десятого|одиннадцатого|двенадцатого|первого|второго|" +
            "ч|ровно|еще|один|новый|a|an|the|for|at|in|to|am|pm|tomorrow|my|minutes?|hours?|seconds?|half|and|o'clock|[\\d:]+|,)$",
    )

    /** [text]: the user's words (any case); true when they ask to set the alarm or the timer they name. */
    fun asked(text: String): Boolean {
        val whole = QuickParser.norm(Spoken.core(text))
        // «засеки минут пять, я макароны поставил»: the order is its own part, the story after the comma is not it.
        val order = whole.split(" , ").firstOrNull { SET.containsMatchIn(it) && CLOCK.containsMatchIn(it) }
        return order != null && order != whole && judge(order) && !ASK.containsMatchIn(whole.substringBefore(order)) || judge(whole)
    }

    private val CLOCK = Regex("$B(?:будильн|таймер|засек|разбуд|буди|подними|отсчит|alarm|timer|wake)[а-яa-z]*$E")

    private fun judge(t: String): Boolean {
        val words = t.split(' ').filter { it.isNotEmpty() }
        if (CHANGE.containsMatchIn(t) || Spoken.told(words)) return false
        // K100: «ежедневный будильник на семь»: the days it repeats on are not a story.
        com.phoneuse.agent.RepeatDays.take(t)?.let { (rest, _) -> return rest.isNotBlank() && judge(rest) }
        if (SET.containsMatchIn(t)) return !ASK.containsMatchIn(t)
        val plain = QuickParser.numbers(t.replace(Regex("$B(?:для|под)\\s+[а-я]+$E"), " ")).split(' ').filter { it.isNotEmpty() }
        return plain.all { NAMED.matches(it) }
    }
}

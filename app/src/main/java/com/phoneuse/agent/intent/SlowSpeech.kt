package com.phoneuse.agent.intent

import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.QuickParser
import com.phoneuse.agent.skills.KinNames
import com.phoneuse.digest.JournalQuick
import com.phoneuse.eyesfree.EyesFreeCommand

/**
 * GOLOS K100: slow and broken speech («на девять утра на девять поставь мне будильник», «мне это ну фонарик бы»): the pieces of
 * one request are all there, only repeated, mixed with words that mean nothing and said in any order. [forms] takes those words
 * and the repeats out and puts the pieces in the order the rules know: the order or the question first, the time last.
 *
 * Nothing here decides what is wanted. Every word that is not in the short lists below stays in the phrase, the rules read a
 * phrase only as a whole, and so a story, a refusal or somebody else's words stay unread. The user's own text (a message, a
 * note, a reminder) never comes here; [text] takes only the voice's stumbling out of it.
 */
internal object SlowSpeech {
    /** Words that never change what a request asks for. */
    private val EMPTY = setOf("ну", "вот", "так", "там", "тут", "же", "уже", "пожалуйста", "просто", "давай", "сейчас", "теперь", "это", "этот", "эту", "эти", "этого", "этому", "этой", "этим", "ты", "мой", "мою", "мои")

    /** They say that something is wanted; a lone noun («фонарик») needs one of them to be a request. */
    private val WISH = setOf("мне", "нам", "бы", "надо", "нужно", "нужен", "нужна", "хочу", "хотел", "хотела", "хочется")

    /** Any of these makes the phrase something else than one plain request of the speaker. */
    private val STOPS = setOf(
        "не", "нет", "нельзя", "или", "если", "когда", "пока", "чтобы", "и", "а", "но", "ли", "потом", "затем", "лучше", "вернее", "точнее", "ой", "стоп", "отмена", "никогда", "никому", "только", "кроме", "вместо",
        "он", "она", "они", "мы", "вы", "я", "тебе", "вам", "ему", "ей", "им", "почему", "зачем", "как", "где", "куда", "можно", "без",
    )
    private val QUESTION = setOf("сколько", "какой", "какая", "какое", "который", "что", "кто")
    private val AT = setOf("в", "во", "на", "через", "к", "до", "с", "по", "у", "из", "от")

    /** An infinitive said as a wish («позвонить бы») and the order it stands for. */
    private val ORDER_OF = mapOf(
        "включить" to "включи", "выключить" to "выключи", "открыть" to "открой", "позвонить" to "позвони", "набрать" to "набери", "поставить" to "поставь", "завести" to "поставь", "прочитать" to "прочитай",
        "сделать" to "сделай", "разбудить" to "разбуди", "запустить" to "запусти", "засечь" to "засеки", "убавить" to "убавь", "прибавить" to "прибавь",
    )
    private val CALLS = setOf("позвони", "набери", "перезвони", "звони")
    private const val MAX_WORDS = 16
    private const val MAX_MOVED = 4

    /** A piece of the request: a word, or a preposition with what it belongs to («на семь утра», «на экране»). */
    private class Piece(val words: List<String>, val time: Boolean) {
        override fun toString() = words.joinToString(" ")
        fun within(other: Piece) = words.size <= other.words.size && other.words.windowed(words.size).any { it == words }
    }

    private fun low(w: String) = Utterance.plainWord(w)

    /** The likeliest first; empty when the phrase is not one plain request. Only the first one may be a call. */
    fun forms(said: String): List<String> {
        val all = said.replace(",", " ").split(' ').map(::low).filter { it.isNotEmpty() }
        if (all.size !in 2..MAX_WORDS || Utterance.textAt(all) < all.size) return emptyList()
        if (all.any { it in STOPS || Spoken.nominative(it) } || Spoken.told(all)) return emptyList()
        val wished = all.any { it in WISH }
        val words = all.filter { it !in EMPTY && it !in WISH }.map { w -> if (wished) ORDER_OF[w] ?: w else w }
        val orders = words.filter { it in Utterance.ORDER }.distinct()
        if (orders.size > 1) return emptyList()
        val lead = orders.firstOrNull() ?: words.firstOrNull { it in QUESTION }
        // «это будильник на семь»: named, not asked for.
        if (lead == null && !wished && all.any { it in EMPTY && it !in setOf("ну", "вот") }) return emptyList()
        if (lead in setOf("найди", "поищи", "загугли", "погугли", "нажми")) return emptyList()
        val pieces = pieces(words.filter { it != lead }) ?: return emptyList()
        if (pieces.isEmpty()) return emptyList()
        if (lead == null && pieces.size == 1 && !wished) return emptyList()
        val times = pieces.filter { it.time }
        if (times.size > 1) return emptyList()
        val rest = pieces.filter { !it.time }
        fun phrase(p: List<Piece>) = (listOfNotNull(lead) + p.flatMap { it.words } + times.flatMap { it.words }).joinToString(" ")
        val out = LinkedHashSet<String>()
        out += phrase(rest)
        // Whom to call is never put together from words said apart.
        if (lead in CALLS || lead == "соедини" || rest.any { p -> p.words.any(KinNames::known) }) {
            val who = rest.flatMap { it.words }
            return if (rest.size == 1 || QuickParser.personLength(who) == who.size) out.take(1) else emptyList()
        }
        if (rest.size in 2..MAX_MOVED) for (p in permutations(rest)) out += phrase(p)
        return out.toList()
    }

    /** «калькулятор мне бы»: an app and a wish, no order: worth asking «открой …?». */
    fun app(said: String): String? {
        val all = said.replace(",", " ").split(' ').map(::low).filter { it.isNotEmpty() }
        if (all.size !in 2..5 || all.none { it == "бы" || it == "нужен" || it == "нужна" || it == "хочу" } || all.any { it in STOPS }) return null
        return all.singleOrNull { it !in EMPTY && it !in WISH }?.takeIf(AppNames::listed)?.let { "открой $it" }
    }

    /** K103: «мне нужен сбербанк, открой»: a bank is not opened, but it must be read, so that the refusal says why. */
    fun bank(said: String): String? {
        val all = said.replace(",", " ").split(' ').map(::low).filter { it.isNotEmpty() }
        if (all.size !in 2..7 || all.any { it in STOPS } || all.none { it in setOf("открой", "запусти", "включи", "зайди") }) return null
        return all.singleOrNull { it !in EMPTY && it !in WISH && it !in setOf("открой", "запусти", "включи", "зайди", "в") }
            ?.takeIf { com.phoneuse.risk.BankAppPolicy.isBlocked("", it) }?.let { "открой $it" }
    }

    /** The one form of [forms] that [reads] takes; null when none does or two of them would be different requests. */
    fun read(said: String, reads: (String) -> Boolean): String? {
        val good = forms(said).filter { plain(it) && reads(it) }
        val first = good.firstOrNull() ?: return null
        val meant = QuickIntent.parse(first)
        return first.takeIf { good.all { g -> QuickIntent.parse(g) == meant } }
    }

    /** Whether [phrase] is a request of the kinds that may be put together here: nothing is sent, answered, taught or cleared. */
    private fun plain(phrase: String): Boolean = when (QuickIntent.parse(phrase)) {
        // «домой хочу» is about the home, not the button: the screen's words need an order or a question.
        null -> phrase.split(' ').any { it in Utterance.ORDER || it in QUESTION } && (EyesFreeCommand.parse(phrase) != null || JournalQuick.parse(phrase) != null)
        is QuickIntent.Message, is QuickIntent.ReplyLast, is QuickIntent.SendSelf, is QuickIntent.PhoneCall, is QuickIntent.Redial, is QuickIntent.Remind, is QuickIntent.Maybe, is QuickIntent.Extra,
        QuickIntent.ClearNotices, QuickIntent.SayAgain, QuickIntent.Stop,
        -> false
        else -> true
    }

    /** [words] as pieces, each said once; null when the same piece was said with different values. */
    private fun pieces(words: List<String>): List<Piece>? {
        val out = ArrayList<Piece>()
        var i = 0
        while (i < words.size) {
            var j = i
            // «на девять утра на девять»: a preposition after a value begins the next piece.
            while (j < words.size && QuickParser.timely(words[j]) && !(j > i && words[j] in setOf("в", "во", "на", "к") && words[j - 1] !in AT)) j++
            while (j > i && words[j - 1] in AT) j--
            val time = j > i && QuickParser.numbers(words.subList(i, j).joinToString(" ")).let { t -> t.any(Char::isDigit) || Regex("час|пол|четверт|минут").containsMatchIn(t) }
            val p = when {
                time || j > i -> Piece(words.subList(i, j), time)
                words[i] in AT && i + 1 < words.size -> { j = i + 2; Piece(words.subList(i, j), false) }
                else -> { j = i + 1; Piece(words.subList(i, j), false) }
            }
            i = j
            if (out.any { p.within(it) }) continue
            out.removeAll { it.within(p) }
            // «завтра» apart from «в семь» is still the one time.
            val same = out.indexOfFirst { it.time && p.time }
            if (same >= 0) return null
            out += p
        }
        val day = out.filter { !it.time && it.words.all { w -> w == "завтра" || w == "утром" || w == "вечером" || w == "на" } }
        val at = out.firstOrNull { it.time } ?: return out
        return out - day.toSet() - at + Piece(at.words + day.flatMap { it.words }, true)
    }

    private fun <T> permutations(list: List<T>): List<List<T>> =
        if (list.size <= 1) listOf(list) else list.indices.flatMap { i -> permutations(list.take(i) + list.drop(i + 1)).map { listOf(list[i]) + it } }

    private val MESSENGER = Regex("^(?:ватсап[а-я]*|вацап[а-я]*|вотсап[а-я]*|whatsapp|телеграм[а-я]*|телег[аеу]|telegram)$")
    private val WRITES = setOf("напиши", "отправь", "скинь", "пошли", "передай", "сообщи", "ответь")

    /** «сергею напиши, что я опоздаю»: the person first, then the order; the text stays as it was said. */
    fun writeFirst(said: String): String? {
        val w = said.split(' ').filter { it.isNotEmpty() }
        val l = w.map(::low)
        // K103: «в телеграме напиши Косте …», «в ватсапе Оле напиши …»: where to write said first.
        if (l.size > 3 && l[0] in setOf("в", "во", "по", "через") && MESSENGER.matches(l[1])) {
            val rest = w.drop(if (l[2] == "ну") 3 else 2)
            val whole = if (low(rest[0]) in WRITES) rest.joinToString(" ") else writeFirst(rest.joinToString(" ")) ?: return null
            return whole.substringBefore(' ') + " " + w[0] + " " + w[1] + " " + whole.substringAfter(' ')
        }
        val n = l.firstOrNull()?.takeIf(QuickParser::dative)?.let { QuickParser.personLength(l) } ?: return null
        if (n !in 1..2 || l.getOrNull(n) !in WRITES || w.take(n).any { !it.last().isLetter() }) return null
        val from = if (l.getOrNull(n + 1) == "ну") n + 2 else n + 1
        return (listOf(w[n]) + w.take(n) + w.drop(from)).joinToString(" ")
    }

    // ---- a time taken back in a reminder ----------------------------------------------------------------------------------

    private val BACK = setOf("ой", "нет", "вернее", "точнее", "лучше", "тьфу", "извини", "прости")

    /** «напомни в пять ой в шесть вечера …»: the time said last. Only a time right before and right after the change of mind. */
    fun lastTime(said: String): String? {
        val w = said.replace(",", " , ").split(' ').filter { it.isNotEmpty() }
        val l = w.map { if (it == ",") "," else low(it) }
        if (l.none { it == "напомни" || it == "напомните" }) return null
        fun back(i: Int) = l[i] in BACK || l[i] == "есть" && l.getOrNull(i - 1) == "то" || l[i] == "то" && l.getOrNull(i + 1) == "есть"
        fun valued(from: Int, to: Int) = from < to && QuickParser.numbers(l.subList(from, to).joinToString(" ")).let { t -> t.any(Char::isDigit) || Regex("час|пол").containsMatchIn(t) }
        val at = l.indices.firstOrNull { it > 0 && back(it) } ?: return null
        var before = at
        while (before > 0 && l[before - 1] == ",") before--
        val end = before
        while (before > 0 && QuickParser.timely(l[before - 1])) before--
        var after = at
        while (after < l.size && (back(after) || l[after] == "," || l[after] == "а" || l[after] == "ну")) after++
        var stop = after
        while (stop < l.size && QuickParser.timely(l[stop])) stop++
        // K103: «завтра, нет, послезавтра в двенадцать»: a day in place of a day, the time once.
        fun days(from: Int, to: Int) = (from until to).filter { l[it] in DAYS }
        val day = days(before, end)
        val then = days(after, stop)
        if (day.size == 1 && then.size == 1 && !valued(before, end) && valued(after, stop)) return (w.take(before) + w.drop(after)).joinToString(" ").replace(" ,", ",")
        if (day.size == 1 && then.size == 1 && valued(before, end) && !valued(after, stop)) return (w.take(day[0]) + w[then[0]] + w.subList(day[0] + 1, end) + w.drop(stop)).joinToString(" ").replace(" ,", ",")
        if (!valued(before, end) || !valued(after, stop)) return null
        return (w.take(before) + w.drop(after)).joinToString(" ").replace(" ,", ",")
    }

    private val DAYS = setOf("сегодня", "завтра", "послезавтра", "понедельник", "вторник", "среду", "четверг", "пятницу", "субботу", "воскресенье")

    /** K103: «поставь напоминание на завтра …», «не дай мне забыть про …»: «напомни …» in other words. */
    fun asReminder(said: String): String = SET_REMINDER.replace(NOT_FORGET.replace(said, "напомни мне "), "напомни ")

    private val SET_REMINDER = Regex("^(?:поставь|сделай|создай|добавь|заведи|установи)\\s+(?:мне\\s+)?(?:новое\\s+)?напоминание\\s+(?=\\S)", RegexOption.IGNORE_CASE)
    private val NOT_FORGET = Regex("^не\\s+дай(?:те)?\\s+(?:мне\\s+)?забыть\\s+(?:мне\\s+)?(?=\\S)", RegexOption.IGNORE_CASE)

    // ---- the user's own text ---------------------------------------------------------------------------------------------

    /**
     * The voice looking for the word, and nothing else. K104: «эм» is a size, «мм» millimetres, «м», «а», «у», «в» may be words or
     * letters: in the user's own text they always stay.
     */
    private val SOUND = Regex("^(?:э+|э{2,}м+|эм{2,}|э-э(?:-э)*)$")

    /** Whether [w] is surely no word of a text. */
    fun sound(w: String): Boolean = SOUND.matches(w)

    /** What a letter comes after: «витамин в в аптеке», «корпус э». */
    private val LABEL = Regex("^(?:витамин[а-я]*|групп[а-я]*|букв[а-я]*|литер[а-я]*|корпус[а-я]*|подъезд[а-я]*|секци[а-я]*|дом[а-я]{0,2}|квартир[а-я]*|размер[а-я]*|класс[а-я]*|код[а-я]{0,2}|сери[а-я]*|номер[а-я]*|блок[а-я]*|вариант[а-я]*|тип[а-я]{0,2}|категори[а-я]*|пункт[а-я]*|маршрут[а-я]*|план[а-я]{0,2}|резус[а-я]*|вход[а-я]{0,2}|ряд[а-я]{0,2}|кабинет[а-я]*)$")

    /** «код эм эл пять»: letters read out. */
    private val LETTER = Regex("^(?:эм|эл|эн|эр|эс|эф|бэ|вэ|гэ|дэ|пэ|тэ|ка|ха|цэ|че|ша|буква|букву|буквы|код|\\d+)$")

    /** Small words nobody says twice on purpose; «да да», «очень очень», «мне мне плохо» may be. */
    private val SMALL = setOf(
        "я", "мы", "он", "она", "они", "вы", "в", "во", "на", "с", "со", "к", "ко", "по", "у", "о", "об", "за", "из", "от", "до", "для", "и", "что", "чтобы", "мой", "моя", "через", "когда", "если", "под", "при", "про",
    )
    private val AFTER_THAT = setOf("я", "мы", "он", "она", "они", "все", "уже", "скоро", "буду", "приеду", "приду", "у", "меня", "не", "завтра", "сегодня")
    private val INFINITIVE = Regex("^[а-я]{3,}(?:ть|ться|ти|чь)$")

    /**
     * [body], the text of a message, a note or a reminder, without the sounds of hesitation, a small word said twice («я я
     * приеду») and what was said over again after such a sound («в магазин ээ в магазин»). When it is not sure that a word is a
     * stumble it stays: the words are the user's. [own]: the user's own reminder, where «выключить выключить» is said once.
     */
    fun text(body: List<String>, own: Boolean = false): List<String> {
        fun sound(i: Int): Boolean {
            val s = low(body[i])
            if (!SOUND.matches(s)) return false
            // A lone «э» may be a letter: not beside other letters and numbers, not after «корпус», not at the end.
            return s != "э" || i < body.size - 1 && listOf(i - 1, i + 1).none { k -> body.getOrNull(k)?.let { x -> LETTER.matches(low(x)) || QuickParser.numbers(low(x)).any(Char::isDigit) } == true } && body.getOrNull(i - 1)?.let { LABEL.matches(low(it)) } != true
        }
        // «я я тебя очень очень люблю»: who repeats a word on purpose may repeat them all so.
        val plain = body.map(::low)
        if (!own && body.indices.none(::sound) && plain.zipWithNext().any { (a, b) -> a == b && a !in SMALL }) return body
        class Said(val word: String, val paused: Boolean)
        val out = ArrayList<Said>()
        var paused = false
        for (i in body.indices) {
            if (sound(i)) { paused = true; continue }
            out += Said(body[i], paused)
            paused = false
            for (n in 3 downTo 1) {
                if (out.size < 2 * n) continue
                val a = out.subList(out.size - 2 * n, out.size - n)
                val b = out.subList(out.size - n, out.size)
                val word = low(b[0].word)
                // A comma or a dot between the two: said so on purpose. Numbers («два два») are never joined.
                if (a.map { low(it.word) } != b.map { low(it.word) } || a.last().word.last().let { !it.isLetter() } || b.any { QuickParser.numbers(low(it.word)).any(Char::isDigit) }) continue
                // «что что купить» asks what; «что что я дома» is one word begun twice.
                if (word == "что" && n == 1 && body.getOrNull(i + 1)?.let { low(it) in AFTER_THAT } != true) continue
                if (word.length == 1 && out.getOrNull(out.size - 2 * n - 1)?.let { LABEL.matches(low(it.word)) || LETTER.matches(low(it.word)) } == true) continue
                if (b[0].paused || n == 1 && i + 1 < body.size && (word in SMALL || own && INFINITIVE.matches(word))) {
                    repeat(n) { out.removeAt(out.size - 1) }
                    break
                }
            }
        }
        val words = out.map { it.word }
        // What was said while looking for the word goes only with the sound after it: «это самое ээ я в больнице».
        val at = body.indices.firstOrNull(::sound) ?: return words
        val search = at > 0 && STALL.matches(body.take(at).joinToString(" ") { low(it) })
        return (if (search) words.drop(at) else words).ifEmpty { body }
    }

    private val STALL = Regex("^(?:(?:ну|вот|это|это самое|как его|как ее|как их|значит|короче|в общем)(?: |$))+$")
}

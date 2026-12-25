package com.phoneuse.agent.intent

import com.phoneuse.agent.LastAnswer
import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.QuickParser
import com.phoneuse.agent.skills.KinNames
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.PathMatch
import com.phoneuse.agent.skills.PathPhrases
import com.phoneuse.agent.skills.Skill
import com.phoneuse.agent.skills.SkillPhrases
import com.phoneuse.digest.JournalQuick
import com.phoneuse.eyesfree.EyesFreeCommand

/**
 * GOLOS K93, the second round: how people really speak, before any rule reads the words. The rules know requests; this
 * layer knows speech: hesitations and repeats («открой э э телеграм», «сто стоп», «позвони по позвони саше»), the everyday
 * forms («скок», «чё»), the verb said last («фонарь вруби»), a word taken back («позвони папе, нет, лучше маме») and a
 * request with something said around it («ничего не слышно, сделай громче»).
 *
 * [resolve] tries them in that order, the mildest first, and stops at the first reading the rules ([reads]) accept; it
 * never decides what a request means by itself. Nothing read: the words as cleaned, and the caller goes on as before
 * (the model, or an honest «не понял»). The text of a message, a note or a reminder is never touched ([fluent]).
 */
object Utterance {
    /** [phrase]: what the rules are to read. [ask]: it was guessed from a part of the words, so it is asked «да / нет» first. */
    data class Reading(val phrase: String, val ask: Boolean = false)

    private const val MAX_CHARS = 220
    private const val MAX_WORDS = 24

    fun resolve(message: String, paths: List<Skill> = emptyList()): Reading {
        if (message.length > MAX_CHARS) return Reading(message)
        // K97: said to somebody else in the room; the rules themselves refuse it too.
        if (Spoken.toOther(message)) {
            // «доченька, открой ватсап»: the phone may be called so too; a harmless request is asked about, the rest is left.
            val rest = Spoken.afterTender(message)?.let { resolve(it, paths) } ?: return Reading(message)
            return if (reads(rest.phrase, paths) && !grave(QuickIntent.parse(rest.phrase), rest.phrase)) Reading(rest.phrase, ask = true) else Reading(message)
        }
        Contrast.reduce(message)?.let { c ->
            for (p in c.phrases) {
                val r = resolve(p, paths)
                if (reads(r.phrase, paths)) return r
            }
            if (c.sure) return Reading(message)
        }
        // K97: «открой ватсап и напиши Кате …»: the message itself, in that messenger.
        OPEN_AND_WRITE.matchEntire(Spoken.lead(message))?.let { m ->
            val whole = "${m.groupValues[2]} в ${m.groupValues[1]} ${m.groupValues[3]}"
            val app = if (m.groupValues[1].startsWith("тел", ignoreCase = true)) "telegram" else "whatsapp"
            val q = QuickIntent.parse(whole)
            if (q == QuickIntent.SayAgain || (q as? QuickIntent.Message)?.app == app) return Reading(whole)
        }
        FOUND_APP.matchEntire(Spoken.core(message))?.let { return Reading("открой " + it.groupValues[1]) }
        // K103: «напомни в пятницу, ой, в субботу …»: a time taken back is read before the rules ask to say it all again.
        SlowSpeech.lastTime(fluent(message))?.takeIf { QuickIntent.parse(it) is QuickIntent.Remind }?.let { return Reading(it) }
        // As said and read by a rule: nothing to add. A pause left in the words is not «as said».
        if (!spoiled(message) && reads(message, paths)) return Reading(message)
        // «включи ну на ютубе …», «напиши ну Тане …»: right after the verb it is never a word of the request.
        val direct = AFTER_VERB.replace(Spoken.lead(message), "$1 ")
        if (direct != Spoken.lead(message) && !spoiled(direct) && reads(direct, paths)) return Reading(direct)
        // K100: «ну это напиши ну маме»: the word after the verb once more, when what stood before the verb is gone.
        val plain = fluent(SORRY.replace(direct, "$1 ")).let { f -> SlowSpeech.lastTime(f)?.takeIf { reads(it, paths) } ?: AFTER_VERB.replace(f, "$1 ") }
        if (reads(plain, paths)) return Reading(plain)
        SlowSpeech.writeFirst(plain)?.takeIf { reads(it, paths) }?.let { return Reading(it) }
        if (plain != message && reads(message, paths)) return Reading(message)
        if (words(plain).size > MAX_WORDS) return Reading(plain)
        for (v in listOf(unstutter(plain), everyday(plain), everyday(unstutter(plain)))) {
            if (v != plain && reads(v, paths)) return Reading(v)
            verbFirst(v)?.takeIf { reads(it, paths) }?.let { return Reading(it) }
        }
        val best = everyday(unstutter(plain))
        corrected(best, paths)?.let { return Reading(it) }
        val forms = Reworded.forms(best).ifEmpty { listOf(best) }
        for (v in forms) {
            if (v != best && reads(v, paths)) return Reading(v)
            verbFirst(v)?.takeIf { reads(it, paths) }?.let { return Reading(it) }
        }
        for (v in forms) if (v != best && FuzzyIntent.understand(best) == null && FuzzyIntent.understand(v)?.question != null) return Reading(v)
        SlowSpeech.read(best) { reads(it, paths) }?.let { return Reading(it) }
        SlowSpeech.bank(best)?.let { return Reading(it) }
        SlowSpeech.app(best)?.let { return Reading(it, ask = true) }
        for (v in listOf(best) + forms) part(v, paths)?.let { return it }
        for (v in forms) Reworded.withoutReason(v) { reads(it, paths) || FuzzyIntent.understand(it)?.question != null }?.let { return Reading(it, ask = QuickIntent.parse(it) is QuickIntent.Alarm) }
        // Not sure enough to do, but enough to ask («вруби музон» → «Открыть «Музыка»?»).
        if (best != plain && FuzzyIntent.understand(plain) == null && FuzzyIntent.understand(best) != null) return Reading(best)
        return Reading(plain)
    }

    /** A word or two for the conversation itself («сто стоп» → «стоп»), without the hesitations; longer phrases as said. */
    fun word(message: String): String = if (words(message).size > 6) message else unstutter(fluent(message))

    /** Whether some rule reads [phrase] surely. */
    fun reads(phrase: String, paths: List<Skill> = emptyList()): Boolean {
        if (phrase.isBlank()) return false
        if (JournalQuick.parse(phrase) != null || LastAnswer.asked(phrase)) return true
        if (PathPhrases.parse(phrase, recording = PathDemo.open) != null) return true
        if (paths.isNotEmpty() && (PathMatch.best(phrase, paths)?.score ?: 0.0) >= 1.0) return true
        if (FuzzyIntent.byRules(phrase)) return true
        return FuzzyIntent.understand(phrase)?.level == FuzzyIntent.Level.HIGH
    }

    // ---- hesitations and repeats --------------------------------------------------------------------------------------

    private val AFTER_VERB = Regex("^(\\p{L}+(?:-ка)?)\\s*,?\\s+(?:ну|э+|э{2,}м*|эм{2,}|вот)\\s*,?\\s+(?!погоди)(?=\\S)", RegexOption.IGNORE_CASE)

    /** K100: «позвони извини папе»: an apology after the verb of an order without a text. */
    private val SORRY = Regex("^(позвони|набери|открой|запусти|включи|выключи|поставь|найди)\\s*,?\\s+(?:извини(?:те)?|прости(?:те)?|тьфу)\\s*,?\\s+(?=\\S)", RegexOption.IGNORE_CASE)

    /** K100: «найди в ютубе ну песни …»: the stumble between the place and what to look for («ну погоди» is a film). */
    private val AFTER_PLACE = Regex("^((?:найди|поищи|ищи)\\s+(?:мне\\s+)?(?:в|на)\\s+\\p{L}+)\\s+(?:ну|э+|э{2,}м*|эм{2,}|вот)\\s+(?!погоди)(?=\\S)", RegexOption.IGNORE_CASE)

    /** K97: [w] as the rules compare it. */
    internal fun plainWord(w: String): String = low(w)

    /** K97: whether [w] (lower case) is a verb whose words after the person are the user's own text. */
    internal fun writes(w: String): Boolean = TEXT_VERB.matches(w)

    /** The word after which the user's own text comes: a verb of writing, or (K104) «заметка» of «сделай заметку …»; -1: none. */
    private fun textVerb(all: List<String>): Int =
        all.take(5).indexOfFirst { TEXT_VERB.matches(low(it)) }.takeIf { it >= 0 } ?: all.take(4).indexOfFirst { low(it) == "заметку" || low(it) == "заметка" }

    /** K97: where the words of the request end and the user's own text (a message, a note) starts. */
    internal fun textAt(all: List<String>): Int {
        val verb = textVerb(all)
        return if (verb < 0) all.size else textStart(all, verb)
    }

    private fun words(s: String): List<String> = s.split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun low(w: String) = w.lowercase().replace('ё', 'е').trim(',', '.', '!', '?', ':', ';', '-', '—')

    /** «э», «эм», «ммм», «хм», «ааа»: a voice looking for the word. */
    private val SOUND = Regex("^(?:э+|э+м+|м{1,}|м+м|хм+|гм+|а{2,}|э-э(?:-э)*|м-м(?:-м)*|ы+|у{2,})$")

    /** Said while looking for the word; none of them is a part of a request. */
    private val STALL = Regex(
        "(?<![а-яёa-z0-9])(?:как\\s+(?:там\\s+)?(?:его|ее|её|их|это)(?:\\s+(?:там|зовут|называется))?|(?:это\\s+)?(?:самое|само)|это\\s+самое|так\\s+сказать|как\\s+бы|в\\s+общем|" +
            "короче(?:\\s+говоря)?|типа|значит|ну\\s+это)(?![а-яёa-z0-9])",
        RegexOption.IGNORE_CASE,
    )

    /** Verbs whose words after the person are the user's own text. */
    private val TEXT_VERB = Regex(
        "^(?:напиш|написа|отправ|ответ|скин|кинь|пошли|послат|запиш|сохрани|передай|передать|сообщи$|сообщите|черкни|напомн|скажи$|переда).*",
    )

    /** What may be repeated right after such a verb without being the text yet. */
    private val HEAD_WORD = setOf("мне", "себе", "в", "во", "на", "по", "сообщение", "смс", "заметку", "что", "телеграм", "ватсап", "вотсап", "избранное", "через")

    private val NUMBER = Regex("^(?:\\d+|ноль|один|одна|два|две|три|четыре|пять|шесть|семь|восемь|девять|десять|[а-я]+надцать|[а-я]*дцать|сорок|[а-я]+десят|девяносто|сто|двести|триста|четыреста|[а-я]+сот)$")

    private fun spoiled(message: String): Boolean {
        val w = words(message).map(::low)
        return w.any(SOUND::matches) || w.zipWithNext().any { (a, b) -> a == b && a.isNotEmpty() && !NUMBER.matches(a) } || TRIPLE.containsMatchIn(message) || STALL.containsMatchIn(message)
    }

    private val TRIPLE = Regex("([а-яёА-ЯЁ])\\1{2,}")

    /**
     * [message] without the sounds of hesitation, the words of a stall and the repeats of a word or of two words; a pause
     * («…») is a space. After a verb of writing only the words up to the person are cleaned: the text stays as it was said.
     */
    fun fluent(message: String): String {
        val all = begunAgain(words(SlowSpeech.asReminder(Spoken.lead(message.replace("…", " ").replace(Regex("\\.{2,}"), " ").replace("- ", " ")))))
        val verb = textVerb(all)
        val edge = if (verb < 0) all.size else textStart(all, verb)
        val head = all.take(edge).joinToString(" ")
        val body = all.drop(edge)
        // The sounds go first: «ааа» cut to «а» would stay as a word.
        var h = STALL.replace(TRIPLE.replace(words(head).filter { !SOUND.matches(low(it)) }.joinToString(" "), "$1"), " ")
        var list = words(h).filter { !SOUND.matches(low(it)) && low(it) != "то" }
        // «то есть» is a correction, not a particle.
        if (Regex("(?i)(?<![а-я])то\\s+есть(?![а-я])").containsMatchIn(h)) list = words(h).filter { !SOUND.matches(low(it)) }
        list = unrepeat(list, body.firstOrNull())
        h = list.joinToString(" ")
        // K100: the text keeps every word of it, only the stumbling of the voice goes.
        val text = SlowSpeech.text(body.dropWhile { SlowSpeech.sound(low(it)) }, own = verb >= 0 && low(all[verb]).startsWith("напомн")).joinToString(" ")
        // «ну это напиши маме …»: nothing is told by «это» before an order.
        while (h.substringBefore(' ').let { low(it) in setOf("это", "вот", "ну") } && low(h.substringAfter(' ', "").substringBefore(' ')) in ORDER) h = h.substringAfter(' ')
        val out = AFTER_PLACE.replace(Spoken.lead(listOf(h, text).filter { it.isNotEmpty() }.joinToString(" ")), "$1 ")
        return out.ifBlank { message.trim() }
    }

    /** K103: «запиши мне ээ запиши купить …»: the order said again before anything was named: from the second one. */
    private fun begunAgain(all: List<String>): List<String> {
        val verb = low(all.firstOrNull() ?: return all)
        if (!TEXT_VERB.matches(verb)) return all
        val at = (1 until all.size).firstOrNull { low(all[it]) == verb } ?: return all
        val between = all.subList(1, at).map(::low)
        return if (between.isNotEmpty() && between.all { SOUND.matches(it) || it in setOf("мне", "себе", "ну", "вот", "это", "заметку", "сообщение") }) all.drop(at) else all
    }

    /** Where the user's own text starts: after the verb, the person and the messenger. */
    private fun textStart(all: List<String>, verb: Int): Int {
        var i = verb + 1
        var person = false
        while (i < all.size && i < verb + 9) {
            val w = low(all[i])
            val name = KinNames.known(w)
            val again = low(all[i - 1]) == w
            when {
                w == "что" || w == "чтобы" -> return i
                // K104: «эм», «мм» are a stumble only on the way to the person; in the text they are a size or a unit.
                // K97: after the person only the messenger still belongs to the head: «маме мне мне плохо» is the text.
                SOUND.matches(w) && (SlowSpeech.sound(w) || all.getOrNull(i + 1)?.let { low(it) == "что" || low(it) == "чтобы" } == true || !person && all.drop(i + 1).take(3).any { KinNames.known(low(it)) || low(it) in HEAD_WORD }) || w in HEAD_WORD && (!person || w !in setOf("мне", "себе", "на", "по")) || again && !(person && w in HEAD_WORD) -> Unit
                name && !person -> person = true
                name && KinNames.patronymic(w) -> Unit
                else -> return i
            }
            if (all[i].endsWith(":")) return i + 1
            i++
        }
        return i
    }

    /** «найди найди», «включи свет включи свет»: said once; numbers are never joined («один один два» is a number). */
    private fun unrepeat(said: List<String>, next: String?): List<String> {
        val out = ArrayList<String>()
        for (w in said) {
            out += w
            var again = true
            while (again) {
                again = false
                for (n in 1..3) {
                    if (out.size < 2 * n) continue
                    val a = out.subList(out.size - 2 * n, out.size - n).map(::low)
                    val b = out.subList(out.size - n, out.size).map(::low)
                    // Short words are repeated on purpose too («ла ла»), but never in a request's own words.
                    if (a == b && (a.none { NUMBER.matches(it) } || n > 1 && a[0] in AT) && a.any { it.isNotEmpty() }) {
                        repeat(n) { out.removeAt(out.size - 1) }
                        again = true
                        break
                    }
                }
            }
        }
        if (next != null && out.size > 1 && low(out.last()) == low(next) && !NUMBER.matches(low(next))) out.removeAt(out.size - 1)
        return out
    }

    /**
     * «сто стоп», «вай вайфай», «по позвони по позвони саше», «таймер де десять минут»: the start of a word, then the
     * word. «По», «на», «от» are words too, so this is only tried when the phrase as said was not read.
     */
    private val PREPOSITIONS = setOf("в", "с", "к", "о", "у", "и", "а", "я", "на", "по", "до", "от", "за", "из", "со", "во", "ко", "об", "про", "под", "над", "без", "для", "при")

    private fun unstutter(said: String): String {
        val all = words(said)
        val verb = textVerb(all)
        val edge = if (verb < 0) all.size else textStart(all, verb)
        val out = ArrayList<String>()
        for ((i, w) in all.withIndex()) {
            val next = all.getOrNull(i + 1)?.let(::low)
            val s = low(w).trimEnd('-')
            if (i < edge && next != null && s.length in 1..4 && next.length > s.length && next.startsWith(s) &&
                // «в ватсапе», «по почте», «до дома» are whole words: a stutter only before an order or at the very start.
                (s !in PREPOSITIONS || s.length > 1 && (next in ORDER || i == 0))
            ) {
                continue
            }
            out += w
        }
        return unrepeat(out, null).joinToString(" ")
    }

    // ---- everyday forms ------------------------------------------------------------------------------------------------

    /** What people say for the words the rules know. */
    private val EVERYDAY: List<Pair<Regex, String>> = listOf(
        "ч[её]|чо|шо|што|чего|че" to "что", "скок|скока|скоко|сколька|сколь" to "сколько", "щас|щя|ща|счас" to "сейчас",
        "вруби(?:те)?|врубай|заведи-ка" to "включи", "выруби(?:те)?|вырубай|потуши|гаси" to "выключи", "брякни|маякни|дрынькни|звякни|набирай|звони" to "позвони",
        "глянь|чекни|зырь|покажь" to "покажи", "музон|музло|музычку|песенку" to "музыку", "телефончик|мобильник|мобилка|мобилу|тел" to "телефон",
        "инет" to "интернет", "вайфайчик" to "вайфай", "видосик|видос|видосики|видосы" to "видео", "погромчее|громчее" to "громче", "потишее" to "тише",
        "ваще|вообще|вообще-то" to "", "уже|же|ка|давай-ка|ну|вот" to "", "запускай|открывай|отворяй" to "открой", "сообщеньки|сообщенья|сообщухи|сообщалки" to "сообщения",
        "прочитай-ка|почитай|читани|зачти" to "прочитай", "батарейка|батарейке|батарейкой|батареечка" to "батарея", "нету" to "нет",
    ).map { (from, to) -> Regex("(?<![а-яёa-z0-9-])(?:$from)(?![а-яёa-z0-9-])", RegexOption.IGNORE_CASE) to to }

    private fun everyday(said: String): String {
        val all = words(said)
        val verb = textVerb(all)
        val edge = if (verb < 0) all.size else textStart(all, verb)
        var h = all.take(edge).joinToString(" ")
        for ((from, to) in EVERYDAY) h = from.replace(h, to)
        // K100: «на главный ну на главный экран»: the repeat is seen once the word between is gone.
        h = unrepeat(words(h), null).joinToString(" ")
        return words(listOf(h, all.drop(edge).joinToString(" ")).joinToString(" ")).joinToString(" ")
    }

    /** «найди мне приложение госуслуги и открой»: opening it, in two steps. */
    private val FOUND_APP = Regex("^(?:найди|поищи)\\s+(?:мне\\s+)?(?:приложение|программу)\\s+(.+?)\\s+и\\s+(?:открой|запусти|включи)(?:\\s+(?:его|ее|её))?$", RegexOption.IGNORE_CASE)

    private val OPEN_AND_WRITE = Regex(
        "^(?:открой|запусти|зайди\\s+в|перейди\\s+в)\\s+(телеграм[а-я]*|телегу|ватсап|вотсап|вацап)\\s*,?\\s+(?:и\\s+)?(?:там\\s+)?(напиши|отправь|скинь|кинь)\\s+(.+)$", RegexOption.IGNORE_CASE,
    )

    // ---- the verb said last ---------------------------------------------------------------------------------------------

    /** An order in the second person: what a request to the phone starts with. */
    internal val ORDER: Set<String> = setOf(
        "открой", "откройте", "запусти", "зайди", "перейди", "включи", "включите", "выключи", "выключите", "отключи", "поставь", "ставь", "заведи", "установи", "засеки", "разбуди",
        "сделай", "прибавь", "убавь", "увеличь", "уменьши", "позвони", "позвоните", "набери", "перезвони", "соедини", "найди", "поищи", "загугли", "погугли", "узнай",
        "прочитай", "прочти", "читай", "озвучь", "покажи", "скажи", "подскажи", "напомни", "напиши", "отправь", "ответь", "скинь", "листай", "прокрути", "нажми", "вернись", "сверни",
        "останови", "продолжи", "переключи", "посвети", "погаси", "зажги", "вызови", "помоги", "повтори", "проложи", "построй", "убери", "отмени", "закрой", "верни", "замолчи",
    )

    /** «фонарь включи», «уведомления прочитай мне», «восемь девятьсот … набери» → the verb first. */
    private fun verbFirst(said: String): String? {
        val w = words(said)
        val tail = if (w.size > 2 && low(w.last()) in setOf("мне", "нам", "пожалуйста")) 1 else 0
        val at = w.size - 1 - tail
        if (at < 1 || low(w[at]) !in ORDER || w.take(at).any { low(it) in ORDER || low(it) == "не" || Spoken.nominative(low(it)) }) return null
        return (listOf(w[at]) + w.take(at)).joinToString(" ")
    }

    // ---- a word taken back ---------------------------------------------------------------------------------------------

    /** «нет», «ой», «ой нет», «то есть», «вернее», «лучше» between what was said first and what is meant. */
    private val BACK = Regex(
        "(?:[\\s,]+)(?:(?:ой|а|ну|э)[\\s,]+)*(?:хотя\\s+нет|нет|не|ой|то\\s+есть|вернее|точнее|лучше|стоп|тьфу|извини(?:те)?|прости(?:те)?|ошибся|ошиблась)(?:[\\s,]+(?:ой|нет|не|давай|лучше|вернее|точнее|то\\s+есть|стоп|а|погоди|подожди|тьфу|извини(?:те)?|прости(?:те)?))*[\\s,]+",
        RegexOption.IGNORE_CASE,
    )
    private val AT = setOf("в", "во", "на", "через", "к", "до", "с", "по")

    /**
     * «позвони папе нет лучше маме» → «позвони маме», «на семь ой нет на восемь» → the last value of the same kind: the
     * words before the correction give the request, the words after it take the place of the ones taken back. Only when
     * the rules read the result as the same kind of request as the first words (or the end is a whole request itself).
     */
    private fun corrected(said: String, paths: List<Skill>): String? {
        val all = words(said)
        if (textVerb(all) >= 0) return null
        val marks = BACK.findAll(said).toList()
        val m = marks.lastOrNull() ?: return null
        if (Regex("^[\\s,]*не[\\s,]*$", RegexOption.IGNORE_CASE).matches(m.value)) return null
        // «маме, нет, папе, нет, маме»: the request is what stood before the first change of mind.
        val a = words(said.substring(0, marks.first().range.first).trim(',', ' '))
        val b = words(said.substring(m.range.last + 1).trim(',', ' '))
        // K97: «позвони нет не Ире позвони Свете»: the «не» names who is not meant; only an order after that is one.
        if (words(m.value).any { low(it) == "не" }) {
            val at = b.indexOfFirst { low(it) in ORDER }
            return if (at in 1..3) b.drop(at).joinToString(" ").takeIf { reads(it, paths) } else null
        }
        // «включи фонарик, нет, не надо»: called off.
        if (a.isEmpty() || b.isEmpty() || b.size > 7 || b.any { low(it) in setOf("не", "надо", "нужно", "нет") }) return null
        val end = b.joinToString(" ")
        // K100: «включи фонарик, ой, то есть выключи»: only the order is another one.
        if (b.size == 1 && low(b[0]) in ORDER && a.size in 2..4 && low(a[0]) in ORDER) return (b + a.drop(1)).joinToString(" ").takeIf { reads(it, paths) }
        if (low(b.first()) in ORDER) return end.takeIf { reads(it, paths) }
        // K100: «… нет, внуку позвони»: a whole order again, its verb last.
        if (low(b.last()) in ORDER) verbFirst(end)?.takeIf { reads(it, paths) }?.let { return it }
        val first = kind(a.joinToString(" "))
        // K100: «громче, то есть тише»: one word in place of the other.
        if (a.size == 1 && first != null) return end.takeIf { kind(it) == first && reads(it, paths) }
        // «таймер на пять, нет, на десять минут»: the same preposition on both sides is a value in place of a value.
        if (first == null && a.none { low(it) in ORDER } && !(low(b.first()) in AT && a.any { low(it) == low(b.first()) })) return null
        val cuts = LinkedHashSet<Int>()
        // «на семь … на восемь»: from the same preposition; else as many words as were said instead.
        if (low(b.first()) in AT) a.indexOfLast { low(it) == low(b.first()) }.takeIf { it > 0 }?.let { cuts += it }
        if (a.size - b.size > 0) cuts += a.size - b.size
        for (k in a.size - 1 downTo 1) cuts += k
        for (k in cuts) {
            val whole = (a.take(k) + b).joinToString(" ")
            val now = kind(whole) ?: continue
            if (first != null && now != first) continue
            // A name in place of a name: as many words, no more («маме нет дома никого»).
            if (now == QuickIntent.Call::class && b.size > a.size - k + 1) continue
            // K97: «позвони маме нет времени», «… нет связи»: a person or a number, else it is a reason, not another name.
            if (now == QuickIntent.Call::class && !KinNames.person(low(b.first())) && !NUMBER.matches(low(b.first()))) continue
            if (reads(whole, paths)) return whole
        }
        return null
    }

    private fun kind(s: String): Any? = QuickIntent.parse(s)?.let { it::class } ?: FuzzyIntent.understand(s)?.kind

    // ---- a request with something said around it ----------------------------------------------------------------------------

    private val QUESTION = Regex("^(?:который\\s+час|сколько\\s+(?:сейчас\\s+)?(?:времени|время|заряда|процентов|памяти)|какое\\s+(?:сегодня\\s+)?число|какой\\s+(?:сегодня\\s+)?день|что\\s+(?:тут\\s+|там\\s+)?на\\s+экране)")

    /** Words that make what stands around the request a story, somebody's words, a condition or another request. */
    private val OTHERS = setOf(
        "если", "бы", "чтобы", "когда", "пока", "кто", "почему", "зачем", "разве", "ли", "или", "вчера", "завтра", "потом", "раньше", "никогда", "никому", "только",
        "говорит", "говорят", "кричит", "пишет", "просит", "просят", "велит", "поет", "поется", "спрашивает", "орет", "шепчет", "твердит", "повторяет", "требует", "советует",
        "предлагает", "командует", "напоминает", "отвечает", "обещает", "жалуется", "фильме", "песне", "книге", "сериале", "сне", "телевизору", "радио", "урок", "уроке",
        "он", "она", "они", "ты", "вы", "мама", "папа", "друг", "подруга", "сосед", "соседка", "внук", "внучка", "учительница", "врач", "доктор",
    )

    /** «не слышно», «ничего не вижу», «не знаю что говорить»: a complaint is a reason, not a refusal. */
    private val COMPLAINT = Regex(
        "(?<![а-я])(?:(?:я|мне|ничего|совсем|вообще|плохо|так|тут|уже|никак)\\s+)*не\\s+(?:слышно|слышу|слыхать|видно|вижу|разберу|понимаю|понятно|знаю|помню|могу|получается|успеваю|разбираюсь|хватает)" +
            "(?:\\s+(?:ничего|что|как|где|куда|его|ее|тут|там|это|делать|говорить|сказать|нажать|нажимать|спросить|читать|быть))*",
    )

    /** What may follow a request without being a part of it: why it is wanted, how the user feels. */
    private val AFTER = Regex(
        "^(?:(?:а|и|уже|так|очень|слишком|больно|там|тут|мне|меня|совсем)\\s+)*(?:надоел[аои]?|мешает|мешаешь|темно|громко|тихо|скучно|срочно|быстрее|скорее|болит|страшно|плохо|холодно|хватит|устал[а]?|" +
            "опаздываю|тороплюсь|спешу|сплю|голова\\s+болит|уши\\s+болят|глаза\\s+болят|спать\\s+хочу|хочу\\s+спать)(?:\\s+(?:уже|очень|тут|мне|так|он[аи]?|голова|что-то))*$",
    )

    private val NOT_BEFORE = Regex("^(?:[а-я]+(?:ит|ет|ят|ут|ют|ат)(?:ся)?)$")
    private const val VERB_CHARS = 4
    private val STATE = setOf("болит", "болят", "мешает", "мешают", "хватает", "гудит", "звенит", "нет", "привет", "свет", "интернет", "раздражает", "надоедает", "бесит", "бесят")

    /** Whether [side] (lower case) is only what people say beside a request. [after]: it stands after it. */
    private fun aside(side: List<String>, after: Boolean): Boolean {
        if (side.isEmpty()) return true
        if (side.size > 8) return false
        val text = side.joinToString(" ")
        val rest = words(COMPLAINT.replace(text, " "))
        if (after) return rest.isEmpty() || AFTER.matches(rest.joinToString(" "))
        if (rest.any { it in OTHERS || it in ORDER || it == "не" || it == "нет" || it == "нельзя" }) return false
        if (rest.any { it.length >= VERB_CHARS && NOT_BEFORE.matches(it) && it !in STATE }) return false
        // «скажи, что …», a place or a time in front belongs to the request («в семь …», «на кухне …»).
        if (rest.lastOrNull() in AT || rest.any { NUMBER.matches(it) }) return false
        return rest.none { Spoken.past(it) && it !in setOf("устал", "устала", "надоел", "надоела", "надоело", "забыл", "забыла", "стало", "села", "сел") }
    }

    /**
     * The one part of [said] that is a request by itself, when everything around it is only talk ([aside]): «темно, включи
     * фонарик», «выключи эту музыку, надоела». A call goes to its card as ever; an alarm is asked about first.
     */
    private fun part(said: String, paths: List<Skill>): Reading? {
        val all = words(said)
        val low = all.map(::low)
        val starts = low.indices.filter { i -> low[i] in ORDER || low[i] == "давай" && low.getOrNull(i + 1) in LOUDNESS || QUESTION.containsMatchIn(low.drop(i).joinToString(" ")) }
        // Two orders: two requests, or somebody's words with one inside.
        if (starts.isEmpty() || low.count { it in ORDER } > 2) return null
        for (i in starts) {
            // «скажи, милая, сколько времени»: the asking word belongs to the question.
            val asks = QUESTION.containsMatchIn(low.drop(i).joinToString(" "))
            if (!aside(low.take(i).filterNot { asks && it in setOf("скажи", "подскажи") }, after = false)) continue
            if (i > 0 && low[i - 1] == "не") continue
            // K100: «вот и скажи ему, сколько времени»: said about somebody else.
            if (asks && low.take(i).any { it == "ему" || it == "ей" || it == "им" }) continue
            val writes = TEXT_VERB.matches(low[i])
            for (end in all.size downTo i + 1) {
                if (i == 0 && end == all.size) continue
                // The words after a verb of writing are its text, whatever they are.
                if (writes && end < all.size) break
                if (end < all.size && !aside(low.subList(end, low.size), after = true)) continue
                val inner = all.subList(i, end).joinToString(" ")
                if (inner.contains(Regex("(?i)(?<![а-я])не(?![а-я])")) && !writes) continue
                val whole = pronoun(inner, all.take(i)) ?: inner
                // A sure reading, or one to ask about («Открыть «Музыка»?»): the caller asks it as ever.
                if (!reads(whole, paths) && FuzzyIntent.understand(whole) == null) continue
                val q = QuickIntent.parse(whole)
                // K97: what goes to people or to the line needs words known to be the user's own beside it: «реклама позвони по …».
                // A call for help keeps its own words («сильное кровотечение, вызови скорую»), only not a sign or an advert read aloud.
                val beside = low.take(i) + low.drop(end)
                val own = if ((q as? QuickIntent.Call)?.who == QuickParser.RESCUE_NUMBER) beside.none { it in READ_ALOUD } else beside.all { it in OWN_TALK || KinNames.known(it) && !Spoken.nominative(it) }
                if (grave(q, whole) && !own) continue
                return Reading(whole, ask = q is QuickIntent.Alarm)
            }
        }
        return null
    }

    private fun grave(q: QuickIntent?, whole: String): Boolean = q is QuickIntent.Call || q is QuickIntent.Message || q is QuickIntent.ReplyLast || q is QuickIntent.PhoneCall || q is QuickIntent.Redial ||
        q is QuickIntent.SendSelf || q == QuickIntent.ClearNotices || SkillPhrases.parse(whole) is SkillPhrases.Ask.Reply

    private val LOUDNESS = setOf("громче", "погромче", "тише", "потише")
    private val READ_ALOUD = setOf("реклама", "рекламе", "надпись", "написано", "диктор", "книжке", "газете", "объявление", "объявлении", "плакат", "инструкции", "анекдот", "шутка", "цитата", "фраза", "слова", "песня", "стихи", "игра", "игре")

    private val OWN_TALK = setOf(
        "темно", "жарко", "холодно", "громко", "тихо", "плохо", "больно", "скучно", "страшно", "срочно", "быстро", "быстрее", "скорее", "ой", "ох", "ах", "все", "так", "мне", "меня", "я", "очень", "уже", "совсем",
        "помогите", "помоги", "надоело", "надоели", "устал", "устала", "забыл", "забыла", "хочу", "хочется", "поговорить", "с", "со", "нужно", "надо", "сейчас", "теперь", "тогда", "диктую", "скучаю", "соскучился",
        "соскучилась", "болит", "сердце", "голова", "живот", "горит", "пожар", "тут", "там", "ничего", "не", "слышно", "видно", "вижу", "слышу", "могу", "знаю", "понимаю", "что", "делать", "как", "где", "у", "и", "ну", "же",
        "подожди", "погоди", "опаздываю", "тороплюсь", "спешу", "мешают", "мешает", "упал", "упала",
    )

    /** «хочу поговорить с леной, позвони ей» → «позвони лена»: the person named just before. */
    private fun pronoun(order: String, before: List<String>): String? {
        val m = Regex("^(позвони|набери|перезвони)\\s+(?:ей|ему|им)$", RegexOption.IGNORE_CASE).matchEntire(order.trim()) ?: return null
        val names = before.map(::low).filter { KinNames.known(it) }.distinct()
        return names.singleOrNull()?.let { "${m.groupValues[1]} $it" }
    }
}

package com.phoneuse.agent.intent

import com.phoneuse.agent.QuickParser
import com.phoneuse.agent.skills.KinNames

/**
 * GOLOS K97: «X, а не Y», «не Y, а X», «X, не Y», «X вместо Y» always mean X: a value, a person, an app or the action itself.
 * [reduce] gives the request with only X left; the rules then read it as any other. The text of a message or a note and a long
 * search keep their own «а не»: there it is what the user wants to say, not a choice between two requests.
 */
internal object Contrast {
    /** [phrases]: the request with X alone, the likeliest first. [sure]: the words can only be a contrast, so nothing else may be read in them. */
    class Reduced(val phrases: List<String>, val sure: Boolean)

    private val AT = setOf("в", "во", "на", "через", "к", "до", "с", "по")
    private val TIME = Regex(
        "^(?:\\d+(?::\\d+)?|час[а-я]*|минут[а-я]*|секунд[а-я]*|процент[а-я]*|%|утра|вечера|дня|ночи|утром|вечером|днем|ночью|завтра|сегодня|половин[а-я]*|четверт[а-я]*|без|с|" +
            "пол(?:часа|втор[а-я]*|тора|день|ночь|[а-я]+ого)|полудн[а-я]*|максимум|минимум|перв[а-я]*|втор[а-я]*|трет[а-я]*|(?:четвер|пя|шес|седь|вось|девя|деся|одиннадца|двенадца)[а-я]*(?:ого|ый|ой|ую))$",
    )
    private val UNIT = Regex("^(?:час[а-я]*|минут[а-я]*|секунд[а-я]*|процент[а-я]*|%|утра|вечера|дня|ночи)$")

    /** What the contrast may be about before the user's own text starts: the person, the messenger, the words beside the verb. */
    private val HEAD = Regex("^(?:мне|себе|в|во|на|по|через|сообщение|смс|телеграм[а-я]*|телег[аеу]|ватсап[а-я]*|вотсап[а-я]*|вацап[а-я]*|,)$")
    private val MESSENGER = Regex("^(?:телеграм[а-я]*|телег[аеу]|ватсап[а-я]*|вотсап[а-я]*|вацап[а-я]*|смс)$")
    private val ASKING = setOf("почему", "зачем", "как", "что", "где", "когда", "кто", "сколько", "какой", "какая", "какое", "какие", "чем", "если", "ли")
    private val SEARCH = setOf("найди", "поищи", "ищи", "загугли", "погугли", "узнай")
    private const val MAX_SEARCH = 6

    /** «Не звони папе, а маме»: the order behind the refusal. */
    private val DO = mapOf(
        "звони" to "позвони", "набирай" to "набери", "ставь" to "поставь", "заводи" to "заведи", "включай" to "включи", "выключай" to "выключи", "отключай" to "отключи",
        "открывай" to "открой", "запускай" to "запусти", "пиши" to "напиши", "отправляй" to "отправь", "отвечай" to "ответь", "делай" to "сделай", "буди" to "разбуди",
        "читай" to "прочитай", "ищи" to "найди",
    )

    private fun isTime(w: String) = TIME.matches(QuickParser.numbers(w))

    fun reduce(message: String): Reduced? {
        val said = Spoken.lead(message).replace(",", " , ").split(Regex("\\s+")).filter { it.isNotEmpty() }
        val w = said.map(Utterance::plainWord).mapIndexed { i, s -> if (said[i] == ",") "," else s }
        if (w.none { it == "не" || it == "вместо" }) return null
        fun text(tokens: List<String>) = tokens.joinToString(" ").replace(Regex("(?:\\s*,)+"), ",").trim(',', ' ')
        val verb = w.take(5).indexOfFirst(Utterance::writes)
        val reminds = verb >= 0 && w[verb].startsWith("напом")

        /** The end of what is named from [from]: a time, a person, or everything up to a comma. */
        fun end(from: Int): Int {
            var i = from
            if (w.getOrNull(i) in AT) i++
            val v = i
            while (i < w.size && isTime(w[i])) i++
            if (i > v) return i
            if (verb >= 0) {
                if (w.getOrNull(i)?.let(MESSENGER::matches) == true) return i + 1
                val n = QuickParser.personLength(w.drop(i).takeWhile { it != "," })
                return if (n > 0) i + n else i
            }
            while (i < w.size && w[i] != ",") i++
            return i
        }

        /** Whether a contrast at [k] is still about the request, not inside the user's own text. */
        fun beforeText(k: Int): Boolean {
            if (verb < 0 || k <= verb) return true
            var i = verb + 1
            while (i < k) {
                val n = QuickParser.personLength(w.subList(i, k).takeWhile { it != "," })
                i += when { n > 0 -> n; HEAD.matches(w[i]) || reminds && isTime(w[i]) -> 1; else -> return false }
            }
            return true
        }
        fun asSearch(k: Int) = w.take(k).any { it in SEARCH } && (k > MAX_SEARCH || w.take(k).any { it in ASKING })

        // «X, а не Y» and «X, не Y».
        val no = w.indices.firstOrNull { it > 0 && w[it] == "не" && w[it - 1] == "а" }
        val bare = if (no != null) null else w.indices.firstOrNull { it > 0 && w[it] == "не" && w[it - 1] !in setOf("нет", "ой", "лучше", "и") && w.drop(it).none { a -> a == "а" } && alike(w, it) }
        val k = no ?: bare
        if (k != null) {
            val cut = if (no != null) k - 1 else k
            if (!beforeText(cut) || asSearch(cut)) return null
            val y = w.drop(k + 1)
            val x = said.take(cut)
            val lowX = w.take(cut).filter { it != "," }
            if (y.isEmpty() || lowX.isEmpty()) return null
            if (y[0] in setOf("надо", "нужно", "стоит") || lowX.any { it == "не" }) return Reduced(emptyList(), true)
            // «…, а не то обидится»: or else.
            if (y[0] == "то") return Reduced(listOf(text(x)), true)
            // «выключи, а не включи фонарик»: the same thing for both.
            if (lowX.size == 1 && lowX[0] in Utterance.ORDER && y[0] in Utterance.ORDER) return Reduced(listOf(text(x.filter { it != "," } + said.drop(k + 2))), true)
            val stop = end(k + 1)
            if (verb >= 0 && stop == k + 1) return null
            val units = if (isTime(lowX.last()) && !UNIT.matches(lowX.last())) said.subList(k + 1, stop).filter { UNIT.matches(Utterance.plainWord(it)) } else emptyList()
            return Reduced(listOf(text(x) + " " + text(units + said.drop(stop))).map { it.trim() }, true)
        }

        // «не Y, а X».
        val n = w.indexOf("не")
        val a = if (n < 0) -1 else (n + 2 until w.size).firstOrNull { w[it] == "а" } ?: -1
        if (a > 0 && a + 1 < w.size) {
            if (!beforeText(n) || asSearch(n)) return null
            val pre = said.take(n)
            val x = said.drop(a + 1)
            val lowX = w.drop(a + 1)
            if (lowX[0] in setOf("то", "потом", "я", "ты", "он", "она", "они", "мы", "вы")) return null
            if (verb in 0 until n && end(a + 1) == a + 1) return null
            if (pre.any { it != "," }) return Reduced(listOf(text(pre + x)), false)
            val y = said.subList(n + 1, a).filter { it != "," }
            val order = DO[Utterance.plainWord(y[0])]
            // «не ставь будильник на восемь, а на семь»: the rest of the refused order stays.
            if (order != null) {
                val b = if (lowX[0] == order) x.drop(1) else x
                val whole = if (b.isEmpty()) emptyList() else (y.size - 1 downTo 1).map { c -> text(listOf(order) + y.subList(1, c) + b) }
                return Reduced((if (lowX[0] in Utterance.ORDER) listOf(text(x)) else emptyList()) + if (lowX[0] in Utterance.ORDER && lowX[0] != order) emptyList() else whole, true)
            }
            return Reduced(listOf(text(x)), false)
        }

        // «X вместо Y», «вместо Y X».
        val i = w.indexOf("вместо")
        if (i >= 0 && i + 1 < w.size && beforeText(i) && !asSearch(i)) {
            val stop = if (i == 0) w.indexOfFirst { it in Utterance.ORDER }.takeIf { it in 2..4 } ?: return null else if (verb >= 0) end(i + 1) else minOf(w.size, i + 3).takeIf { it == w.size } ?: (i + 2)
            return Reduced(listOf(text(said.take(i) + said.drop(stop))), true)
        }
        return null
    }

    /** «позвони маме, не папе», «на семь, не на восемь»: the same kind of thing on both sides of the «не» at [k]. */
    private fun alike(w: List<String>, k: Int): Boolean {
        val x = w.take(k).filter { it != "," }
        val y = w.drop(k + 1)
        if (x.isEmpty() || y.isEmpty()) return false
        val person = KinNames.person(x.last()) && KinNames.person(y[0]) && !Spoken.nominative(y[0]) && (y.size == 1 || w.any(Utterance::writes))
        return person || y[0] in AT && y[0] in x && y.size > 1 && y.drop(1).all(::isTime) && isTime(x.last())
    }
}

package com.phoneuse.agent.intent

import com.phoneuse.agent.QuickParser

/**
 * GOLOS K97: the same request in other words, for [Utterance] to try when the rules read none as it was said: the words put
 * inside it dropped («открой ну этот телеграм», «что мне там написали»), the infinitive as an order («вайфай включать»), the
 * verb moved to the front, and the reason said after it left out («открой камеру, хочу внука снять»). Nothing here decides:
 * every form still has to be read by the rules word for word, so a word that changes the meaning («не», «или», «умеет»,
 * somebody's name) stays in the phrase and keeps it unread. The user's own text (a message, a search) is not touched.
 */
internal object Reworded {
    private val INSIDE = setOf(
        "ну", "вот", "это", "этот", "эта", "эту", "эти", "этого", "этой", "этом", "этих", "там", "тут", "сейчас", "мне", "нам", "же", "просто", "нынче", "пожалуй", "какую-нибудь", "какой-нибудь", "какое-нибудь", "что-нибудь", "давай",
    )
    private val HESITATION = setOf("ну", "вот", "это", "этот", "эту", "эта")
    private val WHAT_LI = Regex("\\s+что\\s+ли$", RegexOption.IGNORE_CASE)
    private val TO = Regex("(?<=[а-яё]{3})-(?:то|ка)$", RegexOption.IGNORE_CASE)
    private val KEEPS_TO = setOf("что-то", "кто-то", "где-то", "как-то", "какой-то", "какая-то", "какое-то", "какие-то", "когда-то", "куда-то", "почему-то", "чего-то")
    private val SEARCH = setOf("найди", "поищи", "загугли", "погугли", "ищи")
    private val PLACE = Regex("^(?:интернет[а-я]*|инет[а-я]*|сети|гугл[а-я]*|яндекс[а-я]*|ютуб[а-я]*|браузер[а-я]*|картах|карте)$")

    /** An infinitive (and the imperfective order) → the order the rules know. */
    private val ORDER_OF = mapOf(
        "включать" to "включи", "включить" to "включи", "включай" to "включи", "выключать" to "выключи", "выключить" to "выключи", "выключай" to "выключи", "отключать" to "отключи", "отключить" to "отключи",
        "открывать" to "открой", "открыть" to "открой", "запускать" to "запусти", "запустить" to "запусти", "звонить" to "позвони", "позвонить" to "позвони", "набрать" to "набери",
        "читать" to "прочитай", "прочитать" to "прочитай", "почитать" to "прочитай", "ставить" to "поставь", "поставить" to "поставь", "делать" to "сделай", "сделать" to "сделай", "искать" to "найди", "найти" to "найди",
        "идти" to "иди", "вернуться" to "вернись", "листать" to "листай", "убавить" to "убавь", "прибавить" to "прибавь", "напомнить" to "напомни", "писать" to "напиши", "написать" to "напиши", "разбудить" to "разбуди",
    )

    /** «Мне бы», «хочу», «надо»: a wish before the infinitive; anything else there («люблю», «можно ли», «зачем») is no request. */
    private val WISH = Regex("^(?:(?:я|мне|нам|ты|можешь)\\s+)?(?:(?:бы|хочу|хотеть|хотел(?:а)?\\s+бы|надо|нужно|можешь)\\s+)*", RegexOption.IGNORE_CASE)

    private fun low(w: String) = Utterance.plainWord(w)

    fun forms(said: String): List<String> {
        val out = LinkedHashSet<String>()
        val clean = inner(said)
        for (v in listOf(said, clean)) {
            out += v
            order(v)?.let { out += it }
            for (x in listOfNotNull(v, order(v))) front(x)?.let { out += it }
        }
        return out.filter { it.isNotBlank() }
    }

    /** [said] without the words people put inside a request; at least two words must be left («мне уже домой» is no «домой»). */
    private fun inner(said: String): String {
        val all = WHAT_LI.replace(said, "").split(' ').filter { it.isNotEmpty() }.map { if (low(it) in KEEPS_TO) it else TO.replace(it, "") }
        val edge = edge(all)
        // K100: «это таймер на пять минут» tells what it is; only an order after it makes «это» an empty word.
        val named = low(all.firstOrNull().orEmpty()) in setOf("это", "вот") && all.none { low(it) in Utterance.ORDER || low(it) in ORDER_OF || low(it) == "говори" || low(it) == "читай" }
        val head = all.take(edge).filterIndexed { i, w -> (low(w) !in INSIDE || named && i == 0) && !(low(w) == "уже" && i > 0) }
        var tail = all.drop(edge)
        if (edge < all.size && low(all[0]) in SEARCH) tail = tail.dropWhile { low(it) in HESITATION && tail.size > 1 }
        val kept = ArrayList<String>()
        for (w in head) {
            val l = low(w)
            val last = kept.lastOrNull()?.let(::low)
            when {
                l == last -> Unit
                // «сообщение сообщения», «следующую песню следующую»: the word found again.
                last != null && last.length >= STEM && l.take(STEM) == last.take(STEM) -> kept[kept.size - 1] = w
                l.length >= STEM && kept.size >= 2 && low(kept[kept.size - 2]) == l -> Unit
                l == "где" && kept.size == 1 && last == "где" -> Unit
                else -> kept += w
            }
        }
        val res = kept + tail
        return if (res.size >= 2) res.joinToString(" ") else said
    }

    private const val STEM = 5

    /** Where the user's own words start: the text of a message, the words of a search. */
    private fun edge(all: List<String>): Int {
        if (all.isNotEmpty() && low(all[0]) in SEARCH) {
            val at = all.take(MAX_PLACE).indexOfFirst { PLACE.matches(low(it)) }
            if (at > 0) return at + 1
            return all.withIndex().firstOrNull { (i, w) -> i > 0 && low(w) !in INSIDE }?.index ?: all.size
        }
        return Utterance.textAt(all)
    }

    private const val MAX_PLACE = 8

    /** «мне бы фонарик включить», «вайфай включать» → the order first. Only the infinitive at the start or at the end. */
    private fun order(said: String): String? {
        val w = WISH.replace(said, "").split(' ').filter { it.isNotEmpty() }
        if (w.size < 2) return null
        val first = ORDER_OF[low(w.first())]
        val last = ORDER_OF[low(w.last())]
        return when {
            first != null -> (listOf(first) + w.drop(1)).joinToString(" ")
            last != null && w.dropLast(1).none { Spoken.nominative(low(it)) || low(it) in Utterance.ORDER } -> (listOf(last) + w.dropLast(1)).joinToString(" ")
            else -> null
        }
    }

    /** «свет включи на телефоне», «потише сделай …»: the one order after a word or two, put first. */
    private fun front(said: String): String? {
        val w = said.split(' ').filter { it.isNotEmpty() }
        val at = w.indexOfFirst { low(it) in Utterance.ORDER }
        if (at !in 1..2 || at == w.size - 1 || w.count { low(it) in Utterance.ORDER } != 1 || Utterance.writes(low(w[at]))) return null
        if (w.take(at).any { Spoken.nominative(low(it)) || low(it) in STOPS || Spoken.past(low(it)) }) return null
        // «плохо мне, позвони в скорую»: what stands before a call is no part of it, unless it is the person.
        if (low(w[at]) in setOf("позвони", "набери", "перезвони", "соедини", "вызови") && w.take(at).none { com.phoneuse.agent.skills.KinNames.known(low(it)) }) return null
        return (listOf(w[at]) + w.take(at) + w.drop(at + 1)).joinToString(" ")
    }

    private val STOPS = setOf("не", "нет", "нельзя", "и", "а", "но", "или", "если", "когда", "кто", "что", "он", "она", "они", "ты", "вы", "я", "мы", "там", "говорит", "скажи")

    // ---- the reason after the request ----------------------------------------------------------------------------------

    private val REASON = setOf("хочу", "хочется", "надо", "нужно", "чтобы", "чтоб", "буду", "будем", "я", "мы", "у", "потому", "собираюсь", "ничего")
    private val NOT_REASON = setOf(
        "не", "нет", "и", "а", "но", "или", "если", "когда", "пока", "потом", "затем", "лучше", "вернее", "точнее", "ой", "говорит", "говорят", "просит", "кричит", "велит", "пишет", "спрашивает", "ты", "вы", "он", "она", "они", "тебе",
        "тебя", "тобой", "вас", "вам", "только", "кроме", "завтра", "вечером", "утром", "днем", "ночью", "ли", "стоп", "отмена",
    )
    private val AT = setOf("в", "во", "на", "через", "к", "до", "с", "со", "по", "из", "от", "для", "про", "под", "за", "как", "что", "где", "кто")
    private val INFINITIVE = Regex("^[а-я]{2,}(?:ть|ться|ти|чь)$")
    private val GOES_ON = Regex("^[а-я]{2,}(?:ит|ет|ят|ут|ют|ат)(?:ся)?$")

    /** The longest start of [said] that [reads] takes, when all that follows is why it is wanted; null: no such start. */
    fun withoutReason(said: String, reads: (String) -> Boolean): String? {
        val w = said.split(' ').filter { it.isNotEmpty() }
        if (w.size < 4 || low(w[0]) !in Utterance.ORDER && w.none { low(it) in Utterance.ORDER } || Utterance.textAt(w) < w.size || low(w[0]) in SEARCH) return null
        for (cut in w.size - 2 downTo 2) {
            if (!reason(w.drop(cut).map(::low))) continue
            val head = w.take(cut).joinToString(" ")
            if (harmless(head) && reads(head)) return head
        }
        return null
    }

    private fun reason(tail: List<String>): Boolean {
        if (tail.size > MAX_REASON || tail.first() in AT || tail.any { it in NOT_REASON || it in Utterance.ORDER || Spoken.nominative(it) || QuickParser.numbers(it).any(Char::isDigit) } || Spoken.told(tail)) return false
        return tail.first() in REASON || INFINITIVE.matches(tail.last()) || tail.last() in WANTED && tail.any(INFINITIVE::matches) || GOES_ON.matches(tail.first()) || tail.size >= 2 && GOES_ON.matches(tail[1])
    }

    private val WANTED = setOf("надо", "нужно", "хочу")

    private const val MAX_REASON = 8

    /** Not the line, a message or the screen's own words: there a tail is more likely somebody else's speech. */
    private fun harmless(head: String): Boolean = when (val q = com.phoneuse.agent.QuickIntent.parse(head)) {
        null -> com.phoneuse.eyesfree.EyesFreeCommand.parse(head) == null
        is com.phoneuse.agent.QuickIntent.PhoneCall, is com.phoneuse.agent.QuickIntent.Message, is com.phoneuse.agent.QuickIntent.ReplyLast, is com.phoneuse.agent.QuickIntent.SendSelf,
        is com.phoneuse.agent.QuickIntent.Redial, com.phoneuse.agent.QuickIntent.ClearNotices,
        -> false
        else -> q != com.phoneuse.agent.QuickIntent.Stop
    }
}

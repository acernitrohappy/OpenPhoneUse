package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.intent.Spoken
import com.phoneuse.i18n.tr
import com.phoneuse.routine.Reminder
import com.phoneuse.routine.ReminderTime
import com.phoneuse.voice.SpeechPace
import com.phoneuse.voice.headset.LockedHandsFree
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/** GOLOS K100: what [QuickExtras] does without the model ([QuickIntent.Extra]). */
sealed interface QuickExtra {
    /** «Говори медленнее» (-1), «быстрее» (+1), «с обычной скоростью» (0). */
    data class SpeechRate(val step: Int) : QuickExtra

    /** «Отмени будильник», «отключи будильник на семь» ([at], minutes of the day). */
    data class CancelAlarm(
        val at: Int? = null,
        /** «на семь»: the morning's or the evening's. */
        val bare: Boolean = false,
        /** K104: days from today, when the day was named. */
        val day: Int? = null,
        /** K104: «утренний», «вечером»: the hours it may ring at. */
        val hours: IntRange? = null,
        /** K104: «который звонит». */
        val rings: Boolean = false,
        /** K104: the alarm (epoch minute) the user's «да» was given for. */
        val sure: Long? = null,
    ) : QuickExtra

    /** «Запиши заметку купить молоко»; an empty [text]: asked what to write. */
    data class Note(val text: String) : QuickExtra

    /** «Какая завтра погода в Софии»: [query] for a web search, offered, never made by itself. */
    data class Weather(val query: String) : QuickExtra

    /** K103: «какие у меня напоминания». */
    data object Reminders : QuickExtra

    /** K103: «удали напоминание про таблетки»; [all] of them; [sure]: the ids the user's «да» was given for. */
    data class ForgetReminder(val about: String, val all: Boolean = false, val sure: Set<Long> = emptySet()) : QuickExtra

    /** K103: «напоминай каждый день в девять …»: [alarm], the words of a repeating alarm to offer instead, or null: no time said. */
    data class RepeatReminder(val alarm: String?) : QuickExtra

    /** K103: «кто звонит». */
    data object WhoCalls : QuickExtra
}

/** What the phone does for [QuickExtras]; Android's is [com.phoneuse.phone.AndroidExtras], set when the app starts. */
interface ExtraDevice {
    /** The next alarm; [fromClock]: it is the clock app's, the one [dismissAlarm] speaks to. */
    class NextAlarm(val at: ZonedDateTime, val fromClock: Boolean)

    fun nextAlarm(): NextAlarm?

    /** Whether an alarm is heard now. */
    fun alarmRings(): Boolean

    /** Asks the clock app to call off the alarm at [at]; false: no app took it (always for null: K104, see [QuickExtras]). */
    fun dismissAlarm(at: ZonedDateTime?): Boolean

    /** Opens a new note with [text] in a notes app; the app's name, or null when the phone has none for it. */
    fun openNote(text: String): String?

    /** K103: the reminders still to come, the nearest first. */
    fun reminders(): List<Reminder> = emptyList()

    fun removeReminders(ids: Set<Long>) {}

    /** K103: the name on the call that rings or goes on, or null: none, or not known. */
    fun caller(): String? = null

    fun phoneRings(): Boolean = false
}

/** GOLOS K100: the words of [QuickExtra], read only as a whole phrase. */
internal object ExtraWords {
    /** [t]: the phrase as [QuickParser.parse] reads it; [raw]: as the user said it. */
    fun parse(t: String, raw: String): QuickExtra? = rate(t) ?: cancel(t) ?: reminders(t) ?: note(raw) ?: weather(t)

    // ---- K103: the reminders, the call that rings --------------------------------------------------------------------------

    private val LIST = Regex("^(?:(?:какие|покажи|прочитай|прочти|назови|перечисли|есть(?:\\s+ли)?|сколько|что)\\s+(?:(?:у\\s+меня|мои|мне|все|там|есть|стоят|в)\\s+)*|мои\\s+)напоминани(?:я|й|ях)(?:\\s+(?:у\\s+меня|есть|стоят|на\\s+сегодня|на\\s+завтра))*$")
    private val FORGET = Regex("^(?:удали|удалить|отмени|отменить|убери|сотри|сними)\\s+(?:мне\\s+)?(?:(?:это|мое|последнее|все|мои)\\s+)*напоминани(?:е|я)(?:\\s+(?:(?:про|о|об|насчет)\\s+)?(.+))?$")
    private val SURE = Regex("^удали напоминание №([\\d,]+)$")
    private val CALLS = Regex("^(?:а\\s+)?(?:кто\\s+(?:(?:это|там|мне|сейчас)\\s+)*звонит(?:\\s+(?:мне|сейчас|там))*|от\\s+кого\\s+(?:сейчас\\s+)?звонок|чей\\s+(?:это\\s+)?звонок)$")

    fun reminders(t: String): QuickExtra? {
        if (CALLS.matches(t)) return QuickExtra.WhoCalls
        if (LIST.matches(t)) return QuickExtra.Reminders
        SURE.matchEntire(t.replace(" , ", ","))?.let { m -> return QuickExtra.ForgetReminder("", sure = m.groupValues[1].split(',').mapNotNull(String::toLongOrNull).toSet()) }
        FORGET.matchEntire(t)?.let { m -> return QuickExtra.ForgetReminder(m.groupValues[1].trim(), all = Regex("(?<![а-я])все(?![а-я])").containsMatchIn(t.substringBefore("напоминани"))) }
        return repeat(t)
    }

    private val AGAIN = Regex("^(?:(?:пожалуйста|мне)\\s+)*(?:напоминай(?:те)?|напомни(?:те)?)(?:\\s+мне)?(?![а-я])")

    /** «напоминай каждый день в девять пить таблетки»: reminders do not repeat, an alarm does. */
    private fun repeat(t: String): QuickExtra? {
        val verb = AGAIN.find(t) ?: return null
        val (rest, days) = RepeatDays.take(t.substring(verb.range.last + 1).trim()) ?: return null
        // The time by the reminder's own rules.
        val r = QuickParser.remind("напомни $rest") as? QuickIntent.Remind
        val a = r?.at?.takeIf { it.inSeconds == null } ?: return QuickExtra.RepeatReminder(null)
        val hour = if (r.bare && a.hour < NearHour.MORNING) a.hour + 12 else a.hour
        return QuickExtra.RepeatReminder("поставь будильник на %d:%02d %s".format(hour, a.minute, RepeatDays.words(days)))
    }

    private fun words(t: String) = t.split(' ').filter { it.isNotEmpty() && it != "," }

    // ---- the speech rate ---------------------------------------------------------------------------------------------------

    private val SPEAK = setOf("говори", "говорите", "говорить", "читай", "читайте", "читать", "рассказывай", "произноси", "речь", "речи", "темп", "скорость", "скоростью", "темпом", "голос", "говоришь", "читаешь", "speak", "talk", "speech")
    private val SLOWER = Regex("^(?:по)?медленн?е(?:е|й)$|^slower$")
    private val FASTER = Regex("^(?:по)?быстре(?:е|й)$|^faster$")
    private val AROUND = setOf("ты", "мне", "чуть", "чуть-чуть", "чуточку", "немного", "немножко", "еще", "а", "сделай", "поставь", "давай", "можешь", "с", "на", "в", "свою", "твою", "так", "намного", "гораздо", "сильно", "please", "a", "bit", "little")
    private val TOO = setOf("слишком", "очень", "больно", "сильно", "чересчур", "как-то", "too")

    /** K103: «ты слишком быстро говоришь, помедленней»: every part of it says the same thing. */
    fun rate(t: String): QuickExtra? {
        val said = t.replace(Regex("^(?:ты\\s+)?(?:тараторишь|частишь)(?:\\s*,)?\\s+"), "").replace(Regex("(?<=(?:говоришь|читаешь))\\s+(?=(?:давай\\s+)?(?:по)?(?:медленн|быстре))"), " , ")
        if (said == "тараторишь" || said == "ты тараторишь") return QuickExtra.SpeechRate(-1)
        val parts = said.split(",").map { it.trim() }.filter { it.isNotEmpty() }.map(::ratePart)
        return parts.firstOrNull()?.takeIf { first -> parts.all { it == first } }
    }

    private fun ratePart(t: String): QuickExtra? {
        val w = words(t)
        if (w.isEmpty() || w.size > 9) return null
        val spoken = w.any { it in SPEAK }
        val slow = w.count(SLOWER::matches)
        val fast = w.count(FASTER::matches)
        fun only(vararg more: String) = w.all { it in SPEAK || it in AROUND || SLOWER.matches(it) || FASTER.matches(it) || it in more }
        if ("говоришь" in w || "читаешь" in w) {
            // «ты слишком быстро говоришь»: a complaint is the request; «ты говоришь быстрее» is only told.
            if (w.none { it in TOO } || !w.all { it in SPEAK || it in AROUND || it in TOO || it == "быстро" || it == "медленно" }) return null
            return when { "быстро" in w && "медленно" !in w -> QuickExtra.SpeechRate(-1); "медленно" in w && "быстро" !in w -> QuickExtra.SpeechRate(1); else -> null }
        }
        // «не так быстро», «говори не быстро», «не торопись».
        if ("не" in w) {
            if (t == "не торопись" || t == "не тараторь" || t == "не спеши") return QuickExtra.SpeechRate(-1)
            if (slow + fast > 0 || !w.all { it in SPEAK || it in AROUND || it in TOO || it in setOf("не", "быстро", "медленно") } || !spoken && "так" !in w) return null
            return when { "быстро" in w && "медленно" !in w -> QuickExtra.SpeechRate(-1); "медленно" in w && "быстро" !in w && spoken -> QuickExtra.SpeechRate(1); else -> null }
        }
        if (spoken && w.any { it in USUAL } && w.all { it in SPEAK || it in AROUND || it in USUAL || it == "как" || it == "обычно" || it == "верни" }) return QuickExtra.SpeechRate(0)
        val size = when {
            slow > 0 && fast == 0 && only() -> -1
            // «быстрее» alone hurries anybody; the rate only when speaking is named.
            fast > 0 && slow == 0 && spoken && only() -> 1
            // «скорость речи поменьше», «убавь темп речи».
            w.any { it == "скорость" || it == "темп" } && w.any { it == "речи" || it == "голоса" } && w.all { it in SPEAK || it in AROUND || it in MORE || it in LESS || it == "голоса" } ->
                (if (w.any { it in MORE }) 1 else 0) - (if (w.any { it in LESS }) 1 else 0)
            w.size == 2 && w.any { it == "говори" || it == "читай" } && w.any { it == "медленно" } -> -1
            else -> 0
        }
        return if (size == 0) null else QuickExtra.SpeechRate(size)
    }

    private val USUAL = setOf("обычной", "обычном", "обычную", "обычный", "нормальной", "нормально", "нормальном", "нормальную", "прежней", "прежнюю", "обычно")
    private val MORE = setOf("больше", "побольше", "прибавь", "увеличь", "выше", "повыше")
    private val LESS = setOf("меньше", "поменьше", "убавь", "уменьши", "ниже", "пониже")

    // ---- an alarm called off -----------------------------------------------------------------------------------------------

    private val OFF = setOf("отмени", "отмените", "отменить", "выключи", "выключите", "выключить", "отключи", "отключите", "отключить", "убери", "уберите", "убрать", "удали", "удалить", "сними", "снять", "сбрось", "останови", "заглуши")
    private val ALARM = Regex("^будил(?:ьн|н)(?:ик|ика|ек|ичек)$")
    private val NEAR = setOf("мой", "этот", "мне", "мне", "ближайший", "следующий", "сегодняшний", "завтрашний", "утренний", "вечерний", "ежедневный", "который", "у", "меня", "стоит", "звонит", "звенит", "поставленный")

    private val SURE_ALARM = Regex("^отмени будильник №(\\d+)$")
    private val MORNING = setOf("утренний", "утром", "утра")
    private val EVENING = setOf("вечерний", "вечером", "вечера")

    /** «Все будильники» and other words are left to the clock app's own screen, as before. */
    fun cancel(t: String): QuickExtra? {
        SURE_ALARM.matchEntire(t)?.let { m -> return QuickExtra.CancelAlarm(sure = m.groupValues[1].toLongOrNull() ?: return null) }
        val w = words(t)
        if (w.size > 10 || w.count { it in OFF } != 1 || w.count(ALARM::matches) != 1) return null
        val rest = w.filter { it !in OFF && !ALARM.matches(it) && it !in NEAR }
        if (!rest.all(QuickParser::timely)) return null
        // K104: every word that says which alarm it is counts: «завтрашний» is not the one that rings tonight.
        val days = listOfNotNull(0.takeIf { "сегодня" in w || "сегодняшний" in w }, 1.takeIf { "завтра" in w || "завтрашний" in w }, 2.takeIf { "послезавтра" in w })
        if (days.size > 1 || w.any(MORNING::contains) && w.any(EVENING::contains)) return null
        val part = when { w.any(MORNING::contains) -> 4..11; w.any(EVENING::contains) -> 16..23; else -> null }
        val ask = QuickExtra.CancelAlarm(day = days.firstOrNull(), hours = part, rings = "звонит" in w || "звенит" in w)
        val said = rest.filter { it !in setOf("сегодня", "завтра", "послезавтра") }.joinToString(" ")
        if (said.split(' ').all { it.isEmpty() || it == "на" || it == "в" || it in MORNING || it in EVENING }) return ask
        val a = QuickParser.clock(QuickParser.numbers(said))?.takeIf { it.inSeconds == null } ?: return null
        return ask.copy(at = a.hour * 60 + a.minute, bare = a.hour in 1..11 && !QuickParser.dayPart(said))
    }

    // ---- a note --------------------------------------------------------------------------------------------------------------

    private val NOTE = Regex(
        "^(?:(?:запиши|запишите|сделай|создай|добавь|напиши|сохрани|оставь)\\s+(?:мне\\s+|себе\\s+)?(?:новую\\s+|одну\\s+)?(?:(?:в|во)\\s+)?замет(?:ку|ки|ках)|новая\\s+заметка|заметка)(?![а-я])\\s*[:,—-]?\\s*(?:(?:о\\s+том\\s*,?\\s+)?что(?:бы)?\\s+(?=\\S))?(.*)$",
    )
    private val WRITE_DOWN = Regex("^(?:запиши|запишите)\\s*[:,]?\\s+(?:(?:мне|себе|пожалуйста)\\s+)*(?:что\\s+)?([а-я0-9-]+)(?:\\s.*)?$")

    /** «Запиши меня к врачу», «запиши видео», «запиши путь»: another thing than a note. */
    private val NOT_NOTE = setOf(
        "меня", "нас", "его", "ее", "их", "маму", "папу", "сына", "дочку", "внука", "видео", "аудио", "голос", "голосовое", "звук", "разговор", "звонок", "песню", "музыку", "экран", "путь", "маршрут", "как", "контакт",
        "в", "на", "к", "это", "слово", "сообщение", "диктофон", "диктофоном", "фильм", "передачу", "все", "то", "за", "и", "навык", "команду", "избранное", "нет", "не",
    )

    fun note(raw: String): QuickExtra? {
        val said = raw.trim().replace(Regex("\\s+"), " ")
        val low = said.lowercase().replace('ё', 'е')
        if (low.length != said.length) return null
        if (Regex("^(?:запиши|сделай|создай|добавь|новая|напиши)\\s+(?:мне\\s+|новую\\s+)?заметк[ау]$").matches(low.trimEnd('.', '!'))) return QuickExtra.Note("")
        // K103: «запиши мне, запиши купить …»: the same order begun again.
        Regex("^(запиши|запишите|сделай|создай|добавь|сохрани)\\s+(?:(?:мне|себе|ну|вот|заметку)\\s*,?\\s+)*(?=\\1(?![а-я]))").find(low)?.let { return note(said.substring(it.range.last + 1)) }
        val at = NOTE.matchEntire(low)?.groups?.get(1)?.range?.first?.takeIf { it < said.length && !low.startsWith("заметка") }
            ?: WRITE_DOWN.matchEntire(low)?.groups?.get(1)?.takeIf { it.value !in NOT_NOTE && !com.phoneuse.agent.skills.KinNames.known(it.value) }?.range?.first ?: return null
        val text = said.substring(at).trim().trimEnd('.').trim()
        return if (text.isEmpty()) null else QuickExtra.Note(text.replaceFirstChar { it.uppercase() })
    }

    // ---- the weather ---------------------------------------------------------------------------------------------------------

    private val WEATHER = Regex("^(?:погод[ауые]|погодой|прогноз|прогнозом|градус(?:ов|а)?|температура|дождь|дождя|снег|снега|гроза|мороз|холодно|тепло|жарко|прохладно|ветер|осадки)$")
    private val ASKS = setOf("какая", "какой", "какую", "что", "сколько", "будет", "ли", "скажи", "подскажи", "узнай", "покажи", "расскажи", "прогноз", "ждать", "ожидается")
    private val WHEN = setOf("сегодня", "завтра", "послезавтра", "сейчас", "утром", "днем", "вечером", "ночью", "неделю", "выходные")
    private val WITH = setOf("там", "тут", "идет", "у", "нас", "мне", "на", "за", "улице", "улицей", "окном", "дворе", "с", "а", "по", "погоды", "погоду", "какая-нибудь", "ну", "пожалуйста", "или", "нет")
    private val PLACE = Regex("(?<![а-я])(?:в|во)\\s+([а-я-]{3,}(?:\\s+[а-я-]{4,})?)$")

    fun weather(t: String): QuickExtra? {
        val place = PLACE.find(t)?.groupValues?.get(1)?.takeIf { p -> p.split(' ').none { it in WHEN || it in WITH || it in ASKS || QuickParser.timely(it) || it.startsWith("телефон") || it.startsWith("приложени") } }
        val w = words(if (place != null) PLACE.replace(t, "") else t)
        if (w.isEmpty() || w.size > 9 || w.none(WEATHER::matches) || !w.all { WEATHER.matches(it) || it in ASKS || it in WHEN || it in WITH }) return null
        val named = w.any { it.startsWith("погод") || it == "прогноз" }
        // «сколько градусов в духовке»: no weather there.
        if (!named && place != null && w.any { it.startsWith("градус") || it == "температура" }) return null
        // «холодно», «дождь» alone are told, not asked; «сколько градусов» only of the street.
        if (!named && w.none { it in ASKS }) return null
        if (w.any { it.startsWith("градус") || it == "температура" } && !named && w.none { it == "улице" || it == "улицей" || it == "окном" || it == "дворе" || it in WHEN }) return null
        if (named && w.none { it in ASKS } && w.any { it !in WHEN && it !in setOf("на") && !it.startsWith("погод") }) return null
        val day = w.firstOrNull { it in WHEN && it != "сейчас" }
        return QuickExtra.Weather(listOfNotNull("погода", place?.let { "в $it" }, day?.let { if (it == "неделю" || it == "выходные") "на $it" else it }).joinToString(" "))
    }
}

/** GOLOS K100: the days an alarm repeats on, taken out of the words of a request. */
internal object RepeatDays {
    private const val B = "(?<![а-я0-9])"
    private const val E = "(?![а-я0-9])"
    private val ALL = DayOfWeek.values().toList()
    private val WORKING = ALL.take(5)
    private val WEEKEND = ALL.drop(5)
    private val STEMS = listOf("понедельник", "вторник", "сред", "четверг", "пятниц", "суббот", "воскресень")
    private const val DAY = "(?:понедельник(?:ам)?|вторник(?:ам)?|сред(?:у|ам)|четверг(?:ам)?|пятниц(?:у|ам)|суббот(?:у|ам)|воскресень(?:е|ям))"

    private val DAILY = Regex("$B(?:на\\s+)?(?:каждый\\s+(?:божий\\s+)?день|каждые\\s+сутки|ежедневн[а-я]*)$E")
    private val MORNINGS = Regex("$B(?:на\\s+)?каждое\\s+утро$E")
    private val EVENINGS = Regex("$B(?:на\\s+)?каждый\\s+вечер$E")
    private val WEEKDAYS = Regex("$B(?:по\\s+(?:будням|будним\\s+дням|рабочим\\s+дням)|в\\s+будни(?:е\\s+дни)?|на\\s+будни(?:е\\s+дни)?|каждый\\s+(?:будний|рабочий)\\s+день|кроме\\s+выходных)$E")
    private val WEEKENDS = Regex("$B(?:по\\s+выходным(?:\\s+дням)?|(?:в|на|каждые)\\s+выходные)$E")
    private val NAMED = Regex("$B(?:по\\s+|(?:в\\s+)?кажд(?:ый|ую|ое)\\s+)$DAY(?:\\s*(?:,|и|,\\s*и)\\s*(?:по\\s+|кажд(?:ый|ую|ое)\\s+)?$DAY)*$E")

    private const val OF = "(?:понедельника|вторника|среды|четверга|пятницы|субботы|воскресенья)"

    /** K104: «каждый день кроме воскресенья»; the days left out. */
    private val EXCEPT = Regex("$B(?:кроме|исключая|но\\s+не\\s+в|только\\s+не\\s+в)\\s+(выходных|(?:$OF|$DAY)(?:\\s*(?:,|и|,\\s*и)\\s*(?:$OF|$DAY))*)$E")
    private val EXCEPT_ANY = Regex("$B(?:кроме|исключая|не|без\\s+выходных)$E")

    private fun named(text: String) = (listOf("понедельник", "вторник", "сред", "четверг", "пятниц", "суббот", "воскресень")).withIndex().filter { (_, s) -> s in text }.map { ALL[it.index] }

    private val ONCE = Regex("$B(?:в|во|на)\\s+$DAY(?:\\s*(?:,|и|,\\s*и)\\s*(?:(?:в|во|на)\\s+)?$DAY)*$E")

    /** K103: «на субботу и воскресенье»: days named once, as [take]. */
    fun once(t: String): Pair<String, List<DayOfWeek>>? {
        val m = ONCE.find(t) ?: return null
        return ONCE.replace(t, " ").replace(Regex("\\s+"), " ").trim(' ', ',') to STEMS.withIndex().filter { (_, s) -> Regex(s).containsMatchIn(m.value) }.map { ALL[it.index] }
    }

    /** [days] as [take] reads them back: «каждый день», «по субботам и воскресеньям». */
    fun words(days: List<DayOfWeek>): String = when (days) {
        ALL -> "каждый день"
        WORKING -> "по будням"
        else -> "по " + days.joinToString(" и ") { listOf("понедельникам", "вторникам", "средам", "четвергам", "пятницам", "субботам", "воскресеньям")[it.value - 1] }
    }

    /** K104: whether [t] leaves some days out in words [take] did not read. */
    fun excepts(t: String): Boolean = EXCEPT_ANY.containsMatchIn(t)

    /** [t] without the days, and the days in order; null when it names none. */
    fun take(t: String): Pair<String, List<DayOfWeek>>? {
        EXCEPT.find(t)?.let { m ->
            val rest = t.removeRange(m.range).replace(Regex("\\s+"), " ").trim(' ', ',')
            val out = if (m.groupValues[1] == "выходных") WEEKEND else named(m.groupValues[1])
            // «кроме воскресенья» with no other days said is every other day too.
            val (left, days) = take(rest) ?: (rest to ALL)
            return (left to days - out.toSet()).takeIf { out.isNotEmpty() && it.second.isNotEmpty() }
        }
        val every = Regex("$B(?:только\\s+)(?=(?:по|в|на|кажд))").replace(t, "")
        if (every != t) return take(every)
        if (DAILY.containsMatchIn(t) && Regex("${B}без\\s+выходных$E").containsMatchIn(t)) return take(Regex("${B}без\\s+выходных$E").replace(t, " "))
        fun cut(re: Regex, with: String = " ") = re.replace(t, with).replace(Regex("\\s+"), " ").trim(' ', ',')
        return when {
            WEEKDAYS.containsMatchIn(t) -> cut(Regex("(?:${DAILY.pattern}\\s*,?\\s*)?${WEEKDAYS.pattern}")) to WORKING
            WEEKENDS.containsMatchIn(t) -> cut(WEEKENDS) to WEEKEND
            NAMED.containsMatchIn(t) -> cut(NAMED) to STEMS.withIndex().filter { (_, s) -> Regex(s).containsMatchIn(NAMED.find(t)!!.value) }.map { ALL[it.index] }
            DAILY.containsMatchIn(t) -> cut(DAILY) to ALL
            MORNINGS.containsMatchIn(t) -> cut(MORNINGS, " утром ") to ALL
            EVENINGS.containsMatchIn(t) -> cut(EVENINGS, " вечером ") to ALL
            else -> null
        }
    }
}

/**
 * GOLOS K100: which moment a reminder means. «В четыре» said in the evening is four in the afternoon of the next day, not the
 * middle of the night: of the two hours the words fit, the nearest one people are awake at. «Утра», «ночи», «16:00» are kept.
 * The runner always says the moment it took.
 */
internal object NearHour {
    const val MORNING = 6
    private val AWAKE = MORNING..23

    /** An hour of the night is meant only when it is about to come («в час» at half past midnight). */
    private const val SOON_MINUTES = 60L

    /** The moment of [r] counted from [from]; null: the day named is today and the time has passed. */
    fun at(r: QuickIntent.Remind, from: ZonedDateTime): ZonedDateTime? {
        val a = r.at
        a.inSeconds?.let { return from.plusSeconds(it.toLong()) }
        val today = from.toLocalDate()
        val hours = if (r.bare) listOf(a.hour % 12, a.hour % 12 + 12) else listOf(a.hour)
        fun on(day: LocalDate): ZonedDateTime? {
            val left = hours.map { day.atTime(it, a.minute).atZone(from.zone) }.filter { it.isAfter(from) }
            return left.firstOrNull { !r.bare || it.hour in AWAKE || it.isBefore(from.plusMinutes(SOON_MINUTES + 1)) } ?: if (day == today) null else left.lastOrNull()
        }
        return when {
            // «в среду в одиннадцать» on a Wednesday evening is the next one's morning: today is called «сегодня».
            r.day != null -> today.with(TemporalAdjusters.nextOrSame(r.day)).let { d ->
                val first = d.atTime(hours.first { !r.bare || it in AWAKE }, a.minute).atZone(from.zone)
                if (first.isAfter(from)) first else first.plusWeeks(1)
            }
            r.inDays != null -> on(today.plusDays(r.inDays.toLong()))
            a.tomorrow -> on(today.plusDays(1))
            else -> on(today) ?: on(today.plusDays(1))
        }
    }

    val PASSED: String get() = tr("That time has already passed today. Say it with «tomorrow», for example.", "오늘 그 시간은 이미 지났어요. 예를 들어 «내일»이라고 말해 주세요.")
}

/** GOLOS K100: does [QuickExtra] and says honestly what came of it. */
internal object QuickExtras {
    @Volatile var device: ExtraDevice? = null

    /**
     * GOLOS K100: with no model set up: what is left to say honestly of [message] when the phone could not do it ([run] gave
     * null), or null. With a model the weather and the note are the model's, as before.
     */
    fun withoutModel(message: String): AgentEvent.Finished? {
        return when (val what = (QuickIntent.parse(message) as? QuickIntent.Extra)?.what) {
            is QuickExtra.Weather -> {
                FuzzyAsk.askPhrase("загугли ${what.query}")
                done(tr("I cannot know the weather without the internet. Search the web for «${what.query}»? Yes or no.", "인터넷 없이는 날씨를 알 수 없어요. 인터넷에서 «${what.query}»을(를) 찾을까요? 예 또는 아니요."))
            }
            is QuickExtra.Note -> failed(
                tr(
                    "This phone has no notes app that takes a text from me, so the note is not written. I can remind you: say «remind me tomorrow at nine» and the text.",
                    "이 휴대폰에는 글을 받아 주는 메모 앱이 없어서 메모를 적지 못했어요. 대신 알려 드릴 수 있어요: «내일 9시에 알려 줘»와 내용을 말해 주세요.",
                ),
            )
            else -> null
        }
    }

    /** The end of the run; null: not to be done here (the clock app's screen, [withoutModel] or the model goes on). */
    suspend fun run(what: QuickExtra, wait: suspend (Long) -> Unit = { delay(it) }): AgentEvent.Finished? {
        if (LockedHandsFree.isActive && what !is QuickExtra.SpeechRate && what !is QuickExtra.Weather) {
            return failed(tr("The phone is locked: unlock it for this.", "휴대폰이 잠겨 있어요: 이 일은 잠금을 풀고 해 주세요."))
        }
        return when (what) {
            is QuickExtra.SpeechRate -> done(rate(what.step))
            is QuickExtra.CancelAlarm -> cancel(what, wait)
            is QuickExtra.Note -> note(what.text)
            is QuickExtra.Weather -> null
            QuickExtra.Reminders -> device?.let { d -> done(listed(d.reminders())) }
            is QuickExtra.ForgetReminder -> device?.let { forget(what, it) }
            is QuickExtra.RepeatReminder -> if (what.alarm == null) {
                done(tr("I cannot repeat a reminder, but an alarm can repeat. Say, for example: «set an alarm for nine every day».", "알림은 반복할 수 없지만 알람은 반복할 수 있어요. 예: «매일 9시 알람 맞춰 줘»."))
            } else {
                FuzzyAsk.askPhrase(what.alarm)
                done(tr("I cannot repeat a reminder yet. Do «${what.alarm}» instead? Yes or no.", "아직 알림을 반복할 수 없어요. 대신 «${what.alarm}» 할까요? 예 또는 아니요."))
            }
            QuickExtra.WhoCalls -> device?.let { d ->
                val name = d.caller()
                done(
                    when {
                        name != null -> tr("The call: $name.", "전화: $name.")
                        d.phoneRings() -> tr("The phone rings, but I cannot see who it is.", "전화가 울리지만 누구인지 보이지 않아요.")
                        else -> tr("Nobody is calling now. To hear who called, say «who called me».", "지금 걸려 온 전화가 없어요. 누가 전화했는지 들으려면 «누가 전화했어»라고 말해 주세요.")
                    },
                )
            }
        }
    }

    private fun shown(r: Reminder): String {
        val now = ZonedDateTime.now()
        return ReminderTime.describe(Instant.ofEpochMilli(r.at).atZone(now.zone), now) + " — " + r.text
    }

    /** K106: the first [SAID] and how many more there are; what is to be deleted is always named whole. */
    private fun named(all: List<Reminder>): String {
        val first = all.take(SAID).joinToString("; ", transform = ::shown)
        val left = all.size - SAID
        return if (left > 0) first + tr("; and ${left} more", " 외 ${left}개") else first
    }

    private fun listed(all: List<Reminder>): String =
        if (all.isEmpty()) tr("There are no reminders.", "알림이 없어요.") else tr("Reminders: ${named(all)}.", "알림: ${named(all)}.")

    /** Never at once: what is to be deleted is named, and only a «да» deletes it. */
    private fun forget(ask: QuickExtra.ForgetReminder, d: ExtraDevice): AgentEvent.Finished {
        val all = d.reminders()
        if (ask.sure.isNotEmpty()) {
            val gone = all.filter { it.id in ask.sure }
            if (gone.isEmpty()) return done(tr("There is no such reminder any more.", "그 알림은 이제 없어요."))
            d.removeReminders(gone.map { it.id }.toSet())
            return if (d.reminders().none { it.id in ask.sure }) done(tr("Deleted: ${gone.joinToString("; ", transform = ::shown)}.", "지웠어요: ${gone.joinToString("; ", transform = ::shown)}.")) else failed(tr("Could not delete the reminder.", "알림을 지우지 못했어요."))
        }
        if (all.isEmpty()) return done(listed(all))
        val stems = ask.about.split(' ').filter { it.length > 2 }.map { it.take(STEM) }
        val found = if (stems.isEmpty()) all else all.filter { r -> r.text.lowercase().replace('ё', 'е').split(Regex("[^а-яa-z0-9]+")).let { w -> stems.all { s -> w.any { it.startsWith(s) } } } }
        if (found.isEmpty()) return done(tr("I found no such reminder.", "그런 알림을 찾지 못했어요.") + " " + listed(all))
        if (found.size > 1 && !ask.all) return done(tr("Which one should I delete? Say it with a word of it.", "어느 것을 지울까요? 내용의 단어를 함께 말해 주세요.") + " " + listed(found))
        FuzzyAsk.askPhrase("удали напоминание №" + found.joinToString(",") { it.id.toString() })
        return done(tr("Delete: ${found.joinToString("; ", transform = ::shown)}? Yes or no.", "지울까요: ${found.joinToString("; ", transform = ::shown)}? 예 또는 아니요."))
    }

    private const val SAID = 5
    private const val STEM = 5

    private fun done(text: String) = AgentEvent.Finished(text, false, TaskStatus.COMPLETED)

    private fun failed(why: String) = AgentEvent.Finished("", false, TaskStatus.FAILED, why)

    private fun rate(step: Int): String {
        if (step == 0) {
            SpeechPace.reset()
            return tr("I speak at the usual speed again.", "다시 보통 속도로 말할게요.")
        }
        val moved = SpeechPace.move(step)
        return when {
            step < 0 && moved -> tr("I will speak slower.", "더 천천히 말할게요.")
            step < 0 -> tr("I cannot speak any slower.", "더 천천히는 말할 수 없어요.")
            moved -> tr("I will speak faster.", "더 빨리 말할게요.")
            else -> tr("I cannot speak any faster.", "더 빨리는 말할 수 없어요.")
        }
    }

    /**
     * K104: only the one alarm known to be meant is called off. Android tells an app the nearest alarm and no other, so every word of
     * [ask] has to fit that one; its time is said and a «да» asked for, unless the user named both the time and the day. Anything
     * else is the clock app's own screen (null). An alarm that rings now is never stopped from here: the only request there is for
     * it («the next or the ringing one») would call off tomorrow's alarm when it is a timer that rings.
     */
    private suspend fun cancel(ask: QuickExtra.CancelAlarm, wait: suspend (Long) -> Unit): AgentEvent.Finished? {
        val d = device ?: return null
        val named = ask.at != null || ask.day != null || ask.hours != null || ask.sure != null
        if (ask.rings || !named && d.alarmRings()) return null
        val next = d.nextAlarm() ?: return done(tr("No alarm is set: there is nothing to cancel.", "맞춰진 알람이 없어서 취소할 것이 없어요."))
        // Another app's alarm: the clock app would call off one of its own instead.
        if (!next.fromClock) return null
        val minute = next.at.toEpochSecond() / 60
        val inDays = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(next.at.zone), next.at.toLocalDate()).toInt()
        val set = next.at.hour * 60 + next.at.minute
        if (ask.sure != null && ask.sure != minute) return null
        if (ask.at != null && set != ask.at && !(ask.bare && set == ask.at + HALF_DAY)) return null
        if (ask.day != null && ask.day != inDays || ask.hours != null && next.at.hour !in ask.hours) return null
        val time = clock(next.at)
        if (ask.sure == null && (ask.at == null || ask.bare || ask.day == null)) {
            FuzzyAsk.askPhrase("отмени будильник №$minute")
            val which = when (inDays) {
                0 -> tr("today at $time", "오늘 $time")
                1 -> tr("tomorrow at $time", "내일 $time")
                else -> "${next.at.dayOfMonth}.%02d %s".format(next.at.monthValue, time)
            }
            return done(tr("Call off the nearest alarm, $which? Yes or no.", "가장 가까운 알람($which)을 취소할까요? 예 또는 아니요."))
        }
        if (!d.dismissAlarm(next.at)) return null
        repeat(LOOKS) {
            wait(LOOK_MS)
            val now = d.nextAlarm()
            if (now == null || now.at.isAfter(next.at)) {
                val then = now?.let { " " + tr("The next alarm is at ${clock(it.at)}.", "다음 알람은 ${clock(it.at)}이에요.") }.orEmpty()
                return done(tr("The alarm at $time is called off. If it repeats, only this time is.", "$time 알람을 취소했어요. 반복 알람이면 이번 한 번만 취소돼요.") + then)
            }
        }
        return null
    }

    private fun note(text: String): AgentEvent.Finished? {
        if (text.isEmpty()) return done(tr("What should I write? Say it all at once, for example «make a note buy milk».", "무엇을 적을까요? 예를 들어 «우유 사기 메모해»처럼 한 번에 말해 주세요."))
        val app = device?.openNote(text) ?: return null
        return AgentEvent.Finished(
            "", true, TaskStatus.PARTIAL,
            tr("Opened a new note in «$app» with the words «$text». I cannot see whether it was saved: check it on the screen.", "«$app»에 «$text» 새 메모를 열었어요. 저장됐는지는 알 수 없으니 화면에서 확인해 주세요."),
        )
    }

    private fun clock(t: ZonedDateTime) = "%d:%02d".format(t.hour, t.minute)

    private const val HALF_DAY = 12 * 60
    private const val LOOKS = 6
    private const val LOOK_MS = 500L
}

package com.phoneuse.agent

/**
 * GOLOS K43: simple requests read by rules, before any model call ([QuickPath] runs them). Owner's report from the
 * phone: Gemma 4 E4B answers in about a minute and goes round in circles, «Открой настройки» took 12 steps. A request
 * that is surely one of these is done by the code itself with the same tools and checks, on the phone, without the
 * network:
 *
 * - open an app (by its name or a Russian / spoken name: «телеграм», «ватсап», «настройки», «камеру»);
 * - an alarm at a time («разбуди в 7», «будильник на полвосьмого», «на 7:30 завтра», «без четверти восемь»,
 *   «через 20 минут»); a timer («засеки 10 минут», «минут пять»);
 * - read the new messages (WhatsApp, Telegram, mail, SMS or all) through read_messages (K38);
 * - call a contact or a number (the CALL card always asks, button only);
 * - the flashlight and the volume (tools that ask nothing and are undone by the opposite call);
 * - the time and the date;
 * - K45: a note to the user's own Telegram «Избранное» / «Saved Messages» («отправь в телеграме мне самому слово тест»,
 *   «сохрани в избранное …», «send myself … on telegram»): [SendSelf]. The recipient is fixed by the rule, never a
 *   name from the screen; the text still goes only through the send button's SEND card.
 *
 * Russian first, English too; spoken forms, fillers («слушай», «пожалуйста») and a few recognition slips. Anything
 * else is left to the model ([parse] returns null): a negation («не ставь будильник»), a correction mid-phrase («в семь…
 * нет, в восемь»), a second action («открой телеграм и прочитай…»), a deletion, a send or a payment («удали
 * будильник», «напиши маме», «переведи»), a question about an alarm, a sender or a chat named. Only the user's own
 * words are read here: the runner never passes text from a card button, a routine, a notification or the screen.
 * Pure: no Android, no clock (a relative time is kept relative).
 */
sealed interface QuickIntent {
    /** Open the app the user named ([name], as said); [settings]: the settings app. */
    data class OpenApp(val name: String, val settings: Boolean = false) : QuickIntent

    /**
     * An alarm at [hour]:[minute] ([tomorrow]: the user said «завтра»), or [inSeconds] from now («через 20 минут»).
     */
    data class Alarm(val hour: Int = 0, val minute: Int = 0, val tomorrow: Boolean = false, val inSeconds: Int? = null) : QuickIntent

    /** A countdown of [seconds]. */
    data class Timer(val seconds: Int) : QuickIntent

    /** The new messages of [app]: all, whatsapp, telegram, mail or sms (read_messages' filter). */
    data class ReadMessages(val app: String = "all") : QuickIntent

    /** Call [who]: a contact's name as said («маме»), or a number when [number]. */
    data class Call(val who: String, val number: Boolean = false) : QuickIntent

    data class Flashlight(val on: Boolean) : QuickIntent

    /** The media volume to [percent], by [delta] points, or the ringer mode [ringer] (sound, vibrate, silent). */
    data class Volume(val percent: Int? = null, val delta: Int? = null, val ringer: String? = null) : QuickIntent

    data object Time : QuickIntent

    data object Date : QuickIntent

    /** K45: [text] to the user's own Saved Messages («Избранное») in [app] (only "telegram" for now). */
    data class SendSelf(val text: String, val app: String = "telegram") : QuickIntent

    companion object {
        /** The request in [message], or null: leave it to the model. */
        fun parse(message: String): QuickIntent? = QuickParser.parse(message)

        /** GOLOS K54: «открой <приложение> и <остаток>» in [message] ([QuickCompound]), or null. */
        fun compound(message: String): QuickCompound? = QuickParser.compound(message)
    }
}

/**
 * GOLOS K54 (D8): a request that starts by opening an app and goes on with more: «Открой настройки и найди сведения о
 * телефоне», «запусти телеграм, потом найди чат с Мамой», «в настройках найди версию Android». [QuickPath] opens [app]
 * itself, as the quick «открой настройки» does, and the model gets [rest] (and the user's whole message) with the app
 * already on the screen. Not a [QuickIntent]: the code does only the first part, the model does the rest. A send, a
 * payment or a deletion anywhere in it, a negation or a correction, an app that is not installed: all of it goes to the
 * model as before.
 */
data class QuickCompound(val app: QuickIntent.OpenApp, val rest: String)

/** The rules of [QuickIntent.parse]; internal for the tests of each part. */
internal object QuickParser {
    /** Letters and digits: the edges of a word (Java's \b is ASCII-only from JDK 19, so lookarounds instead). */
    private const val L = "а-яёa-z0-9"
    private const val B = "(?<![$L])"
    private const val E = "(?![$L])"

    private fun re(p: String) = Regex(p)

    fun parse(message: String): QuickIntent? {
        val raw = message.trim()
        if (raw.isEmpty() || raw.length > MAX_SELF_CHARS) return null
        // A correction mid-phrase («в семь… а, нет, в восемь»): the model decides which part counts.
        if ('…' in raw || "..." in raw) return null
        // K45: a note to oneself is a send with a fixed recipient; read before the sends the rules leave to the model.
        self(raw)?.let { return it }
        if (raw.length > MAX_CHARS) return null
        val t = strip(norm(raw))
        if (t.isEmpty()) return null
        if (CORRECTION.containsMatchIn(t) || NEGATION.containsMatchIn(t) || FORBIDDEN.containsMatchIn(t)) return null
        if (MULTI.containsMatchIn(t)) return null
        return time(t) ?: date(t) ?: flashlight(t) ?: volume(t) ?: timer(t) ?: alarm(t) ?: read(t) ?: call(t) ?: open(t)
    }

    /** Lower case, ё as е, quotes and end marks gone, "7.30" as "7:30", one space between words, commas kept apart. */
    fun norm(s: String): String = s.lowercase().replace('ё', 'е')
        .replace(Regex("[«»\"“”„!?¿¡()]"), " ")
        .replace(Regex("(?<=\\d)[.](?=\\d\\d)"), ":")
        .replace(Regex("[.;]+(?=\\s|$)"), " ")
        .replace(",", " , ")
        .replace(Regex("\\s+"), " ").trim()

    /** Fillers at the start and the end: «слушай», «ну», «пожалуйста», «можешь», «please», a comma. */
    fun strip(s: String): String {
        var t = s.replace(POLITE, " ").replace(Regex("(?:\\s*,\\s*)+"), " , ").replace(Regex("\\s+"), " ").trim()
        while (true) {
            val next = t.replace(LEAD, "").replace(TAIL, "").trim().trim(',').trim()
            if (next == t) return t
            t = next
        }
    }

    private val LEAD = re(
        "^(?:слушай|послушай|скажи|подскажи|ну|окей|ок|эй|голос|алло|пожалуйста|будь\\s+добр[аы]?|будь\\s+любез[ен][а]?|" +
            "можешь|можно|ты\\s+можешь|давай|please|hey|ok|okay|can\\s+you|could\\s+you|would\\s+you)(?:\\s+|\\s*,\\s*)",
    )
    private val POLITE = re("$B(?:пожалуйста|плиз|please)$E")
    private val TAIL = re("(?:\\s*,)?\\s+(?:пожалуйста|плиз|спасибо|please|thanks|thank\\s+you)$")

    /** A change of mind mid-phrase: the model sorts it out. */
    private val CORRECTION = re("$B(?:нет|ой|лучше|вернее|точнее|отмена|подожди|погоди|стоп|no\\s+wait|actually|instead|sorry)$E")

    /** «не ставь», «не надо», «don't»: never done by rule. */
    private val NEGATION = re("$B(?:не|нельзя|никогда|никому|don't|dont|do\\s+not|never|not|no)$E")

    /**
     * Sends, payments, deletions, cancelling: only the model and its cards (the owner's rule for K43). K45's note to oneself
     * ([self]) is read before this, and its send still asks on the send button's card.
     */
    private val FORBIDDEN = re(
        "$B(?:напиш[а-я]*|написать|отправ[а-я]*|пошли|послать|перешли[а-я]*|переслать|ответь[а-я]*|ответить|черкни|" +
            "передай|сообщи|оплат[а-я]*|заплати|переведи|перевести|купи|закажи|удали[а-я]*|удалить|сотри|стереть|очисти|" +
            "убери|отмени[а-я]*|сбрось|send|text|reply|pay|transfer|buy|order|delete|remove|erase|cancel|clear|forward)$E",
    )

    /** A second action after «и», «а», «потом», a comma: «открой телеграм и прочитай…». */
    private val MULTI = re(
        "(?:$B(?:потом|затем|then|после\\s+этого|а\\s+также)$E)|" +
            "(?:(?:$B(?:и|а|and)$E|,)\\s*(?:[а-яa-z]+\\s+){0,2}?(?:открой|запусти|поставь|разбуди|позвони|набери|прочитай|прочти|" +
            "включи|выключи|засеки|скажи|найди|сделай|зайди|перейди|покажи|посчитай|запиши|создай|добавь|сохрани|глянь|" +
            "посмотри|проверь|open|call|set|read|turn|tell|find|show|check)$E)",
    )

    // ---- the time and the date ------------------------------------------------------------------------------------

    private val TIME = re(
        "^(?:а\\s+)?(?:который\\s+(?:сейчас\\s+)?час|сколько\\s+(?:сейчас\\s+)?(?:времени|время)|какое\\s+(?:сейчас\\s+)?время|" +
            "время|what\\s+time\\s+is\\s+it|what(?:'s|\\s+is)\\s+the\\s+time|the\\s+time)(?:\\s+сейчас|\\s+now)?$",
    )
    private val DATE = re(
        "^(?:а\\s+)?(?:какое\\s+(?:сегодня\\s+|сейчас\\s+)?число|сегодня\\s+какое\\s+число|какая\\s+(?:сегодня\\s+)?дата|" +
            "какой\\s+(?:сегодня\\s+|сейчас\\s+)?день(?:\\s+недели)?|какое\\s+сегодня\\s+число\\s+и\\s+день|" +
            "what(?:'s|\\s+is)\\s+(?:the\\s+|today's\\s+)?date|what\\s+day\\s+is\\s+(?:it|today))(?:\\s+сегодня|\\s+today)?$",
    )

    fun time(t: String): QuickIntent? = if (TIME.matches(t)) QuickIntent.Time else null

    fun date(t: String): QuickIntent? = if (DATE.matches(t)) QuickIntent.Date else null

    // ---- flashlight and volume ------------------------------------------------------------------------------------

    private const val TORCH = "(?:фонарик|фонарь|фонарика|вспышку|flashlight|torch|the\\s+flashlight|the\\s+torch)"
    private val TORCH_ON = re("^(?:включи|включить|зажги|вруби|turn\\s+on|switch\\s+on)\\s+(?:мне\\s+)?$TORCH$|^$TORCH\\s+(?:включи|on)$")
    private val TORCH_OFF = re("^(?:выключи|выключить|погаси|отключи|выруби|turn\\s+off|switch\\s+off)\\s+$TORCH$|^$TORCH\\s+(?:выключи|off)$")

    fun flashlight(t: String): QuickIntent? = when {
        TORCH_ON.matches(t) -> QuickIntent.Flashlight(true)
        TORCH_OFF.matches(t) -> QuickIntent.Flashlight(false)
        else -> null
    }

    private val VOL_PERCENT = re("^(?:сделай\\s+|поставь\\s+|установи\\s+)?(?:громкость|звук)\\s+(?:на\\s+)?(\\d{1,3})\\s*(?:%|процент[а-я]*)?$|^(?:set\\s+)?(?:the\\s+)?volume\\s+(?:to\\s+)?(\\d{1,3})\\s*(?:%|percent)?$")
    private val VOL_MAX = re("^(?:сделай\\s+|поставь\\s+)?(?:громкость|звук)\\s+на\\s+(?:максимум|полную)$|^(?:максимальная\\s+громкость|громче\\s+некуда|max(?:imum)?\\s+volume)$")
    private val VOL_UP = re("^(?:сделай\\s+)?(?:(?:по)?громче|прибавь\\s+(?:звук|громкость)|увеличь\\s+(?:звук|громкость))$|^(?:turn\\s+it\\s+up|volume\\s+up|louder)$")
    private val VOL_DOWN = re("^(?:сделай\\s+)?(?:(?:по)?тише|убавь\\s+(?:звук|громкость)|уменьши\\s+(?:звук|громкость))$|^(?:turn\\s+it\\s+down|volume\\s+down|quieter)$")
    private val VOL_SILENT = re("^(?:(?:выключи|отключи)\\s+звук|без\\s+звука|(?:включи\\s+)?(?:беззвучный|бесшумный)(?:\\s+режим)?|(?:включи\\s+)?режим\\s+без\\s+звука|mute|silent\\s+mode)$")
    private val VOL_VIBRATE = re("^(?:включи\\s+|поставь\\s+на\\s+)?(?:режим\\s+)?(?:вибрацию|вибрация|вибро|виброрежим)$|^vibrate(?:\\s+mode)?$")
    private val VOL_SOUND = re("^(?:включи\\s+звук|верни\\s+звук|unmute|sound\\s+on)$")

    fun volume(t: String): QuickIntent? {
        VOL_PERCENT.matchEntire(t)?.let { m ->
            val p = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toInt()
            return if (p in 0..100) QuickIntent.Volume(percent = p) else null
        }
        return when {
            VOL_MAX.matches(t) -> QuickIntent.Volume(percent = 100)
            VOL_UP.matches(t) -> QuickIntent.Volume(delta = STEP)
            VOL_DOWN.matches(t) -> QuickIntent.Volume(delta = -STEP)
            VOL_SILENT.matches(t) -> QuickIntent.Volume(ringer = "silent")
            VOL_VIBRATE.matches(t) -> QuickIntent.Volume(ringer = "vibrate")
            VOL_SOUND.matches(t) -> QuickIntent.Volume(ringer = "sound")
            else -> null
        }
    }

    /** Points a «громче / тише» moves the media volume. */
    const val STEP = 15

    // ---- timer ------------------------------------------------------------------------------------------------------

    private val TIMER_WORD = re("$B(?:таймер[а-я]*|таймир[а-я]*|тамер[а-я]*|таимер[а-я]*|засеки(?:те)?|засечь|отсчет|отсчитай|timer)$E")
    private val NOT_TIMER = re("$B(?:останов[а-я]*|выключ[а-я]*|отключ[а-я]*|пауз[а-я]*|сколько|осталось|какой|покажи|stop|pause|how)$E")

    fun timer(t: String): QuickIntent? {
        if (!TIMER_WORD.containsMatchIn(t) || NOT_TIMER.containsMatchIn(t)) return null
        val s = duration(numbers(t)) ?: return null
        return if (s in 1..MAX_TIMER) QuickIntent.Timer(s) else null
    }

    private const val MAX_TIMER = 86_400

    // ---- alarm ------------------------------------------------------------------------------------------------------

    private val ALARM_WORD = re(
        "$B(?:будильник[а-я]*|будилник[а-я]*|будильни[кгч][а-я]*|будильнег|разбуди(?:те)?|разбудить|подними\\s+меня|подъем|" +
            "wake\\s+me(?:\\s+up)?|alarm)$E",
    )
    private val NOT_ALARM = re(
        "$B(?:выключ[а-я]*|отключ[а-я]*|сними|останов[а-я]*|какой|какие|когда|покажи|проверь|есть|во\\s+сколько|следующ[а-я]*|" +
            "все|кажд[а-я]*|будн[а-я]*|выходн[а-я]*|ежедневн[а-я]*|по\\s+(?:понедельник|вторник|сред|четверг|пятниц|суббот|воскресень)[а-я]*|" +
            "every|weekdays?|weekends?|turn\\s+off|stop|what|when|which|next|snooze)$E",
    )

    fun alarm(t: String): QuickIntent? {
        if (!ALARM_WORD.containsMatchIn(t) || NOT_ALARM.containsMatchIn(t)) return null
        return clock(numbers(t))
    }

    /**
     * The time of an alarm in [t] (number words already digits, see [numbers]): «7:30», «в 7», «в 7 вечера», «полвосьмого»,
     * «без четверти 8», «четверть восьмого», «полдень», «через 20 минут», «at 7 pm». Null when there is none, or more
     * than one could be meant.
     */
    fun clock(t: String): QuickIntent.Alarm? {
        val tomorrow = re("$B(?:завтра|tomorrow)$E").containsMatchIn(t)
        re("${B}через\\s+(.+)$|${B}in\\s+(.+)$").find(t)?.let { m ->
            val s = duration(m.groupValues[1].ifEmpty { m.groupValues[2] }) ?: return null
            return if (s in 60..MAX_TIMER) QuickIntent.Alarm(inSeconds = s) else null
        }
        var hour: Int
        var minute: Int
        var rest: String
        val found = listOf<() -> Triple<Int, Int, String>?>(
            {
                re("${B}полдень$E|${B}noon$E").find(t)?.let { Triple(12, 0, "") }
                    ?: re("${B}полночь$E|${B}midnight$E").find(t)?.let { Triple(0, 0, "") }
            },
            { re("${B}(?:пол\\s*-?\\s*|половин[аеуы]\\s+)($ORD)$E").find(t)?.let { Triple(ordinal(it.groupValues[1]) - 1, 30, t.substring(it.range.last + 1)) } },
            { re("${B}четверть\\s+($ORD)$E").find(t)?.let { Triple(ordinal(it.groupValues[1]) - 1, 15, t.substring(it.range.last + 1)) } },
            {
                re("${B}без\\s+(\\d{1,2}|четверти)\\s*(?:минут[аы]?\\s+)?(\\d{1,2})$E").find(t)?.let { m ->
                    val x = if (m.groupValues[1] == "четверти") 15 else m.groupValues[1].toInt()
                    val h = m.groupValues[2].toInt()
                    if (x !in 1..30 || h !in 1..24) null else Triple(h - 1, 60 - x, t.substring(m.range.last + 1))
                }
            },
            { re("(?<![\\d:])([01]?\\d|2[0-4]):([0-5]\\d)(?![\\d:])").find(t)?.let { Triple(it.groupValues[1].toInt(), it.groupValues[2].toInt(), t.substring(it.range.last + 1)) } },
            {
                re("${B}(\\d{1,2})\\s+час[а-я]*\\s+(\\d{1,2})\\s+минут[а-я]*").find(t)?.let { Triple(it.groupValues[1].toInt(), it.groupValues[2].toInt(), t.substring(it.range.last + 1)) }
                    ?: re("${B}(?:в|на|к)\\s+(\\d{1,2})\\s+(\\d{2})(?!\\s*(?:минут|мин|сек|час|:))$E").find(t)?.let { Triple(it.groupValues[1].toInt(), it.groupValues[2].toInt(), t.substring(it.range.last + 1)) }
            },
            { re("${B}(?:в|на|к)\\s+час$E").find(t)?.let { Triple(1, 0, t.substring(it.range.last + 1)) } },
            {
                re("${B}(?:в|на|к|at|for)\\s+(\\d{1,2})(?!\\s*(?:минут|мин|сек|:|\\d))(?:\\s*час(?:а|ов)?)?(?:\\s*o'?clock)?$E").find(t)
                    ?.let { Triple(it.groupValues[1].toInt(), 0, t.substring(it.range.last + 1)) }
            },
        ).firstNotNullOfOrNull { it() } ?: return null
        hour = found.first
        minute = found.second
        rest = found.third
        if (hour == 24) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return null
        // The part of the day after the time («7 вечера»), or anywhere in the phrase («вечером»).
        val part = re("^\\s*(утра|вечера|дня|ночи|am|pm|a\\.m\\.|p\\.m\\.)$E").find(rest)?.groupValues?.get(1)
            ?: re("$B(утром|вечером|днем|ночью)$E").find(t)?.groupValues?.get(1)
        hour = when (part) {
            "вечера", "вечером", "pm", "p.m." -> if (hour in 1..11) hour + 12 else hour
            "дня", "днем" -> if (hour in 1..6) hour + 12 else hour
            "ночи", "ночью", "am", "a.m." -> if (hour == 12) 0 else hour
            else -> hour
        }
        return QuickIntent.Alarm(hour, minute, tomorrow)
    }

    private const val ORD = "первого|второго|третьего|четвертого|пятого|шестого|седьмого|восьмого|девятого|десятого|одиннадцатого|двенадцатого"

    private fun ordinal(w: String): Int = ORD.split('|').indexOf(w) + 1

    // ---- numbers and lengths ----------------------------------------------------------------------------------------

    private val UNITS = linkedMapOf(
        "ноль" to 0, "нуль" to 0, "один" to 1, "одна" to 1, "одну" to 1, "два" to 2, "две" to 2, "три" to 3, "четыре" to 4,
        "пять" to 5, "шесть" to 6, "семь" to 7, "восемь" to 8, "девять" to 9,
    )
    private val TEENS = linkedMapOf(
        "десять" to 10, "одиннадцать" to 11, "двенадцать" to 12, "тринадцать" to 13, "четырнадцать" to 14, "пятнадцать" to 15,
        "шестнадцать" to 16, "семнадцать" to 17, "восемнадцать" to 18, "девятнадцать" to 19,
    )
    private val TENS = linkedMapOf("двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50)

    /** «без пяти», «без десяти», «без двадцати»: the genitive of a number of minutes. */
    private val GENITIVE = linkedMapOf(
        "двадцати пяти" to 25, "пяти" to 5, "десяти" to 10, "пятнадцати" to 15, "двадцати" to 20, "трех" to 3, "двух" to 2, "одной" to 1,
    )
    private val ENGLISH = linkedMapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
        "ten" to 10, "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty-five" to 45,
    )

    /** [t] with number words as digits: «семь тридцать» → «7 30», «двадцать три» → «23», «без пяти» → «без 5». */
    fun numbers(t: String): String {
        var s = t
        for ((w, n) in GENITIVE) s = s.replace(re("$B$w$E"), n.toString())
        val units = UNITS.keys.joinToString("|")
        s = s.replace(re("$B(${TENS.keys.joinToString("|")})\\s+($units)$E")) { m -> (TENS.getValue(m.groupValues[1]) + UNITS.getValue(m.groupValues[2])).toString() }
        for ((w, n) in TEENS) s = s.replace(re("$B$w$E"), n.toString())
        for ((w, n) in TENS) s = s.replace(re("$B$w$E"), n.toString())
        for ((w, n) in UNITS) s = s.replace(re("$B$w$E"), n.toString())
        for ((w, n) in ENGLISH.entries.sortedByDescending { it.key.length }) s = s.replace(re("$B$w$E"), n.toString())
        return s
    }

    private val LENGTH_TOKEN = re(
        "(?<![а-яa-z0-9])(полтора\\s+час[а-я]*|полторы\\s+минут[а-я]*|пол\\s*часа|пол\\s*минуты|четверть\\s+часа|half\\s+an\\s+hour|" +
            "\\d{1,5}|час(?:а|ов)?|ч|минут[а-я]*|мин|секунд[а-я]*|сек|hours?|hrs?|h|minutes?|mins?|seconds?|secs?|s)(?![а-яa-z0-9])",
    )

    /**
     * A length in seconds in [t] (digits already, see [numbers]): «10 минут», «1 час 20 минут», «минут пять» (said the
     * other way round), «полчаса», «полтора часа», «час», «минуту». Null when there is none.
     */
    fun duration(t: String): Int? {
        val tokens = LENGTH_TOKEN.findAll(t).map { it.value.replace(Regex("\\s+"), " ") }.toList()
        var total = 0
        var any = false
        var i = 0
        fun unit(w: String): Int? = when {
            w == "ч" || w.startsWith("час") || w == "h" || w.startsWith("hour") || w.startsWith("hr") -> 3600
            w.startsWith("мин") || w.startsWith("min") -> 60
            w.startsWith("сек") || w == "s" || w.startsWith("sec") -> 1
            else -> null
        }
        while (i < tokens.size) {
            val w = tokens[i]
            val fixed = when {
                w.startsWith("полтора") -> 5400
                w.startsWith("полторы") -> 90
                w.replace(" ", "") == "полчаса" || w == "half an hour" -> 1800
                w.replace(" ", "") == "полминуты" -> 30
                w.startsWith("четверть") -> 900
                else -> null
            }
            if (fixed != null) {
                total += fixed; any = true; i++; continue
            }
            val n = w.toIntOrNull()
            val next = tokens.getOrNull(i + 1)
            if (n != null) {
                val u = next?.let(::unit)
                if (u != null) {
                    total += n * u; any = true; i += 2; continue
                }
                i++
                continue
            }
            val u = unit(w) ?: run { i++; return@run null } ?: continue
            // «минут пять»: the unit first, a number after it that has no unit of its own.
            val m = next?.toIntOrNull()
            if (m != null && tokens.getOrNull(i + 2)?.let(::unit) == null) {
                total += m * u; any = true; i += 2; continue
            }
            // «час», «минуту»: one of it, but never a bare «s» or «ч».
            if (w.length > 1 && (w.startsWith("час") || w.startsWith("минут") || w.startsWith("секунд") || w.startsWith("hour") || w.startsWith("minute"))) {
                total += u; any = true
            }
            i++
        }
        return if (any && total > 0) total else null
    }

    // ---- read the new messages ------------------------------------------------------------------------------------

    private const val WHATSAPP = "ватсап[а-я]*|вацап[а-я]*|вотсап[а-я]*|вотсапп[а-я]*|ватсапп[а-я]*|whatsapp|what's\\s+app|watsap"
    private const val TELEGRAM = "телеграм[а-я]*|телеграмм[а-я]*|телег[аеиу]|telegram"
    private const val MAIL = "почт[а-я]*|письм[а-я]*|писем|gmail|джимейл[а-я]*|гмейл[а-я]*|mail|e-?mails?"
    private const val SMS = "смс(?:ки|ку|ок)?|эсэмэс(?:ки|ку|ок)?|sms|texts"
    private const val MESSAGES = "сообщени[а-я]*|$SMS|$MAIL|messages|$WHATSAPP|$TELEGRAM"

    private val READ = re(
        "^(?:(?:прочитай|прочти|прочитать|зачитай|озвучь|покажи|read)\\s+(?:мне\\s+)?(?:мои\\s+|my\\s+)?(?:все\\s+|all\\s+)?(?:новые\\s+|непрочитанные\\s+|свежие\\s+|new\\s+|unread\\s+)?" +
            "(?:$MESSAGES)|(?:есть\\s+(?:ли\\s+)?)?(?:новые|непрочитанные)\\s+(?:сообщени[а-я]*|$SMS|письма)|" +
            "что\\s+(?:мне\\s+)?(?:пишут|написали|нового)|кто\\s+(?:мне\\s+)?(?:написал|писал|пишет)|" +
            "any\\s+new\\s+messages|do\\s+i\\s+have\\s+(?:any\\s+)?new\\s+messages)" +
            "(?:\\s+(?:в|во|из|на|по|in|on|from)\\s+(?:$WHATSAPP|$TELEGRAM|$MAIL|$SMS))?(?:\\s+(?:$WHATSAPP|$TELEGRAM|$MAIL|$SMS))?$",
    )

    fun read(t: String): QuickIntent? {
        if (!READ.matches(t)) return null
        val app = when {
            re("$B(?:$WHATSAPP)$E").containsMatchIn(t) -> "whatsapp"
            re("$B(?:$TELEGRAM)$E").containsMatchIn(t) -> "telegram"
            re("$B(?:$MAIL)$E").containsMatchIn(t) -> "mail"
            re("$B(?:$SMS)$E").containsMatchIn(t) -> "sms"
            else -> "all"
        }
        return QuickIntent.ReadMessages(app)
    }

    // ---- call -------------------------------------------------------------------------------------------------------

    private val CALL = re("^(?:позвони(?:те)?|позвонить|набери(?:те)?|набрать|звякни|звони|call|dial|ring)\\s+(?:на\\s+(?:номер\\s+)?|номер\\s+|to\\s+)?(.+)$")
    private val NOT_CALL = re(
        "$B(?:видео[а-я]*|по\\s+видео|через|в\\s+(?:ватсап[а-я]*|whatsapp|телеграм[а-я]*|telegram|вайбер[а-я]*|viber|скайп[а-я]*|skype|zoom)|" +
            "по\\s+(?:ватсап[а-я]*|whatsapp|телеграм[а-я]*|telegram)|on\\s+(?:whatsapp|telegram|video)|video|такси|taxi|завтра|потом|later)$E",
    )
    private val PRONOUN = re("^(?:ей|ему|им|ней|нему|ним|него|нее|тебе|мне|нам|вам|туда|сюда|ему же|her|him|them|me|us|there|back)$")

    fun call(t: String): QuickIntent? {
        val m = CALL.matchEntire(t) ?: return null
        val who = m.groupValues[1].trim().trim(',').trim()
        if (who.isEmpty() || NOT_CALL.containsMatchIn(who) || PRONOUN.matches(who)) return null
        if (re("^[+\\d][\\d\\s()-]*$").matches(who)) {
            return if (who.count(Char::isDigit) >= 3) QuickIntent.Call(who.filter { it.isDigit() || it == '+' }, number = true) else null
        }
        if (!re("^[а-яa-z][а-яa-z'-]*(?:\\s+[а-яa-z][а-яa-z'-]*){0,2}$").matches(who)) return null
        return QuickIntent.Call(who)
    }

    /**
     * Names to look up for [said] («маме», «Ивану», «дяде Пете»): as said, then the nominative a Russian dative or
     * accusative most likely comes from («мама», «Иван», «Пётр» is not guessed). At most [MAX_NAMES], in that order.
     */
    fun nameForms(said: String): List<String> {
        val words = said.trim().split(Regex("\\s+"))
        val per = words.map { w -> listOf(w) + endings(w) }
        // Every combination, the ones with more words changed first («дяде пете» → «дядя петя» before «дяде петя»).
        var combos = listOf(emptyList<Pair<String, Boolean>>())
        for ((i, forms) in per.withIndex()) {
            combos = combos.flatMap { acc -> forms.map { f -> acc + (f to (f != words[i])) } }
        }
        val ranked = combos.sortedByDescending { c -> c.count { it.second } }.map { c -> c.joinToString(" ") { it.first } }
        return (listOf(said.trim()) + ranked).distinct().take(MAX_NAMES)
    }

    private fun endings(w: String): List<String> {
        if (w.length < 3 || !w.last().isLetter() || w.first() in 'a'..'z') return emptyList()
        val stem = w.dropLast(1)
        return when (w.last()) {
            'е' -> listOf(stem + "а", stem + "я")
            'у' -> listOf(stem, stem + "а")
            'ю' -> listOf(stem + "й", stem + "ь", stem + "я")
            'и' -> listOf(stem + "я", stem + "ь")
            else -> emptyList()
        }
    }

    private const val MAX_NAMES = 8

    // ---- K45: a note to oneself in Telegram ---------------------------------------------------------------------

    private const val SELF_VERB =
        "(?:отправь(?:те)?|отправить|напиши(?:те)?|написать|пошли(?:те)?|скинь(?:те)?|сохрани(?:те)?|запиши(?:те)?|send|write|save|text)"

    /** The user as the recipient: «мне самому», «себе», «самому», «в избранное», «saved messages», «myself». */
    private const val SELF_WHO =
        "(?:мне\\s+самому|мне\\s+самой|самому\\s+себе|самой\\s+себе|себе\\s+самому|себе\\s+самой|себе|самому|самой|" +
            "в\\s+избранное|в\\s+сохраненные(?:\\s+сообщения)?|избранное|" +
            "(?:to\\s+)?(?:my\\s+)?saved\\s+messages|(?:to\\s+)?myself|to\\s+me|me)"

    /**
     * K50: «мне» alone is not the recipient (it could be «скинь мне в телеграм от Маши…»), but it may stand between the
     * other words: «отправь мне в телеграм самому слово тест» (D6 from the phone). The recipient is then «самому».
     */
    private const val SELF_WEAK = "(?:мне)"

    /** Saved Messages only exists in Telegram: «в избранное» and «saved messages» name it alone. */
    private val SELF_TELEGRAM_ONLY = re("$B(?:избранное|сохраненные|saved\\s+messages)$E")

    private const val SELF_APP =
        "(?:(?:в|во|по|через|на|in|on|via|to)\\s+)?(?:телеграм[а-я]*|телеграмм[а-я]*|телег[аеиу]|тг|telegram|tg)"

    private const val SELF_OBJECT =
        "(?:слово|текст|сообщение|заметку|запись|фразу|напоминание|the\\s+word|the\\s+text|a\\s+note|note|a\\s+message|message|word)"

    private val SELF_LEAD = re("^(?:(?:слушай|послушай|ну|окей|ок|голос|пожалуйста|давай|please|hey|ok|okay)[\\s,]+)*")

    /**
     * K50: one word of the head, in any order: the verb (1), the recipient (2), Telegram (3), «слово» / «текст» (4), a
     * bare «мне» (5). The alternatives are tried in this order, so «мне самому» is the recipient before «мне» alone.
     */
    private val SELF_HEAD = re("^\\s*[,:]?\\s*(?:($SELF_VERB)|($SELF_WHO)|($SELF_APP)|($SELF_OBJECT)|($SELF_WEAK))$E")
    private val SELF_POLITE_END = re("(?:\\s*,)?\\s+(?:пожалуйста|плиз|please)\\s*$")
    private val SELF_TAIL = re("\\s*[,]?\\s+(?:($SELF_WHO)|($SELF_APP))\\s*$")
    private val OTHER_MESSENGER = re("$B(?:ватсап[а-я]*|вацап[а-я]*|вотсап[а-я]*|whatsapp|вайбер[а-я]*|viber|смс|sms|почт[а-я]*|mail)$E")

    /**
     * K45: «отправь в телеграме мне самому слово тест», «сохрани себе в телеграм: купить хлеб», «запиши заметку себе в
     * телеграм …», «send myself test on telegram», «save to saved messages …» → [QuickIntent.SendSelf] with the text as
     * the user said it (case kept). The words before the text must hold the verb, the user as the recipient and
     * Telegram (or «избранное» / «saved messages», Telegram's own), in any order; another messenger, a negation or a
     * correction there leaves it to the model.
     *
     * K50 (D6): the verb may stand anywhere in the head («в избранное в телеграме отправь …», «telegram saved messages
     * send …»), and «мне» may stand apart from «самому» («отправь мне в телеграм самому слово тест»). With no text at all
     * («отправь себе в телеграм») the text is empty: [QuickPath] asks what to send, and nothing is opened or sent.
     */
    fun self(raw: String): QuickIntent.SendSelf? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > MAX_SELF_CHARS) return null
        // The same length as [text], so a position in it is a position in what the user typed.
        val low = text.lowercase().replace('ё', 'е')
        if (low.length != text.length) return null
        var at = SELF_LEAD.find(low)?.range?.last?.plus(1) ?: 0
        var verb = false
        var who = false
        var app = false
        while (at < low.length) {
            val m = SELF_HEAD.find(low.substring(at)) ?: break
            if (m.value.isBlank()) break
            val g = m.groupValues
            when {
                g[1].isNotEmpty() -> verb = true
                g[2].isNotEmpty() -> {
                    who = true
                    if (SELF_TELEGRAM_ONLY.containsMatchIn(g[2])) app = true
                }
                g[3].isNotEmpty() -> app = true
            }
            at += m.range.last + 1
        }
        if (!verb) return null
        var body = text.substring(minOf(at, text.length))
        // «отправь себе тест в телеграм»: Telegram or the recipient said after the text.
        while (true) {
            // K50: «…, пожалуйста» at the end is a filler, not the text.
            val polite = SELF_POLITE_END.find(body.lowercase())
            if (polite != null) {
                body = body.substring(0, polite.range.first)
                continue
            }
            val m = SELF_TAIL.find(body.lowercase().replace('ё', 'е')) ?: break
            if (m.groupValues[1].isNotEmpty()) {
                who = true
                if (SELF_TELEGRAM_ONLY.containsMatchIn(m.groupValues[1])) app = true
            } else {
                app = true
            }
            body = body.substring(0, m.range.first)
        }
        body = body.trim().trimStart(':', ',', '-', '—').trim()
            .removeSurrounding("«", "»").removeSurrounding("\"").removeSurrounding("“", "”").removeSurrounding("„", "“")
            .trim().trimEnd('.', '!').trim()
        if (!who || !app) return null
        val head = low.substring(0, minOf(at, low.length))
        if (NEGATION.containsMatchIn(head) || CORRECTION.containsMatchIn(head) || OTHER_MESSENGER.containsMatchIn(head)) return null
        return QuickIntent.SendSelf(body)
    }

    private const val MAX_SELF_CHARS = 500

    // ---- K54: open an app, then more ----------------------------------------------------------------------------------

    /** «затем», «потом», «then» after the joint of a compound request. */
    private const val NEXT = "(?:затем|потом|после\\s+этого|then)"

    /** «<open the app> и / , / потом / затем <the rest>»: the opening part and the rest, split at the first joint. */
    private val THEN = re(
        "^(.+?)(?:\\s*,\\s*(?:(?:и|а|and)\\s+)?(?:$NEXT\\s+)?|\\s+(?:и|а|and)\\s+(?:$NEXT\\s+)?|\\s+$NEXT\\s+)(.+)$",
    )

    /** «в <app> найди …»: the app in the prepositional case, then a verb of looking or going. */
    private val IN_APP = re(
        "^(?:в|во|in)\\s+([а-яa-z0-9][а-яa-z0-9'+&-]*(?:\\s+[а-яa-z0-9][а-яa-z0-9'+&-]*){0,2}?)\\s+" +
            "((?:найди|найти|посмотри|покажи|открой|зайди|перейди|проверь|узнай|включи|выключи|find|show|check|open|look)$E.*)$",
    )

    /**
     * K54: the opening of an app at the start of [message] and the rest of it ([QuickCompound]), or null. Only when the
     * whole message is not a quick command of its own ([parse]), the opening part is one [open] would do, and nothing in
     * the message is a send, a payment, a deletion ([FORBIDDEN]) or a correction; a negation in the opening part too.
     */
    fun compound(message: String): QuickCompound? {
        val raw = message.trim()
        if (raw.isEmpty() || raw.length > MAX_COMPOUND_CHARS) return null
        if ('…' in raw || "..." in raw) return null
        if (parse(raw) != null) return null
        val t = strip(norm(raw))
        if (t.isEmpty() || CORRECTION.containsMatchIn(t) || FORBIDDEN.containsMatchIn(t)) return null
        IN_APP.matchEntire(t)?.let { m ->
            val app = open("открой " + m.groupValues[1].trim()) as? QuickIntent.OpenApp ?: return null
            return rest(m.groupValues[2])?.let { QuickCompound(app, it) }
        }
        val m = THEN.matchEntire(t) ?: return null
        val head = m.groupValues[1].trim().trim(',').trim()
        if (NEGATION.containsMatchIn(head)) return null
        val app = open(head) as? QuickIntent.OpenApp ?: return null
        return rest(m.groupValues[2])?.let { QuickCompound(app, it) }
    }

    /** The rest of a compound request, or null when it has no word of its own. */
    private fun rest(s: String): String? = s.trim().trim(',').trim().takeIf { re("[а-яa-z]{2,}").containsMatchIn(it) }

    private const val MAX_COMPOUND_CHARS = 200

    // ---- open an app --------------------------------------------------------------------------------------------------

    private val OPEN = re(
        "^(?:открой(?:те)?|открыть|запусти(?:те)?|запустить|зайди\\s+в|перейди\\s+в|open|launch|start|go\\s+to)\\s+" +
            "(?:мне\\s+)?(?:приложение\\s+|программу\\s+|прогу\\s+|app\\s+|the\\s+app\\s+|the\\s+)?(.+)$",
    )
    private val SETTINGS = setOf("настройки", "настройках", "параметры", "settings", "налаштування")

    /** Words after the verb that make it more than opening an app (a part of it, a chat, a link). */
    private val MORE = re(
        "$B(?:в|во|на|у|с|со|для|про|к|из|от|in|on|with|for|to|from)$E|[,:/@]|\\.[a-z]|$B(?:пункт|раздел|вкладк|страниц|чат|переписк|" +
            "последн|новост|диалог|контакт\\s|сообщени|звонки|историю|настройки\\s|wi-?fi|bluetooth|блютуз|экран)[а-я]*",
    )

    fun open(t: String): QuickIntent? {
        val m = OPEN.matchEntire(t) ?: return null
        val name = m.groupValues[1].trim()
        if (name.isEmpty() || name.split(' ').size > 3) return null
        if (name in SETTINGS) return QuickIntent.OpenApp(name, settings = true)
        if (MORE.containsMatchIn(name)) return null
        if (!re("^[а-яa-z0-9][а-яa-z0-9'+&-]*(?:\\s+[а-яa-z0-9][а-яa-z0-9'+&-]*){0,2}$").matches(name)) return null
        return QuickIntent.OpenApp(name)
    }

    private const val MAX_CHARS = 100
}

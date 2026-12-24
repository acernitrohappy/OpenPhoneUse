package com.phoneuse.agent.intent

import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.skills.SkillPhrases
import com.phoneuse.eyesfree.EyesFreeCommand
import com.phoneuse.i18n.tr

/**
 * GOLOS K71 «Быстрый интеллект без модели»: live speech the exact rules (K43–K70) miss, understood without the model.
 * On the phone a quick command takes ~0.03 s and the model ~30 s, so every phrase caught here is a phrase done at once.
 *
 * The phrase is normalized ([SpeechNorm]: polite words, number words, split app names, recognition slips of app names)
 * and aligned with example phrases with slots ([Template], [Aligner]): «найди в {app} {query}», «позвони {name}». The best
 * example gives a [Guess]: its [Guess.phrase] is the request in the exact rules' own words («найди в ютуб кофе»), and the
 * runner does it through the same ways as a typed command ([com.phoneuse.agent.QuickPath], the skills, the screen
 * commands), with the same checks and cards. A phrase is guessed only when those rules accept the canonical words
 * ([verified]); otherwise it goes to the model as before.
 *
 * - [Level.HIGH]: done as the exact command would be.
 * - [Level.MEDIUM]: only for actions without consequences (open, search, a settings page, the screen): a short question
 *   «Найти в YouTube «кофе»? Да или нет», kept for a minute ([FuzzyAsk]); a call goes to the model.
 * - below: the model, as now ([understand] returns null).
 *
 * Never guessed: a send, a reply, a payment, a deletion, a bank, a like ([DANGER]), a negation or a correction, two
 * requests in one («открой X и сделай Y» stays with K54). A call is only ever given to the existing call path, whose
 * card always asks. Only the user's own message is read here, as for the quick commands.
 */
object FuzzyIntent {
    enum class Kind {
        OPEN_APP, APP_SEARCH, APP_PLAY, WEB_SEARCH, CALL, CALL_WHO, TIMER, ALARM, SETTINGS_PAGE, FLASHLIGHT_ON, FLASHLIGHT_OFF,
        LOUDER, QUIETER, READ_MESSAGES, TIME, DATE, SCREEN, READ_SCREEN, BACK, HOME,
        /** K84: the phone's storage, battery and RAM, told from the system ([QuickIntent.PhoneStatus]). */
        STORAGE_LEVEL, BATTERY_LEVEL, RAM_LEVEL,
    }

    enum class Level { HIGH, MEDIUM }

    /**
     * What the fuzzy layer understood: [phrase] in the exact rules' words, [level], the [score] (0..1) and, for
     * [Level.MEDIUM] (or a call with no name), the [question] to say.
     */
    data class Guess(val kind: Kind, val phrase: String, val level: Level, val score: Double, val question: String? = null)

    /** At or above it: done without a question. */
    const val HIGH = 0.9

    /** At or above it (and below [HIGH]): asked first, for the harmless kinds only. */
    const val MEDIUM = 0.7

    /** The kinds a [Level.MEDIUM] guess may ask about: nothing is sent, called, paid, deleted or read aloud by them. */
    private val HARMLESS = setOf(
        Kind.OPEN_APP, Kind.APP_SEARCH, Kind.APP_PLAY, Kind.WEB_SEARCH, Kind.SETTINGS_PAGE, Kind.TIMER, Kind.FLASHLIGHT_ON,
        Kind.FLASHLIGHT_OFF, Kind.LOUDER, Kind.QUIETER, Kind.TIME, Kind.DATE, Kind.SCREEN, Kind.READ_SCREEN, Kind.BACK, Kind.HOME,
        Kind.STORAGE_LEVEL, Kind.BATTERY_LEVEL, Kind.RAM_LEVEL,
    )

    /** Kinds that only say something. */
    private val TELLS = setOf(Kind.READ_MESSAGES, Kind.TIME, Kind.DATE, Kind.SCREEN, Kind.READ_SCREEN, Kind.STORAGE_LEVEL, Kind.BATTERY_LEVEL, Kind.RAM_LEVEL)

    private val PHONE = setOf("телефон", "звонилку")
    private val NO_PLAYER = setOf("Часы", "Камера", "Калькулятор", "Календарь", "Контакты", "Погода", "Заметки", "Google Maps", "Gmail")

    /** Kinds of a few fixed words, asked about only when every word fits. */
    private val EXACT = setOf(Kind.TIME, Kind.DATE, Kind.LOUDER, Kind.QUIETER, Kind.BACK, Kind.HOME)
    private const val EXACT_SCORE = 0.8
    private const val NAME_SCORE = 0.75

    // ---- the words of the examples -------------------------------------------------------------------------------------

    private const val FIND = "найди|найти|поищи|поищите|ищи|найдите|отыщи|поиск|искать|покажи:0.95|посмотри:0.9"
    private const val OPEN = "открой|открыть|откройте|открою|открывай|запусти|запустить|запустите|зайди|перейди|включи:0.88|покажи:0.9"
    /** A Settings page is only opened, never switched («включи вай-фай» stays with the model and its cards, K56). */
    private const val OPEN_PAGE = "открой|открыть|откройте|открою|открывай|зайди|перейди|покажи:0.9"
    private const val IN = "в|во|на|через|по"
    private const val CALL = "позвони|позвонить|позвоните|набери|набрать|наберите|звони|звякни|позвонишь|вызови:0.9|созвонись:0.9"
    private const val PLAY = "включи|поставь|воспроизведи|проиграй|запусти|врубай|вруби"
    private const val UNIT = "unit=минут|минуты|минуту|минутку|минуток|мин|секунд|секунды|секунду|сек|час|часа|часов"
    private const val PART = "part=утра|вечера|дня|ночи?"
    private const val TORCH = "фонарик|фонарь|фонарика|вспышку|свет:0.85"
    private const val SETTINGS = "настройки|параметры|настройках"

    private val TEMPLATES: List<Template> by lazy {
        listOf(
            Kind.APP_PLAY to "$PLAY {query} $IN {app}",
            Kind.APP_PLAY to "$FIND $IN {app} {query} и $PLAY",
            Kind.APP_PLAY to "$FIND {query} $IN {app} и $PLAY",
            Kind.APP_SEARCH to "$FIND $IN {app} {query}",
            Kind.APP_SEARCH to "$FIND {query} $IN {app}",
            Kind.APP_SEARCH to "$IN {app} $FIND {query}",
            Kind.APP_SEARCH to "{app} $FIND {query}",
            Kind.APP_SEARCH to "$OPEN {app} $FIND {query}",
            Kind.WEB_SEARCH to "$FIND $IN интернете|инете|сети|браузере|интернет {query}",
            Kind.WEB_SEARCH to "$FIND {query} $IN интернете|инете|сети|браузере|интернет",
            Kind.WEB_SEARCH to "гугли|загугли|погугли|прогугли {query}",
            Kind.OPEN_APP to "$OPEN в|во? приложение|прогу|программу? {app}",
            Kind.OPEN_APP to "{app} $OPEN",
            Kind.SETTINGS_PAGE to "$OPEN_PAGE в|во? $SETTINGS? {page}",
            Kind.SETTINGS_PAGE to "$OPEN_PAGE {page} $SETTINGS",
            Kind.SETTINGS_PAGE to "$SETTINGS {page}",
            Kind.CALL to "$CALL {name}",
            Kind.CALL to "{name} $CALL",
            Kind.CALL_WHO to CALL,
            Kind.TIMER to "поставь|заведи|установи|включи|запусти|сделай? таймер|таймир|таймера на? {n} $UNIT",
            Kind.TIMER to "засеки|отсчитай|засечь {n} $UNIT",
            Kind.TIMER to "{n} $UNIT таймер|таймир",
            Kind.ALARM to "поставь|заведи|установи|сделай? будильник|будильнек|будильничек на|в {n} $PART",
            Kind.ALARM to "разбуди|подними меня? в|на {n} $PART",
            Kind.FLASHLIGHT_ON to "включи|вруби|зажги|включить $TORCH",
            Kind.FLASHLIGHT_OFF to "выключи|выруби|погаси|отключи|выключить $TORCH",
            Kind.LOUDER to "сделай|давай? погромче|громче|прибавь|увеличь звук|громкость?",
            Kind.QUIETER to "сделай|давай? потише|тише|убавь|уменьши звук|громкость?",
            Kind.READ_MESSAGES to "прочитай|прочти|зачитай|озвучь новые|непрочитанные|последние? сообщения|сообщение|смс|эсэмэски",
            Kind.READ_MESSAGES to "прочитай|прочти|зачитай|озвучь новые|непрочитанные|последние? сообщения|сообщение $IN|из {app}",
            Kind.TIME to "сколько|который сейчас|щас? времени|время|час",
            Kind.TIME to "скажи|подскажи|назови? время|времени",
            Kind.DATE to "какое|какой сегодня|щас|сейчас? число|дата|день",
            Kind.SCREEN to "скажи|покажи|расскажи|подскажи? что|чего на|у экране|экран|экраны",
            Kind.SCREEN to "опиши|расскажи|скажи что? на? экран|экране|экрана",
            Kind.READ_SCREEN to "прочитай|читай|прочти|зачитай все|весь экран?",
            Kind.BACK to "назад|вернись|вернуться|обратно назад?",
            Kind.BACK to "вернись|иди|шаг|верни назад|обратно",
            Kind.HOME to "домой|на главный|главную экран?",
            // K84: «скока памити свободно», «сколко зарядки»: the level from the system, nothing is changed.
            Kind.STORAGE_LEVEL to "сколько|скока|скоко осталось|есть? свободной|свободного|свободно? памяти|места|хранилища",
            Kind.STORAGE_LEVEL to "сколько|скока|скоко памяти|места свободно|осталось",
            Kind.BATTERY_LEVEL to "сколько|скока|скоко|какой осталось? заряда|зарядки|заряд|батареи|процентов",
            Kind.BATTERY_LEVEL to "уровень|процент заряда|зарядки|батареи",
            Kind.RAM_LEVEL to "сколько|скока|скоко свободной? оперативки|оперативной|озу памяти?",
        ).map { (kind, example) -> Template(kind, example) }
    }

    // ---- never guessed -------------------------------------------------------------------------------------------------

    /**
     * Stems of a send, a reply, a payment, a deletion, money, a bank, a like or a subscription: such a phrase is never
     * guessed (only the exact paths and their cards, or the model).
     */
    private val DANGER = listOf(
        "отправ", "напиш", "написа", "пиши", "пошли", "послат", "скин", "перешл", "пересл", "ответ",
        "оплат", "платеж", "платёж", "заплат", "перевед", "перевод", "купи", "купит", "покупк", "закаж", "заказ", "удал", "сотр", "стер",
        "очист", "отмен", "сброс", "банк", "сбер", "тиньк", "втб", "альфа", "деньг", "рубл", "доллар", "кошел", "карточ",
        "лайк", "подпиш", "отпиш", "коммент", "репост", "поделись", "огон", "реакц", "сердеч", "пароль", "код",
        "send", "text", "reply", "pay", "transfer", "buy", "order", "delete", "remove", "erase", "bank", "money", "like", "share",
    )

    /** A negation or a change of mind: the model sorts it out. */
    private val NEGATION = setOf(
        "не", "нет", "нельзя", "никогда", "никому", "лучше", "вернее", "точнее", "отмена", "стоп", "подожди", "погоди",
        "don't", "dont", "not", "no", "never", "actually", "instead",
    )

    /** Two requests in one: K54's compound path or the model, never split by the fuzzy layer. */
    private val SECOND = setOf("потом", "затем", "then", ",")

    /** Whole words of the same kind whose stems would catch harmless words too («сообщи» / «сообщения»). */
    private val DANGER_WORDS = setOf("сообщи", "сообщите", "передай", "передайте", "черкни", "плати", "переведи")

    private fun dangerous(words: List<String>): Boolean =
        words.any { w -> w in NEGATION || w in SECOND || w in DANGER_WORDS || DANGER.any { d -> w.startsWith(d) } }

    // ---- understanding -------------------------------------------------------------------------------------------------

    /**
     * What [message] asks, when the exact rules missed it and the fuzzy layer is sure enough; null: the model's, as
     * before. Pure; takes well under a millisecond on the JVM ([K71FuzzyIntentTest]).
     */
    fun understand(message: String): Guess? {
        if (message.length > MAX_CHARS || '…' in message || "..." in message) return null
        // K97: «Лена, позвони»: said to her.
        if (Spoken.toOther(message)) return null
        val norm = SpeechNorm.normalize(message)
        val words = SpeechNorm.words(norm)
        if (words.isEmpty() || words.size > MAX_WORDS || dangerous(words)) return null
        // The exact rules' own phrase: theirs, even when their path declined it (no such app, a bank, a messenger).
        if (byRules(message)) return null
        val aligner = Aligner(words)
        var best: Matched? = null
        for (t in TEMPLATES) {
            val m = aligner.match(t) ?: continue
            if (best == null || m.score > best.score + 1e-9) best = m
        }
        val m = best ?: return null
        if (m.score < MEDIUM) return null
        val kind = m.template.kind
        // K93: a story or a question is not a command («таймер уже сработал»); these kinds only tell, so they may be asked so.
        if (kind !in TELLS && Spoken.told(words)) return null
        // «время обедать», «сделай погромче телевизор»: a word left over is about something else; asking would only annoy.
        if (kind in EXACT && m.score < EXACT_SCORE) return null
        if ((kind == Kind.TIMER || kind == Kind.ALARM) && !ClockWords.asked(message)) return null
        // «позвони» with no one named: a question, nothing is looked up or called.
        if (kind == Kind.CALL_WHO) return if (m.score >= HIGH) Guess(kind, "", Level.HIGH, m.score, ASK_WHO) else null
        // «открой яндекс такси» is another app than «Яндекс»: a word left over is a part of the name.
        if (kind == Kind.OPEN_APP && m.score < NAME_SCORE) return null
        // «мама звонит»: told, not asked.
        if (kind == Kind.CALL && words.any { it.startsWith("звонит") || it.startsWith("звонят") || it.startsWith("звонок") }) return null
        // «найди расписание врача в телефоне», «открой фото мамы»: not the dialler, not somebody's gallery.
        if (kind == Kind.APP_SEARCH && m.app?.say in PHONE) return null
        if (kind == Kind.OPEN_APP && words.any { com.phoneuse.agent.skills.KinNames.known(it) }) return null
        // «поставь музыку на будильник»: nothing is played in the clock or the camera.
        if (kind == Kind.APP_PLAY && m.app?.shown in NO_PLAYER) return null
        val phrase = canonical(m) ?: return null
        if (!verified(kind, phrase)) return null
        if (m.score >= HIGH) return Guess(kind, phrase, Level.HIGH, m.score)
        if (kind !in HARMLESS) return null
        return Guess(kind, phrase, Level.MEDIUM, m.score, question(m))
    }

    /** The request of [m] in the exact rules' own words, or null when its slots do not make one. */
    private fun canonical(m: Matched): String? {
        val s = m.slots
        val app = s["app"]
        val query = s["query"]?.trim()
        return when (m.template.kind) {
            Kind.OPEN_APP -> app?.let { "открой $it" }
            Kind.APP_SEARCH -> if (app != null && !query.isNullOrBlank()) "найди в $app $query" else null
            Kind.APP_PLAY -> if (app != null && !query.isNullOrBlank()) "найди в $app $query и включи" else null
            Kind.WEB_SEARCH -> query?.takeIf { it.isNotBlank() }?.let { "загугли $it" }
            Kind.CALL -> s["name"]?.let { "позвони $it" }
            Kind.CALL_WHO -> null
            Kind.TIMER -> s["n"]?.let { n -> "таймер на $n ${unit(s["unit"])}" }
            Kind.ALARM -> s["n"]?.let { n -> listOfNotNull("будильник на $n", s["part"]).joinToString(" ") }
            Kind.SETTINGS_PAGE -> s["page"]?.let { "открой настройки $it" }
            Kind.FLASHLIGHT_ON -> "включи фонарик"
            Kind.FLASHLIGHT_OFF -> "выключи фонарик"
            Kind.LOUDER -> "громче"
            Kind.QUIETER -> "тише"
            Kind.READ_MESSAGES -> app?.let { a -> READ_APPS[a]?.let { "прочитай сообщения $it" } } ?: if (app == null) "прочитай новые сообщения" else null
            Kind.TIME -> "который час"
            Kind.DATE -> "какое сегодня число"
            Kind.SCREEN -> "что на экране"
            Kind.READ_SCREEN -> "прочитай все"
            Kind.BACK -> "назад"
            Kind.HOME -> "домой"
            Kind.STORAGE_LEVEL -> "сколько свободной памяти"
            Kind.BATTERY_LEVEL -> "сколько заряда"
            Kind.RAM_LEVEL -> "сколько оперативной памяти"
        }
    }

    /** The messengers read_messages filters by, in the words of the exact rule. */
    private val READ_APPS = mapOf("ватсап" to "в ватсапе", "телеграм" to "в телеграме", "гмейл" to "в почте", "джимейл" to "в почте")

    private fun unit(said: String?): String = when {
        said == null -> "минут"
        said.startsWith("сек") -> "секунд"
        said.startsWith("час") -> "час"
        else -> "минут"
    }

    /**
     * Whether the exact rules read [phrase] as [kind]: the guess is only ever a request those rules (and their checks)
     * accept, so the fuzzy layer adds phrases and never a new way around a check.
     */
    fun verified(kind: Kind, phrase: String): Boolean = when (kind) {
        Kind.APP_SEARCH -> (SkillPhrases.builtin(phrase) as? SkillPhrases.Ask.AppSearch)?.play == false
        Kind.APP_PLAY -> (SkillPhrases.builtin(phrase) as? SkillPhrases.Ask.AppSearch)?.play == true
        Kind.WEB_SEARCH -> SkillPhrases.builtin(phrase) is SkillPhrases.Ask.WebSearch
        Kind.OPEN_APP -> QuickIntent.parse(phrase) is QuickIntent.OpenApp
        Kind.CALL -> (QuickIntent.parse(phrase) as? QuickIntent.Call)?.number == false
        Kind.CALL_WHO -> false
        Kind.TIMER -> QuickIntent.parse(phrase) is QuickIntent.Timer
        Kind.ALARM -> QuickIntent.parse(phrase) is QuickIntent.Alarm
        Kind.SETTINGS_PAGE -> QuickIntent.parse(phrase) is QuickIntent.SettingsPage
        Kind.FLASHLIGHT_ON -> QuickIntent.parse(phrase) == QuickIntent.Flashlight(true)
        Kind.FLASHLIGHT_OFF -> QuickIntent.parse(phrase) == QuickIntent.Flashlight(false)
        Kind.LOUDER, Kind.QUIETER -> QuickIntent.parse(phrase) is QuickIntent.Volume
        Kind.READ_MESSAGES -> QuickIntent.parse(phrase) is QuickIntent.ReadMessages
        Kind.TIME -> QuickIntent.parse(phrase) == QuickIntent.Time
        Kind.DATE -> QuickIntent.parse(phrase) == QuickIntent.Date
        Kind.SCREEN, Kind.READ_SCREEN, Kind.BACK, Kind.HOME -> EyesFreeCommand.parse(phrase) != null
        Kind.STORAGE_LEVEL -> (QuickIntent.parse(phrase) as? QuickIntent.PhoneStatus)?.fact == com.phoneuse.agent.StatusFact.STORAGE
        Kind.BATTERY_LEVEL -> (QuickIntent.parse(phrase) as? QuickIntent.PhoneStatus)?.fact == com.phoneuse.agent.StatusFact.BATTERY
        Kind.RAM_LEVEL -> (QuickIntent.parse(phrase) as? QuickIntent.PhoneStatus)?.fact == com.phoneuse.agent.StatusFact.RAM
    }

    /**
     * Whether the exact rules (K43–K70) alone do [message] without the model, its app named as their lists name it (the
     * self-check's S3 and the tests count the fuzzy layer's gain with it; the installed apps are not read).
     */
    fun byRules(message: String): Boolean {
        if (EyesFreeCommand.parse(message) != null) return true
        if (com.phoneuse.agent.skills.ReactPhrases.parse(message) != null) return true
        when (val ask = SkillPhrases.parse(message)) {
            null -> Unit
            is SkillPhrases.Ask.AppSearch -> return (1..2).any { n ->
                SkillPhrases.split(ask.words, n)?.first?.let { AppNames.listed(SkillPhrases.spokenApp(it)) } == true
            }
            else -> return true
        }
        val i = QuickIntent.parse(message) ?: return QuickIntent.compound(message)?.app?.let { it.settings || AppNames.listed(it.name) } == true
        return if (i is QuickIntent.OpenApp && !i.settings) AppNames.listed(i.name) else true
    }

    /** The short question of a [Level.MEDIUM] guess, to say and to show. */
    private fun question(m: Matched): String {
        val app = m.app?.shown ?: m.slots["app"].orEmpty()
        val query = m.slots["query"].orEmpty()
        return when (m.template.kind) {
            Kind.APP_SEARCH -> tr("Search «$app» for «$query»? Yes or no.", "«$app»에서 «$query»을(를) 찾을까요? 예 또는 아니요.")
            Kind.APP_PLAY -> tr("Play «$query» in «$app»? Yes or no.", "«$app»에서 «$query»을(를) 틀까요? 예 또는 아니요.")
            Kind.OPEN_APP -> tr("Open «$app»? Yes or no.", "«$app»을(를) 열까요? 예 또는 아니요.")
            Kind.WEB_SEARCH -> tr("Search the web for «$query»? Yes or no.", "인터넷에서 «$query»을(를) 찾을까요? 예 또는 아니요.")
            else -> {
                val said = canonical(m).orEmpty()
                tr("Did you mean «$said»? Yes or no.", "«$said»라는 뜻인가요? 예 또는 아니요.")
            }
        }
    }

    /** «позвони» with no name. */
    val ASK_WHO: String get() = tr("Whom should I call? Say it with the name, for example «call mom».", "누구에게 전화할까요? 이름과 함께 말해 주세요. 예: «엄마에게 전화해».")

    /** A «да» whose request the quick ways could not do after all (the app is gone): said plainly, nothing was done. */
    val NOT_QUICK: String get() = tr("I could not do it without the model: please say the whole request once more.", "모델 없이는 하지 못했어요. 요청을 처음부터 다시 말해 주세요.")

    private const val MAX_CHARS = 160
    private const val MAX_WORDS = 14
}

/**
 * GOLOS K71: the fuzzy layer's last question («Найти в YouTube «кофе»? Да или нет»), waiting [TTL_MS] for the user's «да»
 * or «нет» in their next message. Only a harmless request is ever kept here ([FuzzyIntent.Guess] of [FuzzyIntent.Level.MEDIUM]);
 * a «да» runs it through the same quick ways, a «нет» or anything else forgets it.
 */
object FuzzyAsk {
    sealed interface Answer {
        /** «Да»: do [phrase] (the exact rules' words of the guess). */
        data class Yes(val phrase: String) : Answer

        /** «Нет»: nothing is done. */
        data object No : Answer
    }

    private class Pending(val phrase: String, val at: Long)

    @Volatile
    private var pending: Pending? = null

    /** The clock (tests set their own). */
    @Volatile
    var clock: () -> Long = { System.currentTimeMillis() }

    /** Keeps [guess] (a [FuzzyIntent.Level.MEDIUM] one) for the next message. */
    /** GOLOS K86: keeps [phrase] (the exact words of a saved path, «навык <фраза>») for the next «да». */
    fun askPhrase(phrase: String) {
        pending = phrase.takeIf { it.isNotBlank() }?.let { Pending(it, clock()) }
    }

    fun ask(guess: FuzzyIntent.Guess) {
        pending = if (guess.level == FuzzyIntent.Level.MEDIUM && guess.phrase.isNotBlank()) Pending(guess.phrase, clock()) else null
    }

    /**
     * The answer [message] gives to the question asked last, or null (no question waiting, too old, or the message is
     * not a plain yes or no: then the question is forgotten and the message goes its usual way).
     */
    fun answer(message: String): Answer? {
        val p = pending ?: return null
        pending = null
        if (clock() - p.at > TTL_MS) return null
        val t = message.lowercase().replace('ё', 'е').replace(Regex("[^а-яa-z ]"), " ").replace(Regex("\\s+"), " ").trim()
        return when (t) {
            in YES -> Answer.Yes(p.phrase)
            in NO -> Answer.No
            else -> null
        }
    }

    /** Forgets the question (tests). */
    fun clear() {
        pending = null
    }

    val NOT_DONE: String get() = tr("OK, I won't do it.", "알겠어요, 하지 않을게요.")

    private val YES = setOf(
        "да", "ага", "угу", "конечно", "давай", "да давай", "верно", "точно", "правильно", "да пожалуйста", "ну да", "да да",
        "ок", "окей", "хорошо", "yes", "yeah", "yep", "sure", "ok", "okay",
    )
    private val NO = setOf("нет", "не", "не надо", "неа", "нет не надо", "нет спасибо", "отмена", "не нужно", "no", "nope", "cancel")

    const val TTL_MS = 60_000L
}

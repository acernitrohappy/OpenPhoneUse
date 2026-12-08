package com.phoneuse.agent.skills

/**
 * GOLOS K59: what the user's own message asks of the skills, read by rule (no model): keep the last plan as a skill,
 * list or delete skills, run one by name, or one of the built-in paths in its usual words. Only clear forms are taken;
 * anything else is null and goes its usual way (the quick commands, then the model).
 */
object SkillPhrases {
    sealed interface Ask {
        /** «Запомни как навык <title>». */
        data class Save(val title: String) : Ask

        /** «Мои навыки». */
        data object List : Ask

        /** «Удали навык <title>». */
        data class Delete(val title: String) : Ask

        /** «Навык <title>». */
        data class Run(val title: String) : Ask

        /**
         * «Найди в <app> <query>»: the words after «в»; the app is found among the installed apps ([split]). K67 [play]:
         * «… и включи»: the first video of the results is played too.
         */
        data class AppSearch(val words: kotlin.collections.List<String>, val play: Boolean = false) : Ask

        /** K67 «Найди в гугле <query>», «загугли <query>»: a web search. */
        data class WebSearch(val query: String) : Ask

        /** K67 «Найди ближайшую аптеку», «где рядом заправка»: the map with [what] around the phone ([said]: as said). */
        data class Nearby(val what: String, val said: String) : Ask

        /** K67 «Ответь Маше, что буду через десять минут»: [who] as said, [text] the reply. */
        data class Reply(val who: String, val text: String) : Ask

        /** K67 «Прочитай документ», «прочитай этот файл»: the text of the document on the screen. */
        data object ReadDocument : Ask

        /** K67 «Читай дальше»: the next part of the document being read. */
        data object ReadMore : Ask

        /** «Найди в настройках <section>». */
        data class Settings(val section: String) : Ask

        /** «Открой чат с <name> в WhatsApp»; [forms] are the name as said and its nominatives. */
        data class WhatsAppChat(val name: String, val forms: kotlin.collections.List<String>) : Ask
    }

    private const val L = "а-яёa-z0-9"
    private const val B = "(?<![$L])"
    private const val E = "(?![$L])"
    private val O = setOf(RegexOption.IGNORE_CASE)

    private const val SKILL_RU = "навык(?:ом|а|и|ов)?"
    private val SAVE = listOf(
        Regex("^(?:запомни|сохрани)(?:\\s+(?:это|эт[оу]\\s+задачу|так))?\\s+(?:как\\s+)?$SKILL_RU\\s+(.+)$", O),
        Regex("^(?:remember|save)(?:\\s+(?:this|it))?\\s+as\\s+(?:a\\s+)?skill\\s+(.+)$", O),
    )
    private val LIST = listOf(
        Regex("^(?:мои|все|покажи|покажи\\s+мои|список)\\s+навык(?:и|ов)$", O),
        Regex("^какие\\s+(?:у\\s+тебя\\s+)?(?:есть\\s+)?навыки$", O),
        Regex("^(?:my|list|show)\\s+(?:my\\s+)?skills$", O),
    )
    private val DELETE = listOf(
        Regex("^(?:удали|забудь|сотри)\\s+$SKILL_RU\\s+(.+)$", O),
        Regex("^(?:delete|remove|forget)\\s+(?:the\\s+)?skill\\s+(.+)$", O),
    )
    private val RUN = listOf(
        Regex("^(?:(?:выполни|запусти|сделай|включи)\\s+)?навык\\s+(.+)$", O),
        Regex("^(?:run\\s+)?(?:the\\s+)?skill\\s+(.+)$", O),
    )

    private const val WA = "(?:ватсап[а-я]*|вотсап[а-я]*|вацап[а-я]*|ватсапп[а-я]*|вотсапп[а-я]*|whatsapp)"
    private const val CHAT = "(?:чат|переписку|диалог)"
    private val WHATSAPP = listOf(
        Regex("^(?:открой|покажи|зайди\\s+в|перейди\\s+в)\\s+$CHAT\\s+(?:со?\\s+)?(.+?)\\s+(?:в|во)\\s+$WA$", O),
        Regex("^(?:в\\s+)?$WA\\s+(?:открой|покажи)\\s+$CHAT\\s+(?:со?\\s+)?(.+)$", O),
        Regex("^(?:открой|зайди\\s+в)\\s+$WA\\s+(?:и\\s+)?(?:открой\\s+)?$CHAT\\s+(?:со?\\s+)?(.+)$", O),
        Regex("^open\\s+(?:the\\s+)?(?:whatsapp\\s+)?chat\\s+with\\s+(.+?)\\s+(?:in|on)\\s+whatsapp$", O),
        Regex("^open\\s+(?:the\\s+)?whatsapp\\s+chat\\s+with\\s+(.+)$", O),
    )
    private val SETTINGS = listOf(
        Regex("^(?:найди|открой|покажи)\\s+в\\s+настройках\\s+(?:раздел\\s+|пункт\\s+)?(.+)$", O),
        Regex("^настройки\\s*[:—–-]\\s*(.+)$", O),
        Regex("^(?:find|open|show)\\s+(.+?)\\s+in\\s+(?:the\\s+)?settings$", O),
    )
    private val SEARCH = listOf(
        Regex("^(?:найди|поищи|ищи)\\s+в\\s+(.+)$", O),
        Regex("^поиск\\s+в\\s+(.+)$", O),
    )
    private val SEARCH_EN = Regex("^search\\s+(?:for\\s+)?(.+?)\\s+(?:in|on)\\s+(.+)$", O)
    private val SEARCH_EN2 = Regex("^search\\s+(\\S+)\\s+for\\s+(.+)$", O)

    // ---- K67 ------------------------------------------------------------------------------------------------------------

    /** «… и включи», «… и запусти первое видео», «… and play it»: the search, then the first video played. */
    private val PLAY = Regex(
        "^(.+?)\\s*,?\\s+(?:и\\s+(?:сразу\\s+)?(?:включи|запусти|поставь|воспроизведи|проиграй)|and\\s+play)" +
            "(?:\\s+(?:его|ее|её|их|it|первое|первый|первую|the\\s+first))?(?:\\s+(?:видео|ролик|клип|песню|video|one))?$",
        O,
    )

    /** The web search engine as the app's first word: «в гугле котиков». «В гугл картах …» is the maps app (an app search). */
    private val GOOGLE = setOf("гугле", "гугл", "гугель", "гугеле", "google", "гугли")
    private val GOOGLE_APPS = setOf("картах", "карты", "maps", "плей", "play", "фото", "photos", "диске", "drive", "драйве", "переводчике", "translate", "keep")
    private val WEB = listOf(Regex("^(?:загугли|погугли|google)\\s+(.+)$", O))

    private const val NEAR = "(?:рядом(?:\\s+со\\s+мной)?|поблизости|неподал[её]ку|недалеко|около\\s+меня|возле\\s+меня|вокруг)"
    private val NEARBY = listOf(
        Regex("^(?:найди|покажи|поищи|ищи|где|подскажи)\\s+(?:мне\\s+)?(?:здесь\\s+|тут\\s+)?(?:самую\\s+|самый\\s+|самое\\s+)?ближайш[а-я]*\\s+(.+?)(?:\\s+$NEAR)?$", O),
        Regex("^(?:найди|покажи|поищи|ищи|где)\\s+(?:мне\\s+)?(?:здесь\\s+|тут\\s+)?$NEAR\\s+(.+)$", O),
        Regex("^(?:найди|покажи|поищи|ищи|где)\\s+(?:мне\\s+)?(.+?)\\s+$NEAR$", O),
        Regex("^(?:find|show)\\s+(?:me\\s+)?(?:the\\s+)?nearest\\s+(.+)$", O),
        Regex("^(?:find|show)\\s+(?:me\\s+)?(?:an?\\s+)?(.+?)\\s+(?:nearby|near\\s+me|around\\s+here)$", O),
        Regex("^where(?:'s|\\s+is)\\s+the\\s+nearest\\s+(.+)$", O),
    )

    private val REPLY = listOf(
        Regex("^ответь(?:те)?\\s+([^,:]{1,40}?)\\s*(?:,\\s*что\\s+|\\s+что\\s+|\\s*:\\s*|,\\s*)(.+)$", O),
        Regex("^reply\\s+to\\s+([^,:]{1,40}?)\\s*(?:,\\s*that\\s+|\\s+that\\s+|\\s*:\\s*|,\\s*)(.+)$", O),
    )

    private const val DOC = "(?:документ|файл|pdf|пдф|текст\\s+документа|документ\\s+на\\s+экране|файл\\s+на\\s+экране)"
    private val READ_DOC = listOf(
        Regex("^(?:прочитай|прочти|зачитай|почитай|читай|озвучь)\\s+(?:мне\\s+)?(?:вслух\\s+)?(?:этот\\s+|открытый\\s+|мой\\s+)?$DOC(?:\\s+вслух)?$", O),
        Regex("^read\\s+(?:me\\s+)?(?:this|the|the\\s+open)\\s+(?:document|file|pdf)(?:\\s+aloud)?$", O),
    )
    private val READ_MORE = listOf(
        Regex("^(?:читай|прочитай|прочти)\\s+дальше$|^продолжай\\s+(?:читать|чтение)$|^дальше\\s+читай$", O),
        Regex("^(?:read\\s+on|continue\\s+reading|keep\\s+reading)$", O),
    )

    /**
     * K67: apps said in Russian that the quick commands' names do not know yet («в фейсбуке» → «facebook»); the
     * stem is enough, the case ending is dropped. Any other name is returned as said.
     */
    fun spokenApp(said: String): String {
        val n = said.trim().lowercase().replace('ё', 'е').replace('э', 'е')
        return SPOKEN_APPS.entries.firstOrNull { (stem, _) -> n.startsWith(stem) && n.length - stem.length <= 2 }?.value ?: said
    }

    /** GOLOS K71: the stems above and their apps' English names, for the fuzzy layer's app names (read only). */
    val spokenAppNames: Map<String, String> get() = SPOKEN_APPS

    private val SPOKEN_APPS = mapOf(
        "фейсбук" to "facebook", "пинтерест" to "pinterest", "твиттер" to "twitter", "нетфликс" to "netflix",
        "авито" to "avito", "озон" to "ozon", "вайлдберриз" to "wildberries", "алиэкспресс" to "aliexpress", "амазон" to "amazon",
        "инстаграмм" to "instagram", "тик ток" to "tiktok", "ютьюб" to "youtube", "спотифай" to "spotify",
    )

    /** «аптеку» → «аптека», «заправку» → «заправка»: the place as a map searches it (the accusative after «найди»). */
    fun place(said: String): String = said.trim().split(' ').joinToString(" ") { w ->
        val l = w.lowercase()
        when {
            w.length < 4 || l.first() in 'a'..'z' -> w
            l.endsWith("ую") -> w.dropLast(2) + "ая"
            l.endsWith("юю") -> w.dropLast(2) + "яя"
            l.endsWith("у") -> w.dropLast(1) + "а"
            l.endsWith("ю") -> w.dropLast(1) + "я"
            else -> w
        }
    }

    /** Words that are not an app («найди в интернете», «в телефоне»): the model's. */
    private val NOT_WHO = setOf("на", "в", "во", "по", "им", "ему", "ей", "всем", "to", "on", "in", "all", "them", "him", "her")

    private val AND = setOf("и", "а", "потом", "затем", "and", "then")
    private val SECOND = setOf(
        "поставь", "лайкни", "лайкай", "подпишись", "подпишитесь", "напиши", "отправь", "оставь", "прокомментируй", "комментируй",
        "сохрани", "открой", "включи", "запусти", "удали", "купи", "закажи", "позвони", "перешли", "поделись", "отпишись",
        "like", "follow", "subscribe", "comment", "send", "write", "buy", "order", "delete", "share", "play", "open",
    )

    /** «Найди рядом меня» and the like: not a place. */
    private val NOT_PLACES = setOf("меня", "мне", "себя", "me", "it")

    private val NOT_APPS = setOf("настройках", "интернете", "сети", "телефоне", "памяти", "файлах", "папке", "списке", "чате", "переписке", "settings", "the")

    private fun clean(message: String): String =
        message.trim().replace(Regex("[«»\"“”„]"), "").replace(Regex("\\s+"), " ").trimEnd('.', '!', '?', ' ')

    fun parse(message: String): Ask? {
        val t = clean(message)
        if (t.isEmpty() || t.length > 200) return null
        SAVE.firstNotNullOfOrNull { it.find(t) }?.let { return Ask.Save(title(it.groupValues[1]) ?: return null) }
        if (LIST.any { it.matches(t) }) return Ask.List
        DELETE.firstNotNullOfOrNull { it.find(t) }?.let { return Ask.Delete(title(it.groupValues[1]) ?: return null) }
        RUN.firstNotNullOfOrNull { it.find(t) }?.let { return Ask.Run(title(it.groupValues[1]) ?: return null) }
        return builtin(t)
    }

    /** Only the built-in paths' words («открой чат с …», «найди в …»): the part the quick commands may go before. */
    fun builtin(message: String): Ask? {
        val t = clean(message)
        if (t.isEmpty() || t.length > 200) return null
        // K67: a reply keeps its text as said (commas and all), so it is read before anything else.
        REPLY.firstNotNullOfOrNull { it.find(t) }?.let { m ->
            // «ответь на SMS от …», «ответь в чате …»: not a person's name; the model's.
            val who = m.groupValues[1].trim().takeIf { it.isNotEmpty() && it.split(' ').size <= 3 && it.split(' ').first().lowercase() !in NOT_WHO } ?: return null
            val text = m.groupValues[2].trim().takeIf { it.length in 1..500 } ?: return null
            return Ask.Reply(who, text.replaceFirstChar { it.uppercase() })
        }
        if (READ_DOC.any { it.matches(t) }) return Ask.ReadDocument
        if (READ_MORE.any { it.matches(t) }) return Ask.ReadMore
        NEARBY.firstNotNullOfOrNull { it.find(t) }?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotEmpty() && it.split(' ').size <= 3 && it.lowercase() !in NOT_PLACES && !it.lowercase().startsWith("в ") }
            ?.let { said -> return Ask.Nearby(place(said), said) }
        WEB.firstNotNullOfOrNull { it.find(t) }?.let { m -> return m.groupValues[1].trim().takeIf { it.isNotEmpty() }?.let { Ask.WebSearch(it) } }
        // «… и включи»: the search part is read as usual, then marked to play.
        PLAY.find(t)?.let { m ->
            val search = builtin(m.groupValues[1]) as? Ask.AppSearch ?: return null
            return search.copy(play = true)
        }
        WHATSAPP.firstNotNullOfOrNull { it.find(t) }?.let { m ->
            val name = m.groupValues[1].trim().takeIf { it.isNotEmpty() && it.split(' ').size <= 3 } ?: return null
            return Ask.WhatsAppChat(nominative(name).first(), nominative(name))
        }
        SETTINGS.firstNotNullOfOrNull { it.find(t) }?.let { m ->
            val section = m.groupValues[1].trim().takeIf { it.length in 2..60 } ?: return null
            return Ask.Settings(section)
        }
        SEARCH.firstNotNullOfOrNull { it.find(t) }?.let { m ->
            val words = m.groupValues[1].split(' ').filter { it.isNotEmpty() }
            if (words.size < 2 || words.first().lowercase() in NOT_APPS) return null
            // «найди в инстаграме платье и поставь лайк»: a second action is the model's (and its cards), not a query.
            if (words.zipWithNext().any { (a, b) -> a.lowercase() in AND && b.lowercase().replace('ё', 'е') in SECOND }) return null
            if (words.first().lowercase() in GOOGLE && words[1].lowercase() !in GOOGLE_APPS) return Ask.WebSearch(words.drop(1).joinToString(" "))
            return Ask.AppSearch(words)
        }
        SEARCH_EN.find(t)?.let { m -> return enSearch(m.groupValues[2], m.groupValues[1]) }
        SEARCH_EN2.find(t)?.let { m -> return enSearch(m.groupValues[1], m.groupValues[2]) }
        return null
    }

    /** An English search keeps the app first: «search youtube for cats» → [youtube, cats]. */
    private fun enSearch(app: String, query: String): Ask? {
        val a = app.trim().split(' ').filter { it.isNotEmpty() }
        if (a.isEmpty() || a.size > 2 || query.isBlank() || a.first().lowercase() in NOT_APPS) return null
        return Ask.AppSearch(listOf(a.joinToString(" "), query.trim()))
    }

    /**
     * Splits «<app> <query>» words: the app takes the first [appWords] words. The caller tries 1 and 2 against the
     * installed apps. An English search is already split ([enSearch]: two items).
     */
    fun split(words: List<String>, appWords: Int): Pair<String, String>? {
        if (words.size <= appWords) return null
        val query = words.drop(appWords).joinToString(" ").trim()
        if (query.isEmpty()) return null
        return words.take(appWords).joinToString(" ") to query
    }

    private fun title(raw: String): String? = raw.trim().trimEnd('.', '!', '?').takeIf { it.length in 1..60 }

    /**
     * «Иваном» → «Иван», «Машей» → «Маша», «Петей» → «Петя», «Анной» → «Анна», «Игорем» → «Игорь»: a name said after
     * «с» is in the instrumental; the chat is titled in the nominative. The name as said comes first when it is
     * already a nominative («чат Иван»).
     */
    fun nominative(name: String): List<String> {
        val words = name.trim().split(Regex("\\s+"))
        fun variants(w: String): List<String> {
            val l = w.lowercase()
            if (w.length < 4) return listOf(w)
            val base = w.dropLast(2)
            return when {
                l.endsWith("ом") || l.endsWith("ём") -> listOf(base)
                l.endsWith("ем") -> listOf(base + "ь", base)
                l.endsWith("ой") -> listOf(base + "а", base + "я")
                l.endsWith("ей") -> listOf(base + "я", base + "а", base + "ь")
                l.endsWith("ою") -> listOf(base + "а")
                l.endsWith("ею") -> listOf(base + "я")
                else -> listOf(w)
            }
        }
        val per = words.map(::variants)
        val out = linkedSetOf<String>()
        for (k in 0 until per.maxOf { it.size }) out += per.joinToString(" ") { forms -> forms.getOrElse(k) { forms.first() } }
        out += name.trim()
        return out.toList()
    }
}

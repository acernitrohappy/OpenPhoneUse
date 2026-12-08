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

        /** «Найди в <app> <query>»: the words after «в»; the app is found among the installed apps ([split]). */
        data class AppSearch(val words: kotlin.collections.List<String>) : Ask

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

    /** Words that are not an app («найди в интернете», «в телефоне»): the model's. */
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

package com.phoneuse.agent.intent

import com.phoneuse.agent.QuickApps
import com.phoneuse.agent.skills.SkillPhrases

/**
 * GOLOS K71: the user's spoken words as the fuzzy layer ([FuzzyIntent]) reads them. Speech recognition (Vosk, Sherpa,
 * Google) writes what it heard: «эй голос, найди пожалуйста в ю тубе кофе», «открой инстограм», «таймер на десять
 * минут». Here that becomes «найди в ютубе кофе», «открой инстограм», «таймер на десять минут»: lower case, ё as е, no
 * polite words, and app names split by the recogniser joined again («ю туб» → «ютуб», «вай фай» → «вайфай»). Pure; used only by the fuzzy layer, never on the
 * text of a note or a reply (the exact rules keep the user's words as said).
 */
object SpeechNorm {
    /** Letters and digits: the edges of a word (Java's \b is ASCII-only). */
    private const val L = "а-яa-z0-9"
    private const val B = "(?<![$L])"
    private const val E = "(?![$L])"

    /** Polite and filler words anywhere in the phrase: they never change what is asked. */
    private val POLITE = Regex(
        "$B(?:пожалуйста|пожалуйсто|пожалста|плиз|please|будь\\s+добр[аы]?|будьте\\s+добры|будь\\s+любез(?:ен|на)|" +
            "будьте\\s+любезны|не\\s+мог(?:ла|ли)?\\s+бы\\s+(?:ты|вы)|если\\s+не\\s+трудно|спасибо|thanks|thank\\s+you)$E",
    )

    /** Fillers at the start: «эй голос», «люцирион» (K87: the new name, beside «голос»), «слушай», «окей», «ну», «можешь». */
    private val LEAD = Regex(
        "^(?:эй|хей|hey|слушай|послушай|слышь|окей|ок|ok|okay|ну|так|а|алло|голос|golos|(?:люцирион|лусирион|lucirion)(?:\\s+(?:войс|voice))?|давай|можешь|можете|можно|" +
            "ты\\s+можешь|сможешь|помоги|мне\\s+нужно|мне\\s+надо|хочу|я\\s+хочу)\\s+",
    )

    /** «открой-ка», «найди-ка»: the particle is a filler. */
    private val KA = Regex("(?<=[а-я])-?ка$E")

    /**
     * App and page names the recogniser splits or writes in Latin: joined into one word, the case ending kept («в ю тубе»
     * → «в ютубе»), so the names of [AppNames] and the exact rules read them.
     */
    private val JOINED = listOf(
        Regex("${B}ю\\s*-?\\s*т[уюь]б([а-я]{0,2})$E") to "ютуб$1",
        Regex("${B}you\\s*tube$E") to "ютуб",
        Regex("${B}вай\\s*-?\\s*фа([йяюеи])$E") to "вайфа$1",
        Regex("${B}wi\\s*-?\\s*fi$E") to "вайфай",
        Regex("${B}блю\\s*-?\\s*ту[зс]([а-я]{0,2})$E") to "блютуз$1",
        Regex("${B}тик\\s*-?\\s*то[кг]([а-я]{0,2})$E") to "тикток$1",
        Regex("${B}tik\\s*-?\\s*tok$E") to "тикток",
        Regex("${B}фе[йи]?с\\s*-?\\s*бук([а-я]{0,2})$E") to "фейсбук$1",
        Regex("${B}(?:what'?s|вотс|ватс|вац)\\s*-?\\s*(?:app|ап|апп|сап)([а-я]{0,2})$E") to "ватсап$1",
        // K82: Russian-only recognizers hear «WhatsApp Бизнес» as «от отца бизнес», «откроется отца бизнес» (S9, 09.12).
        Regex("${B}откро[а-я]*\\s+(?:от\\s+)?(?:отца|отцу|вотса|вацап)\\s+бизнес([а-я]{0,2})$E") to "открой ватсап бизнес$1",
        Regex("${B}(?:от\\s+)?(?:отца|отцу)\\s+бизнес([а-я]{0,2})$E") to "ватсап бизнес$1",
        Regex("${B}инста\\s+грам([а-я]{0,2})$E") to "инстаграм$1",
        Regex("${B}теле\\s+грам+([а-я]{0,2})$E") to "телеграм$1",
        Regex("${B}плей\\s+маркет([а-я]{0,2})$E") to "плеймаркет$1",
        // «по звони маме»: the verb split in two.
        Regex("${B}по\\s+звони(те)?$E") to "позвони$1",
    )

    /**
     * The phrase as the fuzzy layer reads it: lower case, ё as е, no quotes or end marks, polite words and fillers gone,
     * split app names joined (number words become digits only in a number's slot, [Aligner]: a search keeps «на двоих»). A comma stays as a word of its own (a joint of two requests).
     */
    private val MARKS = Regex("[«»\"“”„!?¿¡()…]")
    private val TIME_DOT = Regex("(?<=\\d)[.](?=\\d\\d)")
    private val END = Regex("[.;]+(?=\\s|$)")
    private val SPACES = Regex("\\s+")
    private val COMMAS = Regex("(?:\\s*,\\s*){2,}")

    /** «найди, пожалуйста, в ютубе»: the polite word goes with its commas (they were its pause, not a joint). */
    private val POLITE_PAUSE = Regex("(?:\\s*,)?\\s*${POLITE.pattern}\\s*,?")

    fun normalize(message: String): String {
        var t = message.lowercase().replace('ё', 'е')
            .replace(MARKS, " ")
            .replace(TIME_DOT, ":")
            .replace(END, " ")
            .replace(",", " , ")
        t = POLITE_PAUSE.replace(t, " ")
        t = squeeze(t)
        while (true) {
            val next = squeeze(t.replace(LEAD, "").trim().trimStart(',').trim())
            if (next == t) break
            t = next
        }
        t = t.split(' ').joinToString(" ") { KA.replace(it, "") }
        for ((re, to) in JOINED) t = re.replace(t, to)
        // «на 10 минут ,» and «, ,»: a comma at the edges or doubled is a pause, not a joint.
        return squeeze(t.replace(COMMAS, " , ")).trim().trim(',').trim()
    }

    private fun squeeze(s: String) = s.replace(SPACES, " ").trim()

    /** The words of [normalized] (a comma is a word of its own). */
    fun words(normalized: String): List<String> = normalized.split(' ').filter { it.isNotEmpty() }
}

/**
 * GOLOS K71: the names of apps as the user says them, for the fuzzy layer's {app} slot. The names come from the lists the
 * quick commands and skills already have ([QuickApps.spokenNames], [SkillPhrases.spokenAppNames]); here only the slips of
 * speech recognition are added («инстограм», «воцап», «ютюб», «тг»), each pointing at one of those names. A name is
 * matched as said, without its case ending («в инстограме»), then by its letters (Levenshtein) when it is long enough.
 */
object AppNames {
    /** One app: [say] is the name the exact rules resolve ([QuickApps.resolve], [SkillPhrases.spokenApp]); [shown] for the user. */
    data class App(val say: String, val shown: String)

    /** A name matched: the app and how sure the match is (1.0: a known name or slip; less: by its letters). */
    data class Hit(val app: App, val score: Double)

    /** Recognition slips → a name the existing lists know. Only slips: the names themselves come from those lists. */
    private val SLIPS: Map<String, String> = mapOf(
        "инстограм" to "инстаграм", "инстограмм" to "инстаграм", "инстаграмм" to "инстаграм", "инста" to "инстаграм",
        "инсте" to "инстаграм", "инсты" to "инстаграм", "insta" to "инстаграм", "instagram" to "инстаграм", "инстаграмчик" to "инстаграм",
        "ютюб" to "ютуб", "ютьюб" to "ютуб", "ютубчик" to "ютуб", "ютуп" to "ютуб", "youtube" to "ютуб",
        "воцап" to "ватсап", "вацапп" to "ватсап", "вотсап" to "ватсап", "уатсап" to "ватсап", "ватцап" to "ватсап", "whatsapp" to "ватсап",
        "телеграмм" to "телеграм", "телега" to "телеграм", "телеге" to "телеграм", "телегу" to "телеграм", "тг" to "телеграм",
        "telegram" to "телеграм", "телик" to "телеграм",
        "тикток" to "тикток", "tiktok" to "тикток", "тиктоке" to "тикток",
        "фейсбук" to "фейсбук", "фэйсбук" to "фейсбук", "facebook" to "фейсбук",
        "гугл карты" to "карты", "гугл мапс" to "карты", "google maps" to "карты", "мапс" to "карты",
        "chrome" to "хром", "гмайл" to "гмейл", "gmail" to "гмейл", "джимэйл" to "джимейл",
        "вконтакт" to "вконтакте", "контакте" to "вконтакте", "vk" to "вк",
    )

    /** The app each name of the existing lists opens, with the name to show. Built once from those lists. */
    private val KNOWN: Map<String, App> by lazy {
        val out = LinkedHashMap<String, App>()
        for ((name, targets) in QuickApps.spokenNames) out[name] = App(name, shown(targets.firstOrNull() ?: name))
        // K67's names that the quick commands' list lacks («фейсбук» → «facebook»): said by the English name.
        for ((stem, english) in SkillPhrases.spokenAppNames) if (stem !in out) out[stem] = App(english, shown(english))
        out
    }

    private val SHOWN = mapOf(
        "youtube" to "YouTube", "instagram" to "Instagram", "whatsapp" to "WhatsApp", "telegram" to "Telegram", "tiktok" to "TikTok",
        "facebook" to "Facebook", "maps" to "Google Maps", "chrome" to "Chrome", "gmail" to "Gmail", "vkontakte" to "VK",
        "camera" to "Камера", "clock" to "Часы", "calculator" to "Калькулятор", "calendar" to "Календарь", "contacts" to "Контакты",
        "gallery" to "Галерея", "photos" to "Галерея", "music" to "Музыка", "vending" to "Play Маркет", "spotify" to "Spotify",
        "viber" to "Viber", "weather" to "Погода", "notes" to "Заметки",
    )

    private fun shown(target: String): String = SHOWN[target] ?: target.replaceFirstChar { it.uppercase() }

    /** Endings a name takes after «в», «на», «через»: «ютубе», «инстаграме», «телегу». */
    private val ENDINGS = listOf("ом", "ах", "ой", "е", "у", "а", "ю", "и", "ы")

    /** The app [words] (one or two words of the phrase) name, or null. */
    fun find(words: String): Hit? {
        val w = words.trim()
        if (w.isEmpty() || w.length > 30) return null
        for (form in forms(w)) {
            val name = SLIPS[form] ?: form
            KNOWN[name]?.let { return Hit(it, 1.0) }
        }
        // By the letters: a long enough word one or two letters away from a known name («инстаргам», «телеграф»).
        if (w.length < 5 || ' ' in w) return null
        var best: Hit? = null
        for (form in forms(w)) {
            if (form.length < 5) continue
            for ((name, app) in KNOWN) {
                if (name.length < 5 || ' ' in name) continue
                val s = Fuzzy.similarity(form, name)
                if (s >= MIN_LETTERS && (best == null || s > best.score)) best = Hit(app, s)
            }
        }
        return best
    }

    /**
     * Whether [name] is one of the quick commands' names as said (a case ending aside), without the slips or the
     * letters ([QuickApps.resolve] reads only those); a Latin name is an app's own label («youtube», «facebook»).
     * The skills first turn K67's names into English ([SkillPhrases.spokenApp]): pass the name after that.
     */
    fun listed(name: String): Boolean {
        val n = name.trim().lowercase().replace('ё', 'е')
        if (n.isNotEmpty() && n.all { it in 'a'..'z' || it == ' ' || it == '-' }) return true
        return forms(n).any { it in QuickApps.spokenNames }
    }

    /** [w] as said, then without one case ending (the stem must keep 3 letters). */
    private fun forms(w: String): List<String> {
        val out = linkedSetOf(w)
        for (e in ENDINGS) {
            if (!w.endsWith(e) || w.length - e.length < 3) continue
            val stem = w.dropLast(e.length)
            out += stem
            // «почте» → «почта», «камеру» → «камера», «галерее» → «галерея»: the nominative the lists hold.
            if (e.length == 1) {
                out += stem + "а"
                out += stem + "я"
            }
        }
        // «телеграмме» → «телеграмм» → «телеграм»
        out.toList().forEach { if (it.endsWith("мм")) out += it.dropLast(1) }
        return out.toList()
    }

    /** The lowest letter similarity a name is still taken at (below it the word is not an app). */
    const val MIN_LETTERS = 0.8
}

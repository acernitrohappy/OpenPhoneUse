package com.phoneuse.eyesfree

import com.phoneuse.agent.intent.Spoken

/**
 * GOLOS K65 «Глаза закрыты»: the spoken screen commands done without the model ([EyesFreePath]). Only whole phrases of
 * the user's own words, Russian first and a little English; anything else (a second action, a send, a name of a chat to
 * write to) stays with the quick commands and the model. Pure.
 */
sealed interface EyesFreeCommand {
    /** «что на экране», «опиши экран», «что тут». */
    data object Describe : EyesFreeCommand

    /** «где я», «что открыто». */
    data object Where : EyesFreeCommand

    /** «прочитай всё»: the screen from the top, in portions of [EyesFreePath.PORTION]. */
    data object ReadAll : EyesFreeCommand

    /**
     * «читай дальше»; a bare «дальше», «ещё», «продолжай» ([bare]) counts only while a reading is going on (else it is
     * a word to the model in a conversation, «расскажи … — ещё»).
     */
    data class ReadMore(val bare: Boolean = false) : EyesFreeCommand

    /** «листай вниз / вверх». */
    data class Scroll(val down: Boolean) : EyesFreeCommand

    /** «нажми <текст>»: the element whose label is [label]. */
    data class Press(val label: String) : EyesFreeCommand

    /** «открой третий», «второй пункт»: [number] (1-based; [EyesFreeParser.LAST_ITEM]: the last one) of the list said last. */
    data class OpenNth(val number: Int) : EyesFreeCommand

    /** «назад». */
    data object Back : EyesFreeCommand

    /** «домой», «на главный экран»: only by these explicit words. */
    data object Home : EyesFreeCommand

    /** «что на фото», «что на картинке». */
    data object Photo : EyesFreeCommand

    companion object {
        fun parse(message: String): EyesFreeCommand? = EyesFreeParser.parse(message)
    }
}

internal object EyesFreeParser {
    /** «открой последний»: the last item of the list said ([EyesFreeCommand.OpenNth.number]). */
    const val LAST_ITEM = -1

    private const val L = "а-яa-z0-9"
    private const val B = "(?<![$L])"
    private const val E = "(?![$L])"

    private val FILLERS = Regex("^(?:(?:слушай|скажи|голос|(?:люцирион|лусирион|lucirion)(?:\\s+(?:войс|voice))?|ну|а|так|эй|пожалуйста|please|hey)[,\\s]+)+")
    private val TAIL = Regex("(?:[,\\s]+(?:пожалуйста|please))+$")

    /** The message lower-cased, «ё» as «е», without the edge punctuation and polite fillers. */
    fun normalize(message: String): String = plain(Spoken.core(message))

    private fun plain(message: String): String {
        var t = message.trim().lowercase().replace('ё', 'е')
        t = t.trim { it.isWhitespace() || it in ".,!?…;:\"«»" }
        t = FILLERS.replace(t, "")
        t = TAIL.replace(t, "")
        return t.replace(Regex("\\s+"), " ").trim()
    }

    private val DESCRIBE = Regex(
        "^(?:(?:что|чего|че|шо|чо)\\s+(?:(?:там|сейчас|тут|теперь|у\\s+меня|есть|написано|видно)\\s+)*на\\s+(?:экран[еи]?|икране)(?:\\s+(?:сейчас|написано|видно|есть))?" +
            "|что\\s+(?:ты\\s+)?(?:сейчас\\s+)?видишь|что\\s+(?:тут|здесь)\\s+за\\s+кнопки|какие\\s+(?:тут|здесь|есть|на\\s+экране)\\s+(?:есть\\s+)?кнопки(?:\\s+(?:тут|здесь|есть|на\\s+экране))?" +
            "|(?:опиши|расскажи|озвучь)(?:\\s+мне)?(?:\\s+что)?\\s+(?:на\\s+)?экран(?:е)?" +
            "|что\\s+(?:тут|здесь|видно)(?:\\s+на экране)?|что\\s+(?:(?:тут|здесь|там)\\s+)+(?:написано|есть|видно|показано|показывает|происходит|вылезло|появилось)|что\\s+(?:написано|показывает)(?:\\s+(?:тут|здесь|там))?" +
            "|что\\s+я\\s+вижу" +
            "|what(?:'s| is)\\s+on\\s+(?:the\\s+)?screen|describe\\s+(?:the\\s+)?screen)$",
    )
    private val WHERE = Regex(
        "^(?:где\\s+(?:это\\s+)?я(?:\\s+(?:сейчас|теперь|нахожусь|в\\s+телефоне|оказал(?:ся|ась)|на\\s+улице|есть))*|(?:какой\\s+(?:это|тут|здесь)|мой)\\s+адрес|что\\s+(?:(?:тут|здесь|там|у\\s+меня|сейчас)\\s+)*открыто|какое\\s+(?:сейчас\\s+)?приложение(?:\\s+открыто)?|where\\s+am\\s+i)$",
    )
    private val READ_ALL = Regex(
        "^(?:(?:про|за)?читай|прочти)\\s+(?:мне\\s+)?(?:все|весь\\s+экран|экран(?:\\s+целиком)?|все\\s+на\\s+экране|с\\s+начала|сначала|(?:мне\\s+)?вслух|все\\s+(?:что\\s+)?(?:тут\\s+|здесь\\s+|там\\s+)?(?:написано|есть|вслух)(?:\\s+на\\s+экране)?|(?:вслух\\s+)?все\\s+что\\s+(?:(?:тут|здесь|там|есть|написано)\\s+)*на\\s+экране(?:\\s+(?:написано|есть))?|(?:мне\\s+)?(?:вслух\\s+)?что\\s+(?:(?:тут|здесь|там|сейчас|у\\s+меня)\\s*)*(?:написано|открыто|есть|видно)?(?:\\s+на\\s+экране)?)$|^read\\s+(?:it\\s+)?all$",
    )
    private val READ_MORE = Regex(
        "^(?:(?:про|за)?читай|прочти)\\s+(?:дальше|еще|следующие|следующее)$|^(?:продолжи|продолжай)\\s+читать$|^read\\s+more$",
    )
    private val MORE_BARE = Regex("^(?:дальше|еще|продолжай|следующие|следующее|continue|next)$")
    private val SCROLL = Regex(
        "^(?:листай|листни|пролистай|пролистни|перелистни|полистай|крути|прокрути|прокрутить|листать|скролль|scroll)(?:\\s+(?:экран|страницу|список))?(?:\\s+(вниз|вверх|дальше|назад|обратно|наверх|ниже|выше|down|up))?$",
    )

    /** K93: «вниз», «вверх», «ниже» alone. */
    private val SCROLL_BARE = Regex("^(?:экран\\s+)?(вниз|вверх|ниже|выше|наверх)(?:\\s+(вниз|вверх))?$")
    private val NTH = Regex(
        "^(?:открой|прочитай|выбери|нажми|зайди\\s+в|open|tap)(?:\\s+на)?(?:\\s+(?:пункт|номер|элемент|строку|строчку|чат|сообщение)){0,2}\\s+(\\S+)(?:\\s+(?:пункт|элемент|чат|строку|строчку|сообщение|письмо|ссылку|результат|видео|сверху|по\\s+(?:счету|списку)|в\\s+списке|item)){0,2}$" +
            "|^(?:пункт|номер)\\s+(\\S+)$",
    )
    private val PRESS = Regex("^(?:нажми|тапни|кликни|ткни|коснись|жми|tap|press)(?:\\s+пожалуйста)?(?:\\s+(?:на|по|в|on))?(?:\\s+(?:кнопку|кнопке|button|ссылку|вкладку))?\\s+(.+)$")
    private val BACK = Regex("^(?:назад|вернись(?:\\s+(?:назад|обратно))?|верни(?:сь)?\\s+назад|обратно|верни\\s+(?:все\\s+)?(?:как\\s+было|обратно)|закрой(?:\\s+(?:это|его|ее|окно|страницу|вкладку|окошко|рекламу))?|(?:вернись|верни|перейди|иди)\\s+на\\s+(?:предыдущую|прошлую)\\s+страницу|(?:иди|идти)\\s+назад|уйди\\s+отсюда|выйди(?:\\s+(?:отсюда|из\\s+этого))?|шаг\\s+назад|go\\s+back|back)$")
    private val HOME = Regex("^(?:домой|домой\\s+на\\s+(?:главную|главный(?:\\s+экран)?)|сверни(?:\\s+(?:все|приложение|это|окно))?|закрой\\s+(?:это\\s+)?(?:приложение|программу)|(?:выйди|вернись|перейди)\\s+(?:домой|на\\s+(?:главный|рабочий)(?:\\s+(?:экран|стол))?|на\\s+главную)|на\\s+главную|иди\\s+домой|на\\s+главный\\s+экран|на\\s+рабочий\\s+стол|главный\\s+экран|go\\s+home|home\\s+screen)$")
    private val PHOTO = Regex(
        "^(?:что\\s+(?:на|это\\s+за)\\s+(?:этом\\s+|этой\\s+)?(?:фото|фотографии|фотке|картинке|изображении|снимке|картинка|фотография)" +
            "|опиши\\s+(?:это\\s+)?(?:фото|фотографию|картинку|изображение|снимок)" +
            "|what(?:'s| is)\\s+(?:in|on)\\s+(?:the|this)\\s+(?:photo|picture|image)|describe\\s+(?:the|this)\\s+(?:photo|picture|image))$",
    )

    private val ORDINALS = listOf(
        "перв" to 1, "втор" to 2, "трет" to 3, "четверт" to 4, "пят" to 5, "шест" to 6, "седьм" to 7, "восьм" to 8,
        "девят" to 9, "десят" to 10, "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5,
    )
    /** K93: «открой последний». */
    private val LAST = Regex("^последн(?:ий|юю|ее|яя|ем)$")

    /** The endings of an ordinal after its stem: «третий», «третью», «второй», «первую», «пятое» (not «вторник»). */
    private val ORDINAL_END = Regex("ий|ой|ый|ая|ую|ое|ья|ью|ье|ого|ей|ым")
    private val CARDINALS = mapOf(
        "один" to 1, "одну" to 1, "два" to 2, "две" to 2, "три" to 3, "четыре" to 4, "пять" to 5, "шесть" to 6,
        "семь" to 7, "восемь" to 8, "девять" to 9, "десять" to 10,
    )

    /** «третий», «3», «3-й», «третью», «три»: the number, or null when [word] is not one. */
    fun number(word: String): Int? {
        val w = word.trim().removeSuffix(".")
        if (LAST.matches(w)) return LAST_ITEM
        Regex("^(\\d{1,2})(?:-?(?:й|я|е|ю|ой|ий|ый|ую|st|nd|rd|th))?$").find(w)?.let { return it.groupValues[1].toInt().takeIf { n -> n in 1..99 } }
        CARDINALS[w]?.let { return it }
        // An ordinal: the stem and a short ending («третий», «третью», «пятый», «первое»).
        for ((stem, n) in ORDINALS) if (w == stem || w.startsWith(stem) && ORDINAL_END.matches(w.substring(stem.length))) return n
        return null
    }

    fun parse(message: String): EyesFreeCommand? {
        // K97: «мам, нажми …»: said to somebody else.
        if (Spoken.toOther(message)) return null
        val t = normalize(message)
        if (t.isEmpty() || t.length > 80) return null
        if (PHOTO.matches(t)) return EyesFreeCommand.Photo
        if (DESCRIBE.matches(t)) return EyesFreeCommand.Describe
        if (WHERE.matches(t)) return EyesFreeCommand.Where
        if (READ_ALL.matches(t)) return EyesFreeCommand.ReadAll
        if (READ_MORE.matches(t)) return EyesFreeCommand.ReadMore()
        if (MORE_BARE.matches(t)) return EyesFreeCommand.ReadMore(bare = true)
        SCROLL_BARE.matchEntire(t)?.let { return EyesFreeCommand.Scroll(down = it.groupValues[1] in setOf("вниз", "ниже")) }
        SCROLL.find(t)?.let { m ->
            val dir = m.groupValues[1]
            return EyesFreeCommand.Scroll(down = dir !in setOf("вверх", "назад", "обратно", "наверх", "выше", "up"))
        }
        if (BACK.matches(t)) return EyesFreeCommand.Back
        if (HOME.matches(t)) return EyesFreeCommand.Home
        NTH.find(t)?.let { m ->
            val word = m.groupValues[1].ifEmpty { m.groupValues[2] }
            // «прочитай последнее сообщение» is about the messages, not the list on the screen.
            if (t.startsWith("прочитай") && ("сообщени" in t || "письм" in t || !t.contains(Regex("пункт|элемент|строк")))) return@let
            number(word)?.let { return EyesFreeCommand.OpenNth(it) }
        }
        // K93: only the start is cleaned here: the end is the button's own words.
        PRESS.find(TAIL.replace(plain(Spoken.lead(message)), ""))?.let { m ->
            val label = m.groupValues[1].trim().trim('"', '«', '»', '\'')
            // «нажми и …», a send or a payment in the words: a second action or a risky one stays with the model.
            if (label.isEmpty() || SECOND.containsMatchIn(label)) return null
            return EyesFreeCommand.Press(label)
        }
        return null
    }

    /** A second action after the label («нажми поиск и напиши …»): not one press. */
    private val SECOND = Regex("$B(?:и|а|потом|затем|and|then)$E\\s+\\S+")
}

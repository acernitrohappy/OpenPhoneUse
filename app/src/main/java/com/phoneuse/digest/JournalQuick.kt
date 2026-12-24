package com.phoneuse.digest

import com.phoneuse.agent.QuickParser
import com.phoneuse.agent.intent.Spoken
import com.phoneuse.agent.skills.KinNames
import com.phoneuse.agent.skills.SkillMatch
import java.time.ZonedDateTime

/**
 * GOLOS K57: the journal's quick questions, answered without the model and without the screen: «кто мне написал
 * сегодня», «что в вотсапе», «что в телеграме», «сколько сообщений сегодня». Only the whole message counts (as
 * QuickIntent's phrases): a longer request («…и ответь Ивану») goes to the model. Kept apart from QuickIntent and
 * QuickPath (K56 works there); the runner asks once, before the model ([JournalQuickRun.reply]).
 */
object JournalQuick {
    enum class Kind {
        WHO, APP, COUNT,

        /** GOLOS K93: «что пишет мама», «прочитай сообщения от Маши»: that person's messages ([Ask.who]). */
        FROM,

        /** GOLOS K93: «прочитай уведомления»: the notifications in the shade ([NoticesQuick]). */
        NOTICES,
    }

    /** [app]: a [JournalApps.FILTERS] key, or null for every app. [who]: a person's name as said ([Kind.FROM]). */
    data class Ask(val kind: Kind, val app: String? = null, val who: String? = null)

    private const val WHATSAPP = "ватсап[а-я]*|вацап[а-я]*|вотсап[а-я]*|вотсапп[а-я]*|ватсапп[а-я]*|whatsapp|what's\\s+app|watsap"
    private const val TELEGRAM = "телеграм[а-я]*|телеграмм[а-я]*|телег[аеиу]|тг|telegram"
    private const val VIBER = "вайбер[а-я]*|viber"
    private const val SIGNAL = "сигнал[а-я]*|signal"
    private const val SMS = "смс(?:ки|ках|ок)?|эсэмэс(?:ки|ках|ок)?|sms|texts"
    private const val MAIL = "почт[а-я]*|gmail|джимейл[а-я]*|гмейл[а-я]*|mail|e-?mail"
    private const val APP = "$WHATSAPP|$TELEGRAM|$VIBER|$SIGNAL|$SMS|$MAIL"
    private const val TODAY = "(?:\\s+(?:сегодня|за\\s+сегодня|за\\s+день|today))?"
    private const val IN_APP = "(?:\\s+(?:в|во|из|на|по|in|on|from)\\s+(?:$APP))?"

    private fun re(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private val WHO = re(
        "^(?:а\\s+)?(?:мне\\s+)?(?:кто|кто-нибудь|кто-то)\\s+(?:там\\s+)?(?:мне\\s+)?(?:сегодня\\s+)?(?:написал[аи]?|писал[аи]?|пишет|звонил[аи]?\\s+и\\s+писал[аи]?)(?:\\s+мне)?$TODAY$IN_APP$TODAY$|" +
            "^от\\s+кого\\s+(?:(?:мне|там|это|новое|новые|пришло|пришли)\\s+)*(?:сообщени[а-я]*|смс|письмо)(?:\\s+(?:пришло|пришли|это|мне))*$TODAY$|" +
            "^who\\s+(?:has\\s+)?(?:texted|wrote|written|messaged)(?:\\s+(?:to\\s+)?me)?$TODAY$IN_APP$TODAY$",
    )

    private val IN = re(
        "^(?:а\\s+)?что\\s+(?:там\\s+|нового\\s+|пришло\\s+|у\\s+меня\\s+|мне\\s+)?(?:пишут\\s+|написали\\s+|нового\\s+)?(?:в|во|на|по)\\s+(?:$APP)(?:\\s+(?:нового|пишут|пришло|есть))?$TODAY$|" +
            "^(?:what's|what\\s+is)\\s+(?:new\\s+)?(?:in|on)\\s+(?:$APP)$TODAY$",
    )

    private val COUNT = re(
        "^сколько\\s+(?:у\\s+меня\\s+)?(?:сегодня\\s+)?(?:новых\\s+|всего\\s+)?(?:сообщений|смс|писем)(?:\\s+(?:у\\s+меня|мне))?(?:\\s+пришло)?$TODAY$IN_APP$TODAY(?:\\s+пришло)?$|" +
            "^how\\s+many\\s+(?:new\\s+)?messages(?:\\s+(?:did\\s+i\\s+get|do\\s+i\\s+have))?$TODAY$IN_APP$TODAY$",
    )

    private const val NAME = "([а-яa-z][а-яa-z'-]*(?:\\s+[а-яa-z][а-яa-z'-]*){0,2}?)"

    /** K93: «сообщения от мамы», «что пишет мама»: whose messages. */
    private val FROM = listOf(
        re(
            "^(?:(?:прочитай|прочти|зачитай|почитай|читай|озвучь|покажи|есть(?:\\s+ли)?|какие)\\s+)?(?:мне\\s+)?(?:последн[а-я]*\\s+|нов[а-я]*\\s+|все\\s+)*" +
                "(?:сообщени[а-я]*|смс|письм[оа]|что-нибудь)\\s+от\\s+$NAME$TODAY$",
        ),
        re("^что\\s+(?:там\\s+)?(?:мне\\s+)?(?:сегодня\\s+)?(?:пишет|написал[а]?|прислал[а]?|пишут|написали)\\s+(?:мне\\s+)?$NAME$TODAY$"),
        re("^что\\s+(?:там\\s+)?$NAME\\s+(?:мне\\s+)?(?:пишет|написал[а]?|прислал[а]?)$TODAY$"),
        re("^(?:прочитай|прочти)\\s+что\\s+(?:мне\\s+)?(?:пишет|написал[а]?|прислал[а]?)\\s+(?:мне\\s+)?$NAME$TODAY$"),
    )
    private val NOT_NAMES = re("(?<![а-яa-z])(?:в|во|на|из|по|от|и|или|мне|там|кто|что|нового|новое|сегодня|вчера|ты|он|она|они|не|прочти|прочитай|зачитай|вслух|$APP)(?![а-яa-z])")

    private val NOTICES = re(
        "^(?:что|кто|чего)\\s+(?:(?:там|это|он|она|телефон|у\\s+меня|мне)\\s+)*(?:пиликал[аои]?|пиликнул[аои]?|звякнул[аои]?|звенел[аои]?|прилетел[аои]?|пищал[аои]?|пикнул[аои]?|пришло\\s+на\\s+телефон|пришло\\s+в\\s+телефон)(?:\\s+(?:там|телефон|на\\s+телефон[е]?))*$|" +
            "^(?:есть|появилось)\\s+(?:(?:что|что-то|что-нибудь|чего)\\s+)?нов(?:ого|ое|енького)$|" +
        "^(?:(?:прочитай|прочти|зачитай|почитай|читай|озвучь|покажи|какие|есть(?:\\s+ли)?|что\\s+(?:там\\s+)?(?:в|за))\\s+)?(?:мне\\s+)?(?:(?:у\\s+меня|там|есть|все|мои|последние|новые)\\s+)*" +
            "уведомлени(?:я|ях|й)(?:\\s+(?:у\\s+меня|есть|пришли|там))*$|^(?:read\\s+)?(?:my\\s+)?notifications$",
    )

    /** The question [text] asks of the journal, or null for anything else. */
    fun parse(text: String): Ask? {
        val t = Spoken.core(text).lowercase().replace('ё', 'е').trimEnd('?', '!', '.', ',', '…', ' ').replace(Regex("\\s+"), " ")
        if (t.isEmpty() || t.length > MAX_LENGTH) return null
        if (NOTICES.matches(t)) return Ask(Kind.NOTICES)
        FROM.firstNotNullOfOrNull { it.matchEntire(t) }?.groupValues?.get(1)?.trim()?.let { who ->
            return if (NOT_NAMES.containsMatchIn(who) || who.split(' ').any(Spoken::past)) null else Ask(Kind.FROM, who = who)
        }
        val kind = when {
            COUNT.matches(t) -> Kind.COUNT
            WHO.matches(t) -> Kind.WHO
            IN.matches(t) -> Kind.APP
            else -> return null
        }
        return Ask(kind, app(t))
    }

    private fun app(t: String): String? = when {
        re("(?<![а-яa-z])(?:$WHATSAPP)(?![а-яa-z])").containsMatchIn(t) -> "whatsapp"
        re("(?<![а-яa-z])(?:$TELEGRAM)(?![а-яa-z])").containsMatchIn(t) -> "telegram"
        re("(?<![а-яa-z])(?:$VIBER)(?![а-яa-z])").containsMatchIn(t) -> "viber"
        re("(?<![а-яa-z])(?:$SIGNAL)(?![а-яa-z])").containsMatchIn(t) -> "signal"
        re("(?<![а-яa-z])(?:$SMS)(?![а-яa-z])").containsMatchIn(t) -> "sms"
        re("(?<![а-яa-z])(?:$MAIL|писем)(?![а-яa-z])").containsMatchIn(t) -> "mail"
        else -> null
    }

    /**
     * The answer to [ask] from [source] for today (midnight to now): about one message per chat is opened, so it comes
     * in well under the 2 seconds K57 asks.
     */
    suspend fun answer(ask: Ask, source: JournalSource, now: ZonedDateTime): String {
        val window = DailyDigest.window("today", now)
        val heads = source.heads(window.from, window.to).filter { JournalApps.matches(ask.app, it.packageName) }
        if (ask.kind == Kind.FROM) {
            val who = ask.who.orEmpty()
            val opened = source.open(MessagesToday.toOpen(heads, perChat = QUICK_OPEN, budget = QUICK_OPEN, from = who))
            val own = opened.filter { m -> !m.fromOwner && isFrom(who, m.from.ifBlank { m.chat }) || !m.group && isFrom(who, m.chat) && !m.fromOwner }
            return MessagesToday.speakFrom(who, own.sortedBy { it.at }, now, source.accessEnabled())
        }
        val opened = if (ask.kind == Kind.COUNT) emptyList() else source.open(MessagesToday.toOpen(heads, perChat = 1, budget = QUICK_OPEN))
        return MessagesToday.speak(ask, MessagesToday.build(heads, opened, lastPerChat = 1), now, source.accessEnabled())
    }

    /** Whether [name] (a sender in the journal) is the person said as [who], in any case («от Маши», «Ивана», «мамы»). */
    fun isFrom(who: String, name: String): Boolean =
        (QuickParser.nameForms(who) + genitive(who) + KinNames.alternates(who)).distinct().any { SkillMatch.words(it, listOf(name)) >= NAME_FIT }

    /** «от Ивана» → «Иван», «от Маши» → «Маша», «от Сергея» → «Сергей». */
    private fun genitive(who: String): List<String> {
        val forms = who.split(' ').map { w ->
            val stem = w.dropLast(1)
            when {
                w.length < 3 -> listOf(w)
                w.endsWith("ы") -> listOf(stem + "а")
                w.endsWith("и") -> listOf(stem + "а", stem + "я", stem + "ь")
                w.endsWith("а") -> listOf(stem, w)
                w.endsWith("я") -> listOf(stem + "й", stem + "ь", w)
                else -> listOf(w)
            }
        }
        return (0 until forms.maxOf { it.size }).map { k -> forms.joinToString(" ") { it.getOrElse(k) { _ -> it.first() } } }
    }

    private const val NAME_FIT = 40
    private const val MAX_LENGTH = 80
    const val QUICK_OPEN = 40
}

/** What messages_today and the quick answers read; Android's is [AndroidJournalSource]. */
interface JournalSource {
    fun accessEnabled(): Boolean

    /** The journal's rows of [from, to) without their text, newest first. */
    suspend fun heads(from: Long, to: Long): List<MessageHead>

    /** The messages [ids], opened. */
    suspend fun open(ids: Collection<String>): List<JournalMessage>

    /** The counts per app of the days from [since] on. */
    suspend fun stats(since: Long): List<AppDayStats>
}

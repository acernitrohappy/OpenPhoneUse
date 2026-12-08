package com.phoneuse.digest

import java.time.ZonedDateTime

/**
 * GOLOS K57: the journal's quick questions, answered without the model and without the screen: «кто мне написал
 * сегодня», «что в вотсапе», «что в телеграме», «сколько сообщений сегодня». Only the whole message counts (as
 * QuickIntent's phrases): a longer request («…и ответь Ивану») goes to the model. Kept apart from QuickIntent and
 * QuickPath (K56 works there); the runner asks once, before the model ([JournalQuickRun.reply]).
 */
object JournalQuick {
    enum class Kind { WHO, APP, COUNT }

    /** [app]: a [JournalApps.FILTERS] key, or null for every app. */
    data class Ask(val kind: Kind, val app: String? = null)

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
        "^(?:а\\s+)?кто\\s+(?:мне\\s+)?(?:сегодня\\s+)?(?:написал[аи]?|писал[аи]?|пишет|звонил[аи]?\\s+и\\s+писал[аи]?)(?:\\s+мне)?$TODAY$IN_APP$TODAY$|" +
            "^who\\s+(?:has\\s+)?(?:texted|wrote|written|messaged)(?:\\s+(?:to\\s+)?me)?$TODAY$IN_APP$TODAY$",
    )

    private val IN = re(
        "^(?:а\\s+)?что\\s+(?:там\\s+|нового\\s+|пришло\\s+|у\\s+меня\\s+|мне\\s+)?(?:пишут\\s+|написали\\s+|нового\\s+)?(?:в|во|на|по)\\s+(?:$APP)$TODAY$|" +
            "^(?:what's|what\\s+is)\\s+(?:new\\s+)?(?:in|on)\\s+(?:$APP)$TODAY$",
    )

    private val COUNT = re(
        "^сколько\\s+(?:у\\s+меня\\s+)?(?:сегодня\\s+)?(?:новых\\s+|всего\\s+)?(?:сообщений|смс|писем)(?:\\s+(?:у\\s+меня|мне))?(?:\\s+пришло)?$TODAY$IN_APP$TODAY(?:\\s+пришло)?$|" +
            "^how\\s+many\\s+(?:new\\s+)?messages(?:\\s+(?:did\\s+i\\s+get|do\\s+i\\s+have))?$TODAY$IN_APP$TODAY$",
    )

    /** The question [text] asks of the journal, or null for anything else. */
    fun parse(text: String): Ask? {
        val t = text.trim().lowercase().replace('ё', 'е').trimEnd('?', '!', '.', ',', '…', ' ').replace(Regex("\\s+"), " ")
        if (t.isEmpty() || t.length > MAX_LENGTH) return null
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
        val opened = if (ask.kind == Kind.COUNT) emptyList() else source.open(MessagesToday.toOpen(heads, perChat = 1, budget = QUICK_OPEN))
        return MessagesToday.speak(ask, MessagesToday.build(heads, opened, lastPerChat = 1), now, source.accessEnabled())
    }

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

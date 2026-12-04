package com.phoneuse.phone

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import com.phoneuse.risk.BankAppPolicy

/*
 * GOLOS K38: new messages from WhatsApp, Telegram, Gmail and the SMS apps, read from the notifications in the shade
 * (no screen, no app opened), and the reply through a notification's own reply action (RemoteInput). This file is
 * the pure part, run in JVM tests on fixtures; AndroidMessengerSource reads Android's notifications into it.
 */

/** One message of a notification; [from] is null for the owner's own (MessagingStyle shows sent replies so). */
data class NoticeMessage(val from: String?, val text: String?, val at: Long)

/**
 * A notification of a messenger, SMS or mail app in the shade, taken out of Android's types. [messages] are a
 * MessagingStyle notification's messages; empty for a plain one (mail, some SMS apps), whose [title] (the sender)
 * and [text] are the message. [canReply] is whether it carries a reply action that takes free text ([ReplyActions]).
 */
data class MessengerNotice(
    val key: String,
    val packageName: String,
    val title: String,
    val text: String,
    val postedAt: Long,
    val conversationTitle: String? = null,
    val group: Boolean = false,
    val messages: List<NoticeMessage> = emptyList(),
    val canReply: Boolean = false,
    /** A group summary ("3 new messages in 2 chats"): it repeats its children and is never read. */
    val summary: Boolean = false,
    /** VISIBILITY_SECRET: the app asked for its content to stay hidden; never read. */
    val secret: Boolean = false,
    /** Ongoing or a foreground service (a call, a sync, a voice note being sent): not a message. */
    val ongoing: Boolean = false,
)

/** The apps whose messages read_messages reads; nothing else is looked at. */
object MessengerApps {
    enum class Kind { MESSENGER, SMS, MAIL }

    class App(val name: String, val kind: Kind)

    val KNOWN: Map<String, App> = mapOf(
        "com.whatsapp" to App("WhatsApp", Kind.MESSENGER),
        "com.whatsapp.w4b" to App("WhatsApp Business", Kind.MESSENGER),
        "org.telegram.messenger" to App("Telegram", Kind.MESSENGER),
        "org.telegram.messenger.web" to App("Telegram", Kind.MESSENGER),
        "org.telegram.messenger.beta" to App("Telegram Beta", Kind.MESSENGER),
        "org.telegram.plus" to App("Plus Messenger", Kind.MESSENGER),
        "org.thunderdog.challegram" to App("Telegram X", Kind.MESSENGER),
        "tw.nekomimi.nekogram" to App("Nekogram", Kind.MESSENGER),
        "com.google.android.gm" to App("Gmail", Kind.MAIL),
        "com.google.android.apps.messaging" to App("SMS", Kind.SMS),
        "com.samsung.android.messaging" to App("SMS", Kind.SMS),
        "com.android.mms" to App("SMS", Kind.SMS),
        "com.android.messaging" to App("SMS", Kind.SMS),
    )

    /**
     * Debug e2e only (the agent e2e's test messenger in app/src/debug): package -> name. Nothing in main sets it, and
     * a release build does not even read it ([app] checks BuildConfig.DEBUG first).
     */
    @Volatile var testApps: Map<String, String> = emptyMap()

    /** The test messenger's notification channel: of a [testApps] package only this channel is read (debug e2e). */
    @Volatile var testChannel: String? = null

    fun app(packageName: String): App? =
        KNOWN[packageName] ?: if (com.phoneuse.BuildConfig.DEBUG) testApps[packageName]?.let { App(it, Kind.MESSENGER) } else null

    /** The read_messages filter: "whatsapp", "telegram", "mail", "sms" or null/"all". */
    fun matches(filter: String?, packageName: String): Boolean {
        val app = app(packageName) ?: return false
        return when (filter?.trim()?.lowercase()) {
            null, "", "all" -> true
            "whatsapp" -> packageName.startsWith("com.whatsapp") || packageName in testApps
            "telegram" -> (app.kind == Kind.MESSENGER && !packageName.startsWith("com.whatsapp")) || packageName in testApps
            "mail" -> app.kind == Kind.MAIL
            "sms" -> app.kind == Kind.SMS
            else -> true
        }
    }

    val FILTERS = listOf("all", "whatsapp", "telegram", "mail", "sms")
}

/** A notification action as the reply needs to judge it. */
data class ReplyActionInfo(
    /** Notification.Action.SEMANTIC_ACTION_REPLY. */
    val semanticReply: Boolean,
    /** It has a RemoteInput that takes free text (not only fixed choices). */
    val freeFormInput: Boolean,
    /**
     * Its PendingIntent can be filled in. An immutable one would drop the typed text: the app would get the tap with no
     * reply in it, and "sent" would be false.
     */
    val mutable: Boolean,
    /** A contextual (system smart) action, not the app's own. */
    val contextual: Boolean = false,
)

object ReplyActions {
    /** The index of the action a reply goes through: the app's own free-text reply, the semantic one first; or null. */
    fun pick(actions: List<ReplyActionInfo>): Int? {
        val usable = actions.withIndex().filter { (_, a) -> a.freeFormInput && a.mutable && !a.contextual }
        return (usable.firstOrNull { it.value.semanticReply } ?: usable.firstOrNull())?.index
    }
}

/** One line of a chat as read out: [from] is the sender in a group, null in a 1:1 chat. */
data class ChatLine(val from: String?, val text: String, val at: Long)

/**
 * The new messages of one sender (or one group) in one app. [keys] are its notifications, newest first; [replyKey]
 * is the newest of them that has a reply action, or null. A [bank] chat is a bank or payment sender: its content is
 * never read and it cannot be answered here.
 */
data class MessengerChat(
    val packageName: String,
    val app: String,
    val kind: MessengerApps.Kind,
    val who: String,
    val group: Boolean,
    val lines: List<ChatLine>,
    val lastAt: Long,
    val keys: List<String>,
    val replyKey: String?,
    val bank: Boolean,
)

object MessengerReader {
    /** Lines kept per chat (the newest). */
    const val MAX_LINES = 10

    /** Characters kept per line. */
    const val MAX_LINE_CHARS = 500

    /** Characters of a name. */
    const val MAX_NAME_CHARS = 60

    /**
     * The chats in [notices], newest first: only the [MessengerApps] (and [filter]), never summaries, secret or ongoing
     * notifications; one chat per app and sender (a group: per app and group name); the owner's own messages and
     * attachments' missing text are left out ([ChatLine]s carry only text the app put in the notification). One-time
     * codes are masked. A chat whose app or sender reads as a bank ([BankAppPolicy]) keeps no lines.
     */
    fun chats(notices: List<MessengerNotice>, filter: String? = null): List<MessengerChat> {
        val wanted = notices.filter { n ->
            MessengerApps.matches(filter, n.packageName) && !n.summary && !n.secret && !n.ongoing
        }
        val byChat = LinkedHashMap<Triple<String, String, Boolean>, MutableList<MessengerNotice>>()
        for (n in wanted.sortedByDescending { it.postedAt }) {
            val who = who(n)
            if (who.isBlank()) continue
            byChat.getOrPut(Triple(n.packageName, who, isGroup(n))) { ArrayList() } += n
        }
        val out = ArrayList<MessengerChat>()
        for ((id, list) in byChat) {
            val (pkg, who, group) = id
            val app = MessengerApps.app(pkg) ?: continue
            val bank = BankAppPolicy.isBlocked(pkg, null) || BankAppPolicy.isBlocked(null, who) ||
                list.any { n -> n.messages.any { m -> m.from != null && BankAppPolicy.isBlocked(null, m.from) } }
            val lines = if (bank) emptyList() else lines(list, group)
            if (!bank && lines.isEmpty()) continue
            out += MessengerChat(
                packageName = pkg,
                app = app.name,
                kind = app.kind,
                who = who.take(MAX_NAME_CHARS),
                group = group,
                lines = lines,
                lastAt = list.maxOf { n -> maxOf(n.postedAt, n.messages.maxOfOrNull { it.at } ?: 0L) },
                keys = list.map { it.key },
                replyKey = list.firstOrNull { it.canReply }?.key,
                bank = bank,
            )
        }
        return out.sortedByDescending { it.lastAt }
    }

    private fun isGroup(n: MessengerNotice): Boolean = n.group

    /** The chat's name: the group's, else the sender of the last incoming message, else the title (mail, SMS). */
    fun who(n: MessengerNotice): String {
        if (n.group) return (n.conversationTitle ?: n.title).trim()
        val sender = n.messages.lastOrNull { it.from != null }?.from?.trim()
        return (sender?.takeIf { it.isNotEmpty() } ?: n.conversationTitle?.takeIf { it.isNotBlank() } ?: n.title).trim()
    }

    private fun lines(list: List<MessengerNotice>, group: Boolean): List<ChatLine> {
        val seen = HashSet<Triple<String?, String, Long>>()
        val all = ArrayList<ChatLine>()
        for (n in list) {
            val raw = if (n.messages.isNotEmpty()) {
                n.messages.filter { it.from != null }.map { m -> ChatLine(if (group) m.from?.trim()?.take(MAX_NAME_CHARS) else null, text(m.text), m.at.takeIf { it > 0 } ?: n.postedAt) }
            } else {
                listOf(ChatLine(null, text(n.text.ifBlank { null }), n.postedAt))
            }
            for (l in raw) if (seen.add(Triple(l.from, l.text, l.at))) all += l
        }
        // A media message keeps its place only as "[attachment]"; lines with nothing in them are gone already.
        return all.sortedBy { it.at }.takeLast(MAX_LINES).map { l ->
            val masked = SmsParsers.maskCodes(l.text, l.text)
            l.copy(text = if (masked.length > MAX_LINE_CHARS) masked.take(MAX_LINE_CHARS) + "…" else masked)
        }
    }

    private fun text(t: String?): String = t?.trim()?.takeIf { it.isNotEmpty() } ?: attachment()

    fun attachment(): String = tr("[attachment]", "[첨부]")

    /** "2 messages", "2 сообщения", "메시지 2개" in the app language. */
    fun count(n: Int, kind: MessengerApps.Kind): String = when (Lang.current) {
        AppLanguage.RUSSIAN -> "$n " + if (kind == MessengerApps.Kind.MAIL) ru(n, "письмо", "письма", "писем") else ru(n, "сообщение", "сообщения", "сообщений")
        AppLanguage.KOREAN -> if (kind == MessengerApps.Kind.MAIL) "메일 ${n}통" else "메시지 ${n}개"
        AppLanguage.ENGLISH -> if (kind == MessengerApps.Kind.MAIL) (if (n == 1) "1 email" else "$n emails") else (if (n == 1) "1 message" else "$n messages")
    }

    /** Russian plural: 1 сообщение, 2 сообщения, 5 сообщений, 21 сообщение. */
    fun ru(n: Int, one: String, few: String, many: String): String {
        val m100 = n % 100
        val m10 = n % 10
        return when {
            m100 in 11..14 -> many
            m10 == 1 -> one
            m10 in 2..4 -> few
            else -> many
        }
    }

    /**
     * What is read out for [chat] ([named]: with the sender's name and the texts, the local model): "WhatsApp: Иван
     * Тестов — 2 сообщения: «Привет»; «Ты где?»." Without [named] only the app and the count are said.
     */
    fun speak(chat: MessengerChat, named: Boolean): String {
        val count = count(chat.lines.size, chat.kind)
        if (!named) return "${chat.app}: $count."
        val name = if (chat.group) tr("group «${chat.who}»", "그룹 «${chat.who}»") else chat.who
        val texts = chat.lines.joinToString("; ") { l -> if (l.from != null) "${l.from}: «${l.text}»" else "«${l.text}»" }
        return "${chat.app}: $name — $count: $texts."
    }
}

/** The confirmation card of a reply (ui/chat/ConfirmCopy reads it back; the voice reads it out). */
object MessengerReply {
    /** A private-use marker, then the label in the app language (as SmsTool's "Send text → "). */
    const val MARK = ''

    val CONFIRM_PREFIX: String get() = "$MARK" + tr("Reply → ", "답장 → ")

    /** "Reply → Иван Тестов", then the app, then the whole text. */
    fun confirmSummary(who: String, app: String, text: String): String = "$CONFIRM_PREFIX$who\n$app\n$text"

    /** (who, app, text) of a [confirmSummary], or null for any other summary. */
    fun parse(summary: String): Triple<String, String, String>? {
        if (summary.firstOrNull() != MARK) return null
        val rest = summary.drop(1).substringAfter("→ ", summary.drop(1))
        val who = rest.substringBefore('\n').trim()
        val afterWho = rest.substringAfter('\n', "")
        val app = afterWho.substringBefore('\n').trim()
        val text = afterWho.substringAfter('\n', "")
        return Triple(who, app, text)
    }
}

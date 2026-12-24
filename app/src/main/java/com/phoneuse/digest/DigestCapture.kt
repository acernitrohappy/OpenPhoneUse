package com.phoneuse.digest

import com.phoneuse.phone.SmsParsers
import com.phoneuse.risk.BankAppPolicy
import java.security.MessageDigest

/**
 * One posted notification as the digest journal reads it, already taken out of Android's types (see
 * [AndroidNotice]) so the rules below run in JVM tests. [messages] are a MessagingStyle notification's messages;
 * empty for a plain one (e-mail, some SMS apps), whose [title] and [text] are then the message.
 */
data class IncomingNotice(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val category: String?,
    val title: String,
    val text: String,
    val postedAt: Long,
    /** MessagingStyle's conversation title (a group's name); null for a plain notification or a 1:1 chat. */
    val conversationTitle: String? = null,
    val group: Boolean = false,
    val messages: List<Message> = emptyList(),
    /**
     * K57: InboxStyle's lines (Notification.EXTRA_TEXT_LINES) of a notification without MessagingStyle: each line one
     * message («Иван: привет» or the line alone, from [title]). Empty when the notification has none.
     */
    val lines: List<String> = emptyList(),
) {
    /** [from] is null for the owner's own message (MessagingStyle shows sent replies with no sender). */
    data class Message(val from: String?, val text: String, val at: Long)
}

/** One message in the journal. [chatId] and [id] are hashes; [chat], [from] and [text] are stored sealed. */
data class JournalMessage(
    val id: String,
    val chatId: String,
    val packageName: String,
    val appLabel: String,
    val chat: String,
    val from: String,
    val text: String,
    val at: Long,
    val group: Boolean,
    val fromOwner: Boolean,
    /** K57: a Telegram channel's post (the channel writes, nobody to answer); see [DigestCapture.isChannel]. */
    val channel: Boolean = false,
)

/**
 * K57: what one notice gave the journal: its [messages] to keep, and how many of its messages were dropped as a
 * one-time code or password ([otp]) or as a bank or card notice ([bank]). Counted for the self-check (S7), never stored.
 */
data class Capture(val messages: List<JournalMessage>, val otp: Int = 0, val bank: Int = 0)

/**
 * Which notifications go into the journal and how they become messages. Only messengers and e-mail are kept;
 * one-time codes are dropped (not stored at all), and any code left in a kept text is masked.
 */
object DigestCapture {
    /** Messengers, SMS and e-mail apps whose notifications are kept even without a message category. */
    val CONVERSATION_APPS: Set<String> = setOf(
        // Messengers
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.plus",
        "org.thunderdog.challegram", "com.viber.voip", "org.thoughtcrime.securesms", "com.facebook.orca",
        "com.instagram.android", "jp.naver.line.android", "com.kakao.talk", "com.tencent.mm", "com.discord",
        "com.Slack", "com.microsoft.teams", "com.skype.raider", "com.vkontakte.android", "ru.oneme.app", "im.vector.app",
        "com.wire", "ch.threema.app", "com.imo.android.imoim",
        // SMS
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging", "com.textra",
        // E-mail
        "com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider", "com.yahoo.mobile.client.android.mail",
        "ch.protonmail.android", "com.readdle.spark", "ru.mail.mailapp", "ru.yandex.mail", "com.fsck.k9", "net.thunderbird.android",
    )

    /** Notification.CATEGORY_MESSAGE and CATEGORY_EMAIL. */
    private val CONVERSATION_CATEGORIES = setOf("msg", "email")

    /** "Ivan (3 messages)" / "Группа (2 сообщения)": the count an app adds to a chat's title. */
    private val TITLE_COUNT = Regex("""\s*[(（]\d+\s*\p{L}*[)）]\s*$""")

    // SmsParsers.isVerification knows Korean and English; these add Russian and Spanish words.
    private val CODE_WORDS = Regex("(?iu)(?<!\\p{L})(код\\p{L}*|парол\\p{L}*|подтвержд\\p{L}*|c[oó]digo\\p{L}*|verificaci[oó]n|clave|otp|verification|passcode)(?!\\p{L})")
    private val CODE_DIGITS = Regex("""(?<![\d,])\d{4,8}(?![\d,])""")

    fun isConversation(n: IncomingNotice): Boolean =
        n.packageName in CONVERSATION_APPS || n.category in CONVERSATION_CATEGORIES || n.messages.isNotEmpty()

    /** True for a one-time code message: a code word and a 4–8 digit number. Such messages are never stored. */
    fun isCode(context: String): Boolean =
        CODE_DIGITS.containsMatchIn(context) && (SmsParsers.isVerification(context) || CODE_WORDS.containsMatchIn(context))

    /** Hides any 4–8 digit code in [text] when [context] reads as a code message (kept as a second safety net). */
    fun mask(text: String, context: String): String {
        val masked = SmsParsers.maskCodes(text, context)
        return if (CODE_WORDS.containsMatchIn(context)) CODE_DIGITS.replace(masked) { "●".repeat(it.value.length) } else masked
    }

    fun cleanTitle(title: String): String = TITLE_COUNT.replace(title.trim(), "").trim()

    /** The messages of [n] to keep; empty for a notification that is not a conversation or holds only codes. */
    fun messages(n: IncomingNotice): List<JournalMessage> = capture(n).messages

    /**
     * K57: [n] as journal rows, one per message, with the drops counted. A bank, card or wallet app's notification
     * ([com.phoneuse.risk.BankAppPolicy]) is dropped whole; in any other app a message that reads as a one-time code,
     * a password or a bank notice ([isCode], [isPassword], [isMoneyNotice]) is dropped on its own.
     */
    fun capture(n: IncomingNotice): Capture {
        if (!isConversation(n)) return Capture(emptyList())
        val chat = cleanTitle(n.conversationTitle?.takeIf { it.isNotBlank() } ?: n.title).take(MAX_NAME)
        if (chat.isEmpty() && n.messages.isEmpty() && n.text.isBlank()) return Capture(emptyList())
        val chatId = hash(n.packageName, if (n.group) "g" else "p", chat.lowercase())
        // The id of a message seen again: MessagingStyle has the message's own time; a plain notification and its
        // lines are keyed by the notification (its post time changes when the app posts it again).
        val styled = n.messages.isNotEmpty()
        val raw: List<Triple<String?, String, Long>> = when {
            styled -> n.messages.map { Triple(it.from, it.text, it.at) }
            n.lines.size > 1 -> n.lines.map { line -> lineMessage(line, cleanTitle(n.title), n.postedAt) }
            else -> listOf(Triple(cleanTitle(n.title), n.text, n.postedAt))
        }
        if (BankAppPolicy.isBlocked(n.packageName, n.appLabel)) return Capture(emptyList(), bank = raw.count { it.second.isNotBlank() })
        val channel = isChannel(n, chat)
        var otp = 0
        var bank = 0
        val kept = raw.mapNotNull { (from, body, at) ->
            val text = body.trim()
            if (text.isEmpty()) return@mapNotNull null
            val context = n.title + "\n" + text
            if (isCode(context) || isPassword(text)) {
                otp++
                return@mapNotNull null
            }
            if (isMoneyNotice(text)) {
                bank++
                return@mapNotNull null
            }
            val owner = from == null
            val sender = (from?.let(::cleanTitle) ?: "").take(MAX_NAME)
            val id = if (styled) hash(chatId, sender, at.toString(), text) else hash(chatId, "key", n.key, sender, text)
            JournalMessage(
                id = id,
                chatId = chatId,
                packageName = n.packageName,
                appLabel = n.appLabel.take(MAX_NAME),
                chat = chat.ifEmpty { sender },
                from = sender,
                text = mask(text, context).take(MAX_TEXT),
                at = at,
                group = n.group,
                fromOwner = owner,
                channel = channel,
            )
        }.distinctBy { it.id }
        return Capture(kept, otp, bank)
    }

    /** «Иван: привет» → (Иван, привет); a line with no name is [title]'s. */
    private fun lineMessage(line: String, title: String, at: Long): Triple<String?, String, Long> {
        val m = LINE_SENDER.matchEntire(line.trim())
        return if (m != null) Triple(m.groupValues[1].trim(), m.groupValues[2].trim(), at) else Triple(title, line.trim(), at)
    }

    private val LINE_SENDER = Regex("""^([^:\n]{1,60}):\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)

    /** Telegram and its forks. */
    val TELEGRAM_APPS: Set<String> = setOf("org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.plus", "org.thunderdog.challegram")

    /**
     * K57: a Telegram channel's post. A heuristic: Telegram shows a channel as a conversation whose only author is the
     * channel itself (each message's sender is the chat's name). A group where only a member named as the group writes
     * would read as a channel too; nothing else is known from a notification.
     */
    fun isChannel(n: IncomingNotice, chat: String): Boolean {
        if (n.packageName !in TELEGRAM_APPS || chat.isBlank()) return false
        val senders = n.messages.mapNotNull { it.from?.let(::cleanTitle) }.filter { it.isNotBlank() }
        if (senders.isEmpty()) return false
        val titled = !n.conversationTitle.isNullOrBlank()
        return (n.group || titled) && senders.all { it.equals(chat, ignoreCase = true) }
    }

    // A password given in the text («Ваш пароль: Xk7-pq», «password: …», «contraseña: …»).
    private val PASSWORD = Regex("(?iu)(?<!\\p{L})(парол\\p{L}*|password|passcode|contrase[nñ]a|비밀번호)\\s*[:：=-]\\s*\\S+")

    /** True when [text] hands over a password: never stored. */
    fun isPassword(text: String): Boolean = PASSWORD.containsMatchIn(text)

    // An amount with its currency: «1 250,00 BYN», «-25.40 ₽», «$120», «EUR 300», «150 000 COP», «12,000원».
    private val AMOUNT = Regex(
        "(?iu)(?:\\d[\\d\\s.,]*\\s?(?:₽|руб\\p{L}*|р\\.|byn|byr|usd|eur|€|\\$|cop|uah|грн|kzt|₸|bgn|лв\\p{L}*|£|gbp|krw|원|pln|zł|₺|mxn)(?!\\p{L})|" +
            "(?:\\$|€|£|usd|eur|cop|byn|gbp)\\s?\\d)",
    )

    // Words of a bank or card notice (not «оплата» or «перевод»: those are everyday words of business chats).
    private val MONEY_WORDS = Regex(
        "(?iu)(?<!\\p{L})(списан\\p{L}*|зачислен\\p{L}*|баланс\\p{L}*|остаток|карт(?:а|ы|е|у|ой|очк\\p{L}*)|покупк\\p{L}*|" +
            "card|balance|debit\\p{L}*|credit\\p{L}*|purchase\\p{L}*|withdraw\\p{L}*|transaction\\p{L}*|" +
            "saldo|compra|retiro|tarjeta|잔액|승인|출금|입금)(?!\\p{L})|\\*\\d{4}(?!\\d)",
    )

    /** True for a bank or card notice: an amount with a currency and a bank word (списание, зачисление, баланс, card…). */
    fun isMoneyNotice(text: String): Boolean = AMOUNT.containsMatchIn(text) && MONEY_WORDS.containsMatchIn(text)

    fun hash(vararg parts: String): String {
        val d = MessageDigest.getInstance("SHA-256")
        parts.forEach { d.update(it.toByteArray(Charsets.UTF_8)); d.update(0.toByte()) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    const val MAX_NAME = 80
    const val MAX_TEXT = 1_000
}

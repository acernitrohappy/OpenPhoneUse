package com.phoneuse.digest

import com.phoneuse.phone.SmsParsers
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
)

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
        "com.wire", "ch.threema.app",
        // SMS
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging",
        // E-mail
        "com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider", "com.yahoo.mobile.client.android.mail",
        "ch.protonmail.android", "com.readdle.spark", "ru.mail.mailapp", "ru.yandex.mail", "com.fsck.k9", "net.thunderbird.android",
    )

    /** Notification.CATEGORY_MESSAGE and CATEGORY_EMAIL. */
    private val CONVERSATION_CATEGORIES = setOf("msg", "email")

    /** "Ivan (3 messages)" / "Группа (2 сообщения)": the count an app adds to a chat's title. */
    private val TITLE_COUNT = Regex("""\s*[(（]\d+\s*\p{L}*[)）]\s*$""")

    // SmsParsers.isVerification knows Korean and English; these add Russian and Spanish words.
    private val CODE_WORDS = Regex("(?iu)(?<!\\p{L})(код\\p{L}*|парол\\p{L}*|подтвержд\\p{L}*|c[oó]digo\\p{L}*|verificaci[oó]n|clave)(?!\\p{L})")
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
    fun messages(n: IncomingNotice): List<JournalMessage> {
        if (!isConversation(n)) return emptyList()
        val chat = cleanTitle(n.conversationTitle?.takeIf { it.isNotBlank() } ?: n.title).take(MAX_NAME)
        if (chat.isEmpty() && n.messages.isEmpty() && n.text.isBlank()) return emptyList()
        val chatId = hash(n.packageName, if (n.group) "g" else "p", chat.lowercase())
        val raw: List<Triple<String?, String, Long>> =
            if (n.messages.isNotEmpty()) {
                n.messages.map { Triple(it.from, it.text, it.at) }
            } else {
                listOf(Triple(cleanTitle(n.title), n.text, n.postedAt))
            }
        return raw.mapNotNull { (from, body, at) ->
            val text = body.trim()
            if (text.isEmpty()) return@mapNotNull null
            val context = n.title + "\n" + text
            if (isCode(context)) return@mapNotNull null
            val owner = from == null
            val sender = (from?.let(::cleanTitle) ?: "").take(MAX_NAME)
            // A plain notification updated with the same content is the same message (its post time changes).
            val id = if (n.messages.isNotEmpty()) hash(chatId, sender, at.toString(), text) else hash(chatId, "key", n.key, sender, text)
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
            )
        }.distinctBy { it.id }
    }

    fun hash(vararg parts: String): String {
        val d = MessageDigest.getInstance("SHA-256")
        parts.forEach { d.update(it.toByteArray(Charsets.UTF_8)); d.update(0.toByte()) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    const val MAX_NAME = 80
    const val MAX_TEXT = 1_000
}

package com.phoneuse.digest

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Reads a posted notification into an [IncomingNotice] for the journal. MessagingStyle notifications (WhatsApp,
 * Telegram, Signal, Google Messages...) carry their last messages with sender and time, and the owner's sent
 * replies with no sender; an InboxStyle one its lines (K57); a plain one (e-mail) is one message, its title and text.
 */
object AndroidNotice {
    private const val TAG = "DigestJournal"

    /** Called by the notification listener for a notification it already accepted (not secret, not ongoing). */
    fun record(context: Context, sbn: StatusBarNotification, appLabel: String) {
        try {
            val notice = read(sbn, appLabel) ?: return
            if (!DigestCapture.isConversation(notice)) return
            DigestDb.journal(context).record(notice)
        } catch (e: Exception) {
            Log.w(TAG, "recording a message for the digest failed", e)
        }
    }

    private fun read(sbn: StatusBarNotification, appLabel: String): IncomingNotice? {
        val n = sbn.notification ?: return null
        val extras = n.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()
        val style = try {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        } catch (e: RuntimeException) {
            null
        }
        val owner = style?.user
        val messages = style?.messages.orEmpty().map { m ->
            val person = m.person
            val mine = person == null || owner != null && (
                person.key?.let { it == owner.key } == true || person.name?.toString()?.let { it == owner.name?.toString() } == true
            )
            IncomingNotice.Message(
                from = if (mine) null else person.name?.toString()?.trim().orEmpty(),
                // A picture or a voice note comes without text.
                text = m.text?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "[attachment]",
                at = m.timestamp.takeIf { it > 0 } ?: sbn.postTime,
            )
        }
        return IncomingNotice(
            key = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            category = n.category,
            title = title,
            text = text,
            postedAt = sbn.postTime,
            conversationTitle = style?.conversationTitle?.toString(),
            group = style?.isGroupConversation ?: extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false),
            messages = messages,
            // K57: an InboxStyle notification without MessagingStyle lists its messages as lines.
            lines = if (style == null) {
                extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
            } else {
                emptyList()
            },
        )
    }
}

package com.phoneuse.phone

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What read_messages and reply_message use; Android's is [AndroidMessengerSource]. */
interface MessengerSource {
    /** True while the user has given GOLOS notification access. */
    fun accessEnabled(): Boolean

    /** The notifications of the [MessengerApps] now in the shade, or null while the listener is not connected. */
    suspend fun active(): List<MessengerNotice>?

    /** Sends [text] through the reply action of the notification [key]; nothing else is touched. */
    suspend fun reply(key: String, text: String): ReplyOutcome
}

sealed interface ReplyOutcome {
    /** The app took the reply from its notification's reply action; whether it then sent it, Android does not say (K89). */
    data object Sent : ReplyOutcome

    /** The notification has no reply action that takes free text: only the app itself can answer. */
    data object NoReplyAction : ReplyOutcome

    /** The notification is no longer in the shade (read or answered on the phone, or cleared). */
    data object Gone : ReplyOutcome

    data class Failed(val reason: String) : ReplyOutcome
}

/**
 * Reads the shade through [PhoneUseNotificationListener] (its activeNotifications) and replies through a
 * notification's own RemoteInput action: the app is not opened and its screen is not read.
 */
class AndroidMessengerSource(private val context: Context) : MessengerSource {
    override fun accessEnabled() = PhoneUseNotificationListener.enabled(context)

    override suspend fun active(): List<MessengerNotice>? = withContext(Dispatchers.IO) {
        PhoneUseNotificationListener.active()?.mapNotNull { notice(it) }
    }

    override suspend fun reply(key: String, text: String): ReplyOutcome = withContext(Dispatchers.IO) {
        val all = PhoneUseNotificationListener.active() ?: return@withContext ReplyOutcome.Failed("notification access is not connected")
        val sbn = all.firstOrNull { it.key == key } ?: return@withContext ReplyOutcome.Gone
        val n = sbn.notification ?: return@withContext ReplyOutcome.Gone
        val actions = n.actions.orEmpty()
        val index = ReplyActions.pick(actions.map { info(it) }) ?: return@withContext ReplyOutcome.NoReplyAction
        val action = actions[index]
        val input = action.remoteInputs?.firstOrNull { it.allowFreeFormInput } ?: return@withContext ReplyOutcome.NoReplyAction
        val pending = action.actionIntent ?: return@withContext ReplyOutcome.NoReplyAction
        val fill = Intent()
        RemoteInput.addResultsToIntent(arrayOf(input), fill, Bundle().apply { putCharSequence(input.resultKey, text) })
        RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT)
        try {
            pending.send(context, 0, fill)
            ReplyOutcome.Sent
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "reply action cancelled")
            ReplyOutcome.Failed("the app withdrew its reply action")
        } catch (e: RuntimeException) {
            Log.w(TAG, "reply failed: ${e.javaClass.simpleName}")
            ReplyOutcome.Failed("the app did not take the reply (${e.javaClass.simpleName})")
        }
    }

    private fun notice(sbn: StatusBarNotification): MessengerNotice? {
        val pkg = sbn.packageName ?: return null
        if (MessengerApps.app(pkg) == null) return null
        val n = sbn.notification ?: return null
        // The debug e2e's test messenger is this app itself: only its test channel, never the app's own notices.
        if (pkg !in MessengerApps.KNOWN && n.channelId != MessengerApps.testChannel) return null
        val extras = n.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        // Mail: the big text is the subject and the start of the letter; the plain text only the subject.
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
            // A picture or a voice note comes with no text: read_messages says "[attachment]", it never opens it.
            NoticeMessage(if (mine) null else person?.name?.toString()?.trim().orEmpty(), m.text?.toString(), m.timestamp)
        }
        return MessengerNotice(
            key = sbn.key,
            packageName = pkg,
            title = title,
            text = text,
            postedAt = sbn.postTime,
            conversationTitle = style?.conversationTitle?.toString(),
            group = style?.isGroupConversation ?: extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false),
            messages = messages,
            canReply = ReplyActions.pick(n.actions.orEmpty().map { info(it) }) != null,
            summary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            secret = n.visibility == Notification.VISIBILITY_SECRET,
            ongoing = sbn.isOngoing || n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
        )
    }

    private fun info(a: Notification.Action): ReplyActionInfo = ReplyActionInfo(
        semanticReply = a.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY,
        freeFormInput = a.remoteInputs?.any { it.allowFreeFormInput } == true,
        mutable = mutable(a.actionIntent),
        contextual = a.isContextual,
    )

    private fun mutable(pi: PendingIntent?): Boolean {
        if (pi == null) return false
        // Before Android 12 the system cannot tell; RemoteInput actions are mutable by contract there.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return !pi.isImmutable
    }

    private companion object {
        const val TAG = "MessengerSource"
    }
}

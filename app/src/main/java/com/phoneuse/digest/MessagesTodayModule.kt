package com.phoneuse.digest

import android.content.Context
import com.phoneuse.agent.PermissionNote
import com.phoneuse.agent.ToolContext
import com.phoneuse.agent.ToolModule
import com.phoneuse.agent.ToolResult
import com.phoneuse.agent.enumProp
import com.phoneuse.agent.prop
import com.phoneuse.agent.schema
import com.phoneuse.agent.str
import com.phoneuse.cards.PermissionCard
import com.phoneuse.i18n.tr
import com.phoneuse.model.ToolSpec
import com.phoneuse.phone.PhoneUseNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * GOLOS K57: messages_today — who wrote, how many and the last fragments, from the phone's message journal in one
 * call: no app is opened, no screen is read. The local model gets names and texts (a summary is written from this one
 * result); a cloud model gets apps and counts only, as read_messages gives it. Read-only.
 */
class MessagesTodayModule(
    private val source: JournalSource,
    /** True when this run's model is the local one (see [ModelLocality]). */
    private val isLocal: suspend () -> Boolean,
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
) : ToolModule {
    override val specs: List<ToolSpec> = listOf(
        ToolSpec(
            NAME,
            "Messages received on this phone (WhatsApp, WhatsApp Business, Telegram, Viber, Signal, SMS, mail) from the " +
                "message journal, in one call: per app, chat and sender how many, when last, the last fragments. Use it for " +
                "«кто мне написал», «что в вотсапе/телеграме», «сколько сообщений», «сделай выжимку/что важного в сообщениях»: " +
                "this one result is everything, open no app and read no screen for it. Read-only.",
            schema(
                props = mapOf(
                    "app" to enumProp("Only this app (whatsapp covers WhatsApp Business too). Default: every app.", JournalApps.FILTERS),
                    "since" to prop("string", "today (default), yesterday, last_24h, week, or a time today as HH:MM."),
                    "from" to prop("string", "Only messages from this person or chat (part of the name)."),
                ),
            ),
        ),
    )

    private var asked = false

    override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
        if (name != NAME) return fail("unknown tool $name")
        val app = args.str("app")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (app != null && app !in JournalApps.FILTERS) return fail("invalid arguments: app must be one of ${JournalApps.FILTERS}")
        val clock = now()
        val window = window(args.str("since"), clock) ?: return fail("invalid arguments: since must be today, yesterday, last_24h, week or HH:MM")
        if (!source.accessEnabled()) {
            val label = tr("Read notifications", "알림 읽기")
            return ToolResult(
                PermissionNote.text("권한 필요: $label"),
                null, null, null,
                card = if (!asked) PermissionCard(label, emptyList(), PermissionCard.SETTINGS_NOTIFICATION_LISTENER).also { asked = true } else null,
            )
        }
        val heads = source.heads(window.from, window.to).filter { JournalApps.matches(app, it.packageName) }
        // A cloud model: counts only; nothing is decrypted for it.
        if (!isLocal()) return ToolResult(MessagesToday.cloudReport(window, MessagesToday.build(heads, emptyList()), app), null, null, null)
        val from = args.str("from")?.trim()?.takeIf { it.isNotEmpty() }
        val opened = source.open(MessagesToday.toOpen(heads, perChat = PER_CHAT, budget = OPEN_BUDGET, from = from))
        val summary = MessagesToday.build(heads, opened, from)
        val dropped = MessagesToday.dropped(source.stats(window.from).filter { JournalApps.matches(app, it.packageName) })
        return ToolResult(MessagesToday.report(window, summary, dropped, app, clock), null, null, null)
    }

    private fun fail(reason: String) = ToolResult("ERROR: $reason", null, null, null)

    companion object {
        const val NAME = "messages_today"
        const val PER_CHAT = 12
        const val OPEN_BUDGET = 300

        /** [since] as a window: a period of the daily report, or HH:MM today (a time still ahead is yesterday's). */
        fun window(since: String?, now: ZonedDateTime): DailyDigest.Window? {
            val s = since?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return DailyDigest.window("today", now)
            if (s in DailyDigest.PERIODS) return DailyDigest.window(s, now)
            val m = Regex("^(\\d{1,2})[:.](\\d{2})$").matchEntire(s) ?: return null
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            if (h > 23 || min > 59) return null
            var start = now.with(LocalTime.of(h, min))
            if (start.isAfter(now)) start = start.minusDays(1)
            return DailyDigest.Window("since_$s", start.toInstant().toEpochMilli(), now.toInstant().toEpochMilli() + 1)
        }

        fun forPhone(context: Context, isLocal: suspend () -> Boolean = ModelLocality.SETTINGS) =
            MessagesTodayModule(AndroidJournalSource(context.applicationContext), isLocal)
    }
}

class AndroidJournalSource(private val context: Context) : JournalSource {
    override fun accessEnabled() = PhoneUseNotificationListener.enabled(context)

    override suspend fun heads(from: Long, to: Long) = withContext(Dispatchers.IO) { DigestDb.journal(context).heads(from, to) }

    override suspend fun open(ids: Collection<String>) = withContext(Dispatchers.IO) { DigestDb.journal(context).open(ids) }

    override suspend fun stats(since: Long) = withContext(Dispatchers.IO) { DigestDb.journal(context).stats(since) }
}

/** GOLOS K57: the runner's one call before the model (AgentRunner): a journal question answered from the phone's journal. */
object JournalQuickRun {
    /** The answer to [text], or null when it is not a journal question or the journal cannot be read (the run goes on). */
    suspend fun reply(context: Context, text: String, now: ZonedDateTime = ZonedDateTime.now()): String? {
        val ask = JournalQuick.parse(text) ?: return null
        return try {
            if (ask.kind == JournalQuick.Kind.NOTICES) {
                // GOLOS K93: the notification store the listener already keeps (no new access).
                val app = context.applicationContext
                val source = com.phoneuse.phone.AndroidNotificationSource(app, com.phoneuse.phone.NotificationStore.get(app))
                val on = source.accessEnabled()
                return NoticesQuick.speak(if (on) source.recent(24) else emptyList(), now, on)
            }
            JournalQuick.answer(ask, AndroidJournalSource(context.applicationContext), now)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("JournalQuick", "the journal could not be read: ${e.javaClass.simpleName}")
            null
        }
    }
}

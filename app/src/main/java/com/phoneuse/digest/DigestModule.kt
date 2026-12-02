package com.phoneuse.digest

import android.content.Context
import com.phoneuse.agent.PermissionNote
import com.phoneuse.agent.ToolContext
import com.phoneuse.agent.ToolModule
import com.phoneuse.agent.ToolResult
import com.phoneuse.agent.enumProp
import com.phoneuse.agent.schema
import com.phoneuse.agent.str
import com.phoneuse.cards.PermissionCard
import com.phoneuse.i18n.tr
import com.phoneuse.model.ToolSpec
import com.phoneuse.phone.PhoneUseNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.time.ZonedDateTime

/** Whether the model this run talks to works on the phone itself. The digest's messages go to no other model. */
object ModelLocality {
    /** AuthMode's name for the on-phone model (card K06 adds AuthMode.LOCAL). */
    const val LOCAL_MODE = "LOCAL"

    fun isLocalMode(authModeName: String?): Boolean = authModeName == LOCAL_MODE

    /**
     * The provider chosen in Settings, read at the call. It can differ from the run's own backend if the user
     * switches mid-run; the run's backend can be passed instead (see ToolRegistry.modules).
     */
    val SETTINGS: suspend () -> Boolean = {
        try {
            isLocalMode(com.phoneuse.app.AppGraph.settings.authMode.first().name)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Settings unreadable: refuse rather than guess.
            false
        }
    }
}

/** What daily_digest reads; Android's is [AndroidDigestSource]. */
interface DigestSource {
    /** True while the user has given notification access. */
    fun accessEnabled(): Boolean

    /** The journal's messages in [from, to), oldest first. */
    suspend fun messages(from: Long, to: Long): List<JournalMessage>

    /** The owner's message times per chat over the whole journal. */
    suspend fun ownerTimes(): Map<String, List<Long>>
}

class AndroidDigestSource(private val context: Context) : DigestSource {
    override fun accessEnabled() = PhoneUseNotificationListener.enabled(context)

    override suspend fun messages(from: Long, to: Long) = withContext(Dispatchers.IO) {
        val journal = DigestDb.journal(context)
        // Also drops what is past the 7 days when no notification came for a while (access revoked).
        journal.prune()
        journal.between(from, to)
    }

    override suspend fun ownerTimes() = withContext(Dispatchers.IO) { DigestDb.journal(context).ownerTimes() }
}

/**
 * daily_digest: the owner's evening report, from the journal of messenger and e-mail notifications. Read-only.
 * Refused unless the model is the local one, so the day's messages never reach a cloud model through it.
 */
class DigestModule(
    private val source: DigestSource,
    /** True when this run's model is the local one (see [ModelLocality]). */
    private val isLocal: suspend () -> Boolean,
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
) : ToolModule {
    override val specs: List<ToolSpec> = listOf(
        ToolSpec(
            NAME,
            "The owner's daily report from the messenger and e-mail notifications kept on this phone: who wrote, " +
                "how many messages, questions still waiting for the owner's answer. Call it for 'what happened today', " +
                "'what did I miss', a day report or summary: «что сегодня было», «что я пропустил», «доклад за день». " +
                "Read-only; works only with the local model.",
            schema(
                props = mapOf(
                    "period" to enumProp("Default today. yesterday: the day before; last_24h; week: the last 7 days.", DailyDigest.PERIODS),
                ),
            ),
        ),
    )

    private var asked = false

    override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
        if (name != NAME) return fail("unknown tool $name")
        // First: nothing is read for a cloud model.
        if (!isLocal()) return ToolResult(LOCAL_ONLY, null, null, null)
        if (!source.accessEnabled()) {
            val label = tr("Read notifications", "알림 읽기")
            return ToolResult(
                PermissionNote.text("권한 필요: $label"),
                null, null, null,
                card = if (!asked) PermissionCard(label, emptyList(), PermissionCard.SETTINGS_NOTIFICATION_LISTENER).also { asked = true } else null,
            )
        }
        val period = args.str("period")
        if (period != null && period !in DailyDigest.PERIODS) return fail("invalid arguments: period must be one of ${DailyDigest.PERIODS}")
        val clock = now()
        val window = DailyDigest.window(period, clock)
        val chats = DailyDigest.chats(source.messages(window.from, window.to), source.ownerTimes())
        return ToolResult(DailyDigest.report(window, chats, clock), null, null, null)
    }

    private fun fail(reason: String) = ToolResult("ERROR: $reason", null, null, null)

    companion object {
        const val NAME = "daily_digest"

        /** The refusal for a cloud model; it must not gather the messages another way. */
        val LOCAL_ONLY: String
            get() = "ERROR: " + tr(
                "The daily report works only with the local model on this phone. Switch to it in Settings.",
                "하루 보고는 휴대폰 안의 로컬 모델에서만 돼요. 설정에서 바꿔 주세요.",
            ) + " Tell the user this in one sentence. Do not collect the messages with other tools (notifications, SMS, screen) instead."

        /** The module on the phone; [isLocal] defaults to the provider chosen in Settings. */
        fun forPhone(context: Context, isLocal: suspend () -> Boolean = ModelLocality.SETTINGS) = DigestModule(AndroidDigestSource(context.applicationContext), isLocal)
    }
}

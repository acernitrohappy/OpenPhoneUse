package com.phoneuse.assist

import com.phoneuse.i18n.tr
import com.phoneuse.chat.Conversation
import com.phoneuse.voice.TaskWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The conversation the sheet's "이어서" chip offers: the most recently updated one, or null when there is none. */
fun recentConversation(conversations: List<Conversation>): Conversation? = conversations.maxByOrNull { it.updatedAt }

/** Where a sheet message goes: the chip's conversation when the chip is selected, otherwise a new one (null). */
fun targetConversation(chipSelected: Boolean, recent: Conversation?): Long? = if (chipSelected) recent?.id else null

/** Why an ASSIST run cannot start now, or null when it can: the overlay needs the accessibility service, and one run at a time. */
fun assistBlocker(serviceReady: Boolean, running: Boolean): String? = when {
    !serviceReady -> AssistSender.NO_SERVICE
    running -> AssistSender.BUSY
    else -> null
}

/** K101: why the sheet's microphone may not open: as [assistBlocker] says, but a running task that asks something ([asks]) is no reason. */
fun assistMicBlocker(blocker: String?, asks: Boolean): String? = blocker?.takeUnless { asks && it == AssistSender.BUSY }

/** What [AssistSender.submit] did with a message. */
sealed interface SubmitResult {
    /** Blank text: nothing happened. */
    data object Empty : SubmitResult

    /** The run cannot start; the sheet stays open with the text and shows [reason]. */
    data class Blocked(val reason: String) : SubmitResult

    /** K95: the words were for the running task: a stop, or the answer to its question. Nothing new was sent. */
    data class Taken(val stopped: Boolean) : SubmitResult

    /** The sheet was hidden and the message is on its way. */
    data object Sent : SubmitResult
}

/**
 * Sends a sheet message: checks [blocker] first (a reason the run cannot start, or null), then hides the sheet,
 * waits [settleMs] for the screen to return to the app underneath, and hands the text to [send]
 * (AgentRunner.send with Source.ASSIST). [scope] must outlive the session.
 */
class AssistSender(
    private val scope: CoroutineScope,
    private val send: (conversationId: Long?, text: String) -> Boolean,
    private val blocker: () -> String? = { null },
    private val settleMs: Long = SETTLE_MS,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    /** A tapped "이 화면으로 할 일" row: its text came from the model, never as the user's authorization to send. */
    private val sendSuggested: (conversationId: Long?, text: String) -> Boolean = send,
    /** K95: what the words mean to the running task ([TaskWords.take]); null: nothing. Asked before [blocker]. */
    private val forTask: (String) -> TaskWords.Taken? = { null },
) {
    /** [suggested]: [text] is a suggestion the user tapped, not words they wrote (see [sendSuggested]). */
    fun submit(text: String, conversationId: Long?, suggested: Boolean = false, hide: () -> Unit): SubmitResult {
        val message = text.trim()
        if (message.isEmpty()) return SubmitResult.Empty
        when (val t = if (suggested) null else forTask(message)) {
            null -> Unit
            is TaskWords.Taken.Unclear -> return SubmitResult.Blocked(t.say)
            else -> {
                hide()
                return SubmitResult.Taken(stopped = t == TaskWords.Taken.Stopped)
            }
        }
        blocker()?.let { return SubmitResult.Blocked(it) }
        hide()
        scope.launch {
            wait(settleMs)
            // A false result (the state changed during the wait) is already reported by the runner's toast.
            if (suggested) sendSuggested(conversationId, message) else send(conversationId, message)
        }
        return SubmitResult.Sent
    }

    companion object {
        const val SETTLE_MS = 300L
        val NO_SERVICE: String get() = tr("Please turn on the accessibility service", "접근성 서비스를 켜주세요")
        val BUSY: String get() = tr("Already running. Send again when it's done", "이미 실행 중이에요. 끝난 뒤 다시 보내 주세요")
    }
}

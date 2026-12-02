package com.phoneuse.privacy

import com.phoneuse.chat.ChatRepository
import com.phoneuse.i18n.tr
import kotlinx.coroutines.CancellationException

/**
 * K09: switching models in the middle of a conversation. What the on-phone model read for the user (notifications,
 * messages, contacts, files) stays in that conversation's history, and the history goes with every next message. So a
 * conversation that ever ran on the local model ([ChatRepository.localSeen]) is not continued on a cloud model: the
 * next message starts a new conversation, with no history, and the reply says so ([NEW_CONVERSATION]). The other way
 * round (cloud, then local) the history stays: it goes to the phone only.
 *
 * Decided in AgentRunner right after the provider is chosen, before any history is read: [start], then [ranLocal] for a
 * run on the local model once its message is stored.
 */
object ModelSwitch {
    /** Where a run goes: [conversationId]; [left] is the conversation it was sent to when it moved off it, else null. */
    data class Start(val conversationId: Long, val left: Long? = null)

    /**
     * The conversation a message for [asked] (null: a new one) goes to. [cloud]: this run sends to a cloud model (the
     * provider is a cloud one and allowed); [usesHistory]: the run takes the conversation's history (a routine does not).
     * Such a run of a conversation that ran on the local model goes to a new conversation titled [title]. A flag that
     * cannot be read counts as set.
     */
    suspend fun start(chats: ChatRepository, asked: Long?, cloud: Boolean, usesHistory: Boolean, title: String): Start {
        if (asked != null && cloud && usesHistory && ranLocalBefore(chats, asked)) {
            return Start(chats.createConversation(title), left = asked)
        }
        return Start(asked ?: chats.createConversation(title))
    }

    /** Records that a run on the local model goes to [conversationId]; before the model gets anything. */
    suspend fun ranLocal(chats: ChatRepository, conversationId: Long) = chats.markLocalSeen(conversationId)

    private suspend fun ranLocalBefore(chats: ChatRepository, conversationId: Long): Boolean = try {
        chats.localSeen(conversationId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        true
    }

    /** The line on the reply of the first message in the new conversation. */
    val NEW_CONVERSATION: String
        get() = tr(
            "New chat: the earlier one ran on the local model, so its history stays on the phone and was not sent to the cloud model.",
            "새 대화로 시작했어요. 이전 대화는 로컬 모델에서 진행돼서 그 기록은 휴대폰에만 두고 클라우드 모델로 보내지 않았어요.",
        )
}

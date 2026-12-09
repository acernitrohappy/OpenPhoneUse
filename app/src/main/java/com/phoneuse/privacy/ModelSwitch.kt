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
 * GOLOS K81: the same for the owner's paired computer (GOLOS PC). Trusted, it sees messenger, contact and other personal
 * screens, and its replies stay in the history; so a conversation that ever went to it ([ChatRepository.computerSeen]) is
 * not continued on a cloud model either: the next cloud message starts a new conversation and says so ([PC_STAYS]).
 * Every run on the computer counts, not only one that saw a personal screen: what counts as personal is not known
 * for sure from here (a reply may retell a screen, recall a memory), so the safe side is taken. The computer itself is
 * not a cloud for this rule: it goes on with its own history and with a cloud's (cloud, then computer keeps it), and a
 * conversation of the phone's model still moves when it goes to the computer (K09, as before).
 *
 * Decided in AgentRunner right after the provider is chosen, before any history is read: [start], then [ranLocal] for a
 * run on the local model, or [ranOnComputer] for one on the computer, once its message is stored.
 */
object ModelSwitch {
    /**
     * Where a run goes: [conversationId]; [left] is the conversation it was sent to when it moved off it, else null;
     * [notice] the line on the reply when it moved (K09's or K81's), else null.
     */
    data class Start(val conversationId: Long, val left: Long? = null, val notice: String? = null)

    /**
     * The conversation a message for [asked] (null: a new one) goes to. [cloud]: this run sends to a cloud model (the
     * provider is a cloud one and allowed); [usesHistory]: the run takes the conversation's history (a routine does not).
     * Such a run of a conversation that ran on the local model goes to a new conversation titled [title]; so does one
     * of a conversation that went to the paired computer (K81), unless [computer]: this run goes to that computer
     * itself (it is [cloud] for K09 only). A flag that cannot be read counts as set.
     */
    suspend fun start(chats: ChatRepository, asked: Long?, cloud: Boolean, usesHistory: Boolean, title: String, computer: Boolean = false): Start {
        if (asked == null || !cloud || !usesHistory) return Start(asked ?: chats.createConversation(title))
        if (flag(asked) { chats.localSeen(it) }) return Start(chats.createConversation(title), left = asked, notice = NEW_CONVERSATION)
        if (!computer && flag(asked) { chats.computerSeen(it) }) return Start(chats.createConversation(title), left = asked, notice = PC_STAYS)
        return Start(asked)
    }

    /** Records that a run on the local model goes to [conversationId]; before the model gets anything. */
    suspend fun ranLocal(chats: ChatRepository, conversationId: Long) = chats.markLocalSeen(conversationId)

    /** K81: records that a run on the paired computer goes to [conversationId]; before the computer gets anything. */
    suspend fun ranOnComputer(chats: ChatRepository, conversationId: Long) = chats.markComputerSeen(conversationId)

    private suspend fun flag(conversationId: Long, read: suspend (Long) -> Boolean): Boolean = try {
        read(conversationId)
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

    /** K81: the line on the reply of the first cloud message after the conversation went to the paired computer. */
    val PC_STAYS: String
        get() = tr(
            "The earlier conversation in this chat stayed on the phone: the cloud does not see it.",
            "이 대화의 이전 내용은 휴대폰에 남아 있어요. 클라우드는 볼 수 없어요.",
        )
}

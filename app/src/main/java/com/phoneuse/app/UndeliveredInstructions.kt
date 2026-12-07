package com.phoneuse.app

import com.phoneuse.i18n.tr

/**
 * GOLOS K46: instructions the user sent while a run worked that never reached the model, because the run finished,
 * failed or was stopped first. [conversationId] is the run's conversation: the notice is shown there.
 */
data class UndeliveredInstructions(val conversationId: Long, val texts: List<String>) {
    /** The text of the new task the notice's button sends: every instruction, in the order they were sent. */
    val task: String get() = texts.joinToString("\n")
}

/** GOLOS K46: the words of the queue chip and of the notice about an instruction that did not reach the model. */
object InstructionText {
    /** «В очереди: …»: the instructions still waiting for the model's next step; null when none waits. */
    fun queued(texts: List<String>): String? {
        if (texts.isEmpty()) return null
        val all = texts.joinToString(" · ")
        return tr("Queued: $all", "대기 중: $all")
    }

    /** «Указание не успело дойти: …». */
    fun undelivered(texts: List<String>): String {
        val all = texts.joinToString(" · ")
        return tr("The instruction didn't reach me in time: $all", "지시가 제때 전달되지 않았어요: $all")
    }

    val SEND_AS_TASK: String get() = tr("Send as a new task", "새 작업으로 보내기")
    val CLOSE: String get() = tr("Close", "닫기")

    /** TalkBack, when the chip appears: the text is accepted and will reach the agent. */
    val QUEUED_SPOKEN: String get() = tr("Accepted. I'll take it at the next step", "받았어요. 다음 단계에서 반영할게요")
}

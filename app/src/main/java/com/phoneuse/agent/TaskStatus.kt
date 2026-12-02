package com.phoneuse.agent

import com.phoneuse.i18n.tr

/**
 * The states of a task (GOLOS K24, owner's spec). A run goes CREATED (the runner took the message) → PLANNING (a
 * model call, [AgentEvent.Thinking]) ⇄ EXECUTING (a tool, [AgentEvent.Acting]) ⇄ WAITING_USER (a question or a hand-over
 * to the user) → VERIFYING (the claimed result is checked, [ResultCheck]) → one of the end states: COMPLETED (the
 * result was confirmed, or nothing on the phone was claimed), PARTIAL (something was done, but the claimed result
 * could not be confirmed), FAILED (the model said it could not, or the run stopped on an error or a limit) or
 * CANCELLED (the user stopped it). Success is never reported for a result that was not confirmed.
 */
enum class TaskStatus { CREATED, PLANNING, EXECUTING, WAITING_USER, VERIFYING, COMPLETED, PARTIAL, FAILED, CANCELLED }

/** The limits of one run (GOLOS K24, F2). */
object AgentLimits {
    /** Model steps per task; each instruction the user sends while it runs gives it as many again. */
    const val MAX_STEPS = 30

    /** Repeats of one failed action: it runs at most 1 + MAX_RETRIES times. */
    const val MAX_RETRIES = 2

    /** Refused repeats of a failed action a run is allowed; the next one ends the run as FAILED. */
    const val MAX_REFUSED_REPEATS = 2
}

/** What the user reads (and hears) at the end of a run: the model's words with the run's status in front. */
object TaskReply {
    /** [note] says what was done and what could not be confirmed (PARTIAL), see [ResultCheck.Verdict.note]. */
    fun text(status: TaskStatus, summary: String, note: String? = null): String = when (status) {
        TaskStatus.PARTIAL -> buildString {
            append(tr("Status: partly done, the result is not confirmed.", "상태: 일부만 됐고 결과가 확인되지 않았어요."))
            note?.takeIf { it.isNotBlank() }?.let { append(' ').append(it) }
            if (summary.isNotBlank()) {
                append("\n\n").append(tr("The assistant reported:", "도우미의 보고:")).append(' ').append(summary)
            }
        }
        TaskStatus.FAILED -> tr("Status: not done.", "상태: 완료하지 못했어요.") + if (summary.isNotBlank()) " $summary" else ""
        else -> summary
    }
}

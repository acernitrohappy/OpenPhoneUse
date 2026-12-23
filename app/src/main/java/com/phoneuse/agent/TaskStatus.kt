package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.model.CallMarkers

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
    fun text(status: TaskStatus, summary: String, note: String? = null): String = compose(status, clean(CallMarkers.scrub(summary)), note?.let(CallMarkers::scrub))

    /**
     * GOLOS K70 (г): the model's words without a status or a «Помощник сообщил:» it echoed from an earlier reply in the
     * conversation, whole or cut («мощник сообщил: …»), so the reply never reads «Помощник сообщил: мощник сообщил: …».
     */
    fun clean(summary: String): String {
        var s = summary.trimStart()
        while (true) {
            val before = s
            s = ECHOED_LABEL.replace(s, "").trimStart()
            for (status in statuses()) if (s.startsWith(status, ignoreCase = true)) s = s.substring(status.length).trimStart()
            if (s == before) return s
        }
    }

    /**
     * K70: a stored reply as the model reads it in the next task's history: without the «Помощник сообщил:» label
     * between the status and the model's own words (a small model copied it into its answer).
     */
    fun unlabel(reply: String): String = if (LABEL_LINE.containsMatchIn(reply)) LABEL_LINE.replace(reply, "\n\n") else reply

    /** The reply's label, in any of the app's languages, as a whole word or with its first letters lost. */
    private val ECHOED_LABEL = Regex(
        "^(?:(?:[а-яё]{0,3}мощник|помощник|ассистент)\\s+сообщил[а]?|(?:the\\s+)?assistant\\s+reported|도우미의\\s*보고)\\s*:\\s*",
        RegexOption.IGNORE_CASE,
    )
    private val LABEL_LINE = Regex("\n\n(?:Помощник сообщил|The assistant reported|도우미의 보고):[ \t]*")

    /** The status sentences a reply may start with: in the app language and in English. */
    private fun statuses(): List<String> = listOf(
        failedPrefix(), "Status: not done.",
        tr("Status: partly done, the result is not confirmed.", "상태: 일부만 됐고 결과가 확인되지 않았어요."), "Status: partly done, the result is not confirmed.",
    ).distinct()

    /** K56 (D10): [text] with the words already free of a tool call's service marks («<|call>…<tool_call|>»). */
    private fun compose(status: TaskStatus, summary: String, note: String?): String = when (status) {
        TaskStatus.PARTIAL -> buildString {
            append(tr("Status: partly done, the result is not confirmed.", "상태: 일부만 됐고 결과가 확인되지 않았어요."))
            note?.takeIf { it.isNotBlank() }?.let { append(' ').append(it) }
            if (summary.isNotBlank()) {
                append("\n\n").append(tr("The assistant reported:", "도우미의 보고:")).append(' ').append(summary)
            }
        }
        // K34 D1: a FAILED with a note (nothing was done on the phone) quotes the model's words after it, like PARTIAL.
        TaskStatus.FAILED -> if (note.isNullOrBlank()) {
            failedPrefix() + if (summary.isNotBlank()) " $summary" else ""
        } else {
            buildString {
                append(failedPrefix()).append(' ').append(note)
                if (summary.isNotBlank()) {
                    append("\n\n").append(tr("The assistant reported:", "도우미의 보고:")).append(' ').append(summary)
                }
            }
        }
        // K90: a saved path's reply says after its words where it stopped.
        else -> if (note.isNullOrBlank()) summary else if (summary.isBlank()) note else "${summary.trimEnd()} $note"
    }

    /**
     * K34 D6: the reply of a run that ended on an error of the engine (the accessibility service gone, an empty model
     * reply, a limit, a failed request) reads as not done, like a FAILED finish: "Status: not done." in front of
     * [message], once.
     */
    fun failure(message: String): String {
        val prefix = failedPrefix()
        val text = message.trim()
        return if (text.startsWith(prefix)) text else if (text.isEmpty()) prefix else "$prefix $text"
    }

    private fun failedPrefix() = tr("Status: not done.", "상태: 완료하지 못했어요.")
}

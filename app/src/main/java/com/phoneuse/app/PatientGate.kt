package com.phoneuse.app

import com.phoneuse.agent.UserGate
import com.phoneuse.i18n.tr
import com.phoneuse.risk.RiskCategory
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeoutOrNull

/**
 * K101: how long a task the user started waits on a card. Before, for ever: a card nobody answered kept the screen lit for
 * up to two hours ([ScreenAwake]) and every new request was refused with «уже выполняется». After the limit [onGaveUp]
 * says so and stops the task; nothing is ever approved by waiting.
 */
class PatientGate(
    private val inner: UserGate,
    private val answerMs: Long = ANSWER_MS,
    private val handOffMs: Long = HAND_OFF_MS,
    private val onGaveUp: () -> Unit,
) : UserGate {
    override suspend fun confirm(category: RiskCategory, summary: String): Boolean = waited(answerMs) { inner.confirm(category, summary) }

    override suspend fun ask(question: String, options: List<String>): String = waited(answerMs) { inner.ask(question, options) }

    override suspend fun handToUser(reason: String) = waited(handOffMs) { inner.handToUser(reason) }

    private suspend fun <T : Any> waited(limitMs: Long, card: suspend () -> T): T {
        withTimeoutOrNull(limitMs) { card() }?.let { return it }
        onGaveUp()
        // The stop cancels this task; it never goes on past a card without an answer.
        awaitCancellation()
    }

    companion object {
        const val ANSWER_MS = 10 * 60_000L

        /** «Введите пароль сами»: looking for a password or a card takes longer. */
        const val HAND_OFF_MS = 30 * 60_000L

        val GAVE_UP: String
            get() = tr(
                "No answer came for a long time, so I stopped the task. Ask again when you are ready.",
                "오랫동안 답이 없어서 작업을 멈췄어요. 준비되면 다시 말해 주세요.",
            )
    }
}

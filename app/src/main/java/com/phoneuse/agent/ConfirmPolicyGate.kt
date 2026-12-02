package com.phoneuse.agent

import com.phoneuse.risk.RiskCategory

/**
 * The confirmations the Settings switch "confirm before changes" can switch off: CHANGE only (alarm, wallpaper).
 * SEND (messages, mail, posts), MONEY, SECURITY and DELETE always ask here, whatever the switch, the model's
 * user_authorized or a routine's saved message; the one exception is upstream: ToolExecutor lets a DELETE through
 * without reaching the gate when the user's own words asked for it and the AI judge calls it that single
 * recoverable item (see ToolExecutor.deleteSkips).
 */
object ConfirmPolicy {
    val SWITCHABLE: Set<RiskCategory> = setOf(RiskCategory.CHANGE)

    /** Whether [category] asks the user, given whether confirmations are required ([confirmSend]). */
    fun asks(category: RiskCategory, confirmSend: Boolean): Boolean = confirmSend || category !in SWITCHABLE
}

/**
 * [inner], except that a confirmation [ConfirmPolicy] does not ask for passes without a card. [confirmSend] is read
 * at each confirmation, so taint a run picks up on the way (third-party text) turns the cards back on at once.
 *
 * A SEND always asks: [claimed] (the call claimed user_authorized, see [forClaim]) no longer skips it. It is kept so
 * callers can still pass the claim; it changes nothing for any category.
 */
class ConfirmPolicyGate(
    private val inner: UserGate,
    private val claimed: Boolean = false,
    private val confirmSend: () -> Boolean,
) : UserGate {
    /** This gate for one call: [userAuthorized] is whether that call claimed user_authorized. */
    fun forClaim(userAuthorized: Boolean): ConfirmPolicyGate =
        if (userAuthorized == claimed) this else ConfirmPolicyGate(inner, userAuthorized, confirmSend)

    override suspend fun confirm(category: RiskCategory, summary: String): Boolean = when {
        category == RiskCategory.SEND -> inner.confirm(category, summary)
        ConfirmPolicy.asks(category, confirmSend()) -> inner.confirm(category, summary)
        else -> true
    }

    override suspend fun ask(question: String, options: List<String>): String = inner.ask(question, options)

    override suspend fun handToUser(reason: String) = inner.handToUser(reason)
}

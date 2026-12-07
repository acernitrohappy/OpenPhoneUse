package com.phoneuse.agent

/**
 * GOLOS K42: the reasons a run ended unfinished because of the model itself ([AgentLoop.fault]), as opposed to the
 * user (a "no" on a card, Stop), privacy (a refusal), the phone (no accessibility service) or the task. Only these let
 * the "Auto (hybrid)" brain offer the cloud for the task: a better model may do what the phone's could not.
 */
object ModelFault {
    /** Going round in circles (K35 GoalGuard.Circling), or the same failing step again and again (K24 RepeatGuard). */
    const val CIRCLING = "circling"

    /** The step limit (K24), or a one-goal request's six steps (K35). */
    const val STEP_LIMIT = "step_limit"

    /** Words instead of a tool call, which the result check did not confirm as the answer. */
    const val NO_TOOL_CALL = "no_tool_call"

    /** A reply with neither words nor a tool call. */
    const val EMPTY_REPLY = "empty_reply"

    /** The model call failed or timed out (after the retries), or the input never fit the model's window. */
    const val MODEL_ERROR = "model_error"

    /** GOLOS K54: the model only read the screen, again and again, and never acted ([ObserveGuard]). */
    const val OBSERVE_LOOP = "observe_loop"

    val ALL: Set<String> = setOf(CIRCLING, STEP_LIMIT, NO_TOOL_CALL, EMPTY_REPLY, MODEL_ERROR, OBSERVE_LOOP)
}

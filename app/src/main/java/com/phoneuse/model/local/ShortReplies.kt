package com.phoneuse.model.local

import com.phoneuse.model.InputItem
import com.phoneuse.model.ToolSpec

/**
 * GOLOS K69 «Короткие ответы модели» (Settings → Скорость, off by default until checked on the phone). On the phone's
 * model a step is about a third prefill and two thirds decode (S8, realme RMX3851: ≈12,5 tokens/s), so every token the
 * model writes costs ≈80 ms. Behind the setting a step's reply is kept short, without changing what it means:
 *
 * - [RULE] at the end of the system prompt: the tool call alone, no words around it, no thinking aloud, finish's
 *   summary one short sentence with the values (the call syntax stays Gemma 4's own, which [Gemma4ToolCalls] reads, as
 *   well as the shorter shapes a model told so may write: `tap{index:6}`);
 * - [limits]: no thinking channel (Gemma 4's thought tokens count into the decode) and, once the task is under way (a
 *   tool already answered in this run), a cap on the reply's tokens: [ACTION_TOKENS] for one action, [PLAN_TOKENS] when
 *   the run offers run_plan (a whole plan is longer). The first reply of a task is not capped: it may be the answer
 *   to a question that needs no phone.
 *
 * A capped reply that was cut inside its call does not parse; the loop then asks the model again (K56), as for any
 * reply without a call. The stop after the call is the engine's own: Gemma 4's chat template ends the model's turn at
 * the call's end token, and LiteRT-LM 0.20's Kotlin API has no stop sequences of its own.
 */
object ShortReplies {
    /** A step that acts: a call of about 10–25 tokens, finish with a one-sentence summary well under this. */
    const val ACTION_TOKENS = 96

    /** A step of a run that offers run_plan: a plan of several steps with their words. */
    const val PLAN_TOKENS = 320

    const val RULE = "Short replies: answer with the tool call alone, without words before or after it and without " +
        "thinking aloud. finish's summary is one short sentence with the result and the values you saw."

    /** [instructions] with [RULE] at the end (once). */
    fun instructions(instructions: String): String = if (RULE in instructions) instructions else instructions.trimEnd() + "\n\n" + RULE

    /** The limits of the next reply for a request of [input] with [tools] (see the class comment). */
    fun limits(input: List<InputItem>, tools: List<ToolSpec>): LocalLimits {
        val underWay = input.any { it is InputItem.FunctionOutput }
        val cap = when {
            !underWay -> null
            tools.any { it.name == RUN_PLAN } -> PLAN_TOKENS
            else -> ACTION_TOKENS
        }
        return LocalLimits(maxTokens = cap, noThinking = true)
    }

    /** The name of the whole-plan tool (com.phoneuse.agent.skills.RunPlan.NAME; model/local does not depend on agent/). */
    internal const val RUN_PLAN = "run_plan"
}

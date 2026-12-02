package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.screen.CompressedScreen
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The limit on repeating a failed action (GOLOS K24, F2; owner's spec: no more than two repeats of one failed action).
 * An action is the same when it is the same tool with the same arguments (key order aside). It failed when its result
 * was ERROR, STOPPED, CANCELLED or NOT RUN (for a batch: one of its steps), or when a tap or long press on an element left the screen exactly as it
 * was. After [AgentLimits.MAX_RETRIES] repeats of a failure the next identical call is not run: the model is told to
 * change its plan or report the failure; after [AgentLimits.MAX_REFUSED_REPEATS] such refusals the run ends as FAILED.
 * A success of the action clears its count. A model that keeps asking for the same thing cannot spin to the step limit.
 */
class RepeatGuard(
    private val maxRetries: Int = AgentLimits.MAX_RETRIES,
    private val maxRefused: Int = AgentLimits.MAX_REFUSED_REPEATS,
) {
    private val failures = HashMap<String, Int>()
    var refused = 0
        private set

    /** Null when [call] may run; else the result the model gets instead (the call is not run). */
    fun refusal(call: InputItem.FunctionCall): String? {
        val n = failures[key(call)] ?: return null
        if (n <= maxRetries) return null
        refused++
        return "NOT RUN: this exact action already failed $n times in a row (the limit is ${maxRetries + 1} attempts). " +
            "Do not call it again: try a different way, or finish with success false and say what did not work."
    }

    /** Whether the refusals are used up: the run must end as FAILED. */
    val exhausted: Boolean get() = refused > maxRefused

    /** Records how [call] went; [before] and [after] are the screen it acted on and the one it left. */
    fun record(call: InputItem.FunctionCall, output: String, before: CompressedScreen?, after: CompressedScreen?) {
        val k = key(call)
        if (failed(call.name, output, before, after)) failures[k] = (failures[k] ?: 0) + 1 else failures.remove(k)
    }

    /** How many times in a row [call] failed. */
    fun failures(call: InputItem.FunctionCall): Int = failures[key(call)] ?: 0

    companion object {
        private val FAILED = Regex("^(ERROR|STOPPED|CANCELLED|NOT RUN)")
        private val TOUCH_TOOLS = setOf("tap", "long_press")

        /** A batch's line for a step that did not go through: "2. tap: STOPPED: …" (the batch ends there). */
        private val BATCH_STEP_FAILED = Regex("""(?m)^\d+\. [a-z_]+: (ERROR|STOPPED|CANCELLED)""")

        fun failed(tool: String, output: String, before: CompressedScreen?, after: CompressedScreen?): Boolean {
            if (FAILED.containsMatchIn(output.trimStart())) return true
            if (tool == "batch" && BATCH_STEP_FAILED.containsMatchIn(output.substringBefore("\n\n# Screen"))) return true
            // A touch that changed nothing on the screen did not do what it was for.
            return tool in TOUCH_TOOLS && before != null && after != null && before.packageName == after.packageName &&
                before.text == after.text
        }

        /** The tool and its arguments, with object keys sorted (the same call written in another order is the same). */
        fun key(call: InputItem.FunctionCall): String {
            val args = try {
                canonical(Json.parseToJsonElement(call.argumentsJson))
            } catch (e: Exception) {
                call.argumentsJson.trim()
            }
            return call.name + " " + args
        }

        private fun canonical(e: JsonElement): String = when (e) {
            is JsonObject -> e.entries.sortedBy { it.key }.joinToString(",", "{", "}") { (k, v) -> "\"$k\":" + canonical(v) }
            is JsonArray -> e.joinToString(",", "[", "]") { canonical(it) }
            else -> e.toString()
        }
    }
}

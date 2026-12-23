package com.phoneuse.agent.skills

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.MessengerGuard
import com.phoneuse.agent.RunEvidence
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.arr
import com.phoneuse.agent.enumProp
import com.phoneuse.agent.obj
import com.phoneuse.agent.schema
import com.phoneuse.agent.str
import com.phoneuse.i18n.tr
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.CompressedScreen
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put

/**
 * GOLOS K59: run_plan, the model's whole chain in one call. A local model thinks for seconds before each tap; a task of
 * ten steps never got to the end. With run_plan the model writes the steps once (the [Skill] form: open_app, tap/type by
 * an element's text, description or id, scroll_until, expect, back) and [SkillEngine] goes through them with no model
 * call between them, through the same executor and guards. The model gets one result: every step passed (with the
 * screen at the end), or where the plan and the phone parted (the step, why, the screen there), and plans again from
 * there once ([MAX_FAILED]); then it goes on step by step.
 *
 * Handled by AgentLoop (as delegate), never by the executor: it is offered only when the run has a [SkillBook].
 */
internal class RunPlan(
    private val executor: ToolExecutor,
    private val book: SkillBook?,
    private val lookWaitMs: Int = SkillEngine.LOOK_WAIT_MS,
) {
    /** Plans of this run that stopped on the way. */
    var failed = 0
        private set

    /** What the loop needs back: the tool output for the model, the screen at the end, and whether every step passed. */
    class Result(val output: String, val screen: CompressedScreen?, val ok: Boolean)

    suspend fun FlowCollector<AgentEvent>.run(
        args: JsonObject?,
        evidence: RunEvidence,
        watch: MessengerGuard.Watch?,
        current: CompressedScreen?,
    ): Result {
        if (failed >= MAX_FAILED) return Result(OFF, null, false)
        val plan = try {
            SkillJson.parse(args)
        } catch (e: SkillJson.Bad) {
            return Result("ERROR: invalid plan: ${e.message}. Nothing was done.", null, false)
        }
        emit(AgentEvent.Acting(tr("Plan: ${plan.steps.size} steps", "계획: ${plan.steps.size}단계")))
        val out = with(SkillEngine(executor, evidence, watch, lookWaitMs)) { run(plan, start = current) }
        val screen = out.output.indexOf("# Screen").takeIf { it >= 0 }?.let { "\n\n" + out.output.substring(it) }.orEmpty()
        val doneList = out.done.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")
        if (out.ok) {
            // K90: a PIN pad's keys are never kept, not even of the model's own plan.
            book?.lastPlan = plan.takeUnless { PathBuild.hasPins(it.steps) }
            book?.lastFromPath = false
            return Result("OK: plan done, all ${out.total} steps passed:\n$doneList\nCheck the result on the screen below, then finish.$screen", out.screen, true)
        }
        failed++
        val step = "step ${out.failedAt} of ${out.total} (${SkillEngine.describe(plan.steps[out.failedAt!! - 1], emptyMap())})"
        val before = if (doneList.isEmpty()) "No step before it." else "Done before it:\n$doneList"
        val next = when {
            out.why == SkillEngine.Why.CANCELLED -> "CANCELLED by user. Do not retry: finish and say so."
            out.why == SkillEngine.Why.BANK -> "This is a banking app: Lucirion Voice does not operate it. Finish and tell the user."
            failed >= MAX_FAILED -> "Go on with single steps from the screen below (run_plan is off for this task now)."
            else -> "Plan again from the screen below with one more run_plan, or go on with single steps."
        }
        return Result("STOPPED at $step: ${out.detail}. $before\nNothing after it was done. $next$screen", out.screen, false)
    }

    companion object {
        const val NAME = "run_plan"

        /** Plans that may stop on the way in one run: the first and one plan again (K59: one replanning). */
        const val MAX_FAILED = 2

        const val OFF = "ERROR: run_plan is off for the rest of this task (two plans stopped on the way). Nothing was done. Go on with single steps."

        /** An element by its words (text, description or hint, synonyms), view id and role. */
        private val find = obj(
            "any" to arr(str()),
            "id" to arr(str()),
            "role" to enumProp("Role.", listOf("any", "button", "field", "row")),
        )

        private fun bool() = kotlinx.serialization.json.buildJsonObject { put("type", "boolean") }

        val spec = ToolSpec(
            NAME,
            "Run a whole chain of steps in one call when the way is clear. The app finds each element by its words " +
                "(find.any) and returns one result: all done, or the step that differed with the screen there. Words are " +
                "synonyms such as [\"Поиск\", \"Search\"]; no element numbers or points. At most ${SkillJson.MAX_STEPS} steps. " +
                "Sending, calls, payments and deletions still ask the user on a card.",
            schema(
                required = listOf("steps"),
                props = mapOf(
                    "steps" to arr(
                        obj(
                            "do" to enumProp("Step.", listOf("open_app", "tap", "type", "scroll_until", "expect", "back")),
                            "app" to str(),
                            "find" to find,
                            "text" to str(),
                            "submit" to bool(),
                            "optional" to bool(),
                            "direction" to enumProp("Scroll.", listOf("down", "up")),
                            "has" to find,
                            required = listOf("do"),
                        ),
                    ),
                ),
            ),
        )
    }
}

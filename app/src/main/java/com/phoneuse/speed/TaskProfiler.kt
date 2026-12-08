package com.phoneuse.speed

import com.phoneuse.agent.StepTimings
import com.phoneuse.agent.TaskStatus

/**
 * GOLOS K62: collects one task's [TaskProfile] while it runs. The runner tells it the moments it already knows (the
 * route chosen, each step's [StepTimings], the model's token usage, the check of the result, the end); nothing here
 * changes the run. Thread-safe: the loop and the runner's collector may call from different threads.
 *
 * [clock] in milliseconds; [memoryMb] samples the app's resident memory (read at every step and at the end, the
 * highest is kept); [chargeUah] reads the battery's charge counter (at the start and at the end).
 */
class TaskProfiler(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val memoryMb: () -> Long? = { null },
    private val chargeUah: () -> Long? = { null },
) {
    private val startedAt = clock()
    private val chargeAtStart = runCatching { chargeUah() }.getOrNull()
    private val stages = java.util.EnumMap<Stage, Long>(Stage::class.java)
    private var routedAt: Long? = null
    private var loopEndAt: Long? = null
    private var verifyingAt: Long? = null
    private var steps = 0
    private var restarts = 0
    private var ttft: Long? = null
    private var tokensIn: Int? = null
    private var tokensOut: Int? = null
    private var estimated = false
    private var usageSeen = false
    private var peak: Long? = sample()
    private var end: TaskEnd? = null
    private var brain: String? = null
    private var voice = false

    private fun sample(): Long? = runCatching { memoryMb() }.getOrNull()

    private fun add(stage: Stage, ms: Long) {
        if (ms <= 0) {
            stages.putIfAbsent(stage, 0)
            return
        }
        stages[stage] = (stages[stage] ?: 0) + ms
    }

    private fun peak(mb: Long?) {
        if (mb != null && (peak == null || mb > peak!!)) peak = mb
    }

    /** The task was spoken: recognition took [ms] (from the end of speech to the text); null = typed. */
    @Synchronized fun asr(ms: Long?) {
        if (ms == null) return
        voice = true
        add(Stage.ASR, ms)
    }

    /** The run is about to start its loop (brain chosen, history and memories ready): the routing ends here. */
    @Synchronized fun routed() {
        if (routedAt != null) return
        val now = clock()
        routedAt = now
        add(Stage.ROUTE, now - startedAt)
    }

    /** One agent step's timings ([com.phoneuse.agent.AgentLoop]'s onTimings). */
    @Synchronized fun step(t: StepTimings) {
        steps++
        restarts += t.restarts
        add(Stage.MODEL, t.modelMs)
        val read = t.readMs + t.shotMs
        if (t.tools.isNotEmpty()) {
            add(Stage.READ, read)
            add(Stage.SETTLE, t.settleMs)
            add(Stage.ACTION, (t.toolMs - t.settleMs - read).coerceAtLeast(0))
        }
        if (ttft == null) ttft = t.firstOutputMs ?: t.firstByteMs
        // A provider's own count comes with [usage] (the same figure as t.inputTokens), so it is not added here.
        if (t.inputTokens == null && !usageSeen && t.inputChars > 0) {
            // The phone's model reports no usage: estimated from the characters sent (as the window budget does).
            tokensIn = (tokensIn ?: 0) + t.inputChars / CHARS_PER_TOKEN + 1
            estimated = true
        }
        peak(sample())
    }

    /** The provider's usage of one call (cloud models); replaces the estimate. */
    @Synchronized fun usage(inputTokens: Int, outputTokens: Int) {
        if (estimated) {
            tokensIn = 0
            estimated = false
        }
        usageSeen = true
        tokensIn = (tokensIn ?: 0) + inputTokens
        tokensOut = (tokensOut ?: 0) + outputTokens
    }

    /** The run checks its claimed result now (TaskStatus.VERIFYING). */
    @Synchronized fun status(status: TaskStatus) {
        if (status == TaskStatus.VERIFYING && verifyingAt == null) verifyingAt = clock()
    }

    /** The run finished with [status] (after its check). */
    @Synchronized fun finished(status: TaskStatus) {
        val now = clock()
        loopEndAt = now
        verifyingAt?.let { add(Stage.CHECK, now - it) }
        end = when (status) {
            TaskStatus.COMPLETED -> TaskEnd.DONE
            TaskStatus.PARTIAL -> TaskEnd.PARTIAL
            else -> TaskEnd.FAILED
        }
    }

    /** The run failed (an error, no brain, a refusal). */
    @Synchronized fun failed() {
        if (loopEndAt == null) loopEndAt = clock()
        end = TaskEnd.FAILED
    }

    /** The engine in a few words (a cloud provider and model, «GPU + vision»); no personal data. */
    @Synchronized fun brain(label: String?) {
        if (label != null) brain = label
    }

    /**
     * The task's profile, once it ended. [route] who did it; [cancelled] the user stopped it; [phrase] the start of
     * the task, only when the owner allowed it (see [TaskProfile.phraseOf]).
     */
    @Synchronized fun finish(route: RouteKind, cancelled: Boolean, phrase: String? = null, at: Long = System.currentTimeMillis()): TaskProfile {
        val now = clock()
        peak(sample())
        // A quick command runs inside the loop's start without a model step: its time is the action's.
        if (route == RouteKind.QUICK && steps == 0) {
            val from = routedAt ?: startedAt
            add(Stage.ACTION, (loopEndAt ?: now) - from)
        }
        val charge = chargeAtStart?.let { s -> runCatching { chargeUah() }.getOrNull()?.let { e -> (s - e).takeIf { it >= 0 } } }
        return TaskProfile(
            at = at,
            route = route,
            end = if (cancelled) TaskEnd.CANCELLED else end ?: TaskEnd.FAILED,
            totalMs = (now - startedAt).coerceAtLeast(0),
            stages = LinkedHashMap(stages),
            modelCalls = steps + restarts,
            steps = steps,
            ttftMs = ttft,
            tokensIn = tokensIn,
            tokensOut = tokensOut,
            tokensEstimated = estimated,
            brain = brain,
            chargeUah = charge,
            peakMb = peak,
            voice = voice,
            phrase = phrase,
        )
    }

    companion object {
        /** About 3 characters a token (TokenEstimate's rule for Russian and Korean text). */
        const val CHARS_PER_TOKEN = 3
    }
}

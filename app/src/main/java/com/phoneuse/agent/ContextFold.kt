package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.model.TokenEstimate
import com.phoneuse.model.ToolSpec

/**
 * GOLOS K48: the input budget of a model with a small window (the phone's own, [com.phoneuse.model.ModelClient.contextTokens]).
 * Before each call the agent estimates its input from characters ([TokenEstimate]); past [limit] it folds older steps
 * ([ContextFold]) instead of letting the engine fill its window: LiteRT-LM then ends the turn with an empty reply, and
 * the local prompt drops the oldest messages first, which is the task itself.
 */
internal object ContextBudget {
    /** Room kept for the reply (LocalModelConfig.replyTokens). */
    const val REPLY_TOKENS = 1_024

    /** The share of the rest the input may take: the estimate is rough, and the engine's template adds its own marks. */
    const val SHARE = 0.75

    /** One screenshot in the window (Gemma's visual budget is 280; a little on top). */
    const val IMAGE_TOKENS = 300

    /** The chat template's marks around each message. */
    const val MESSAGE_TOKENS = 4

    fun limit(window: Int): Int = ((window - REPLY_TOKENS).coerceAtLeast(0) * SHARE).toInt()

    /** The estimated tokens of a call: the system prompt, the tool declarations and the input. */
    fun tokens(instructions: String, tools: List<ToolSpec>, input: List<InputItem>): Int =
        TokenEstimate.tokens(instructions) +
            tools.sumOf { TokenEstimate.tokens(it.name) + TokenEstimate.tokens(it.description) + TokenEstimate.tokens(it.parameters.toString()) } +
            input.sumOf { item(it) }

    fun item(it: InputItem): Int = MESSAGE_TOKENS + when (it) {
        is InputItem.UserText -> TokenEstimate.tokens(it.text) + it.images.size * IMAGE_TOKENS
        is InputItem.UserImage -> IMAGE_TOKENS
        is InputItem.AssistantText -> TokenEstimate.tokens(it.text)
        is InputItem.DeveloperText -> TokenEstimate.tokens(it.text)
        is InputItem.FunctionCall -> TokenEstimate.tokens(it.name) + TokenEstimate.tokens(it.argumentsJson)
        is InputItem.FunctionOutput -> TokenEstimate.tokens(it.output)
        // A local model gets no reasoning items; a cloud one is never budgeted here.
        is InputItem.Reasoning -> 0
    }
}

/**
 * GOLOS K48: folds the older steps of a run into one short summary, keeping what the model needs to go on: the task
 * (the user's message and their instructions sent mid-run), the latest plan, the newest screen and the last steps
 * whole. Every older call becomes one line ("- tap {"index":3} → OK ..."), its result's first line after it; older
 * reasoning, words and screen digests go. Model-facing text, in English like the rest of the prompt.
 */
internal object ContextFold {
    const val SUMMARY = "# Earlier steps of this task (folded to fit the phone's model; their screens are gone)"
    const val PLAN = "# Current plan\n"
    const val HISTORY_DROPPED = "[earlier conversation omitted to fit the phone's model]"

    /** The summary keeps the newest lines; each is cut to [LINE_CHARS]. */
    const val MAX_LINES = 24
    const val LINE_CHARS = 160
    const val RESULT_CHARS = 90

    /** The folded input; [moved] maps each old index (and the old size) to its new one (a folded item: the summary's). */
    class Result(val input: List<InputItem>, val moved: IntArray)

    /**
     * Folds [input]'s items after [taskAt] (the user's message) and before [keepFrom] (the first step kept whole).
     * [screenAt] (the newest full screen) and [planAt] (the latest plan's result) are kept as text; [steering] marks
     * the user's mid-run instructions, which are kept too. With [dropHistory] the earlier conversation before the task
     * goes as well (a note says so); a note for the message right before it stays. Null = nothing to fold.
     */
    fun fold(
        input: List<InputItem>,
        taskAt: Int,
        keepFrom: Int,
        screenAt: Int,
        planAt: Int,
        steering: String,
        dropHistory: Boolean = false,
    ): Result? {
        require(taskAt in input.indices) { "taskAt out of range" }
        val from = taskAt + 1
        val until = keepFrom.coerceIn(from, input.size)
        val dropBefore = if (dropHistory) taskAt - (if (taskAt > 0 && input[taskAt - 1] is InputItem.DeveloperText) 1 else 0) else 0
        if (until <= from && dropBefore <= 0) return null

        val names = input.filterIsInstance<InputItem.FunctionCall>().associate { it.callId to it.name }
        // The plan is kept whole below: its call needs no line of its own.
        val planCall = (input.getOrNull(planAt) as? InputItem.FunctionOutput)?.callId
        val lines = ArrayList<String>()
        val lineOfCall = HashMap<String, Int>()
        val kept = ArrayList<Pair<Int, InputItem>>()
        var folded = false
        for (i in from until until) {
            when (val item = input[i]) {
                is InputItem.FunctionCall -> if (item.callId == planCall) folded = true else {
                    lineOfCall[item.callId] = lines.size
                    lines += "- ${item.name} ${item.argumentsJson.take(LINE_CHARS / 2)}"
                    folded = true
                }
                is InputItem.FunctionOutput -> when (i) {
                    planAt -> kept += i to InputItem.UserText(PLAN + item.output)
                    screenAt -> kept += i to InputItem.UserText(item.output)
                    else -> {
                        val at = lineOfCall[item.callId]
                        val result = firstLine(item.output).take(RESULT_CHARS)
                        if (at != null) lines[at] = lines[at] + " → " + result
                        else lines += "- ${names[item.callId] ?: "tool"} → $result"
                        folded = true
                    }
                }
                is InputItem.AssistantText -> {
                    lines += "- said: " + firstLine(item.text).take(RESULT_CHARS)
                    folded = true
                }
                is InputItem.Reasoning -> folded = true
                is InputItem.UserText -> when {
                    item.text.startsWith(SUMMARY) -> {
                        lines.addAll(item.text.removePrefix(SUMMARY).lines().filter { it.isNotBlank() })
                        folded = true
                    }
                    i == screenAt || item.text.startsWith(steering) || item.images.isNotEmpty() -> kept += i to item
                    // Older screen digests, "screen changed" notes and app tips.
                    else -> folded = true
                }
                is InputItem.UserImage, is InputItem.DeveloperText -> kept += i to item
            }
        }
        if (!folded && dropBefore <= 0) return null

        val out = ArrayList<InputItem>(input.size)
        val moved = IntArray(input.size + 1)
        var dropped = false
        for (i in 0 until taskAt) {
            if (i < dropBefore) {
                if (!dropped) {
                    out += InputItem.UserText(HISTORY_DROPPED)
                    dropped = true
                }
                moved[i] = out.size - 1
            } else {
                moved[i] = out.size
                out += input[i]
            }
        }
        moved[taskAt] = out.size
        out += input[taskAt]
        val summaryAt = out.size
        if (lines.isNotEmpty()) {
            val shown = if (lines.size <= MAX_LINES) lines else listOf("- … (${lines.size - MAX_LINES} earlier steps)") + lines.takeLast(MAX_LINES)
            out += InputItem.UserText(SUMMARY + "\n" + shown.joinToString("\n") { it.take(LINE_CHARS) })
        }
        val keptAt = kept.associate { it.first to it.second }
        for (i in from until until) {
            val item = keptAt[i]
            if (item != null) {
                moved[i] = out.size
                out += item
            } else {
                moved[i] = summaryAt.coerceAtMost(out.size)
            }
        }
        for (i in until until input.size) {
            moved[i] = out.size
            out += input[i]
        }
        moved[input.size] = out.size
        return Result(out, moved)
    }

    private fun firstLine(s: String): String = s.trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
}

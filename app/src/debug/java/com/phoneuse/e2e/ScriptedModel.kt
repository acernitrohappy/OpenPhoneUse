package com.phoneuse.e2e

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/*
 * GOLOS K22: the "scripted model" of the agent e2e tests. Debug build only (app/src/debug); it never reaches a
 * release build. It answers the agent loop with tool calls written down in advance and checks, before each answer,
 * that the request carries what the script expects (the tools offered, the screen the engine showed, the result of
 * the last action). Everything it sees and does goes to a journal, which the host script reads back.
 *
 * Script (JSON):
 * {"name": "s2-contact", "steps": [
 *   {"expect": {"tools": ["open_app"], "screen": ["app: com.android.contacts", ["Создать", "Create"]]},
 *    "calls": [{"name": "tap", "args": {"index": {"$label": ["Создать контакт"], "clickable": true}}}],
 *    "text": "optional assistant text", "delay_ms": 0, "repeat": 1, "until": {"output": ["OK"]},
 *    "optional": false, "recheck": 3}
 * ]}
 * expect.tools must all be offered, expect.tools_absent none of them. expect.screen / expect.output / expect.task: every entry must be found (an array entry: any one of its strings),
 * case-insensitively, in the latest screen / the latest tool output / the user's task. expect.absent: none of these.
 * An args value {"$label": ...} becomes the index of the first element of the latest screen whose label contains one
 * of the strings (filters: editable, clickable, nth). A step whose expectation fails first waits for the screen
 * (wait 1500 ms, up to [recheck] times); then an optional step is skipped, any other ends the run with
 * MISMATCH_PREFIX text. A step with repeat > 1 is sent again until it was sent that many times or until's strings are
 * all in the latest tool output.
 */

/** One step of a script; see the file comment. */
class ScriptStep(
    val calls: List<Pair<String, JsonObject>>,
    val text: String? = null,
    val expectTools: List<String> = emptyList(),
    val expectNoTools: List<String> = emptyList(),
    val expectScreen: List<List<String>> = emptyList(),
    val expectOutput: List<List<String>> = emptyList(),
    val expectTask: List<List<String>> = emptyList(),
    val expectAbsent: List<String> = emptyList(),
    val delayMs: Long = 0,
    val repeat: Int = 1,
    val until: List<List<String>> = emptyList(),
    val optional: Boolean = false,
    val recheck: Int = 3,
)

class Script(val name: String, val steps: List<ScriptStep>) {
    companion object {
        fun parse(text: String): Script {
            val root = Json.parseToJsonElement(text).jsonObject
            val steps = root["steps"]?.jsonArray.orEmpty().map { stepOf(it.jsonObject) }
            return Script(root.str("name") ?: "script", steps)
        }

        private fun stepOf(o: JsonObject): ScriptStep {
            val expect = o["expect"] as? JsonObject ?: JsonObject(emptyMap())
            val calls = (o["calls"] as? JsonArray).orEmpty().map {
                val c = it.jsonObject
                (c.str("name") ?: error("call without name")) to (c["args"] as? JsonObject ?: JsonObject(emptyMap()))
            }
            return ScriptStep(
                calls = calls,
                text = o.str("text"),
                expectTools = (expect["tools"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                expectNoTools = (expect["tools_absent"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                expectScreen = groups(expect["screen"]),
                expectOutput = groups(expect["output"]),
                expectTask = groups(expect["task"]),
                expectAbsent = (expect["absent"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                delayMs = (o["delay_ms"] as? JsonPrimitive)?.longOrNull ?: 0,
                repeat = ((o["repeat"] as? JsonPrimitive)?.intOrNull ?: 1).coerceAtLeast(1),
                until = groups((o["until"] as? JsonObject)?.get("output")),
                optional = (o["optional"] as? JsonPrimitive)?.booleanOrNull == true,
                recheck = (o["recheck"] as? JsonPrimitive)?.intOrNull ?: 3,
            )
        }

        /** ["a", ["b", "c"]] -> [[a], [b, c]]: every group must match, a group by any of its strings. */
        private fun groups(e: JsonElement?): List<List<String>> = (e as? JsonArray).orEmpty().map { g ->
            when (g) {
                is JsonArray -> g.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> listOfNotNull(g.contentOrNull)
                else -> emptyList()
            }
        }

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}

/**
 * The scripted [ModelClient]. [journal] receives one JSON object per event. [sleep] waits a step's delay_ms
 * (cancellable: a Stop during it cancels the call, and the step is not counted as sent).
 */
class ScriptedModelClient(
    private val script: Script,
    private val journal: (JsonObject) -> Unit,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) : ModelClient {
    private var index = 0
    private var sent = 0
    private var rechecks = 0
    private var requests = 0
    private var ended = false

    // The calls of the last turn, and whether it was a recheck: the engine may drop a turn (the screen changed while
    // it was "deciding", see AgentLoop's speculation) and ask again, and a dropped turn does not count as sent.
    private var lastCalls: Set<String> = emptySet()
    private var lastWasRecheck = false

    override suspend fun next(
        instructions: String,
        input: List<InputItem>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
    ): ModelTurn {
        val names = tools.map { it.name }
        // A background job (notification analysis, suggestions) asks without the task tools: not part of the script.
        if ("finish" !in names) {
            journal(event("background") { put("tools", names.size) })
            return ModelTurn("", emptyList(), null)
        }
        val request = ++requests
        if (lastCalls.isNotEmpty() && input.none { it is InputItem.FunctionCall && it.callId in lastCalls }) {
            if (lastWasRecheck) rechecks = (rechecks - 1).coerceAtLeast(0) else sent = (sent - 1).coerceAtLeast(0)
            journal(event("dropped") { put("request", request); put("step", index) })
        }
        lastCalls = emptySet()
        val output = lastOutput(input)
        val screen = lastScreen(input)
        journal(
            event("request") {
                put("request", request)
                put("step", index)
                put("tools", names.joinToString(","))
                put("items", input.size)
                put("output", output.take(OUTPUT_CHARS))
            },
        )
        if (ended) return text(MISMATCH_PREFIX + "the script already ended")
        while (true) {
            val step = script.steps.getOrNull(index)
            if (step == null) {
                ended = true
                journal(event("exhausted") { put("request", request) })
                return text(EXHAUSTED)
            }
            if (sent > 0) {
                val done = sent >= step.repeat || (step.until.isNotEmpty() && missing(step.until, output).isEmpty())
                if (done) {
                    advance()
                    continue
                }
            } else {
                val problem = check(step, names, input, output, screen)
                    ?: resolveAll(step, screen).let { (_, error) -> error }
                if (problem != null) {
                    if (rechecks < step.recheck && "wait" in names) {
                        rechecks++
                        journal(event("recheck") { put("step", index); put("why", problem.take(300)) })
                        return turn(request, null, listOf("wait" to buildJsonObject { put("ms", RECHECK_MS) })).also { lastWasRecheck = true }
                    }
                    if (step.optional) {
                        journal(event("skip") { put("step", index); put("why", problem.take(300)) })
                        advance()
                        continue
                    }
                    ended = true
                    journal(
                        event("mismatch") {
                            put("step", index)
                            put("why", problem)
                            put("screen", screen.take(SCREEN_CHARS))
                        },
                    )
                    return text("$MISMATCH_PREFIX step $index: $problem")
                }
            }
            val (calls, error) = resolveAll(step, screen)
            if (error != null) {
                ended = true
                journal(event("mismatch") { put("step", index); put("why", error); put("screen", screen.take(SCREEN_CHARS)) })
                return text("$MISMATCH_PREFIX step $index: $error")
            }
            if (step.delayMs > 0) {
                journal(event("delay") { put("step", index); put("ms", step.delayMs) })
                sleep(step.delayMs)
            }
            sent++
            return turn(request, step.text, calls).also { lastWasRecheck = false }
        }
    }

    private fun advance() {
        index++
        sent = 0
        rechecks = 0
    }

    private fun turn(request: Int, text: String?, calls: List<Pair<String, JsonObject>>): ModelTurn {
        val items = calls.mapIndexed { i, (name, args) -> InputItem.FunctionCall("k22-$request-$i", name, args.toString()) }
        lastCalls = items.map { it.callId }.toSet()
        journal(
            event("turn") {
                put("request", request)
                put("step", index)
                put("calls", JsonArray(items.map { c -> buildJsonObject { put("name", c.name); put("args", c.argumentsJson) } }))
                text?.let { put("text", it) }
            },
        )
        return ModelTurn(text, items, null)
    }

    private fun text(s: String): ModelTurn {
        journal(event("reply") { put("text", s) })
        return ModelTurn(s, emptyList(), null)
    }

    /** What is wrong with the request for [step], or null when it matches. */
    private fun check(step: ScriptStep, tools: List<String>, input: List<InputItem>, output: String, screen: String): String? {
        val absentTools = step.expectTools.filter { it !in tools }
        if (absentTools.isNotEmpty()) return "tools not offered: $absentTools"
        val unexpected = step.expectNoTools.filter { it in tools }
        if (unexpected.isNotEmpty()) return "tools offered that must not be: $unexpected"
        missing(step.expectScreen, screen).takeIf { it.isNotEmpty() }?.let { return "screen lacks $it" }
        missing(step.expectOutput, output).takeIf { it.isNotEmpty() }?.let { return "last output lacks $it" }
        val task = input.filterIsInstance<InputItem.UserText>().joinToString("\n") { it.text }
        missing(step.expectTask, task).takeIf { it.isNotEmpty() }?.let { return "task lacks $it" }
        step.expectAbsent.filter { screen.contains(it, ignoreCase = true) || output.contains(it, ignoreCase = true) }
            .takeIf { it.isNotEmpty() }?.let { return "found what must be absent: $it" }
        return null
    }

    /** The step's calls with every {"$label": …} replaced by an element index of [screen]; or the reason it failed. */
    private fun resolveAll(step: ScriptStep, screen: String): Pair<List<Pair<String, JsonObject>>, String?> {
        val out = ArrayList<Pair<String, JsonObject>>()
        for ((name, args) in step.calls) {
            val resolved = LinkedHashMap<String, JsonElement>()
            for ((k, v) in args) {
                val spec = (v as? JsonObject)?.takeIf { it.containsKey(LABEL) }
                if (spec == null) {
                    resolved[k] = v
                    continue
                }
                val found = ScreenLabels.find(screen, spec) ?: return out to "no element for $spec"
                resolved[k] = JsonPrimitive(found)
            }
            out += name to JsonObject(resolved)
        }
        return out to null
    }

    private fun event(name: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("ev", name)
        put("script", script.name)
        body()
    }

    companion object {
        const val MISMATCH_PREFIX = "K22 SCRIPT MISMATCH:"
        const val EXHAUSTED = "K22 SCRIPT EXHAUSTED"
        const val LABEL = "\$label"
        const val RECHECK_MS = 1500
        private const val OUTPUT_CHARS = 6000
        private const val SCREEN_CHARS = 8000

        /** Strings of [groups] none of whose alternatives is in [hay] (case-insensitive). */
        fun missing(groups: List<List<String>>, hay: String): List<List<String>> =
            groups.filter { g -> g.none { hay.contains(it, ignoreCase = true) } }

        /** The newest tool output or app note (a FunctionOutput or a UserText), or "". */
        fun lastOutput(input: List<InputItem>): String = input.asReversed().firstNotNullOfOrNull {
            when (it) {
                is InputItem.FunctionOutput -> it.output
                is InputItem.UserText -> it.text
                else -> null
            }
        }.orEmpty()

        /** The newest text that carries a screen tree (its "app: " header line), or "". */
        fun lastScreen(input: List<InputItem>): String = input.asReversed().firstNotNullOfOrNull {
            val t = when (it) {
                is InputItem.FunctionOutput -> it.output
                is InputItem.UserText -> it.text
                else -> null
            }
            t?.takeIf { s -> s.startsWith("app: ") || s.contains("\napp: ") }
        }.orEmpty()
    }
}

/** Finds elements in a screen tree as [com.phoneuse.screen.TreeCompressor] writes it: `[n] Class "label" flags (x,y)`. */
object ScreenLabels {
    private val LINE = Regex("""^\[(\d+)] (\S+) "(.*)"(.*)$""")

    /** The index of the [spec]'s element in [screen], or null. */
    fun find(screen: String, spec: JsonObject): Int? {
        val needles = when (val l = spec[ScriptedModelClient.LABEL]) {
            is JsonArray -> l.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOfNotNull(l.contentOrNull)
            else -> emptyList()
        }
        val editable = (spec["editable"] as? JsonPrimitive)?.booleanOrNull == true
        val clickable = (spec["clickable"] as? JsonPrimitive)?.booleanOrNull == true
        val nth = (spec["nth"] as? JsonPrimitive)?.intOrNull ?: 0
        val hits = screen.lineSequence().mapNotNull { LINE.find(it.trim()) }.filter { m ->
            val label = m.groupValues[3]
            val flags = m.groupValues[4]
            needles.any { label.contains(it, ignoreCase = true) } &&
                (!editable || flags.contains(" editable")) &&
                (!clickable || flags.contains(" clickable"))
        }.map { it.groupValues[1].toInt() }.toList()
        return hits.getOrNull(nth)
    }
}

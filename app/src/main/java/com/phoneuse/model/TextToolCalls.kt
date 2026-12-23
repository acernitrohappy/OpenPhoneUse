package com.phoneuse.model

import com.phoneuse.model.local.Gemma4ToolCalls
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * GOLOS K84 (D2, from the phone 09.12): the computer's model (qwen2.5:7b through Ollama, the compact prompt of K31) wrote
 * its call as words — «[scroll direction: up]» — instead of through the function-calling interface; nothing read it, and
 * the user got «Помощник сообщил: [scroll direction: up]» as the answer. The phone's own model had a reader for such text
 * ([Gemma4ToolCalls], K52/K56/K69); a model behind Chat Completions had none.
 *
 * - [recover]: the calls in a reply's words, every shape [Gemma4ToolCalls] reads (Gemma's syntax, a fenced block, JSON,
 *   Python style, K84's square brackets), for the tools the run has only, each checked against its tool's schema
 *   ([validate]), and only when nothing but calls is in the reply (K89): an unknown argument, a missing required one or a value of the wrong type leaves the words as words.
 * - [looksLikeCall]: words that still hold a call of an offered tool that could not be read («[tap index: шестой]»):
 *   never an answer for the user (the loop asks the model once more, as K56 does for a broken call).
 * - [scrub]: such fragments out of what the user sees.
 *
 * A recovered call runs exactly as one through the interface: the executor, RiskGuard and its cards, MessengerGuard,
 * CloudScreenGuard. Pure: no Android.
 */
object TextToolCalls {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The calls [text] consists of (the second value is always null since K89), or null when there is none to run or
     * other words stand around them. [specs]: the tools this run may call
     * (their full schemas). Every call must pass [validate]; when one does not, nothing is taken (the words stay whole).
     */
    fun recover(text: String?, specs: List<ToolSpec>): Pair<List<InputItem.FunctionCall>, String?>? {
        if (text.isNullOrBlank() || specs.isEmpty()) return null
        val byName = specs.associateBy { it.name }
        val (calls, rest) = Gemma4ToolCalls.extract(Gemma4ToolCalls.splitThinking(text).first, byName.keys)
        if (calls.isEmpty()) return null
        // K89 (S10): the call must be the whole reply; one inside words may be a quoted message («Иван пишет: [tap …]»).
        if (!onlyWrapping(rest)) return null
        val checked = calls.map { c -> byName[c.name]?.let { validate(c.name, c.argumentsJson, it) } ?: return null }
        val n = seq.incrementAndGet()
        val out = checked.mapIndexed { i, (name, args) -> InputItem.FunctionCall("text_call_${n}_$i", name, args) }
        return out to null
    }

    /** K89 (S10): whether [rest], what is left of a reply without its calls, has no words of its own. */
    internal fun onlyWrapping(rest: String): Boolean = CallMarkers.scrub(rest).replace(WRAPPING, "").isBlank()

    /** What may stand around a call that is the whole reply: fences with their language, tags, stray punctuation. */
    private val WRAPPING = Regex("""```[ \t]*[A-Za-z_]*|</?(?:tool_calls?|function_calls?|tools?)>|[\s`;,.]+""")

    /** Call ids of recovered calls: unique within the process, as the interface's own are. */
    private val seq = java.util.concurrent.atomic.AtomicLong()

    /**
     * [argumentsJson] of [name] as [spec] declares it, or null: only declared arguments, every required one present, each
     * value of its type (a number or a yes/no written as text is taken as one: «"6"» for an integer; a number for a
     * string), one of its enum's values when it has one (in any case). The arguments as JSON text, with the values fixed.
     */
    fun validate(name: String, argumentsJson: String, spec: ToolSpec): Pair<String, String>? {
        val args = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull() ?: return null
        val props = spec.parameters["properties"] as? JsonObject ?: JsonObject(emptyMap())
        val required = (spec.parameters["required"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        if (required.any { it !in args }) return null
        val fixed = LinkedHashMap<String, JsonElement>()
        for ((key, value) in args) {
            val schema = props[key] as? JsonObject ?: return null
            fixed[key] = typed(value, schema) ?: return null
        }
        return name to JsonObject(fixed).toString()
    }

    /** [value] as [schema]'s type, or null when it is not one. */
    private fun typed(value: JsonElement, schema: JsonObject): JsonElement? {
        val type = (schema["type"] as? JsonPrimitive)?.contentOrNull
        val enum = (schema["enum"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val p = value as? JsonPrimitive
        val v: JsonElement = when (type) {
            "integer" -> {
                val n = p?.longOrNull ?: p?.contentOrNull?.trim()?.toLongOrNull() ?: p?.doubleOrNull?.takeIf { it % 1.0 == 0.0 }?.toLong() ?: return null
                JsonPrimitive(n)
            }
            "number" -> JsonPrimitive(p?.doubleOrNull ?: p?.contentOrNull?.trim()?.replace(',', '.')?.toDoubleOrNull() ?: return null)
            "boolean" -> JsonPrimitive(p?.booleanOrNull ?: when (p?.contentOrNull?.trim()?.lowercase()) { "true", "yes", "да" -> true; "false", "no", "нет" -> false; else -> return null })
            "string" -> if (p == null || p is kotlinx.serialization.json.JsonNull) return null else JsonPrimitive(p.content)
            "array" -> value as? JsonArray ?: return null
            "object" -> value as? JsonObject ?: return null
            else -> value
        }
        if (enum != null) {
            val s = (v as? JsonPrimitive)?.contentOrNull ?: return null
            return enum.firstOrNull { it.equals(s.trim(), ignoreCase = true) }?.let { JsonPrimitive(it) }
        }
        return v
    }

    /**
     * Whether [text] still holds what reads as a call of one of [names]: `[name …]`, `name(…)` and `name{…}` (no space before the bracket: «tap (the button)» is words), or
     * `"name": "<name>"`. Ordinary words never do: the name must be one of the run's tools, as written in code.
     */
    fun looksLikeCall(text: String?, names: Collection<String>): Boolean {
        if (text.isNullOrBlank() || names.isEmpty()) return false
        return pattern(names).containsMatchIn(text)
    }

    /** [text] without the fragments [looksLikeCall] finds; spaces tidied. */
    fun scrub(text: String, names: Collection<String>): String {
        if (!looksLikeCall(text, names)) return text
        return text.replace(fragment(names), " ").replace(Regex("[ \\t]+"), " ").replace(Regex(" *\\n *"), "\n").trim()
    }

    private fun alternatives(names: Collection<String>) = names.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

    private fun pattern(names: Collection<String>): Regex {
        val n = alternatives(names)
        return Regex("""\[\s*(?:$n)(?![A-Za-z0-9_])|(?<![A-Za-z0-9_.])(?:$n)[({]|"(?:name|tool|function)"\s*:\s*"(?:$n)"""")
    }

    private fun fragment(names: Collection<String>): Regex {
        val n = alternatives(names)
        return Regex("""\[\s*(?:$n)(?![A-Za-z0-9_])[^\]]*\]?|(?<![A-Za-z0-9_.])(?:$n)\([^)\n]*\)?|(?<![A-Za-z0-9_.])(?:$n)\{[^}\n]*\}?|\{[^{}]*"(?:name|tool|function)"\s*:\s*"(?:$n)"[^\n]*""")
    }
}

package com.phoneuse.model.local

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/*
 * Tool calls written as text. LiteRT-LM normally parses Gemma 4's calls itself (Message.toolCalls), but when its
 * parser rejects one it fails the turn, and a small model sometimes writes the call into plain text. Both leave the
 * call in the reply text in Gemma 4's own syntax, which this reads:
 *
 *   <|tool_call>call:tap{x:120,label:<|"|>OK<|"|>}<tool_call|>
 *
 * Keys are bare, strings sit between <|"|> marks, numbers, booleans, arrays and objects are as in JSON. The idea of
 * a text fallback follows PokeClaw (Apache 2.0, github.com/agents-io/PokeClaw); this code is written anew.
 */
internal object Gemma4ToolCalls {
    private const val START = "<|tool_call>"
    private const val END = "<tool_call|>"
    private const val QUOTE = "<|\"|>"

    /** A JSON call inside <tool_call>...</tool_call>, which some fine-tunes write instead. */
    private val JSON_CALL = Regex("""<tool_call>\s*(\{.*?\})\s*</tool_call>""", RegexOption.DOT_MATCHES_ALL)

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The model's raw reply in LiteRT-LM's parse error ("Failed to parse tool calls from code block: …\nfull
     * response: …\nerror: …"): only the response, never the parser's error text (GOLOS K48: it read as the answer).
     */
    fun rawReply(msg: String): String =
        if (!msg.contains("full response: ")) msg.substringAfter("response: ", msg).substringBefore("code block:")
        else msg.substringAfter("full response: ").substringBeforeLast("\nerror: ")

    /** The calls in [text] and the text without them (trimmed). Calls that do not parse are left in the text. */
    fun extract(text: String): Pair<List<LocalCall>, String> {
        if (!text.contains("tool_call")) return emptyList<LocalCall>() to text
        val calls = ArrayList<LocalCall>()
        val rest = StringBuilder()
        var i = 0
        while (i < text.length) {
            val start = text.indexOf(START, i)
            if (start < 0) {
                rest.append(text, i, text.length)
                break
            }
            rest.append(text, i, start)
            val bodyStart = start + START.length
            val end = text.indexOf(END, bodyStart).let { if (it < 0) text.length else it }
            val call = parseNative(text.substring(bodyStart, end))
            if (call != null) calls += call else rest.append(text, start, minOf(text.length, end + END.length))
            i = minOf(text.length, end + END.length)
        }
        var remaining = rest.toString()
        for (m in JSON_CALL.findAll(remaining).toList()) {
            parseJsonCall(m.groupValues[1])?.let {
                calls += it
                remaining = remaining.replace(m.value, "")
            }
        }
        return calls to remaining.trim()
    }

    /** `call:name{...}` to a call; null if it does not parse. */
    fun parseNative(body: String): LocalCall? {
        val b = body.trim().removePrefix("call:").trim()
        val brace = b.indexOf('{')
        val name = (if (brace < 0) b else b.substring(0, brace)).trim()
        if (name.isEmpty() || !name.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) return null
        if (brace < 0) return LocalCall(name, "{}")
        val args = toJson(b.substring(brace)) ?: return null
        return runCatching { json.parseToJsonElement(args).jsonObject }.getOrNull()?.let { LocalCall(name, it.toString()) }
    }

    private fun parseJsonCall(text: String): LocalCall? = runCatching {
        val obj = json.parseToJsonElement(text).jsonObject
        val name = (obj["name"] as? JsonPrimitive)?.content ?: return null
        val args = when (val a = obj["arguments"] ?: obj["parameters"]) {
            is JsonObject -> a
            is JsonPrimitive -> if (a.isString) json.parseToJsonElement(a.content).jsonObject else JsonObject(emptyMap())
            else -> JsonObject(emptyMap())
        }
        LocalCall(name, args.toString())
    }.getOrNull()

    /** Gemma 4's argument syntax to JSON text; null when it is malformed. */
    fun toJson(src: String): String? {
        val out = StringBuilder()
        var i = 0
        while (i < src.length) {
            when {
                src.startsWith(QUOTE, i) -> {
                    val close = src.indexOf(QUOTE, i + QUOTE.length)
                    if (close < 0) return null
                    out.append(JsonPrimitive(src.substring(i + QUOTE.length, close)).toString())
                    i = close + QUOTE.length
                }
                src[i] == '"' -> {
                    // A JSON string written with plain quotes: copy it with its escapes.
                    var j = i + 1
                    while (j < src.length && src[j] != '"') j += if (src[j] == '\\') 2 else 1
                    if (j >= src.length) return null
                    out.append(src, i, j + 1)
                    i = j + 1
                }
                src[i] in "{}[],:" -> out.append(src[i++])
                src[i].isWhitespace() -> i++
                else -> {
                    var j = i
                    while (j < src.length && src[j] !in "{}[],:" && !src.startsWith(QUOTE, j)) j++
                    val word = src.substring(i, j).trim()
                    val isKey = src.drop(j).trimStart().startsWith(":")
                    out.append(if (!isKey && literal(word)) word else JsonPrimitive(word).toString())
                    i = j
                }
            }
        }
        return out.toString()
    }

    private val NUMBER = Regex("""-?\d+(\.\d+)?([eE][+-]?\d+)?""")

    private fun literal(word: String) = word == "true" || word == "false" || word == "null" || NUMBER.matches(word)
}

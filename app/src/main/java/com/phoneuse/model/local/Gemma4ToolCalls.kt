package com.phoneuse.model.local

import com.phoneuse.model.TextToolCalls
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
 *
 * GOLOS K52: a small model also writes its call in other shapes, which are read only for the tools the run offered
 * ([extract] with `known`), so that prose is never taken for a call:
 *   - the same syntax with its special tokens lost: `call:tap{index:6}`;
 *   - a fenced block: ```tool_code / ```tool_call / ```json / ```python / ``` with a call inside;
 *   - Python style, as Gemma 3 wrote: `tap(index=6)`, `print(default_api.tap(index=6))`, alone on its line;
 *   - JSON: {"name":"tap","arguments":{…}} (also "parameters"/"args", OpenAI's {"function":{…}}, {"tool_calls":[…]},
 *     {"tap":{…}}), bare or in a block.
 * GOLOS K69 («Короткие ответы модели», [ShortReplies]): a model told to write the call alone may also drop `call:` —
 * `tap{index:6}`, the tool's name right before its braces: read for the offered names only, like the shapes above.
 * Gemma 4's thinking (<|channel>thought …<channel|>) that reached the text is split off first ([splitThinking]).
 * GOLOS K84 (D2, from the phone 09.12: qwen2.5:7b on the computer through Ollama): a call in square brackets, as the screen's
 * «[7] "Save"» lines look — `[scroll direction: up]`, `[tap index: 6]`, `[open_app name: Настройки]`, `[scroll(direction="up")]`,
 * `[scroll {"direction":"up"}]`, also over several lines — read for the offered names only ([bracketCall]).
 */
internal object Gemma4ToolCalls {
    private const val START = "<|tool_call>"
    private const val END = "<tool_call|>"
    private const val QUOTE = "<|\"|>"
    private const val CHANNEL_START = "<|channel>"
    private const val CHANNEL_END = "<channel|>"

    /** A JSON call inside <tool_call>...</tool_call>, which some fine-tunes write instead. */
    private val JSON_CALL = Regex("""<tool_call>\s*(\{.*?\})\s*</tool_call>""", RegexOption.DOT_MATCHES_ALL)

    /** A fenced block: its language word and its body. */
    private val FENCE = Regex("""```[ \t]*([A-Za-z_]*)[^\n`]*\n?(.*?)```""", RegexOption.DOT_MATCHES_ALL)

    /** `call:name{` of the native syntax without its special tokens (not inside another word, e.g. «recall:»). */
    private val BARE_NATIVE = Regex("""(?<![A-Za-z0-9_])call:\s*([A-Za-z_][A-Za-z0-9_.\-]*)\s*\{""")

    /** K69: `name{` of an offered tool without `call:` (not after a letter, a dot, a colon or a quote: never JSON's `"tap":{`). */
    private val SHORT_NATIVE = Regex("""(?<![A-Za-z0-9_.:"'])([A-Za-z_][A-Za-z0-9_]*)[ \t]*\{""")

    /** A Python-style call alone on its line, optionally inside print(...). */
    private val PY_LINE = Regex("""^\s*(?:print\s*\(\s*)?((?:[A-Za-z_]\w*\.)?[A-Za-z_]\w*)\s*\((.*)\)\s*\)?\s*;?\s*$""")

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The model's raw reply in LiteRT-LM's parse error ("Failed to parse tool calls from code block: …\nfull
     * response: …\nerror: …"): only the response, never the parser's error text (GOLOS K48: it read as the answer).
     */
    fun rawReply(msg: String): String =
        if (!msg.contains("full response: ")) msg.substringAfter("response: ", msg).substringBefore("code block:")
        else msg.substringAfter("full response: ").substringBeforeLast("\nerror: ")

    /**
     * K52: [text] without Gemma 4's thinking blocks, and those blocks' text (without the «thought» word). A block left
     * open ends at a tool call (the model's call ends its thinking) or at the end of the text.
     */
    fun splitThinking(text: String): Pair<String, String> {
        if (!text.contains(CHANNEL_START)) return text to ""
        val rest = StringBuilder()
        val thought = StringBuilder()
        var i = 0
        while (i < text.length) {
            val s = text.indexOf(CHANNEL_START, i)
            if (s < 0) {
                rest.append(text, i, text.length)
                break
            }
            rest.append(text, i, s)
            val bodyStart = s + CHANNEL_START.length
            val close = text.indexOf(CHANNEL_END, bodyStart)
            val call = text.indexOf(START, bodyStart)
            val end = when {
                close >= 0 && (call < 0 || close < call) -> close
                call >= 0 -> call
                else -> text.length
            }
            val body = text.substring(bodyStart, end).removePrefix("thought").trimStart('\n', ' ')
            if (thought.isNotEmpty() && body.isNotEmpty()) thought.append('\n')
            thought.append(body)
            i = if (end == close) close + CHANNEL_END.length else end
        }
        return rest.toString().trim() to thought.toString().trim()
    }

    /**
     * K52: a whole reply as the agent takes it: the engine's calls and those in its text (every shape, for [known]),
     * and the text without them or Gemma 4's thinking. K48: when there is neither a call nor text, a call written in
     * the thinking (the engine's channel or a block that reached the text) is still the model's step.
     *
     * GOLOS K89 (S10): a call among other words may be a quoted message («Иван прислал: [tap index: 5]»): only the
     * model's own calls are taken ([ownCalls]); else the words stay whole and the loop asks for the call alone.
     */
    fun read(reply: LocalReply, known: Set<String>): Pair<List<LocalCall>, String> {
        val (visible, leaked) = splitThinking(reply.text)
        val (textCalls, text) = ownCalls(visible, reply.text, known)
        val found = reply.calls + textCalls
        if (found.isNotEmpty() || text.isNotEmpty()) return found to text
        val thought = listOf(reply.thought, leaked).filter { it.isNotBlank() }.joinToString("\n")
        return (if (thought.isBlank()) emptyList() else thoughtCalls(thought, known)) to text
    }

    /** K89: the marks of a call that words never carry: Gemma's tokens, <tool_call>, a ```tool_code / ```tool_call block. */
    private val MARK = Regex("""<\|(?:tool_call|call)>|<tool_call>|```[ \t]*(?:tool_code|tool_call)\b""")

    /** A thinking block that was closed: what stands in it is no lead-in of the call after it. */
    private val CLOSED_THOUGHT = Regex("""<\|channel>(?:(?!<\|channel>|<\|tool_call>).)*?<channel\|>""", RegexOption.DOT_MATCHES_ALL)

    /**
     * K89 (S10): the calls of [visible] (the reply [raw] without its thinking) that are the model's own, and the words
     * left: every shape when the reply is nothing but calls; a marked one ([MARK]) also at the end of the reply, after a
     * finished sentence. Otherwise no call, and [visible] whole.
     */
    private fun ownCalls(visible: String, raw: String, known: Set<String>): Pair<List<LocalCall>, String> {
        val (calls, rest) = extract(visible, known)
        if (calls.isEmpty()) return calls to rest
        val said = raw.replace(CLOSED_THOUGHT, "")
        // An open thinking block that the call ended: its last words lead the call in («Иван прислал: <|tool_call>…»).
        val open = said.contains(CHANNEL_START)
        val own = if (TextToolCalls.onlyWrapping(rest) && !open) true else endsWithMarked(said, calls.size, known)
        return if (own) calls to rest else emptyList<LocalCall>() to visible.trim()
    }

    /** Whether [text] ends with [count] marked calls and nothing else after a finished sentence. */
    private fun endsWithMarked(text: String, count: Int, known: Set<String>): Boolean {
        val at = MARK.find(text)?.range?.first ?: return false
        val (calls, rest) = extract(text.substring(at), known)
        return calls.size == count && TextToolCalls.onlyWrapping(rest) && finished(text.substring(0, at))
    }

    /** Whether the words [before] a call are over: a full stop or a line of its own, never a colon or an open quote. */
    private fun finished(before: String): Boolean {
        val words = before.trimEnd()
        val last = words.lastOrNull() ?: return true
        if (words.count { it == '«' } > words.count { it == '»' } || words.count { it == '“' } > words.count { it == '”' } || words.count { it == '"' } % 2 == 1) return false
        return last in ".!?…" || '\n' in before.substring(words.length) && (last.isLetterOrDigit() || last in ")]}»”\"")
    }

    /**
     * K89 (S10): a call written in the thinking of a reply without words: the thinking is nothing but calls, or it ends
     * with a marked call or with `call:name{…}` on its last line, after a finished sentence.
     */
    private fun thoughtCalls(thought: String, known: Set<String>): List<LocalCall> {
        val (calls, rest) = extract(thought, known)
        if (calls.isEmpty() || TextToolCalls.onlyWrapping(rest) || endsWithMarked(thought, calls.size, known)) return calls
        val line = thought.trimEnd().lastIndexOf('\n') + 1
        val last = thought.substring(line)
        if (!last.trimStart().startsWith("call:") || !finished(thought.substring(0, line))) return emptyList()
        return extract(last, known).let { (c, r) -> if (TextToolCalls.onlyWrapping(r)) c else emptyList() }
    }

    /**
     * The calls in [text] and the text without them (trimmed). Calls that do not parse are left in the text. With
     * [known] (the names of the tools this run offered, K52) the looser shapes are read too, for those names only.
     */
    fun extract(text: String, known: Set<String>? = null): Pair<List<LocalCall>, String> {
        val (strict, rest) = extractStrict(text)
        if (known.isNullOrEmpty()) return strict to rest
        val (loose, left) = extractLoose(rest, known)
        return (strict + loose) to left
    }

    private fun extractStrict(text: String): Pair<List<LocalCall>, String> {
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

    /** K52: the looser shapes (see the file's comment), for the names in [known] only. */
    private fun extractLoose(text: String, known: Set<String>): Pair<List<LocalCall>, String> {
        val calls = ArrayList<LocalCall>()
        var rest = text
        // 1. Fenced blocks: a block whose every call parses is taken out whole.
        for (m in FENCE.findAll(rest).toList()) {
            val found = callsIn(m.groupValues[2], known)
            if (found.isNotEmpty()) {
                calls += found
                rest = rest.replaceFirst(m.value, "")
            }
        }
        // 1b. K84: a call in square brackets: `[scroll direction: up]`, `[tap index: 6]`.
        run {
            val out = StringBuilder()
            var i = 0
            while (true) {
                val m = BRACKET_START.find(rest, i) ?: break
                val close = rest.indexOf(']', m.range.last + 1)
                val nested = rest.indexOf('[', m.range.last + 1)
                val call = if (close >= 0 && (nested < 0 || nested > close)) bracketCall(rest.substring(m.range.first, close + 1), known) else null
                if (call == null) {
                    out.append(rest, i, m.range.last + 1)
                    i = m.range.last + 1
                    continue
                }
                out.append(rest, i, m.range.first)
                calls += call
                i = close + 1
            }
            out.append(rest, minOf(i, rest.length), rest.length)
            rest = out.toString()
        }
        // 2. The native syntax without its tokens.
        run {
            val out = StringBuilder()
            var i = 0
            while (true) {
                val m = BARE_NATIVE.find(rest, i) ?: break
                val open = m.range.last
                val close = matching(rest, open)
                val call = close?.let { parseNative(rest.substring(m.range.first, it + 1))?.let { c -> named(c, known) } }
                if (call == null) {
                    // K56 (D10): a broken nested call «call:tap{index:tap{index:3,x:…}»: its innermost arguments, when that
                    // is unambiguous; else it stays in the text (and the loop asks the model again).
                    val fixed = nested(rest, m.range.first, m.groupValues[1], known)
                    if (fixed != null) {
                        // The opening token in front of it («<|call>», «<|tool_call>») goes with the call.
                        out.append(rest.substring(i, m.range.first).replace(Regex("""<\|(?:tool_call|call)>\s*$"""), ""))
                        calls += fixed.first
                        i = fixed.second
                        continue
                    }
                    if (close == null) break
                    out.append(rest, i, close + 1)
                    i = close + 1
                    continue
                }
                var end = close!! + 1
                // A stray ')' after the call (vLLM's parser notes the model writes one sometimes).
                if (end < rest.length && rest[end] == ')') end++
                out.append(rest, i, m.range.first)
                calls += call
                i = end
            }
            out.append(rest, minOf(i, rest.length), rest.length)
            rest = out.toString()
        }
        // 2b. K69: the native syntax without `call:` either, for the offered names only.
        run {
            val out = StringBuilder()
            var i = 0
            while (true) {
                val m = SHORT_NATIVE.find(rest, i) ?: break
                val name = m.groupValues[1]
                val close = if (name in known) matching(rest, m.range.last) else null
                val call = close?.let { parseNative("call:" + rest.substring(m.range.first, it + 1))?.let { c -> named(c, known) } }
                if (call == null) {
                    out.append(rest, i, m.range.last + 1)
                    i = m.range.last + 1
                    continue
                }
                var end = close!! + 1
                if (end < rest.length && rest[end] == ')') end++
                out.append(rest, i, m.range.first)
                calls += call
                i = end
            }
            out.append(rest, minOf(i, rest.length), rest.length)
            rest = out.toString()
        }
        // 3. Bare JSON objects that are calls.
        run {
            var i = 0
            val out = StringBuilder()
            while (i < rest.length) {
                val brace = listOf(rest.indexOf('{', i), rest.indexOf('[', i)).filter { it >= 0 }.minOrNull() ?: break
                val close = matching(rest, brace)
                val found = close?.let { jsonCalls(rest.substring(brace, it + 1), known) }.orEmpty()
                if (close != null && found.isNotEmpty()) {
                    out.append(rest, i, brace)
                    calls += found
                    i = close + 1
                } else {
                    out.append(rest, i, brace + 1)
                    i = brace + 1
                }
            }
            if (i < rest.length) out.append(rest, i, rest.length)
            rest = out.toString()
        }
        // 4. A Python-style call alone on its line.
        val lines = rest.lines().filter { line ->
            val call = pythonCall(line, known)
            if (call != null) calls += call
            call == null
        }
        rest = lines.joinToString("\n")
        return calls to rest.trim()
    }

    /** K84: the tools a bracketed call may name without arguments. */
    private val BARE_BRACKET = setOf("get_screen")

    /** K84: `[name` of a bracketed call (the name right after the bracket). */
    private val BRACKET_START = Regex("""\[\s*([A-Za-z_][A-Za-z0-9_]*)(?![A-Za-z0-9_])""")

    /**
     * `key: value` / `key=value` of a bracketed call: where each key starts (after the start, a comma, a space or a line
     * break). Keys are lower case, as every tool's arguments are: «Google Play: Маркет» stays one value.
     */
    private val BRACKET_KEY = Regex("""(?:^|[\s,;]+)([a-z_][a-z0-9_]*)\s*[:=]\s*""")

    /**
     * K84: `[name key: value, key2: value2]` (also `key=value`, values quoted or bare, over several lines), `[name]`,
     * `[name(key="value")]`, `[name {"key": "value"}]`, `[name: key=value]` as a call of an offered tool; null otherwise
     * (an unknown name, a positional value, malformed arguments).
     */
    internal fun bracketCall(text: String, known: Set<String>): LocalCall? {
        val t = text.trim()
        if (!t.startsWith("[") || !t.endsWith("]")) return null
        val inner = t.substring(1, t.length - 1).trim()
        val name = Regex("""^[A-Za-z_][A-Za-z0-9_]*""").find(inner)?.value ?: return null
        if (name !in known) return null
        var args = inner.substring(name.length).trim()
        // `[scroll: direction=up]`: a colon right after the name is only a separator.
        if (args.startsWith(":") && !args.startsWith("::")) args = args.substring(1).trim()
        // `[get_screen]`: only a tool that takes nothing; «[tap]» or «[finish]» in words is not a call.
        if (args.isEmpty()) return if (name in BARE_BRACKET) LocalCall(name, "{}") else null
        if (args.startsWith("(") && args.endsWith(")")) return pythonArgs(args.substring(1, args.length - 1))?.let { LocalCall(name, it) }
        if (args.startsWith("{") && args.endsWith("}")) {
            val obj = runCatching { json.parseToJsonElement(args).jsonObject }.getOrNull()
                ?: toJson(args)?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
            return obj?.let { LocalCall(name, it.toString()) }
        }
        val keys = BRACKET_KEY.findAll(args).toList()
        // Anything before the first key is a positional value: not a call we can read.
        if (keys.isEmpty() || args.substring(0, keys.first().range.first).isNotBlank()) return null
        val obj = LinkedHashMap<String, JsonElement>()
        for ((k, m) in keys.withIndex()) {
            val end = keys.getOrNull(k + 1)?.range?.first ?: args.length
            val raw = args.substring(m.range.last + 1, end).trim().trimEnd(',', ';').trim()
            val key = m.groupValues[1]
            if (raw.isEmpty() || key in obj) return null
            obj[key] = bracketValue(raw)
        }
        return LocalCall(name, JsonObject(obj).toString())
    }

    /** A bracketed call's value: a quoted string as it is, a number, true / false / null, else the bare text. */
    private fun bracketValue(raw: String): JsonElement {
        val quoted = listOf("\"" to "\"", "'" to "'", "«" to "»", "“" to "”").firstOrNull { (a, b) -> raw.length >= 2 && raw.startsWith(a) && raw.endsWith(b) }
        if (quoted != null) return JsonPrimitive(raw.substring(1, raw.length - 1))
        return when {
            raw == "true" || raw == "false" -> JsonPrimitive(raw.toBoolean())
            raw == "null" -> kotlinx.serialization.json.JsonNull
            NUMBER.matches(raw) -> raw.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(raw.toDouble())
            else -> JsonPrimitive(raw)
        }
    }

    /** The calls in one fenced block's [body] (native, JSON or Python style), empty when any part of it is not one. */
    private fun callsIn(body: String, known: Set<String>): List<LocalCall> {
        val b = body.trim()
        if (b.isEmpty()) return emptyList()
        jsonCalls(b, known).takeIf { it.isNotEmpty() }?.let { return it }
        val bare = BARE_NATIVE.findAll(b).mapNotNull { m ->
            matching(b, m.range.last)?.let { close -> parseNative(b.substring(m.range.first, close + 1))?.let { named(it, known) } }
        }.toList()
        if (bare.isNotEmpty()) return bare
        val lines = b.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val py = lines.map { pythonCall(it, known) }
        return if (py.isNotEmpty() && py.all { it != null }) py.filterNotNull() else emptyList()
    }

    /**
     * K56 (D10, from the phone): `call:tap{index:tap{index:3,x:…78}` — the model wrote the tool again inside its own
     * arguments and never closed the outer brace. The call at [start] of [s] (named [name]) is read from its innermost
     * arguments when that is unambiguous: every level before it is `key:<the same tool>{`, the innermost has no braces of
     * its own and nothing but closing braces follows it on the line. Arguments cut short («…78») go; a lone x or y next
     * to an index goes too (a point needs both). Returns the call and where its text ends (after `<tool_call|>`), or null.
     */
    internal fun nested(s: String, start: Int, name: String, known: Set<String>): Pair<LocalCall, Int>? {
        val brace = s.indexOf('{', start).takeIf { it >= 0 } ?: return null
        val lineEnd = s.indexOf('\n', brace).let { if (it < 0) s.length else it }
        val tokenAt = listOf(s.indexOf(END, brace), Regex("""<\|(?!"\|>)""").find(s, brace)?.range?.first ?: -1).filter { it in 0 until lineEnd }.minOrNull()
        val segEnd = tokenAt ?: lineEnd
        val body = s.substring(brace, segEnd)
        val prefix = Regex("""^\{(?:\s*[A-Za-z_]\w*\s*:\s*""" + Regex.escape(name) + """\s*\{)+""").find(body) ?: return null
        val inner = body.substring(prefix.range.last)
        val close = inner.indexOf('}')
        val args = if (close < 0) "$inner}" else inner.substring(0, close + 1)
        if (args.drop(1).any { it == '{' || it == '[' }) return null
        if (close >= 0 && inner.substring(close + 1).any { it != '}' && it != ')' && !it.isWhitespace() }) return null
        val call = parseNative("call:$name$args")?.let { named(it, known) } ?: return null
        val obj = runCatching { json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrNull() ?: return null
        var kept = obj.filterValues { v -> !(v is JsonPrimitive && v.isString && (v.content.contains('…') || v.content.contains("..."))) }
        if ("index" in kept && (("x" in kept) != ("y" in kept))) kept = kept - "x" - "y"
        if (kept.isEmpty()) return null
        val end = if (tokenAt != null && s.startsWith(END, tokenAt)) tokenAt + END.length else segEnd
        return call.copy(argumentsJson = JsonObject(kept).toString()) to end
    }

    /** [call] with its name as the run offers it («default_api.tap» → «tap»), or null when it is not offered. */
    private fun named(call: LocalCall, known: Set<String>): LocalCall? {
        if (call.name in known) return call
        val short = call.name.substringAfterLast('.')
        return if (short in known) call.copy(name = short) else null
    }

    /** `name(key=value, …)` (or inside print(...)) as a call of an offered tool; null otherwise. */
    fun pythonCall(line: String, known: Set<String>): LocalCall? {
        val m = PY_LINE.matchEntire(line.trim()) ?: return null
        val name = m.groupValues[1].substringAfterLast('.')
        if (name !in known) return null
        var args = m.groupValues[2].trim()
        // print(tap(index=6)) leaves one ')' of print's in the arguments when the regex took the inner one.
        if (args.count { it == '(' } < args.count { it == ')' } && args.endsWith(")")) args = args.dropLast(1)
        val obj = pythonArgs(args) ?: return null
        return LocalCall(name, obj)
    }

    /** Python keyword arguments to a JSON object's text; null for positional arguments or malformed text. */
    fun pythonArgs(src: String): String? {
        if (src.isBlank()) return "{}"
        val out = StringBuilder("{")
        var i = 0
        var expectKey = true
        var depth = 0
        while (i < src.length) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    val sb = StringBuilder()
                    while (j < src.length && src[j] != c) {
                        if (src[j] == '\\' && j + 1 < src.length) {
                            sb.append(
                                when (val e = src[j + 1]) {
                                    'n' -> '\n'
                                    't' -> '\t'
                                    else -> e
                                },
                            )
                            j += 2
                        } else {
                            sb.append(src[j++])
                        }
                    }
                    if (j >= src.length) return null
                    if (depth == 0 && expectKey) return null
                    out.append(JsonPrimitive(sb.toString()).toString())
                    i = j + 1
                }
                c == '[' || c == '{' -> {
                    if (depth == 0 && expectKey) return null
                    depth++
                    out.append(c)
                    i++
                }
                c == ']' || c == '}' -> {
                    depth--
                    if (depth < 0) return null
                    out.append(c)
                    i++
                }
                c == ',' -> {
                    out.append(',')
                    if (depth == 0) expectKey = true
                    i++
                }
                c == ':' -> {
                    out.append(':')
                    i++
                }
                else -> {
                    var j = i
                    while (j < src.length && src[j] !in "=,:[]{}\"'" && !src[j].isWhitespace()) j++
                    val word = src.substring(i, j)
                    if (word.isEmpty()) return null
                    val k = src.indexOfFirstNonSpace(j)
                    if (depth == 0 && expectKey) {
                        if (k >= src.length || src[k] != '=' || !word.all { it.isLetterOrDigit() || it == '_' }) return null
                        out.append(JsonPrimitive(word).toString()).append(':')
                        expectKey = false
                        i = k + 1
                        continue
                    }
                    out.append(
                        when (word) {
                            "True", "true" -> "true"
                            "False", "false" -> "false"
                            "None", "null" -> "null"
                            else -> if (NUMBER.matches(word)) word else JsonPrimitive(word).toString()
                        },
                    )
                    i = j
                }
            }
        }
        if (depth != 0) return null
        out.append('}')
        return runCatching { json.parseToJsonElement(out.toString()).jsonObject.toString() }.getOrNull()
    }

    private fun String.indexOfFirstNonSpace(from: Int): Int {
        var k = from
        while (k < length && this[k].isWhitespace()) k++
        return k
    }

    /** The calls a JSON text holds, for offered names only (see the file's comment for the shapes). */
    private fun jsonCalls(text: String, known: Set<String>): List<LocalCall> {
        val e = runCatching { json.parseToJsonElement(text.trim()) }.getOrNull() ?: return emptyList()
        return jsonCalls(e, known)
    }

    private fun jsonCalls(e: JsonElement, known: Set<String>): List<LocalCall> = when (e) {
        is JsonArray -> e.flatMap { jsonCalls(it, known) }
        is JsonObject -> {
            (e["tool_calls"] as? JsonArray)?.let { jsonCalls(it, known) }
                ?: listOf("tool_call", "function_call", "function", "call").firstNotNullOfOrNull { k -> (e[k] as? JsonObject)?.let { inner -> callOf(inner, known) } }?.let(::listOf)
                ?: callOf(e, known)?.let(::listOf)
                ?: e.entries.singleOrNull()?.let { (k, v) -> if (k in known && v is JsonObject) listOf(LocalCall(k, v.toString())) else null }
                ?: emptyList()
        }
        else -> emptyList()
    }

    /** {"name": …, "arguments"|"parameters"|"args"|"params"|"input": …} or {"tool": …, …}; null when not an offered call. */
    private fun callOf(obj: JsonObject, known: Set<String>): LocalCall? {
        val raw = ((obj["name"] ?: obj["tool"] ?: obj["tool_name"]) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val args = obj["arguments"] ?: obj["parameters"] ?: obj["args"] ?: obj["params"] ?: obj["input"]
        val a = when (args) {
            null -> JsonObject(emptyMap())
            is JsonObject -> args
            is JsonPrimitive -> if (args.isString) runCatching { json.parseToJsonElement(args.content).jsonObject }.getOrNull() ?: return null else return null
            else -> return null
        }
        return named(LocalCall(raw, a.toString()), known)
    }

    /** The index of the bracket that closes the one at [open] (strings, also <|"|> ones, skipped); null if none. */
    private fun matching(s: String, open: Int): Int? {
        var depth = 0
        var i = open
        while (i < s.length) {
            when {
                s.startsWith(QUOTE, i) -> {
                    val close = s.indexOf(QUOTE, i + QUOTE.length)
                    if (close < 0) return null
                    i = close + QUOTE.length
                    continue
                }
                s[i] == '"' -> {
                    var j = i + 1
                    while (j < s.length && s[j] != '"') j += if (s[j] == '\\') 2 else 1
                    if (j >= s.length) return null
                    i = j + 1
                    continue
                }
                s[i] == '{' || s[i] == '[' -> depth++
                s[i] == '}' || s[i] == ']' -> {
                    depth--
                    if (depth == 0) return i
                    if (depth < 0) return null
                }
            }
            i++
        }
        return null
    }

    /**
     * K52: what shape a reply's text has, for the S5 report (never the words): «gemma4» (its call syntax), «gemma4-bare»
     * (without the special tokens), «tool_code», «json», «python», «markdown» (another fenced block), «thinking» (a
     * thinking block only) or «prose».
     */
    fun shape(text: String): String {
        val t = text.trim()
        return when {
            t.contains(START) || t.contains(END) -> "gemma4"
            BARE_NATIVE.containsMatchIn(t) -> "gemma4-bare"
            SHORT_NATIVE.find(t)?.let { m -> t.startsWith(m.value) && matching(t, m.range.last) != null } == true -> "gemma4-short"
            Regex("```[ \\t]*(tool_code|tool_call)").containsMatchIn(t) -> "tool_code"
            Regex("```[ \\t]*json").containsMatchIn(t) || Regex("""\{\s*"(name|tool|function|tool_calls)"\s*:""").containsMatchIn(t) -> "json"
            t.lines().any { PY_LINE.matches(it.trim()) && Regex("""\w\s*=""").containsMatchIn(it) } -> "python"
            t.contains("```") -> "markdown"
            t.contains(CHANNEL_START) || t.contains(CHANNEL_END) -> "thinking"
            else -> "prose"
        }
    }

    /** `call:name{...}` to a call; null if it does not parse. */
    fun parseNative(body: String): LocalCall? {
        var b = body.trim().removePrefix("call:").trim()
        // K52: a stray ')' after the closing brace.
        if (b.endsWith(")") && b.count { it == ')' } > b.count { it == '(' }) b = b.dropLast(1).trimEnd()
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

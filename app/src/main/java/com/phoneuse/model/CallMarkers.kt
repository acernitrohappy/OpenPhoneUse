package com.phoneuse.model

/**
 * GOLOS K56 (D10): the service marks of a tool call that reached a model's words. From the phone (realme RMX3851, Gemma 4
 * E4B): «Помощник сообщил: <|call>call:tap{index:tap{index:3,x:…78}<tool_call|>» — a broken (nested) call the parser
 * could not read went to the user as the answer. Such words are never an answer: the loop asks the model once more
 * with a hint on the format ([has]), and no text that goes to the chat or a status ever shows these marks ([scrub]).
 *
 * Pure: no Android. Only marks that ordinary words never contain: Gemma's special tokens (<|tool_call>, <tool_call|>,
 * <|call>, <|"|>, <|channel>…), <tool_call>…</tool_call>, a ```tool_code / ```tool_call block, `call:name{` and
 * `print(default_api.`.
 */
object CallMarkers {
    /** Gemma's special tokens and the XML-like call tags of other models. */
    private val TOKENS = Regex(
        """<\|(?:tool_call|tool_response|call|channel|turn|"|tool|im_start|im_end|start_of_turn|end_of_turn)\|?>|""" +
            """<(?:tool_call|tool_response|call|channel|turn|tool|end_of_turn|start_of_turn)\|>|</?tool_call>|</?function_call>|""" +
            """<start_function_call>|<end_function_call>""",
    )

    /** A fenced block a call is written in. */
    private val CALL_FENCE = Regex("""```[ \t]*(?:tool_code|tool_call|function_call)\b[^\n]*\n?(.*?)(?:```|$)""", RegexOption.DOT_MATCHES_ALL)

    /** A whole call between its tags: <tool_call>…</tool_call>, <|tool_call>…<tool_call|>, <function_call>…</function_call>. */
    private val CALL_BLOCK = Regex(
        """<tool_call>.*?</tool_call>|<\|tool_call>.*?<tool_call\|>|<function_call>.*?</function_call>|<start_function_call>.*?<end_function_call>""",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** `call:name{` of Gemma's syntax (not inside a word, e.g. «recall:»). */
    private val BARE_CALL = Regex("""(?<![A-Za-z0-9_])call:\s*[A-Za-z_][A-Za-z0-9_.\-]*\s*\{""")

    private val DEFAULT_API = Regex("""print\s*\(\s*default_api\.""")

    /** Whether [text] carries a tool call's service marks (then it is not an answer for the user). */
    fun has(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        return TOKENS.containsMatchIn(text) || BARE_CALL.containsMatchIn(text) || DEFAULT_API.containsMatchIn(text) ||
            Regex("""```[ \t]*(?:tool_code|tool_call|function_call)\b""").containsMatchIn(text)
    }

    /**
     * [text] without any call's service marks: call blocks and `call:name{…}` fragments go whole, the tokens go, a quote
     * token becomes a plain quote; spaces are tidied. Words around them stay. Empty when nothing else was there.
     */
    fun scrub(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        if (!has(text)) return text
        var s = text.replace(CALL_FENCE, " ").replace(CALL_BLOCK, " ")
        s = s.replace("<|\"|>", "\"")
        s = removeBareCalls(s)
        s = s.replace(Regex("""print\s*\(\s*default_api\.[^\n]*"""), " ")
        s = s.replace(TOKENS, " ")
        return s.replace(Regex("[ \\t]+"), " ").replace(Regex(" *\\n *"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    /** `call:name{…}` fragments out of [s]: to the brace that closes the first one, or (unbalanced) to the end of the line. */
    private fun removeBareCalls(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (true) {
            val m = BARE_CALL.find(s, i) ?: break
            out.append(s, i, m.range.first)
            var depth = 0
            var j = m.range.last
            var end = -1
            while (j < s.length) {
                when (s[j]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            end = j + 1
                            break
                        }
                    }
                    '\n' -> break
                }
                j++
            }
            if (end < 0) {
                // Unbalanced (a broken call): the rest of its line, up to a closing token if there is one.
                val line = s.indexOf('\n', m.range.last).let { if (it < 0) s.length else it }
                val token = TOKENS.find(s, m.range.last)?.takeIf { it.range.first < line }
                end = token?.range?.last?.plus(1) ?: line
            }
            if (end < s.length && s[end] == ')') end++
            out.append(' ')
            i = end
        }
        out.append(s, minOf(i, s.length), s.length)
        return out.toString()
    }

    /**
     * What the model is told when its words held a call that could not be read (the tool protocol is English, like every
     * other result): nothing was run, and the format with a short example. [snippet]: the start of what it wrote.
     */
    fun hint(snippet: String): String =
        "Your last reply contained a tool call that could not be read, so nothing was done and nothing was shown to the " +
            "user: «${snippet.take(HINT_SNIPPET).replace('\n', ' ')}». Call exactly one tool, with flat arguments and " +
            "no tool inside another, for example <|tool_call>call:tap{index:3}<tool_call|> (or tap with {\"index\": 3} " +
            "through the function-calling interface). When the task is done or cannot be done, call finish with a short " +
            "summary in plain words."

    private const val HINT_SNIPPET = 120
}

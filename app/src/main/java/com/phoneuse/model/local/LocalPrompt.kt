package com.phoneuse.model.local

import com.phoneuse.model.Conversation
import com.phoneuse.model.InputItem
import com.phoneuse.model.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.phoneuse.model.TokenEstimate
import java.util.Base64

/**
 * How the agent's request becomes a local model's prompt. The agent sends the whole run every step; the local
 * model has a small window ([LocalModelConfig.contextTokens]), so this also cuts what does not fit: long tool
 * outputs are shortened, screenshots older than the newest are dropped, and the oldest messages go first.
 */
internal object LocalPrompt {
    /** What one step sends: the conversation's [history] and the [last] message, which the model answers. */
    data class Request(
        val system: String,
        val tools: List<LocalToolSpec>,
        val history: List<LocalMessage>,
        val last: LocalMessage,
        /** K69: the limits of this step's reply («Короткие ответы модели»); none by default. */
        val limits: LocalLimits = LocalLimits.NONE,
    ) {
        /** K53: the step gives the model a picture of the screen (in its last message or in the history it reopens). */
        val hasImages: Boolean get() = (history + last).any { it is LocalMessage.User && it.images.isNotEmpty() }
    }

    /**
     * K53: the full agent prompt's rules about the screenshot, and what a run without pictures (no vision part loaded,
     * or the «text only» setting) reads instead, so the model is never told to look at a picture it does not get.
     * The compact prompt (the phone model's default) has no such rule. The first is locked against AgentPrompt by a test.
     */
    const val SCREENSHOT_RULE = "- Every screen comes twice:"
    const val TEXT_ONLY_RULE =
        "- Every screen comes as the numbered element list only, as text: read the screen from the list and act by the number of the element you mean."
    private val TEXT_ONLY_EDITS = listOf(
        ", or a screenshot to see what the tree hides" to "",
        " (scroll, sort, other tabs, screenshot)" to " (scroll, sort, other tabs)",
        " If the text or numbers you need are not in the screen list (charts, finance and stock apps that draw their screens), read them from the screenshot." to
            " If the text or numbers you need are not in the screen list, say so plainly; never guess them.",
    )

    /** K53: [instructions] for a run that sends no pictures: the screenshot rules become the element list's. */
    fun textOnly(instructions: String): String {
        var out = instructions.lines().joinToString("\n") { line ->
            if (line.trimStart().startsWith(SCREENSHOT_RULE)) line.substringBefore(SCREENSHOT_RULE) + TEXT_ONLY_RULE else line
        }
        for ((from, to) in TEXT_ONLY_EDITS) out = out.replace(from, to)
        return out
    }

    /** Put in place of a screenshot that is no longer sent. */
    const val IMAGE_DROPPED = "[earlier screenshot not shown]"

    /** Appended to a tool output or text cut to fit. */
    const val CUT = " …[cut to fit the local model]"

    /** Sent when the input ends without a user or tool message (the model must answer something). */
    const val CONTINUE = "Continue."

    fun build(
        instructions: String,
        input: List<InputItem>,
        tools: List<ToolSpec>,
        config: LocalModelConfig,
        images: Boolean,
        turnOf: (String) -> String?,
    ): Request {
        val callNames = input.filterIsInstance<InputItem.FunctionCall>().associate { it.callId to it.name }
        val grouped = Conversation.group(
            input,
            keepReasoning = { false },
            sameTurn = { assistant, call ->
                val t = turnOf(call.callId)
                t != null && t == assistant.calls.lastOrNull()?.let { turnOf(it.callId) }
            },
        )
        val messages = ArrayList<LocalMessage>()
        for (m in grouped) when (m) {
            is Conversation.Assistant -> {
                val calls = m.calls.map { LocalCall(it.name, it.argumentsJson.ifBlank { "{}" }) }
                if (m.texts.isNotEmpty() || calls.isNotEmpty()) messages += LocalMessage.Model(m.texts.joinToString("\n"), calls)
            }
            is Conversation.User -> {
                if (m.results.isNotEmpty()) {
                    messages += LocalMessage.Tool(
                        m.results.map { LocalToolResponse(callNames[it.callId] ?: "tool", cut(it.output, config.maxToolOutputChars)) },
                    )
                }
                val text = StringBuilder()
                val pictures = ArrayList<ByteArray>()
                for (p in m.parts) when (p) {
                    is Conversation.Part.Text -> text.appendLine(p.text)
                    is Conversation.Part.Context -> text.appendLine(Conversation.context(p.text))
                    is Conversation.Part.Image -> if (images) decode(p.image.base64)?.let { pictures += it } else text.appendLine(IMAGE_DROPPED)
                }
                if (text.isNotBlank() || pictures.isNotEmpty()) messages += LocalMessage.User(text.toString().trim(), pictures)
            }
        }
        if (messages.isEmpty() || messages.last() is LocalMessage.Model) messages += LocalMessage.User(CONTINUE)
        keepNewestImages(messages, if (images) config.maxImages else 0)

        val specs = tools.map { toolSpec(it, config) }
        val last = messages.removeAt(messages.lastIndex)
        val budget = config.contextTokens - config.replyTokens
        val fixed = tokens(instructions) + specs.sumOf { tokens(it.descriptionJson) } + cost(last, config)
        var room = budget - fixed
        // The newest messages are kept; a message that does not fit ends the history there.
        val kept = ArrayList<LocalMessage>()
        for (m in messages.asReversed()) {
            val c = cost(m, config)
            if (c > room) break
            kept += m
            room -= c
        }
        kept.reverse()
        // The history starts with a user message: a tool output or a reply without what led to it confuses the model.
        while (kept.isNotEmpty() && kept.first() !is LocalMessage.User) kept.removeAt(0)
        return Request(if (images) instructions else textOnly(instructions), specs, kept, last)
    }

    /** Only the newest [max] screenshots stay; older ones become [IMAGE_DROPPED]. */
    private fun keepNewestImages(messages: MutableList<LocalMessage>, max: Int) {
        var left = max
        for (i in messages.indices.reversed()) {
            val m = messages[i] as? LocalMessage.User ?: continue
            if (m.images.isEmpty()) continue
            val keep = m.images.takeLast(left.coerceAtLeast(0))
            left -= keep.size
            if (keep.size < m.images.size) {
                val note = (m.text + "\n" + IMAGE_DROPPED).trim()
                messages[i] = LocalMessage.User(note, keep)
            }
        }
    }

    /** GOLOS's tool spec as the OpenAPI function description LiteRT-LM renders into Gemma's prompt. */
    fun toolSpec(spec: ToolSpec, config: LocalModelConfig): LocalToolSpec {
        val obj = buildJsonObject {
            put("name", spec.name)
            put("description", cut(spec.description, config.maxToolDescriptionChars))
            put("parameters", schema(spec.parameters, config))
        }
        return LocalToolSpec(spec.name, obj.toString())
    }

    /** Keys the Gemma prompt has no use for are dropped; nested descriptions are shortened. */
    private fun schema(e: JsonElement, config: LocalModelConfig): JsonElement = when (e) {
        is JsonObject -> JsonObject(
            e.filterKeys { it !in DROPPED_KEYS }.mapValues { (k, v) ->
                if (k == "description" && v is JsonPrimitive && v.isString) JsonPrimitive(cut(v.content, config.maxParamDescriptionChars))
                else schema(v, config)
            },
        )
        is JsonArray -> JsonArray(e.map { schema(it, config) })
        else -> e
    }

    private val DROPPED_KEYS = setOf("additionalProperties", "\$schema", "strict", "title", "examples")

    fun cut(text: String, max: Int): String = if (text.length <= max) text else text.take(max) + CUT

    private fun decode(base64: String): ByteArray? = runCatching { Base64.getDecoder().decode(base64) }.getOrNull()

    /**
     * A rough token count: about 3 characters a token, on the safe side for Korean and Russian text. Digits count one
     * token each (GOLOS K48): Gemma's tokenizer splits numbers into digits, and a screen tree is full of coordinates
     * ("(540,1823)"), so the plain 3-a-token count was a third to a half short on screens.
     */
    fun tokens(text: String): Int = TokenEstimate.tokens(text)

    fun cost(m: LocalMessage, config: LocalModelConfig): Int = when (m) {
        is LocalMessage.User -> tokens(m.text) + m.images.size * config.imageTokens
        is LocalMessage.Model -> tokens(m.text) + m.calls.sumOf { tokens(it.name) + tokens(it.argumentsJson) }
        is LocalMessage.Tool -> m.responses.sumOf { tokens(it.name) + tokens(it.response) }
    } + 4
}

/**
 * Limits of the local provider. [contextTokens] is the engine's window (EngineConfig.maxNumTokens): Gemma 4 E2B
 * takes up to 32K, but every token costs phone memory and prefill time, so the default is smaller.
 */
data class LocalModelConfig(
    val contextTokens: Int = 16_384,
    val replyTokens: Int = 1_024,
    val maxImages: Int = 1,
    /** What one image costs in the window (Gemma's default visual token budget). */
    val imageTokens: Int = 280,
    val maxToolOutputChars: Int = 6_000,
    val maxToolDescriptionChars: Int = 600,
    val maxParamDescriptionChars: Int = 240,
    val temperature: Double = 0.6,
    val topK: Int = 64,
    val topP: Double = 0.95,
)

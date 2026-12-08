package com.phoneuse.model.local

/*
 * The seam between the local model provider and the on-device engine. [LocalModelClient] speaks only these types;
 * [LiteRtLmEngine] maps them onto LiteRT-LM, and unit tests put a fake engine behind them (no model file, no
 * native code). Nothing here touches the network: the engine reads one model file from app storage.
 */

/** A tool as the engine declares it to the model: an OpenAPI-style function description, as JSON text. */
data class LocalToolSpec(val name: String, val descriptionJson: String)

/** A tool call the model made; [argumentsJson] is a JSON object. */
data class LocalCall(val name: String, val argumentsJson: String)

/** The result of one tool call, sent back by name (the engine has no call ids). */
data class LocalToolResponse(val name: String, val response: String)

sealed interface LocalMessage {
    /** [images] are encoded image bytes (JPEG, PNG), sent before [text]. */
    data class User(val text: String, val images: List<ByteArray> = emptyList()) : LocalMessage {
        override fun equals(other: Any?): Boolean =
            other is User && other.text == text && other.images.size == images.size &&
                other.images.indices.all { other.images[it].contentEquals(images[it]) }

        override fun hashCode(): Int = text.hashCode() * 31 + images.sumOf { it.contentHashCode() }
    }

    data class Model(val text: String, val calls: List<LocalCall> = emptyList()) : LocalMessage

    data class Tool(val responses: List<LocalToolResponse>) : LocalMessage
}

/**
 * What the model answered: [text] (may still hold tool-call markup the engine could not parse, see
 * [Gemma4ToolCalls]), the [calls] the engine parsed, and [finishReason] ("stop", "max_tokens", or null if unknown).
 * [thought] is what the model wrote in a side channel (Gemma 4's thinking): LiteRT-LM keeps it out of the text
 * (Message.channels), so a reply that is only a thought has an empty [text] (GOLOS K48).
 */
data class LocalReply(
    val text: String,
    val calls: List<LocalCall>,
    val finishReason: String? = null,
    val thought: String = "",
)

/** A conversation inside the engine: it keeps the messages sent so far (its KV cache). */
interface LocalSession : AutoCloseable {
    /** Sends [message] and waits for the model's whole reply; [onText] gets the reply text as it is decoded. */
    suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply

    /**
     * The engine's own figures for the last [send] (GOLOS K23, the "Check model and voice" screen), or null when the
     * engine was not loaded to measure ([LiteRtLmEngine.loadToMeasure]) or does not report them.
     */
    fun stats(): LocalStats? = null

    /**
     * GOLOS K52: waits until the engine has really finished the last [send], also one stopped by a cancel (the native
     * decode ends on its own thread a little after [send] gave up), at most [timeoutMs]; false when it had not ended by
     * then. Nothing may close this session or open another conversation on its engine before it returns true.
     */
    suspend fun awaitIdle(timeoutMs: Long): Boolean = true

    /** GOLOS K62: tokens still free in this conversation's window, or null when the engine does not tell. */
    fun room(): Int? = null
}

/** What the engine measured for one turn: tokens it read (prefill) and wrote (decode), their speed, first token time. */
data class LocalStats(
    val prefillTokens: Int,
    val prefillTokensPerSecond: Double,
    val decodeTokens: Int,
    val decodeTokensPerSecond: Double,
    val timeToFirstTokenSeconds: Double,
)

/** A loaded model. */
interface LocalEngine : AutoCloseable {
    /** The model takes images (screenshots); false = screen tree text only. */
    val supportsImages: Boolean

    /** A new conversation primed with [system], [tools] and [history] (nothing is decoded until [LocalSession.send]). */
    fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession
}

/** The engine failed or the model file is missing or unreadable; [retryable] false: the same request cannot help. */
class LocalEngineException(message: String, cause: Throwable? = null, val retryable: Boolean = false, val contextFull: Boolean = false) :
    Exception(message, cause)

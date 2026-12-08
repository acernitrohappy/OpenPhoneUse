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
    /**
     * GOLOS K69: from the send to the engine's first piece of the reply (any: text, a call, a thought), and to its end,
     * in ms; null when the engine does not tell. The first piece is about the end of the prefill (the engine may hold a
     * tool call back until it is whole, so for a call-only reply it can come late: see [LocalStats] for exact figures).
     */
    val firstMs: Long? = null,
    val totalMs: Long? = null,
)

/**
 * GOLOS K69 «Короткие ответы модели»: limits of one reply. [maxTokens] caps its decode (LiteRT-LM's maxOutputToken,
 * thinking tokens included); [noThinking] asks the model not to think aloud (Gemma 4's thinking channel). Null and
 * false: the engine's defaults, as before K69.
 */
data class LocalLimits(val maxTokens: Int? = null, val noThinking: Boolean = false) {
    companion object {
        val NONE = LocalLimits()
    }
}

/**
 * GOLOS K69, S8: one turn of the phone's model as [LocalRuntime] saw it: whether it opened a conversation (a full
 * prefill of [prefillChars] characters) or went on in the open one, the reply's timing ([LocalReply.firstMs],
 * [LocalReply.totalMs]), the characters it wrote (text, calls and thought) and the engine's own figures when it was
 * loaded to measure ([LocalStats]).
 */
data class LocalTurn(
    val opened: Boolean,
    val prefillChars: Int,
    val firstMs: Long?,
    val totalMs: Long?,
    val outChars: Int,
    val stats: LocalStats? = null,
    /** Why it opened a conversation anew ([LocalRuntime.reopenReason]); null when it went on in the open one. */
    val reopen: Reopen.Why? = null,
)

/** GOLOS K69: the reasons a step of the phone's model reads its whole input again (a full prefill). */
object Reopen {
    const val NEW = "new"
    const val PROMPT = "prompt"
    const val LENGTH = "length"
    const val SHORTENED = "shortened"
    const val NO_ROOM = "no_room"
    const val CHANGED = "changed"

    data class Why(val code: String, val at: Int? = null, val kind: String? = null)
}

/** A conversation inside the engine: it keeps the messages sent so far (its KV cache). */
interface LocalSession : AutoCloseable {
    /** Sends [message] and waits for the model's whole reply; [onText] gets the reply text as it is decoded. */
    suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply

    /** GOLOS K69: [send] within [limits]; an engine that has no such limits sends as is. */
    suspend fun send(message: LocalMessage, limits: LocalLimits, onText: (String) -> Unit): LocalReply = send(message, onText)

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

    /**
     * GOLOS K72: [close] (and a session's close) may be called while a stopped decode still runs: the engine frees each
     * part only after it (LiteRtLmEngine, K52). False: nothing may be closed before [LocalSession.awaitIdle] said so.
     */
    val deferredClose: Boolean get() = false
}

/**
 * GOLOS K72: one copy of the model in memory at a time (two engines of Gemma 4 E4B on the GPU do not fit beside each
 * other). [acquire] waits until the holder before has [release]d, at most its timeout; the holder is the engine.
 */
class EngineSlot {
    private val free = java.util.concurrent.Semaphore(1)
    @Volatile private var holder: Any? = null

    /** True when [owner] holds the slot now (it was free, or freed within [timeoutMs]). */
    fun acquire(owner: Any, timeoutMs: Long): Boolean {
        if (holder === owner) return true
        if (!free.tryAcquire(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) return false
        holder = owner
        return true
    }

    /** [owner] gives the slot back (nothing when it does not hold it). */
    @Synchronized
    fun release(owner: Any) {
        if (holder !== owner) return
        holder = null
        free.release()
    }

    val held: Boolean get() = holder != null

    companion object {
        /** The slot of every LiteRT-LM engine of the process. */
        val PROCESS = EngineSlot()
    }
}

/** The engine failed or the model file is missing or unreadable; [retryable] false: the same request cannot help. */
class LocalEngineException(message: String, cause: Throwable? = null, val retryable: Boolean = false, val contextFull: Boolean = false) :
    Exception(message, cause)

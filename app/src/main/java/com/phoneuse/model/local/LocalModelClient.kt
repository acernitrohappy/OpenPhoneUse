package com.phoneuse.model.local

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelException
import com.phoneuse.model.ModelFailure
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * The "Local model (on this phone)" provider: a [ModelClient] over an on-device engine (LiteRT-LM with Gemma 4,
 * see [LiteRtLmEngine]). Everything stays on the phone: no request leaves it, no key is needed.
 *
 * Compared with the cloud providers it is honest about less: no hosted web search, no reasoning items, no prompt
 * cache or token usage, and a small window (see [LocalPrompt]). Text streams as it is decoded. Screenshots go to
 * the model only when the engine loaded its vision part ([LocalEngine.supportsImages]) and [images] allows it.
 */
class LocalModelClient(
    private val runtime: LocalRuntime,
    private val config: LocalModelConfig = LocalModelConfig(),
    private val images: Boolean = true,
) : ModelClient {

    override suspend fun next(
        instructions: String,
        input: List<InputItem>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
    ): ModelTurn {
        val started = System.currentTimeMillis()
        var firstOutput: Long? = null
        val filter = ToolMarkupFilter { delta ->
            if (firstOutput == null) firstOutput = System.currentTimeMillis() - started
            onTextDelta(delta)
        }
        val reply = try {
            runtime.run(
                prepare = { engine -> LocalPrompt.build(instructions, input, tools, config, images && engine.supportsImages, ::turnOf) },
                onText = filter::accept,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: LocalEngineException) {
            throw ModelException(
                null, e.message ?: "local model failed",
                code = if (e.contextFull) "context_length_exceeded" else null,
                retryable = e.retryable, failure = ModelFailure.BAD_RESPONSE,
            )
        }
        val (textCalls, text) = Gemma4ToolCalls.extract(reply.text)
        var found = reply.calls + textCalls
        // K48: a call written inside the thinking channel is still the model's step (the text around it is not).
        if (found.isEmpty() && text.isEmpty() && reply.thought.contains("tool_call")) found = Gemma4ToolCalls.extract(reply.thought).first
        if (found.isEmpty() && text.isEmpty() && reply.finishReason == "max_tokens") {
            // K48: the window filled up before the model wrote anything: the agent cuts its input down and asks again.
            throw ModelException(
                null, "The local model's context is full (empty reply at the window's end)",
                code = "context_length_exceeded", retryable = false, failure = ModelFailure.BAD_RESPONSE,
            )
        }
        val turn = TURNS.incrementAndGet()
        val calls = found.mapIndexed { i, c ->
            InputItem.FunctionCall("local_${turn}_$i", c.name, c.argumentsJson)
        }
        return ModelTurn(text.ifEmpty { null }, calls, usage = null, firstOutputMs = firstOutput)
    }

    /** K48: the engine's window, which the agent budgets its input against. */
    override val contextTokens: Int get() = config.contextTokens

    /** The response a call came from: its id is local_<turn>_<index>. */
    private fun turnOf(callId: String): String? =
        callId.takeIf { it.startsWith("local_") }?.split('_')?.getOrNull(1)

    private companion object {
        val TURNS = AtomicLong()
    }
}

/**
 * Holds the loaded engine and its open conversation for the whole app: loading a 2.6 GB model takes seconds, and
 * LiteRT-LM runs one conversation at a time, so calls queue on [lock].
 *
 * The conversation is kept between steps. When a step's history is exactly what the open conversation already
 * holds (its earlier messages plus the model's own reply), only the new message is sent and the engine reuses its
 * cache; otherwise (a new run, a trimmed history, a screenshot after a tool output) the conversation is opened anew
 * from the history, which costs a full prefill.
 */
class LocalRuntime(private val load: () -> LocalEngine) {
    private val lock = Mutex()
    private var engine: LocalEngine? = null
    private var session: LocalSession? = null
    private var sessionKey: Pair<String, List<LocalToolSpec>>? = null
    private var transcript: List<LocalMessage> = emptyList()

    /** How many conversations were opened (tests check the reuse). */
    @Volatile var opened = 0
        private set

    /** Loads the engine if needed, builds the request with [prepare] (it may ask the engine what it takes) and sends it. */
    internal suspend fun run(prepare: (LocalEngine) -> LocalPrompt.Request, onText: (String) -> Unit): LocalReply = lock.withLock {
        val e = engine ?: try {
            load().also { engine = it }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            throw t as? LocalEngineException ?: LocalEngineException("The local model could not be loaded: ${t.message}", t)
        }
        send(e, prepare(e), onText)
    }

    private suspend fun send(e: LocalEngine, request: LocalPrompt.Request, onText: (String) -> Unit): LocalReply {
        val key = request.system to request.tools
        val reuse = session != null && sessionKey == key && transcript == request.history
        val s = if (reuse) session!! else {
            closeSession()
            try {
                e.open(request.system, request.tools, request.history).also {
                    session = it
                    sessionKey = key
                    opened++
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                throw t as? LocalEngineException ?: LocalEngineException("The local model could not start: ${t.message}", t)
            }
        }
        return try {
            val reply = s.send(request.last, onText)
            transcript = request.history + request.last + modelMessage(reply)
            if (reply.finishReason == "max_tokens") closeSession()
            reply
        } catch (t: Throwable) {
            // A failed or stopped turn leaves the conversation in an unknown state: the next step starts afresh.
            closeSession()
            if (t is CancellationException) throw t
            throw t as? LocalEngineException ?: LocalEngineException("The local model failed: ${t.message}", t)
        }
    }

    /** The reply as the agent will send it back next step (text without call markup, then the calls). */
    private fun modelMessage(reply: LocalReply): LocalMessage.Model {
        val (textCalls, text) = Gemma4ToolCalls.extract(reply.text)
        return LocalMessage.Model(text, (reply.calls + textCalls).map { LocalCall(it.name, it.argumentsJson.ifBlank { "{}" }) })
    }

    private fun closeSession() {
        runCatching { session?.close() }
        session = null
        sessionKey = null
        transcript = emptyList()
    }

    /** Frees the model's memory (the model file was removed or replaced). */
    suspend fun unload() = lock.withLock {
        closeSession()
        runCatching { engine?.close() }
        engine = null
    }
}

/** Passes decoded text on, but holds back anything from the start of tool-call markup (it is parsed, not shown). */
internal class ToolMarkupFilter(private val out: (String) -> Unit) {
    private val seen = StringBuilder()
    private var sent = 0
    private var stopped = false

    fun accept(delta: String) {
        if (stopped || delta.isEmpty()) return
        seen.append(delta)
        val markup = MARKERS.map { seen.indexOf(it) }.filter { it >= 0 }.minOrNull()
        val end = markup ?: run {
            // A tail that may still become a marker waits for the next delta.
            val lt = seen.lastIndexOf("<")
            if (lt >= sent && MARKERS.any { it.startsWith(seen.substring(lt)) }) lt else seen.length
        }
        if (end > sent) {
            out(seen.substring(sent, end))
            sent = end
        }
        if (markup != null) stopped = true
    }

    private companion object {
        val MARKERS = listOf("<|tool_call>", "<tool_call>")
    }
}

package com.phoneuse.model.local

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/*
 * The LiteRT-LM engine (Google AI Edge, Apache 2.0, com.google.ai.edge.litertlm:litertlm-android) behind
 * [LocalEngine]. Uses only its documented Kotlin API (docs/api/kotlin/getting_started.md): Engine, Conversation with
 * automaticToolCalling = false (GOLOS runs the tools), OpenApiTool for the declarations, Message.tool with
 * Content.ToolResponse for results, Content.ImageBytes for screenshots.
 *
 * Loading tries the GPU first and falls back to the CPU; the vision part is optional, and without it the provider
 * sends the screen tree only.
 */
class LiteRtLmEngine private constructor(
    private val engine: Engine,
    override val supportsImages: Boolean,
    private val config: LocalModelConfig,
    /** "GPU" or "CPU", shown on the local model screen. */
    val backendName: String,
    /** Loaded by [loadToMeasure]: sessions report the engine's benchmark figures ([LocalSession.stats]). */
    private val measured: Boolean = false,
) : LocalEngine {

    override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
        val conversation = engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(system),
                initialMessages = history.map(::toMessage),
                tools = tools.map { spec -> tool(DeclaredTool(spec.descriptionJson)) },
                samplerConfig = SamplerConfig(topK = config.topK, topP = config.topP, temperature = config.temperature),
                automaticToolCalling = false,
            ),
        )
        return Session(conversation, measured, config.contextTokens)
    }

    override fun close() = engine.close()

    private class Session(
        private val conversation: com.google.ai.edge.litertlm.Conversation,
        private val measured: Boolean,
        /** The engine's window (EngineConfig.maxNumTokens). */
        private val window: Int,
    ) : LocalSession {
        @OptIn(ExperimentalApi::class)
        override fun stats(): LocalStats? = if (!measured) null else runCatching {
            val b = conversation.getBenchmarkInfo()
            LocalStats(b.lastPrefillTokenCount, b.lastPrefillTokensPerSecond, b.lastDecodeTokenCount, b.lastDecodeTokensPerSecond, b.timeToFirstTokenInSecond)
        }.getOrNull()

        override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply =
            suspendCancellableCoroutine { cont ->
                val text = StringBuilder()
                val thought = StringBuilder()
                val calls = ArrayList<LocalCall>()
                cont.invokeOnCancellation { runCatching { conversation.cancelProcess() } }
                val callback = object : MessageCallback {
                    override fun onMessage(message: Message) {
                        val piece = message.toString()
                        if (piece.isNotEmpty()) {
                            text.append(piece)
                            onText(piece)
                        }
                        // K48: Message.toString() is the contents only; a thinking channel is kept apart.
                        for (v in message.channels.values) thought.append(v)
                        for (c in message.toolCalls) calls += LocalCall(c.name, argumentsJson(c))
                    }

                    override fun onDone() {
                        if (!cont.isActive) return
                        // K48: LiteRT-LM ends a decode that filled the window with a normal onDone (its conversation
                        // does not return an error on max tokens), so a full window is told by the token count.
                        val used = runCatching { conversation.getTokenCount() }.getOrNull()
                        val reason = when {
                            used == null -> null
                            used >= window - WINDOW_SLACK -> "max_tokens"
                            else -> "stop"
                        }
                        cont.resume(LocalReply(text.toString(), calls, reason, thought.toString()))
                    }

                    override fun onError(throwable: Throwable) {
                        if (!cont.isActive) return
                        val msg = throwable.message.orEmpty()
                        when {
                            throwable is CancellationException -> cont.cancel(throwable)
                            // The engine's tool-call parser refused the call: the raw reply is in the message, and
                            // Gemma4ToolCalls reads it from the text.
                            msg.contains("Failed to parse tool calls") ->
                                cont.resume(LocalReply(text.toString() + rawFrom(msg), calls))
                            CONTEXT_FULL.any { msg.contains(it, ignoreCase = true) } ->
                                cont.resumeWithException(LocalEngineException("The local model's context is full: $msg", throwable, retryable = true, contextFull = true))
                            else -> cont.resumeWithException(LocalEngineException("The local model failed: $msg", throwable, retryable = true))
                        }
                    }
                }
                try {
                    conversation.sendMessageAsync(toMessage(message), callback)
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWithException(LocalEngineException("The local model failed: ${t.message}", t, retryable = true))
                }
            }

        override fun close() = conversation.close()

        private fun rawFrom(msg: String): String = Gemma4ToolCalls.rawReply(msg)
    }

    /** A tool declaration only: with automaticToolCalling off LiteRT-LM never runs it. */
    private class DeclaredTool(private val description: String) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = description
        override fun execute(paramsJsonString: String): String = "{}"
    }

    companion object {
        /** K48: a window this close to full after a reply means the decode ran out of room. */
        internal const val WINDOW_SLACK = 8

        private val CONTEXT_FULL = listOf("max_tokens", "maximum number of tokens", "kv-cache", "kv cache", "context")
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Loads the model at [modelFile]. Takes seconds and much memory: call off the main thread. [gpu] false
         * skips the GPU (some phones crash in their GPU driver); [cacheDir] keeps the engine's compiled caches.
         * K51: [attempts] are the tries in order (by default those of «Авто» or «CPU» as [gpu] says); [onAttempt] is told
         * each try's label before it starts, since a GPU driver can end the whole process while the model loads.
         */
        fun load(
            modelFile: File,
            cacheDir: File,
            config: LocalModelConfig = LocalModelConfig(),
            gpu: Boolean = true,
            attempts: List<LocalAccel.Attempt> = LocalAccel.attempts(LocalAccel.State(if (gpu) Accelerator.AUTO else Accelerator.CPU)),
            onAttempt: (String) -> Unit = {},
        ): LiteRtLmEngine {
            if (!modelFile.isFile) throw LocalEngineException("No local model file. Choose a .litertlm file in Settings.")
            var last: Throwable? = null
            for (a in attempts) {
                runCatching { onAttempt(a.label) }
                val engine = Engine(
                    EngineConfig(
                        modelPath = modelFile.absolutePath,
                        backend = if (a.gpu) Backend.GPU() else Backend.CPU(),
                        visionBackend = if (a.vision) Backend.GPU() else null,
                        maxNumTokens = config.contextTokens,
                        cacheDir = cacheDir.absolutePath,
                    ),
                )
                try {
                    engine.initialize()
                    return LiteRtLmEngine(engine, a.vision, config, if (a.gpu) "GPU" else "CPU")
                } catch (t: Throwable) {
                    last = t
                    runCatching { engine.close() }
                }
            }
            throw LocalEngineException("The local model could not be loaded: ${last?.message}", last)
        }

        /**
         * GOLOS K23 (the "Check model and voice" screen): loads [modelFile] on exactly one backend, the GPU when [gpu]
         * or else the CPU, without the vision part and without falling back, with the engine's benchmark on so that
         * sessions report [LocalSession.stats]. Throws when that backend fails. Does not touch the app's own engine
         * ([LocalModel.runtime]) or its settings. Blocking, seconds: call off the main thread.
         */
        @OptIn(ExperimentalApi::class)
        fun loadToMeasure(modelFile: File, cacheDir: File, config: LocalModelConfig = LocalModelConfig(), gpu: Boolean): LiteRtLmEngine {
            if (!modelFile.isFile) throw LocalEngineException("No local model file. Choose a .litertlm file in Settings.")
            val engine = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = if (gpu) Backend.GPU() else Backend.CPU(),
                    visionBackend = null,
                    maxNumTokens = config.contextTokens,
                    cacheDir = cacheDir.absolutePath,
                ),
            )
            try {
                synchronized(BENCHMARK_FLAG) {
                    // The flag is read by initialize(); it is set back at once so the app's own engine is not measured.
                    ExperimentalFlags.enableBenchmark = true
                    try {
                        engine.initialize()
                    } finally {
                        ExperimentalFlags.enableBenchmark = false
                    }
                }
            } catch (t: Throwable) {
                runCatching { engine.close() }
                throw LocalEngineException("The local model could not be loaded on the ${if (gpu) "GPU" else "CPU"}: ${t.message}", t)
            }
            return LiteRtLmEngine(engine, false, config, if (gpu) "GPU" else "CPU", measured = true)
        }

        private val BENCHMARK_FLAG = Any()

        internal fun toMessage(m: LocalMessage): Message = when (m) {
            is LocalMessage.User -> Message.user(
                Contents.of(
                    buildList<Content> {
                        m.images.forEach { add(Content.ImageBytes(it)) }
                        if (m.text.isNotEmpty() || m.images.isEmpty()) add(Content.Text(m.text))
                    },
                ),
            )
            is LocalMessage.Model -> Message.model(
                contents = Contents.of(if (m.text.isEmpty()) emptyList() else listOf(Content.Text(m.text))),
                toolCalls = m.calls.map { ToolCall(it.name, arguments(it.argumentsJson)) },
            )
            is LocalMessage.Tool -> Message.tool(Contents.of(m.responses.map { Content.ToolResponse(it.name, it.response) }))
        }

        private fun arguments(argumentsJson: String): Map<String, Any?> =
            (runCatching { json.parseToJsonElement(argumentsJson) }.getOrNull() as? JsonObject)
                ?.mapValues { plain(it.value) } ?: emptyMap()

        private fun plain(e: JsonElement): Any? = when (e) {
            is JsonNull -> null
            is JsonPrimitive -> if (e.isString) e.content else e.booleanOrNull ?: e.longOrNull ?: e.doubleOrNull ?: e.content
            is JsonObject -> e.mapValues { plain(it.value) }
            is JsonArray -> e.map { plain(it) }
        }

        private fun argumentsJson(call: ToolCall): String = JsonObject(call.arguments.mapValues { element(it.value) }).toString()

        private fun element(v: Any?): JsonElement = when (v) {
            null -> JsonNull
            is JsonElement -> v
            is String -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            // Parsed numbers arrive as doubles: whole ones go back as integers (coordinates, indexes).
            is Number -> v.toDouble().let { d -> if (d % 1.0 == 0.0 && Math.abs(d) < 1e15) JsonPrimitive(d.toLong()) else JsonPrimitive(d) }
            is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to element(x) })
            is Iterable<*> -> JsonArray(v.map { element(it) })
            is Array<*> -> JsonArray(v.map { element(it) })
            else -> JsonPrimitive(v.toString())
        }
    }
}

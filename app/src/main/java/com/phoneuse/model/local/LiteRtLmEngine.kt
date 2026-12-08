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
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/*
 * The LiteRT-LM engine (Google AI Edge, Apache 2.0, com.google.ai.edge.litertlm:litertlm-android) behind
 * [LocalEngine]. Uses only its documented Kotlin API (docs/api/kotlin/getting_started.md): Engine, Conversation with
 * automaticToolCalling = false (GOLOS runs the tools), OpenApiTool for the declarations, Message.tool with
 * Content.ToolResponse for results, Content.ImageBytes for screenshots.
 *
 * Loading follows [LocalAccel.attempts] (K52: the GPU with and then without the vision part; the CPU only when the owner
 * chose it); without the vision part the provider sends the screen tree only.
 *
 * GOLOS K52 (three CRASH_NATIVE in libart.so during local tasks): the engine calls back from its own thread, and a decode
 * stopped by a cancel (the Stop button, a screen that changed while the model thought, a time limit) goes on there for a
 * moment. So no callback calls into the conversation or lets an exception out, a conversation is closed natively only
 * after its decode ended, a new conversation waits for a stopped one, and the engine is closed after its conversations.
 */
class LiteRtLmEngine private constructor(
    private val engine: Engine,
    override val supportsImages: Boolean,
    private val config: LocalModelConfig,
    /** "GPU" or "CPU", shown on the local model screen. */
    val backendName: String,
    /** Loaded by [loadToMeasure]: sessions report the engine's benchmark figures ([LocalSession.stats]). */
    private val measured: Boolean = false,
    /** K72: this engine's hold on [EngineSlot.PROCESS], given back once the engine is closed natively. */
    private val slot: Any = Any(),
) : LocalEngine {

    /** K72: [close] is safe under a decode (K52: conversations close after their decode, the engine after them). */
    override val deferredClose: Boolean get() = true

    /** K52: the conversations opened on this engine and not closed natively yet. */
    private val live = HashSet<Session>()

    /** K52: [close] was asked for; the engine is closed once no conversation of it is decoding (see [closeIfDone]). */
    private var closeWanted = false
    private var closed = false

    override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
        // K52: one conversation decodes at a time; a stopped decode of another one is waited for first.
        // A conversation being closed is waited for until it is freed (as before K52, one conversation lives at a time).
        val before = synchronized(live) { live.toList() }
        before.forEach { it.blockUntilIdle(IDLE_WAIT_MS); it.blockUntilFreed(CALLBACK_GRACE_MS * 10) }
        // K72: a decode that is still running after the wait is never joined by a second conversation (two decodes on
        // one engine at once); the caller tries again later.
        if (before.any { it.decoding }) throw LocalEngineException("The local model is still finishing the previous answer", retryable = true)
        synchronized(live) { if (closeWanted) throw LocalEngineException("The local model is being unloaded", retryable = true) }
        val conversation = engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(system),
                initialMessages = history.map(::toMessage),
                tools = tools.map { spec -> tool(DeclaredTool(spec.descriptionJson)) },
                samplerConfig = SamplerConfig(topK = config.topK, topP = config.topP, temperature = config.temperature),
                automaticToolCalling = false,
            ),
        )
        return Session(conversation, measured, config.contextTokens).also { synchronized(live) { live += it } }
    }

    /**
     * K52: frees the engine, but never under a conversation that is still decoding (a stopped decode keeps calling back
     * into it from the engine's thread for a moment): then the engine is closed right after that conversation's close.
     */
    override fun close() {
        val open = synchronized(live) {
            closeWanted = true
            live.toList()
        }
        // A conversation left open is closed with the engine (an idle one at once, a decoding one after its decode).
        open.forEach { it.close() }
        closeIfDone()
    }

    private fun closeIfDone() {
        val now = synchronized(live) {
            if (!closeWanted || closed || live.isNotEmpty()) false else true.also { closed = true }
        }
        if (now) {
            runCatching { engine.close() }
            EngineSlot.PROCESS.release(slot)
        }
    }

    private fun closedNatively(s: Session) {
        synchronized(live) { live -= s }
        closeIfDone()
    }

    /** One generation of a [Session]: [end] is called once, from the engine's onDone or onError (or a failed start). */
    private class Generation {
        private val latch = CountDownLatch(1)
        val done: Boolean get() = latch.count == 0L
        fun end() = latch.countDown()
        fun block(timeoutMs: Long): Boolean = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private inner class Session(
        private val conversation: com.google.ai.edge.litertlm.Conversation,
        private val measured: Boolean,
        /** The engine's window (EngineConfig.maxNumTokens). */
        private val window: Int,
    ) : LocalSession {
        /** K52: the last generation; a new one starts only after it ended. */
        @Volatile private var current: Generation? = null
        private val closing = AtomicBoolean(false)
        private val nativeClosed = AtomicBoolean(false)

        private val busy: Boolean get() = current?.done == false

        /** K72: a decode of this conversation is running (also one stopped by a cancel, until its end). */
        val decoding: Boolean get() = busy && !nativeClosed.get()

        @OptIn(ExperimentalApi::class)
        override fun stats(): LocalStats? = if (!measured || busy || nativeClosed.get()) null else runCatching {
            val b = conversation.getBenchmarkInfo()
            LocalStats(b.lastPrefillTokenCount, b.lastPrefillTokensPerSecond, b.lastDecodeTokenCount, b.lastDecodeTokensPerSecond, b.timeToFirstTokenInSecond)
        }.getOrNull()

        /** K62: the window less the tokens the conversation holds; read only while no decode runs. */
        override fun room(): Int? = if (busy || nativeClosed.get()) null else runCatching { window - conversation.getTokenCount() }.getOrNull()

        override suspend fun awaitIdle(timeoutMs: Long): Boolean {
            val g = current ?: return true
            if (g.done) return true
            return withTimeoutOrNull(timeoutMs) {
                while (!g.done) delay(IDLE_POLL_MS)
                true
            } ?: false
        }

        fun blockUntilIdle(timeoutMs: Long): Boolean = current?.block(timeoutMs) ?: true

        /** When this conversation is being closed: waits (at most [timeoutMs]) until it is freed natively. */
        fun blockUntilFreed(timeoutMs: Long) {
            val until = System.currentTimeMillis() + timeoutMs
            while (closing.get() && !nativeClosed.get() && System.currentTimeMillis() < until) Thread.sleep(IDLE_POLL_MS)
        }

        override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply = send(message, LocalLimits.NONE, onText)

        /**
         * K69: [limits] go to this one message only (sendMessageAsync's maxOutputToken and thinkingConfig, LiteRT-LM
         * 0.20); the conversation's own settings stay. The reply's [LocalReply.firstMs] and [LocalReply.totalMs] are
         * measured on the engine's thread from the send.
         */
        override suspend fun send(message: LocalMessage, limits: LocalLimits, onText: (String) -> Unit): LocalReply {
            if (closing.get()) throw LocalEngineException("The local model's conversation is closed", retryable = true)
            if (!awaitIdle(IDLE_WAIT_MS)) throw LocalEngineException("The local model is still finishing the previous answer", retryable = true)
            val generation = Generation()
            // K72: the start and [close] take turns: a close either sees this generation (and waits for its end) or comes
            // first (and the send is refused), never a close between the check and the native send.
            synchronized(this) {
                if (closing.get()) throw LocalEngineException("The local model's conversation is closed", retryable = true)
                current = generation
            }
            val result = CompletableDeferred<LocalReply>()
            val text = StringBuilder()
            val thought = StringBuilder()
            val calls = ArrayList<LocalCall>()
            val sentAt = System.nanoTime()
            // K69: the first piece of any kind (text, a call, a thought), in ns from the send; 0 = none yet.
            val firstAt = java.util.concurrent.atomic.AtomicLong(0L)
            fun since(t: Long): Long = (t - sentAt) / 1_000_000
            // K52: everything the engine's thread calls here only reads its message and fills these buffers; nothing
            // calls back into the conversation, and nothing may throw out into the native code.
            val callback = object : MessageCallback {
                override fun onMessage(message: Message) {
                    if (generation.done) return
                    try {
                        firstAt.compareAndSet(0L, System.nanoTime())
                        val piece = message.toString()
                        synchronized(text) {
                            if (piece.isNotEmpty()) text.append(piece)
                            // K48: Message.toString() is the contents only; a thinking channel is kept apart.
                            for (v in message.channels.values) thought.append(v)
                            for (c in message.toolCalls) calls += LocalCall(c.name, argumentsJson(c))
                        }
                        if (piece.isNotEmpty()) runCatching { onText(piece) }
                    } catch (t: Throwable) {
                        // A Kotlin exception must never unwind into the engine's thread.
                    }
                }

                override fun onDone() {
                    try {
                        val end = System.nanoTime()
                        val first = firstAt.get().takeIf { it != 0L }?.let(::since)
                        result.complete(
                            synchronized(text) {
                                LocalReply(text.toString(), calls.toList(), null, thought.toString(), firstMs = first, totalMs = since(end))
                            },
                        )
                    } finally {
                        generation.end()
                    }
                }

                override fun onError(throwable: Throwable) {
                    try {
                        val msg = throwable.message.orEmpty()
                        val sofar = synchronized(text) { text.toString() }
                        when {
                            throwable is CancellationException -> result.completeExceptionally(throwable)
                            // The engine's tool-call parser refused the call: the raw reply is in the message, and
                            // Gemma4ToolCalls reads it from the text.
                            msg.contains("Failed to parse tool calls") ->
                                result.complete(LocalReply(sofar + rawFrom(msg), synchronized(text) { calls.toList() }, null, synchronized(text) { thought.toString() }))
                            CONTEXT_FULL.any { msg.contains(it, ignoreCase = true) } ->
                                result.completeExceptionally(LocalEngineException("The local model's context is full: $msg", throwable, retryable = true, contextFull = true))
                            else -> result.completeExceptionally(LocalEngineException("The local model failed: $msg", throwable, retryable = true))
                        }
                    } catch (t: Throwable) {
                        result.completeExceptionally(t)
                    } finally {
                        generation.end()
                    }
                }
            }
            try {
                val think = if (limits.noThinking) ThinkingConfig(enableThinking = false) else null
                if (limits.maxTokens == null && think == null) {
                    conversation.sendMessageAsync(toMessage(message), callback)
                } else {
                    conversation.sendMessageAsync(toMessage(message), callback, maxOutputToken = limits.maxTokens, thinkingConfig = think)
                }
            } catch (t: Throwable) {
                generation.end()
                throw LocalEngineException("The local model failed: ${t.message}", t, retryable = true)
            }
            val reply = try {
                result.await()
            } catch (e: CancellationException) {
                // K52: asks the engine to stop; the decode ends on its own thread later, and [awaitIdle] waits for it.
                if (!generation.done) runCatching { conversation.cancelProcess() }
                throw e
            }
            // K48: LiteRT-LM ends a decode that filled the window with a normal onDone (its conversation does not return
            // an error on max tokens), so a full window is told by the token count. K52: read here, on the caller's
            // thread after the decode ended, never from inside the engine's callback.
            val used = if (reply.finishReason != null) null else runCatching { conversation.getTokenCount() }.getOrNull()
            val reason = when {
                reply.finishReason != null -> reply.finishReason
                used == null -> null
                used >= window - WINDOW_SLACK -> "max_tokens"
                else -> "stop"
            }
            return reply.copy(finishReason = reason)
        }

        /**
         * K52: the conversation is closed natively only when its decode has ended: a close during a (stopped) decode
         * waits for its end on [CLOSER], never on the engine's own thread, with a short grace for the callback to return.
         */
        override fun close() {
            val g = synchronized(this) {
                if (!closing.compareAndSet(false, true)) return
                current
            }
            if (g == null || g.done) {
                nativeClose()
            } else {
                CLOSER.execute {
                    if (g.block(LEAK_AFTER_MS)) {
                        Thread.sleep(CALLBACK_GRACE_MS)
                        nativeClose()
                    }
                    // Never ended: the conversation and its engine are left open (memory) rather than freed under the
                    // engine's thread (a native crash).
                }
            }
        }

        private fun nativeClose() {
            if (!nativeClosed.compareAndSet(false, true)) return
            runCatching { conversation.close() }
            closedNatively(this)
        }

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

        /** K52: how long a stopped decode is waited for before a new turn, a new conversation or a close. */
        const val IDLE_WAIT_MS = 15_000L

        /** K52: a decode that never ended after this long leaves its conversation open instead of freeing it. */
        private const val LEAK_AFTER_MS = 120_000L

        /** K52: after onDone/onError the engine's thread still returns from the callback; the native close waits this long. */
        private const val CALLBACK_GRACE_MS = 100L

        private const val IDLE_POLL_MS = 20L

        /** K72: how long a load waits for the engine loaded before it to be freed ([takeSlot]). */
        const val SLOT_WAIT_MS = 20_000L

        /** K52: one thread that closes conversations whose decode was still running at close (never the engine's thread). */
        private val CLOSER = Executors.newSingleThreadExecutor { r -> Thread(r, "litertlm-closer").apply { isDaemon = true } }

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
            /**
             * K69, S8: the engine's benchmark on (ExperimentalFlags.enableBenchmark, read by initialize() and set back at
             * once), so that its sessions report [LocalSession.stats]: prefill and decode apart. Only S8's own engine.
             */
            measure: Boolean = false,
        ): LiteRtLmEngine {
            if (!modelFile.isFile) throw LocalEngineException("No local model file. Choose a .litertlm file in Settings.")
            val slot = takeSlot()
            // K72: the slot goes back when no try loaded (also when a try throws before its own catch).
            try {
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
                        if (measure) initializeMeasured(engine) else engine.initialize()
                        return LiteRtLmEngine(engine, a.vision, config, if (a.gpu) "GPU" else "CPU", measured = measure, slot = slot)
                    } catch (t: Throwable) {
                        last = t
                        runCatching { engine.close() }
                    }
                }
                throw LocalEngineException("The local model could not be loaded: ${last?.message}", last)
            } catch (t: Throwable) {
                EngineSlot.PROCESS.release(slot)
                throw t
            }
        }

        /**
         * GOLOS K23 (the "Check model and voice" screen): loads [modelFile] on exactly one backend, the GPU when [gpu]
         * or else the CPU, without the vision part and without falling back, with the engine's benchmark on so that
         * sessions report [LocalSession.stats]. Throws when that backend fails. Does not touch the app's own engine
         * ([LocalModel.runtime]) or its settings. Blocking, seconds: call off the main thread.
         */
        fun loadToMeasure(modelFile: File, cacheDir: File, config: LocalModelConfig = LocalModelConfig(), gpu: Boolean): LiteRtLmEngine {
            if (!modelFile.isFile) throw LocalEngineException("No local model file. Choose a .litertlm file in Settings.")
            val slot = takeSlot()
            var engine: Engine? = null
            try {
                engine = Engine(
                    EngineConfig(
                        modelPath = modelFile.absolutePath,
                        backend = if (gpu) Backend.GPU() else Backend.CPU(),
                        visionBackend = null,
                        maxNumTokens = config.contextTokens,
                        cacheDir = cacheDir.absolutePath,
                    ),
                )
                initializeMeasured(engine)
            } catch (t: Throwable) {
                engine?.let { e -> runCatching { e.close() } }
                EngineSlot.PROCESS.release(slot)
                throw LocalEngineException("The local model could not be loaded on the ${if (gpu) "GPU" else "CPU"}: ${t.message}", t)
            }
            return LiteRtLmEngine(engine, false, config, if (gpu) "GPU" else "CPU", measured = true, slot = slot)
        }

        /**
         * K72: one copy of the model in memory: a load waits (at most [SLOT_WAIT_MS]) until the engine loaded before is
         * closed natively (a close under a decode ends with that decode), and is refused when it is not by then. The
         * app's runtime, S5/S8's own engines and «Проверка модели и голоса» all load here.
         */
        private fun takeSlot(): Any {
            val slot = Any()
            if (!EngineSlot.PROCESS.acquire(slot, SLOT_WAIT_MS)) {
                throw LocalEngineException(
                    "Another copy of the local model is still in memory (an earlier answer is still ending). Try again in a minute or restart the app.",
                    retryable = true,
                )
            }
            return slot
        }

        private val BENCHMARK_FLAG = Any()

        /** [engine] initialized with the benchmark on; the flag is read by initialize() and set back at once. */
        @OptIn(ExperimentalApi::class)
        private fun initializeMeasured(engine: Engine) {
            synchronized(BENCHMARK_FLAG) {
                ExperimentalFlags.enableBenchmark = true
                try {
                    engine.initialize()
                } finally {
                    ExperimentalFlags.enableBenchmark = false
                }
            }
        }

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

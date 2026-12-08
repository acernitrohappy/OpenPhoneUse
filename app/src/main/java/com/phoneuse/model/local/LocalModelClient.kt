package com.phoneuse.model.local

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelException
import com.phoneuse.model.ModelFailure
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    /** K53: told around each step that gives the model a picture of the screen (the task mark's «vision: …»). */
    private val frames: FrameMarks? = null,
    /** GOLOS K69 «Короткие ответы модели» (off by default): read at each step, see [ShortReplies]. */
    private val short: () -> Boolean = { false },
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
        // K53: set when this step's request carries a picture; the mark is written just before it goes to the engine.
        var framed = false
        var ok = false
        val shortOn = runCatching { short() }.getOrDefault(false)
        val system = if (shortOn) ShortReplies.instructions(instructions) else instructions
        val limits = if (shortOn) ShortReplies.limits(input, tools) else LocalLimits.NONE
        val reply = try {
            runtime.run(
                prepare = { engine ->
                    LocalPrompt.build(system, input, tools, config, images && engine.supportsImages, ::turnOf).copy(limits = limits).also { r ->
                        if (r.hasImages && frames != null) {
                            framed = true
                            runCatching { frames?.before() }
                        }
                    }
                },
                onText = filter::accept,
            ).also { ok = true }
        } catch (e: CancellationException) {
            throw e
        } catch (e: LocalEngineException) {
            throw ModelException(
                null, e.message ?: "local model failed",
                code = if (e.contextFull) "context_length_exceeded" else null,
                retryable = e.retryable, failure = ModelFailure.BAD_RESPONSE,
            )
        } finally {
            // The process lived through the step: the picture did not end it, whatever the step's result.
            if (framed) runCatching { frames?.after(ok) }
        }
        // K52: the calls are read in every shape Gemma 4 writes them in, for the tools offered this step only.
        val (found, text) = Gemma4ToolCalls.read(reply, tools.mapTo(HashSet()) { it.name })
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
 * GOLOS K53: the marks around a step that gives the phone's model a picture of the screen. [before] is called right
 * before such a request goes to the engine (still under the engine's lock), [after] once the step has ended with the
 * process alive ([ok]: the engine answered). If the process dies in between, the task mark still says «vision: …»,
 * and the next start knows the native crash came on a picture (ExitReasons.engineVerdict → IMAGE_CRASH).
 */
interface FrameMarks {
    fun before()
    fun after(ok: Boolean)
}

/**
 * Holds the loaded engine and its open conversation for the whole app: loading a 2.6 GB model takes seconds, and
 * LiteRT-LM runs one conversation at a time, so calls queue on [lock].
 *
 * The conversation is kept between steps. When a step's history is exactly what the open conversation already
 * holds (its earlier messages plus the model's own reply), only the new message is sent and the engine reuses its
 * cache; otherwise (a new run, a trimmed history, a screenshot after a tool output) the conversation is opened anew
 * from the history, which costs a full prefill.
 *
 * GOLOS K52: [lock] is one for the whole process ([NATIVE]): the app's runtime, a sandbox run's own one (S5 «на
 * процессоре») and every load, turn, close and unload of them take turns, never two at once. A turn that was stopped
 * (Stop, a screen that changed while the model thought, a time limit) holds the lock until the engine has really
 * ended its decode ([LocalSession.awaitIdle]); only then is the conversation closed, so nothing is freed or opened anew
 * under a decode that still calls back from the engine's thread.
 */
class LocalRuntime(
    private val lock: Mutex = NATIVE,
    /**
     * GOLOS K62 «Ускорение: повторное использование контекста» (off by default): the open conversation is also kept
     * when the new history differs from it only in older tool outputs or texts that got shorter (the agent replaces
     * an older screen by its digest, [com.phoneuse.agent.AgentLoop]'s elideScreen) — the engine then still holds the
     * longer text, which costs window but no new prefill. See [shrunkOnly]; kept only while the window has room.
     */
    private val reuseShrunk: () -> Boolean = { false },
    /**
     * GOLOS K72 «безопасный режим»: once after a native crash of the phone's model on the GPU without vision
     * ([LocalModel.beginTask]), every step opens its conversation anew (a full prefill): no conversation goes on.
     */
    private val safe: () -> Boolean = { false },
    /**
     * GOLOS K72: where the engine's blocking work runs (a load takes seconds, a close frees gigabytes): never the
     * caller's thread, which may be the main one (Settings «Ускоритель», «Удалить модель» call [unload] from the screen).
     */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val load: () -> LocalEngine,
) {
    private var engine: LocalEngine? = null
    private var session: LocalSession? = null
    private var sessionKey: Pair<String, List<LocalToolSpec>>? = null
    private var transcript: List<LocalMessage> = emptyList()

    /** How many conversations were opened (tests check the reuse). */
    @Volatile var opened = 0
        private set

    /** GOLOS K62: characters of history sent to the engine when a conversation was opened (the prefill's size). */
    @Volatile var prefilledChars = 0L
        private set

    /** GOLOS K62: steps that went on in the open conversation although older outputs had been shortened. */
    @Volatile var reusedShrunk = 0
        private set

    /**
     * GOLOS K72: steps whose history matched the open conversation exactly but whose window had no room for the new
     * message and a reply: opened anew (a full prefill of the budgeted history) instead of going on past the window.
     */
    @Volatile var noRoomReopens = 0
        private set

    /**
     * GOLOS K69, S8: told after every turn that went well ([LocalTurn]: a new conversation or the open one, the reply's
     * timing and size, the engine's figures when it measures). Null (the app's runtime): nothing is told.
     */
    @Volatile var onTurn: ((LocalTurn) -> Unit)? = null

    /** K52: conversations whose decode never ended: kept (not closed) with their engine, which is then not closed either. */
    private val stuck = ArrayList<LocalSession>()

    /** Loads the engine if needed, builds the request with [prepare] (it may ask the engine what it takes) and sends it. */
    internal suspend fun run(prepare: (LocalEngine) -> LocalPrompt.Request, onText: (String) -> Unit): LocalReply = lock.withLock {
        val e = engine ?: try {
            // K72: one engine in memory: another runtime on this lock (S5/S8's own, or the app's) frees its engine first.
            freeOthers()
            // K72: a load that ends after a cancel is still kept (and so freed later), never lost with its memory.
            withContext(io + NonCancellable) { load() }.also {
                engine = it
                synchronized(HOLDERS) { HOLDERS += this }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            throw t as? LocalEngineException ?: LocalEngineException("The local model could not be loaded: ${t.message}", t)
        }
        send(e, prepare(e), onText)
    }

    /** K72: the other runtimes of [lock] that hold an engine free it (called under [lock]). */
    private suspend fun freeOthers() {
        val others = synchronized(HOLDERS) { HOLDERS.filter { it !== this && it.lock === lock } }
        for (o in others) o.free()
    }

    private suspend fun send(e: LocalEngine, request: LocalPrompt.Request, onText: (String) -> Unit): LocalReply {
        if (stuck.isNotEmpty() && !drainStuck(IDLE_WAIT_MS)) {
            throw LocalEngineException("The local model is still finishing an earlier answer", retryable = true)
        }
        val key = request.system to request.tools
        val open = session
        // K72: the safe mode goes on in no conversation (each step a full prefill), once after a crash without vision.
        val safeOn = runCatching { safe() }.getOrDefault(false)
        val matches = !safeOn && open != null && sessionKey == key && transcript == request.history
        // K72: an exact match goes on only while the window has room for the new message and a reply: the engine also
        // holds what the agent does not count (the model's thinking, its call markup), so an exact match alone could
        // go past the window (EngineConfig.maxNumTokens), where LiteRT-LM may abort instead of answering.
        val exact = matches && roomFor(open!!, request.last)
        if (matches && !exact) noRoomReopens++
        // K62: behind its setting, older outputs that only got shorter do not cost a new prefill while there is room.
        val shrunk = !safeOn && !matches && open != null && sessionKey == key && runCatching { reuseShrunk() }.getOrDefault(false) &&
            shrunkOnly(transcript, request.history) && roomFor(open, request.last)
        if (shrunk) reusedShrunk++
        val reopened = !(exact || shrunk)
        // K69, S8: why this step reads everything again (only worked out while S8 listens).
        val why = when {
            !reopened || onTurn == null -> null
            matches -> Reopen.Why(Reopen.NO_ROOM)
            else -> reopenReason(open != null, sessionKey == key, transcript, request.history, runCatching { reuseShrunk() }.getOrDefault(false))
        }
        var prefill = 0
        val s = if (!reopened) open!! else {
            closeSession()
            try {
                withContext(io + NonCancellable) { e.open(request.system, request.tools, request.history) }.also {
                    session = it
                    sessionKey = key
                    opened++
                    prefill = request.system.length + request.history.sumOf(::chars)
                    prefilledChars += prefill
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                throw t as? LocalEngineException ?: LocalEngineException("The local model could not start: ${t.message}", t)
            }
        }
        return try {
            val reply = s.send(request.last, request.limits, onText)
            // K62: after a reuse of shortened outputs the conversation holds the longer ones; the agent's (shorter)
            // history is what the next step is compared with, so a further shortening is told as such.
            transcript = request.history + request.last + modelMessage(reply, request.tools.mapTo(HashSet()) { it.name })
            onTurn?.let { tell ->
                val out = reply.text.length + reply.thought.length + reply.calls.sumOf { it.name.length + it.argumentsJson.length }
                val stats = runCatching { s.stats() }.getOrNull()
                runCatching { tell(LocalTurn(reopened, prefill + chars(request.last), reply.firstMs, reply.totalMs, out, stats, why)) }
            }
            if (reply.finishReason == "max_tokens") closeSession()
            reply
        } catch (t: Throwable) {
            // A failed or stopped turn leaves the conversation in an unknown state: the next step starts afresh. K52: a
            // stopped one is closed only after the engine ended its decode, still under the lock.
            withContext(NonCancellable) { closeSession() }
            if (t is CancellationException) throw t
            throw t as? LocalEngineException ?: LocalEngineException("The local model failed: ${t.message}", t)
        }
    }

    /**
     * K62: whether the open conversation has room for [last] and a reply (unknown room counts as room). K72: also for an
     * exact match; a picture counts as the budget counts it ([LocalModelConfig.imageTokens]).
     */
    private fun roomFor(s: LocalSession, last: LocalMessage): Boolean {
        val room = runCatching { s.room() }.getOrNull() ?: return true
        val images = (last as? LocalMessage.User)?.images?.size ?: 0
        return room > com.phoneuse.model.TokenEstimate.tokens(textOf(last)) + images * IMAGE_TOKENS + SHRUNK_RESERVE_TOKENS
    }

    /** The reply as the agent will send it back next step (text without call markup, then the calls). */
    private fun modelMessage(reply: LocalReply, known: Set<String>): LocalMessage.Model {
        val (calls, text) = Gemma4ToolCalls.read(reply, known)
        return LocalMessage.Model(text, calls.map { LocalCall(it.name, it.argumentsJson.ifBlank { "{}" }) })
    }

    /** K52: closes the open conversation once its decode has ended; one that never ends is kept in [stuck], not closed. */
    private suspend fun closeSession() {
        val s = session
        session = null
        sessionKey = null
        transcript = emptyList()
        if (s == null) return
        if (s.awaitIdle(IDLE_WAIT_MS)) withContext(io) { runCatching { s.close() } } else stuck += s
    }

    /** K52: closes the [stuck] conversations that ended meanwhile; true when none is left. */
    private suspend fun drainStuck(timeoutMs: Long): Boolean {
        val it = stuck.iterator()
        while (it.hasNext()) {
            val s = it.next()
            if (s.awaitIdle(timeoutMs)) {
                withContext(io) { runCatching { s.close() } }
                it.remove()
            }
        }
        return stuck.isEmpty()
    }

    /**
     * Frees the model's memory (the model file was removed or replaced). K52: waits for a decode in progress (the lock)
     * and for a stopped one to end; an engine under a decode that never ended is left loaded rather than freed under it.
     */
    suspend fun unload() = lock.withLock { free() }

    /**
     * [unload] under [lock] (held by the caller). K72: the native close runs on [io], never the caller's (main) thread;
     * under a decode that never ended an engine whose close waits for its decodes ([LocalEngine.deferredClose]) is
     * closed that way (freed once the decode ends, so the next load is not refused for a copy still in memory).
     */
    private suspend fun free() = withContext(NonCancellable) {
        closeSession()
        val clean = drainStuck(IDLE_WAIT_MS)
        val e = engine
        if (clean) {
            if (e != null) withContext(io) { runCatching { e.close() } }
        } else {
            // Kept referenced (never collected and finalized under the engine's thread).
            val left = stuck.toList()
            synchronized(KEPT) { KEPT.addAll(left + listOfNotNull(e)) }
            if (e != null && e.deferredClose) withContext(io) { left.forEach { runCatching { it.close() } }; runCatching { e.close() } }
            stuck.clear()
        }
        engine = null
        synchronized(HOLDERS) { HOLDERS -= this@LocalRuntime }
    }

    companion object {
        /** K62: tokens kept free for the reply when a conversation goes on (K72: an exact match too). */
        const val SHRUNK_RESERVE_TOKENS = 1024

        /** K72: what a picture in the new message costs in the window (as [LocalPrompt]'s budget counts it). */
        private val IMAGE_TOKENS = LocalModelConfig().imageTokens

        /** K62: at least this many first characters must stay the same for an output to count as shortened. */
        const val SHRUNK_PREFIX = 8

        /**
         * K62: [now] is [held] with some older tool outputs or texts shortened and nothing else changed: the same
         * messages in the same order, the same calls and pictures; each changed text keeps its first [SHRUNK_PREFIX]
         * characters and got shorter. False when nothing changed (that is an exact match) or anything else did.
         */
        fun shrunkOnly(held: List<LocalMessage>, now: List<LocalMessage>): Boolean {
            if (held.size != now.size || held.isEmpty()) return false
            var changed = false
            for (i in held.indices) {
                val a = held[i]
                val b = now[i]
                if (a == b) continue
                val ok = when {
                    a is LocalMessage.Tool && b is LocalMessage.Tool -> a.responses.size == b.responses.size &&
                        a.responses.zip(b.responses).all { (x, y) -> x.name == y.name && (x.response == y.response || shorter(x.response, y.response)) }
                    a is LocalMessage.User && b is LocalMessage.User -> a.images.isEmpty() && b.images.isEmpty() && shorter(a.text, b.text)
                    else -> false
                }
                if (!ok) return false
                changed = true
            }
            return changed
        }

        /**
         * K69, S8: why a step opened a conversation anew instead of going on in the open one: none was open ([Reopen.NEW]:
         * the first step, or the one after a failed or cut turn), the system prompt or the tools changed, the history has
         * another length (the window's budget dropped its oldest messages, a fold), only older outputs got shorter but the
         * reuse is off ([Reopen.SHORTENED]) or there was no room ([Reopen.NO_ROOM]), or a message differs: [Reopen.Why.at]
         * is its index and [Reopen.Why.kind] its kind («user», «model», «tool»).
         */
        fun reopenReason(open: Boolean, sameKey: Boolean, held: List<LocalMessage>, now: List<LocalMessage>, reuseOn: Boolean): Reopen.Why = when {
            !open -> Reopen.Why(Reopen.NEW)
            !sameKey -> Reopen.Why(Reopen.PROMPT)
            held.size != now.size -> Reopen.Why(Reopen.LENGTH)
            shrunkOnly(held, now) -> Reopen.Why(if (reuseOn) Reopen.NO_ROOM else Reopen.SHORTENED)
            else -> {
                val i = held.indices.firstOrNull { held[it] != now[it] } ?: 0
                Reopen.Why(Reopen.CHANGED, i, kind(now.getOrNull(i)))
            }
        }

        private fun kind(m: LocalMessage?): String = when (m) {
            is LocalMessage.User -> "user"
            is LocalMessage.Model -> "model"
            is LocalMessage.Tool -> "tool"
            null -> "?"
        }

        private fun shorter(old: String, new: String): Boolean =
            new.length < old.length && new.length >= SHRUNK_PREFIX && old.regionMatches(0, new, 0, SHRUNK_PREFIX)

        private fun textOf(m: LocalMessage): String = when (m) {
            is LocalMessage.User -> m.text
            is LocalMessage.Model -> m.text + m.calls.joinToString { it.argumentsJson }
            is LocalMessage.Tool -> m.responses.joinToString("\n") { it.response }
        }

        internal fun chars(m: LocalMessage): Int = textOf(m).length

        /** K52: the one lock of every LiteRT-LM engine in the process (see [LocalRuntime]). */
        val NATIVE = Mutex()

        /** K72: the runtimes that hold a loaded engine now (weakly: a dropped runtime does not stay here). */
        private val HOLDERS: MutableSet<LocalRuntime> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

        /** K52: engines and conversations left under a decode that never ended (see [unload]). */
        private val KEPT = ArrayList<Any>()

        /** K52: how long a stopped decode is waited for before its conversation is closed (it usually ends at once). */
        const val IDLE_WAIT_MS = 15_000L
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
            (maxOf(sent, seen.length - LONGEST) until seen.length).firstOrNull { i ->
                val tail = seen.substring(i)
                MARKERS.any { it.length > tail.length && it.startsWith(tail) }
            } ?: seen.length
        }
        if (end > sent) {
            out(seen.substring(sent, end))
            sent = end
        }
        if (markup != null) stopped = true
    }

    private companion object {
        /** K52: also a fenced call block and Gemma 4's thinking, which are parsed or kept apart, not shown. */
        val MARKERS = listOf("<|tool_call>", "<tool_call>", "```tool_code", "```tool_call", "<|channel>")
        val LONGEST = MARKERS.maxOf { it.length }
    }
}

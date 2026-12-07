package com.phoneuse.model

import com.phoneuse.i18n.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * GOLOS K55: how long a step waits for a cloud model, and what the owner is told meanwhile.
 *
 * Field fact (realme, 0.6.11, «Облако · Gemini», free key): a task hung over 4 minutes on «Думаю…» with no line at all.
 * Before K55 a step could wait 3 × 120 s for a stream with no byte (OkHttp's read timeout, two network retries), or
 * five 429/5xx answers with their backoff, and the UI showed nothing of it. Now:
 * - while the model has not answered, the chat and the overlay get a line every [Limits.noticeMs] («Нет ответа от
 *   Gemini 15 с…»), and before each repeat a line with the reason, the wait and the attempt («Gemini занят (лимит
 *   бесплатного тарифа) — жду 20 с, попытка 2 из 4»);
 * - a step ends when no first byte came in [Limits.firstByteMs] or the waiting of the step passed [Limits.stepWaitMs];
 * - a final failure is a [ModelException] with a [CODE_PREFIX] code, not retryable (ModelRetry does not start the
 *   waits over), whose message says the reason and what to do, in the app language.
 */
object CloudWait {
    /** [ModelException.code] of a failure this file worded; ModelRetry shows its message as it is. */
    const val CODE_PREFIX = "cloud_wait:"

    data class Limits(
        val firstByteMs: Long = 45_000,
        val stepWaitMs: Long = 90_000,
        val noticeMs: Long = 15_000,
        val attempts: Int = 4,
        val baseRetryMs: Long = 2_000,
        val maxRetryWaitMs: Long = 30_000,
    )

    /** Why a cloud call failed, as far as the owner needs to know. */
    enum class Reason { RATE_MINUTE, RATE_DAY, OVERLOADED, NETWORK, NO_ANSWER, WAIT_LIMIT, MODEL_UNAVAILABLE, AUTH, OTHER }

    /** Set by the HTTP client when the first byte of the answer (or an error answer) arrives. */
    class FirstByte : AbstractCoroutineContextElement(FirstByte) {
        companion object Key : CoroutineContext.Key<FirstByte>

        val signal = CompletableDeferred<Unit>()
        fun mark() {
            signal.complete(Unit)
        }
        val marked: Boolean get() = signal.isCompleted
    }

    private val MODEL_MISSING = Regex(
        """(?i)model[^.\n]{0,80}(not found|is not supported|not supported|does not exist|not available|unknown)|(unknown|invalid|unsupported) model""",
    )

    fun classify(e: ModelException): Reason {
        val status = e.status
        val m = e.message.orEmpty()
        val code = e.code.orEmpty()
        return when {
            code.startsWith(CODE_PREFIX) -> runCatching { Reason.valueOf(code.removePrefix(CODE_PREFIX)) }.getOrDefault(Reason.OTHER)
            status == 401 || status == 403 -> Reason.AUTH
            status == 404 || (status == 400 && MODEL_MISSING.containsMatchIn(m)) -> Reason.MODEL_UNAVAILABLE
            // A free-tier quota of 0: this model is not in the key's free tier at all.
            status == 429 && Regex("""(?i)limit:\s*0\b""").containsMatchIn(m) -> Reason.MODEL_UNAVAILABLE
            status == 429 && (code.endsWith(":per_day") || Regex("""(?i)per ?day|daily""").containsMatchIn(m) ||
                code == "insufficient_quota") -> Reason.RATE_DAY
            status == 429 -> Reason.RATE_MINUTE
            status != null && status >= 500 -> Reason.OVERLOADED
            status == null && e.failure == ModelFailure.NETWORK && !e.afterOutput -> Reason.NETWORK
            else -> Reason.OTHER
        }
    }

    /** Whether the same request may go again after a wait. */
    fun retryable(r: Reason): Boolean = r == Reason.RATE_MINUTE || r == Reason.OVERLOADED || r == Reason.NETWORK

    private fun secs(ms: Long): Long = (ms + 999) / 1000

    /** The line before a repeat: why, how long, which attempt. */
    fun waitLine(provider: String, free: Boolean, r: Reason, e: ModelException, waitMs: Long, attempt: Int, of: Int): String {
        val s = secs(waitMs)
        val why = when (r) {
            Reason.RATE_MINUTE -> if (free) tr("$provider is busy (free tier limit)", "$provider 사용량이 몰렸어요(무료 등급 한도)") else tr("$provider is busy (rate limit)", "$provider 요청 한도에 걸렸어요")
            Reason.OVERLOADED -> tr("$provider is overloaded (error ${e.status})", "$provider 서버가 바빠요(오류 ${e.status})")
            else -> tr("No connection to $provider", "$provider 에 연결되지 않아요")
        }
        return why + " — " + tr("waiting $s s, attempt $attempt of $of", "${s}초 기다려요, 시도 $attempt/$of")
    }

    /** The line while no byte of the answer came yet. */
    fun silentLine(provider: String, elapsedMs: Long): String {
        val s = secs(elapsedMs)
        return tr("No answer from $provider for $s s…", "$provider 응답 없음 ${s}초…")
    }

    /** The line when a model id the key cannot use was replaced. */
    fun modelSwitchLine(failed: String, chosen: String): String =
        tr("Model $failed is not available for this key — chose $chosen", "이 키로는 $failed 모델을 쓸 수 없어요 — $chosen 로 바꿨어요")

    /** The owner-facing message of a final failure. */
    fun finalMessage(provider: String, free: Boolean, r: Reason, e: ModelException?, model: String, limits: Limits, attempts: Int): String = when (r) {
        Reason.RATE_DAY -> if (free) {
            tr("The free $provider limit is used up (per day). Wait or switch to \"My computer\".", "무료 $provider 한도를 다 썼어요(하루). 기다리거나 '내 컴퓨터'로 바꿔 주세요.")
        } else {
            tr("The $provider limit is used up (per day). Wait or switch the model in Settings.", "$provider 한도를 다 썼어요(하루). 기다리거나 설정에서 모델을 바꿔 주세요.")
        }
        Reason.RATE_MINUTE -> if (free) {
            tr("The free $provider limit is used up (per minute). Wait or switch to \"My computer\".", "무료 $provider 한도를 다 썼어요(분당). 기다리거나 '내 컴퓨터'로 바꿔 주세요.")
        } else {
            tr("The $provider limit is used up (per minute). Wait a minute and try again.", "$provider 한도를 다 썼어요(분당). 1분 뒤 다시 시도해 주세요.")
        }
        Reason.OVERLOADED -> tr(
            "$provider is overloaded (error ${e?.status}); $attempts attempts did not help. Try later or switch to \"My computer\".",
            "$provider 서버가 바빠요(오류 ${e?.status}). ${attempts}번 시도했지만 안 됐어요. 나중에 다시 하거나 '내 컴퓨터'로 바꿔 주세요.",
        )
        Reason.NETWORK -> tr("No connection to $provider. Check the internet and try again.", "$provider 에 연결되지 않아요. 인터넷을 확인하고 다시 시도해 주세요.")
        Reason.NO_ANSWER -> tr(
            "$provider did not answer in ${secs(limits.firstByteMs)} s — the step was stopped. Check the internet or try later; on the free tier choose a Flash-Lite model.",
            "$provider 가 ${secs(limits.firstByteMs)}초 동안 답하지 않아 단계를 멈췄어요. 인터넷을 확인하거나 나중에 다시 해 주세요. 무료 등급에서는 Flash-Lite 모델을 고르세요.",
        )
        Reason.WAIT_LIMIT -> tr(
            "$provider gave no answer in ${secs(limits.stepWaitMs)} s of waiting — the step was stopped. Try later or switch to \"My computer\".",
            "$provider 를 ${secs(limits.stepWaitMs)}초 기다렸지만 답이 없어 단계를 멈췄어요. 나중에 다시 하거나 '내 컴퓨터'로 바꿔 주세요.",
        )
        Reason.MODEL_UNAVAILABLE -> tr(
            "Model $model is not available for this key. Choose another one in Settings › Cloud › $provider.",
            "이 키로는 $model 모델을 쓸 수 없어요. 설정 › 클라우드 › $provider 에서 다른 모델을 골라 주세요.",
        )
        Reason.AUTH, Reason.OTHER -> e?.message.orEmpty()
    }

    /** The line on the result when the phone's model finished a task of the hybrid brain. */
    fun fellBackLine(provider: String): String =
        tr("$provider stopped answering — I finished on the phone's model.", "$provider 가 응답하지 않아 휴대폰 모델로 마쳤어요.")

    /**
     * The models tried in order after [failed] could not be used: the Flash-Lite family first (fast, function calling,
     * the largest free daily limit), then Flash. Only ids [listed] by the key's own models endpoint are chosen.
     */
    val GEMINI_PREFERRED = listOf(
        "gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-flash-lite-latest", "gemini-2.5-flash-lite",
        "gemini-flash-latest", "gemini-3.5-flash", "gemini-2.5-flash",
    )

    fun pickModel(failed: String, listed: List<String>, preferred: List<String> = GEMINI_PREFERRED): String? {
        val ids = listed.map { it.removePrefix("models/") }.filter { it != failed }
        preferred.firstOrNull { it in ids }?.let { return it }
        val usable = ids.filter { id -> listOf("tts", "image", "live", "embedding", "audio", "preview").none { it in id } }
        return usable.firstOrNull { "flash-lite" in it } ?: usable.firstOrNull { "flash" in it }
    }
}

/**
 * GOLOS K55: [inner] (a cloud model) under [CloudWait]'s limits and lines. [onWait] gets each line for the chat and the
 * overlay; it may be called on any thread. [switchModel] (Gemini) names another model when the chosen one is not
 * available for the key and builds its client; null = none. [fallback] (the hybrid brain only): the phone's model,
 * which takes this and every later step once the cloud failed for one of [CloudWait.Reason]'s reasons; [adapt] turns
 * the cloud prompt and tools into the phone's (the compact prompt), [onFallback] is told once.
 */
class CloudWaitClient(
    private val inner: ModelClient,
    private val provider: String,
    private val model: String,
    private val free: Boolean = false,
    private val onWait: (String) -> Unit,
    private val limits: CloudWait.Limits = CloudWait.Limits(),
    private val switchModel: (suspend (failed: String) -> Pair<String, ModelClient>?)? = null,
    private val fallback: (() -> ModelClient)? = null,
    private val adapt: (String, List<ToolSpec>) -> Pair<String, List<ToolSpec>> = { i, t -> i to t },
    private val onFallback: (CloudWait.Reason) -> Unit = {},
    override val promptStyle: PromptStyle = inner.promptStyle,
) : ModelClient, PromptStyled {
    @Volatile private var current: ModelClient = inner
    @Volatile private var currentModel: String = model
    @Volatile private var switched = false
    @Volatile private var onPhone: ModelClient? = null

    /** The model id calls go to now (another one after a switch). */
    val modelId: String get() = currentModel

    /** K48: once on the phone's model, its window is the one to budget for. */
    override val contextTokens: Int? get() = onPhone?.contextTokens ?: inner.contextTokens

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
        next(instructions, input, tools, onTextDelta) {}

    override suspend fun next(
        instructions: String,
        input: List<InputItem>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
        onSearch: (WebSearchCall) -> Unit,
    ): ModelTurn {
        onPhone?.let { phone ->
            val (i, t) = adapt(instructions, tools)
            return phone.next(i, input, t, onTextDelta, onSearch)
        }
        val failure = try {
            return cloud(instructions, input, tools, onTextDelta, onSearch)
        } catch (e: ModelException) {
            e
        }
        val make = fallback
        val reason = CloudWait.classify(failure)
        if (make == null || reason == CloudWait.Reason.OTHER || failure.afterOutput) throw failure
        val phone = make()
        onPhone = phone
        onFallback(reason)
        val (i, t) = adapt(instructions, tools)
        return phone.next(i, input, t, onTextDelta, onSearch)
    }

    private suspend fun cloud(
        instructions: String,
        input: List<InputItem>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
        onSearch: (WebSearchCall) -> Unit,
    ): ModelTurn {
        var waited = 0L
        var attempt = 1
        while (true) {
            val budget = minOf(limits.firstByteMs, limits.stepWaitMs - waited)
            if (budget <= 0) throw fail(CloudWait.Reason.WAIT_LIMIT, null, attempt)
            val mark = CloudWait.FirstByte()
            val started = System.nanoTime()
            val e = try {
                return once(current, mark, budget, instructions, input, tools, onTextDelta, onSearch)
            } catch (x: ModelException) {
                x
            }
            waited += (System.nanoTime() - started) / 1_000_000
            when (val r = CloudWait.classify(e)) {
                CloudWait.Reason.NO_ANSWER -> {
                    // Out of the step's budget rather than the first byte's: say so.
                    throw fail(if (budget < limits.firstByteMs) CloudWait.Reason.WAIT_LIMIT else r, e, attempt)
                }
                CloudWait.Reason.MODEL_UNAVAILABLE -> {
                    val other = if (switched) null else switchModel?.let { pick -> runCatching { pick(currentModel) }.getOrNull() }
                    if (other == null) throw fail(r, e, attempt)
                    switched = true
                    onWait(CloudWait.modelSwitchLine(currentModel, other.first))
                    currentModel = other.first
                    current = other.second
                }
                CloudWait.Reason.RATE_MINUTE, CloudWait.Reason.OVERLOADED, CloudWait.Reason.NETWORK -> {
                    if (attempt >= limits.attempts) throw fail(r, e, attempt)
                    val backoff = limits.baseRetryMs shl (attempt - 1).coerceAtMost(5)
                    // At least what the server asked for (Google's RetryInfo); the step's budget below bounds it.
                    val wait = maxOf(backoff.coerceAtMost(limits.maxRetryWaitMs), e.retryAfterMs ?: 0L)
                    // Waiting longer than the step may: the reason now, not after the wait.
                    if (waited + wait > limits.stepWaitMs) throw fail(r, e, attempt)
                    onWait(CloudWait.waitLine(provider, free, r, e, wait, attempt + 1, limits.attempts))
                    delay(wait)
                    waited += wait
                    attempt++
                }
                CloudWait.Reason.RATE_DAY -> throw fail(r, e, attempt)
                CloudWait.Reason.WAIT_LIMIT -> throw fail(r, e, attempt)
                CloudWait.Reason.AUTH, CloudWait.Reason.OTHER -> throw e
            }
        }
    }

    private fun fail(r: CloudWait.Reason, e: ModelException?, attempts: Int) = ModelException(
        e?.status,
        CloudWait.finalMessage(provider, free, r, e, currentModel, limits, attempts),
        code = CloudWait.CODE_PREFIX + r.name,
        retryable = false,
    )

    /** One call; a [CloudWait.Reason.NO_ANSWER] failure when no byte came within [budgetMs]. */
    private suspend fun once(
        client: ModelClient,
        mark: CloudWait.FirstByte,
        budgetMs: Long,
        instructions: String,
        input: List<InputItem>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
        onSearch: (WebSearchCall) -> Unit,
    ): ModelTurn = coroutineScope {
        val timedOut = AtomicBoolean(false)
        val call = async {
            withContext(mark) {
                client.next(
                    instructions, input, tools,
                    { mark.mark(); onTextDelta(it) },
                    { mark.mark(); onSearch(it) },
                )
            }
        }
        val watchdog = launch {
            var elapsed = 0L
            while (true) {
                val next = minOf(elapsed + limits.noticeMs, budgetMs)
                if (withTimeoutOrNull(next - elapsed) { mark.signal.await() } != null) return@launch
                elapsed = next
                if (elapsed >= budgetMs) {
                    timedOut.set(true)
                    call.cancel()
                    return@launch
                }
                onWait(CloudWait.silentLine(provider, elapsed))
            }
        }
        try {
            call.await()
        } catch (c: CancellationException) {
            currentCoroutineContext().ensureActive() // a Stop stays a Stop
            if (!timedOut.get()) throw c
            throw ModelException(null, "no first byte in $budgetMs ms", code = CloudWait.CODE_PREFIX + CloudWait.Reason.NO_ANSWER.name, retryable = false)
        } finally {
            watchdog.cancel()
        }
    }
}

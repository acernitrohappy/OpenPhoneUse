package com.phoneuse.model

import com.phoneuse.agent.ModelRetry
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Collections

/**
 * GOLOS K55: a cloud step's wait is limited and shown (realme, 0.6.11: «Облако · Gemini» hung over 4 minutes on
 * «Думаю…» with no line). Fake clients only: no network. Limits are scaled down to milliseconds.
 */
class K55CloudWaitTest {
    private var before: AppLanguage = AppLanguage.KOREAN

    @Before fun russian() {
        before = Lang.current
        Lang.current = AppLanguage.RUSSIAN
    }

    @After fun restore() {
        Lang.current = before
    }

    private val small = CloudWait.Limits(firstByteMs = 400, stepWaitMs = 900, noticeMs = 150, attempts = 4, baseRetryMs = 10, maxRetryWaitMs = 50)

    /** Answers each call with the next step: a turn, an error, or no byte at all (hangs until cancelled). */
    private class Scripted(vararg steps: Any) : ModelClient {
        val left = ArrayDeque(steps.toList())
        var calls = 0
        val prompts = ArrayList<String>()
        val toolLists = ArrayList<List<String>>()

        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            calls++
            prompts += instructions
            toolLists += tools.map { it.name }
            return when (val s = left.removeFirstOrNull() ?: HANG) {
                is ModelTurn -> {
                    s.text?.let(onTextDelta)
                    s
                }
                is ModelException -> throw s
                HANG -> awaitCancellation()
                else -> error("bad step $s")
            }
        }
    }

    private object HANG

    private fun turn(text: String? = "ok", call: String? = null) =
        ModelTurn(text, listOfNotNull(call?.let { InputItem.FunctionCall("c1", it, "{}") }), null)

    private fun tool(name: String) = ToolSpec(name, name, JsonObject(emptyMap()))

    private fun rate(perDay: Boolean = false, retryMs: Long? = null) = ModelException(
        429, "Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_requests, limit: 20",
        retryAfterMs = retryMs, code = if (perDay) "RESOURCE_EXHAUSTED:per_day" else "RESOURCE_EXHAUSTED:per_minute",
    )

    private val lines: MutableList<String> = Collections.synchronizedList(ArrayList())

    private fun wait(
        inner: ModelClient,
        limits: CloudWait.Limits = small,
        switch: (suspend (String) -> Pair<String, ModelClient>?)? = null,
        fallback: (() -> ModelClient)? = null,
        fellBack: MutableList<CloudWait.Reason> = ArrayList(),
    ) = CloudWaitClient(
        inner, "Gemini", "gemini-x", free = true, onWait = { lines += it }, limits = limits, switchModel = switch,
        fallback = fallback, adapt = { i, t -> "COMPACT:$i" to t.filter { it.name == "tap" } }, onFallback = { fellBack += it },
    )

    private suspend fun failure(block: suspend () -> Unit): ModelException {
        try {
            block()
        } catch (e: ModelException) {
            return e
        }
        fail("no failure")
        throw IllegalStateException()
    }

    // --- п.2: the wait is shown ---

    @Test fun rateLimitIsRetriedWithAVisibleLine() = runBlocking {
        val inner = Scripted(rate(), turn("готово"))
        val result = wait(inner).next("p", emptyList(), emptyList()) {}
        assertEquals("готово", result.text)
        assertEquals(2, inner.calls)
        assertEquals(1, lines.size)
        val line = lines.single()
        assertTrue(line, line.startsWith("Gemini занят (лимит бесплатного тарифа) — жду "))
        assertTrue(line, line.endsWith(" с, попытка 2 из 4"))
    }

    @Test fun serverAskedWaitIsHonouredAndNamed() = runBlocking {
        val inner = Scripted(rate(retryMs = 120), turn())
        wait(inner).next("p", emptyList(), emptyList()) {}
        assertEquals("Gemini занят (лимит бесплатного тарифа) — жду 1 с, попытка 2 из 4", lines.single())
    }

    @Test fun overloadAndNetworkHaveTheirOwnLines() = runBlocking {
        val inner = Scripted(
            ModelException(503, "The model is overloaded."),
            ModelException(null, "Network error: reset", failure = ModelFailure.NETWORK),
            turn(),
        )
        wait(inner).next("p", emptyList(), emptyList()) {}
        assertTrue(lines[0], lines[0].startsWith("Gemini перегружен (ошибка 503) — жду "))
        assertTrue(lines[0], lines[0].endsWith("попытка 2 из 4"))
        assertTrue(lines[1], lines[1].startsWith("Нет связи с Gemini — жду "))
        assertTrue(lines[1], lines[1].endsWith("попытка 3 из 4"))
    }

    @Test fun silenceIsReportedWhileWaiting() = runBlocking {
        val e = failure { wait(Scripted(HANG)).next("p", emptyList(), emptyList()) {} }
        assertTrue(lines.toString(), lines.isNotEmpty())
        assertTrue(lines.toString(), lines.all { it.startsWith("Нет ответа от Gemini ") && it.endsWith(" с…") })
        assertEquals(CloudWait.CODE_PREFIX + "NO_ANSWER", e.code)
    }

    // --- п.3: the limits of a step ---

    @Test fun noFirstByteStopsTheStep() = runBlocking {
        val inner = Scripted(HANG, turn())
        val started = System.nanoTime()
        val e = failure { wait(inner).next("p", emptyList(), emptyList()) {} }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $ms ms", ms in 350..1500)
        assertEquals(1, inner.calls) // no repeat after a silence
        assertFalse(e.retryable)
        assertEquals("Gemini не ответил за 1 с — шаг прерван. Проверьте интернет или попробуйте позже; на бесплатном тарифе выберите модель Flash-Lite.", e.message)
        // ModelRetry neither repeats it nor rewords it.
        assertFalse(ModelRetry.shouldRetry(e, 0))
        assertEquals(e.message, ModelRetry.message(e))
    }

    @Test fun firstByteKeepsAStreamingAnswerAlive() = runBlocking {
        // The answer starts at once and then takes longer than the first-byte limit: it is not cut.
        val slow = object : ModelClient {
            override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
                onTextDelta("Пиш")
                kotlinx.coroutines.delay(600)
                return turn("Пишу")
            }
        }
        assertEquals("Пишу", wait(slow).next("p", emptyList(), emptyList()) {}.text)
    }

    @Test fun httpClientMarkIsAFirstByte() = runBlocking {
        // ChatCompletionsClient marks the context element on the first SSE line: a tool-call-only answer counts too.
        val marking = object : ModelClient {
            override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
                kotlin.coroutines.coroutineContext[CloudWait.FirstByte]!!.mark()
                kotlinx.coroutines.delay(600)
                return turn(null, "tap")
            }
        }
        assertEquals("tap", wait(marking).next("p", emptyList(), emptyList()) {}.calls.single().name)
    }

    @Test fun stepWaitLimitEndsRepeatsBeforeItIsPassed() = runBlocking {
        // Each 503 asks for 350 ms: the third wait would pass the step's 900 ms, so the step ends with the reason now.
        val busy = { ModelException(503, "overloaded", retryAfterMs = 350) }
        val inner = Scripted(busy(), busy(), busy(), busy(), turn())
        val started = System.nanoTime()
        val e = failure { wait(inner).next("p", emptyList(), emptyList()) {} }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $ms ms", ms < 900)
        assertEquals(CloudWait.CODE_PREFIX + "OVERLOADED", e.code)
        assertTrue(e.message!!, e.message!!.startsWith("Gemini перегружен (ошибка 503); повторы (3) не помогли."))
        assertEquals(3, inner.calls)
    }

    @Test fun attemptsAreBounded() = runBlocking {
        val inner = Scripted(rate(), rate(), rate(), rate(), turn())
        val e = failure { wait(inner).next("p", emptyList(), emptyList()) {} }
        assertEquals(4, inner.calls)
        assertEquals(3, lines.size)
        assertEquals("Исчерпан лимит бесплатного Gemini (в минуту). Подождите или переключитесь на «Мой компьютер».", e.message)
    }

    @Test fun hybridFinishesOnThePhoneAfterASilence() = runBlocking {
        val cloud = Scripted(HANG)
        val phone = Scripted(turn(null, "tap"), turn("готово"))
        val fellBack = ArrayList<CloudWait.Reason>()
        val client = wait(cloud, fallback = { phone }, fellBack = fellBack)
        val first = client.next("FULL", emptyList(), listOf(tool("tap"), tool("web_fetch"))) {}
        assertEquals("tap", first.calls.single().name)
        assertEquals(listOf(CloudWait.Reason.NO_ANSWER), fellBack)
        // The next step goes straight to the phone, with its compact prompt; the cloud is not asked again.
        client.next("FULL", emptyList(), listOf(tool("tap"), tool("web_fetch"))) {}
        assertEquals(1, cloud.calls)
        assertEquals(listOf("COMPACT:FULL", "COMPACT:FULL"), phone.prompts)
        assertEquals(listOf("tap"), phone.toolLists[0])
    }

    @Test fun hybridFinishesOnThePhoneAfterTheDailyLimit() = runBlocking {
        val phone = Scripted(turn("готово"))
        val fellBack = ArrayList<CloudWait.Reason>()
        wait(Scripted(rate(perDay = true)), fallback = { phone }, fellBack = fellBack).next("p", emptyList(), emptyList()) {}
        assertEquals(listOf(CloudWait.Reason.RATE_DAY), fellBack)
    }

    @Test fun cloudOnlyModeFailsHonestly() = runBlocking {
        val e = failure { wait(Scripted(rate(perDay = true))).next("p", emptyList(), emptyList()) {} }
        assertEquals("Исчерпан лимит бесплатного Gemini (в день). Подождите или переключитесь на «Мой компьютер».", e.message)
        assertTrue(lines.isEmpty()) // a daily limit is not waited for
    }

    // --- п.4: Gemini's errors in words ---

    @Test fun missingModelIsReplacedWithALine() = runBlocking {
        val other = Scripted(turn("готово"))
        var asked: String? = null
        val client = wait(
            Scripted(ModelException(404, "models/gemini-x is not found for API version v1main, or is not supported for generateContent.")),
            switch = { failed -> asked = failed; "gemini-3.5-flash-lite" to other },
        )
        assertEquals("готово", client.next("p", emptyList(), emptyList()) {}.text)
        assertEquals("gemini-x", asked)
        assertEquals("Модель gemini-x недоступна для этого ключа — выбрана gemini-3.5-flash-lite", lines.single())
        assertEquals("gemini-3.5-flash-lite", client.modelId)
    }

    @Test fun missingModelWithoutAnotherIsSaid() = runBlocking {
        val e = failure {
            wait(Scripted(ModelException(400, "* GenerateContentRequest.model: unknown model gemini-x")), switch = { null })
                .next("p", emptyList(), emptyList()) {}
        }
        assertEquals("Модель gemini-x недоступна для этого ключа. Выберите другую: Настройки › Облако › Gemini.", e.message)
        assertEquals(CloudWait.CODE_PREFIX + "MODEL_UNAVAILABLE", e.code)
    }

    @Test fun zeroFreeQuotaMeansTheModelIsNotInTheFreeTier() {
        val e = ModelException(429, "Quota exceeded for metric: generate_content_free_tier_requests, limit: 0, model: gemini-x")
        assertEquals(CloudWait.Reason.MODEL_UNAVAILABLE, CloudWait.classify(e))
    }

    @Test fun authStaysAsItWas() = runBlocking {
        val e = failure { wait(Scripted(ModelException(401, "Проверьте ключ Gemini API"))).next("p", emptyList(), emptyList()) {} }
        assertEquals(401, e.status)
        assertEquals("Проверьте ключ Gemini API", e.message)
        assertNull(e.code)
    }

    @Test fun geminiErrorBodyGivesStatusPeriodAndWait() {
        val client = ChatCompletionsClient(ChatCompletionsClient.Endpoint("http://unused/", "k"), "k", ModelOptions("m", false, "low"), OkHttpClient())
        val body = """[{"error":{"code":429,"message":"You exceeded your current quota. Please retry in 23.4s.","status":"RESOURCE_EXHAUSTED",
            "details":[{"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]},
            {"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"23s"}]}}]"""
        val info = client.errorInfo(body)
        assertEquals("RESOURCE_EXHAUSTED:per_day", info.code)
        assertEquals(23_000L, info.retryAfterMs)
        assertEquals(CloudWait.Reason.RATE_DAY, CloudWait.classify(ModelException(429, info.message, code = info.code)))
        val noDetails = client.errorInfo("""{"error":{"message":"Please retry in 1.5s.","status":"RESOURCE_EXHAUSTED"}}""")
        assertEquals(1_500L, noDetails.retryAfterMs)
        assertEquals(CloudWait.Reason.RATE_MINUTE, CloudWait.classify(ModelException(429, noDetails.message, code = noDetails.code)))
    }

    @Test fun pickModelPrefersFlashLiteTheKeyLists() {
        val listed = listOf("models/gemini-3.6-flash", "models/gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gemini-3.8-flash-tts")
        assertEquals("gemini-3.5-flash-lite", CloudWait.pickModel("gemini-flash-latest", listed))
        assertEquals("gemini-3.1-flash-lite", CloudWait.pickModel("gemini-3.5-flash-lite", listed))
        assertEquals("gemini-9-flash-lite", CloudWait.pickModel("x", listOf("gemini-9-flash-lite-tts", "gemini-9-flash-lite")))
        assertNull(CloudWait.pickModel("x", listOf("x", "gemini-embedding-001")))
    }

    // --- п.6: «Проверить Gemini» ---

    @Test fun checkReportsTimeModelAndTools() = runBlocking {
        val r = CloudCheck.run(Scripted(turn(null, CloudCheck.TOOL)), "gemini-3.5-flash-lite")
        assertTrue(r.answered)
        assertEquals(true, r.tools)
        val text = CloudCheck.describe(r, "Gemini")
        assertTrue(text, text.startsWith("✓ Gemini ответил за "))
        assertTrue(text, text.contains("Модель: gemini-3.5-flash-lite"))
        assertTrue(text, text.contains("Инструменты: да"))
    }

    @Test fun checkSaysWhenTheModelWroteInsteadOfCallingTheTool() = runBlocking {
        val r = CloudCheck.run(Scripted(turn("ok")), "m")
        assertEquals(false, r.tools)
        assertTrue(CloudCheck.describe(r, "Gemini").contains("Инструменты: нет"))
    }

    @Test fun checkShowsTheCodeAndAnAvailableModel() = runBlocking {
        val r = CloudCheck.run(Scripted(ModelException(404, "model not found")), "gemini-x") { "gemini-3.1-flash-lite" }
        assertFalse(r.answered)
        assertEquals(404, r.status)
        val text = CloudCheck.describe(r, "Gemini")
        assertTrue(text, text.startsWith("✗ Ошибка 404 (модель недоступна)"))
        assertTrue(text, text.contains("Доступна для этого ключа: gemini-3.1-flash-lite"))
    }

    @Test fun checkHasItsOwnTimeLimit() = runBlocking {
        val r = CloudCheck.run(Scripted(HANG), "m", timeoutMs = 200)
        assertFalse(r.answered)
        assertEquals(CloudWait.Reason.NO_ANSWER, r.reason)
        assertTrue(CloudCheck.describe(r, "Gemini").startsWith("✗ Нет ответа от Gemini за "))
    }
}

package com.phoneuse.diagnostics

import com.phoneuse.agent.AgentPrompt
import com.phoneuse.agent.FakeUserGate
import com.phoneuse.agent.GoalGuard
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.local.LocalCall
import com.phoneuse.model.local.LocalEngine
import com.phoneuse.model.local.LocalLimits
import com.phoneuse.model.local.LocalMessage
import com.phoneuse.model.local.LocalModelClient
import com.phoneuse.model.local.LocalReply
import com.phoneuse.model.local.LocalRuntime
import com.phoneuse.model.local.LocalSession
import com.phoneuse.model.local.LocalStats
import com.phoneuse.model.local.LocalToolSpec
import com.phoneuse.model.local.LocalTurn
import com.phoneuse.model.local.Reopen
import com.phoneuse.model.local.ShortReplies
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K69 «Скорость: полное сравнение способов и короче ответ модели»: S8's ways on the sandbox with a fake phone
 * model behind the real local path (LocalRuntime, LocalModelClient, LocalPrompt, AgentLoop's compact prompt): the model
 * calls of each way (skill 0, run_plan 2, step by step 4, code 0), the full prefills with and without the context reuse,
 * the short replies' limits and shorter output, and the report's table with the fastest way that did the task.
 */
class K69SpeedWaysTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    /**
     * A fake phone model: answers the newest screen it is sent as S8's code does ([SandboxScript]); offered run_plan, it
     * first plans the whole way once. [wordy]: it writes a sentence before each call unless told not to think aloud
     * (short replies). Every reply «took» [firstMs] to its first piece and [totalMs] in all.
     */
    private class SandboxEngine(private val wordy: Boolean = false, private val stats: LocalStats? = null) : LocalEngine {
        override val supportsImages = false
        var planned = false
        val limits = ArrayList<LocalLimits>()
        val systems = ArrayList<String>()

        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
            systems += system
            val plans = tools.any { it.name == "run_plan" }
            return object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply = send(message, LocalLimits.NONE, onText)

                override suspend fun send(message: LocalMessage, limits: LocalLimits, onText: (String) -> Unit): LocalReply {
                    this@SandboxEngine.limits += limits
                    val text = when (message) {
                        is LocalMessage.Tool -> message.responses.joinToString("\n") { it.response }
                        is LocalMessage.User -> message.text
                        is LocalMessage.Model -> ""
                    }
                    if (plans && !planned) {
                        planned = true
                        return LocalReply("", listOf(LocalCall("run_plan", PLAN)), firstMs = 300, totalMs = 2_000)
                    }
                    val (name, args) = SandboxScript.next(text.takeIf { "# Screen" in it })
                    val words = if (wordy && !limits.noThinking) "Сейчас я нажму нужный пункт на экране, чтобы продвинуться к цели задачи." else ""
                    return LocalReply(words, listOf(LocalCall(name, args)), firstMs = 300, totalMs = 1_000)
                }

                override fun stats(): LocalStats? = stats

                override fun close() = Unit
            }
        }

        override fun close() = Unit
    }

    private val gate = FakeUserGate().apply { confirmResult = false }

    private val ways = SpeedWays(
        executor = { device -> ToolExecutor(device, gate, screenshots = false) },
        instructions = AgentPrompt.INSTRUCTIONS, style = PromptStyle.COMPACT, observeFirst = false,
    )

    private class Phone(engine: SandboxEngine, reuse: Boolean, short: Boolean) {
        val runtime = LocalRuntime(Mutex(), reuseShrunk = { reuse }) { engine }
        val client = LocalModelClient(runtime, images = false, short = { short })
    }

    private fun model(engine: SandboxEngine = SandboxEngine(), reuse: Boolean = false, short: Boolean = false, plans: Boolean = false): SpeedBench.Run = runBlocking {
        val phone = Phone(engine, reuse, short)
        ways.model(phone.client, plans, phone.runtime)
    }

    @Test fun theS8TaskIsNotAOneGoalRequest() {
        // S8 plays the sandbox as the settings app: a one-goal «открой настройки» would end at the app's first screen.
        assertNull(GoalGuard.parse(ModelSandbox.GOAL))
    }

    @Test fun everyWayDoesTheTaskWithItsOwnNumberOfModelCalls() = runBlocking {
        val code = ways.code()
        val skill = ways.skill()
        val step = model()
        val reuse = model(reuse = true)
        val plan = model(plans = true)
        val planReuse = model(reuse = true, plans = true)
        for ((name, r) in listOf("code" to code, "skill" to skill, "step" to step, "reuse" to reuse, "plan" to plan, "planReuse" to planReuse)) {
            assertTrue("$name: ${r.failure}", r.ok)
        }
        assertEquals(0, code.modelCalls)
        assertEquals(4, code.steps)
        assertEquals(0, skill.modelCalls)
        assertEquals(3, skill.steps)
        assertEquals(4, step.modelCalls)
        assertEquals(4, reuse.modelCalls)
        assertEquals(2, plan.modelCalls)
        assertEquals(2, planReuse.modelCalls)
        // Nothing in the sandbox asked a card (the settings app's rows of this task are not switches).
        assertTrue(gate.confirms.toString(), gate.confirms.isEmpty())
        // K62's reuse goes on in the open conversation: one full prefill for the whole task.
        assertEquals(1, reuse.prefills)
        assertTrue("prefills ${step.prefills} vs ${reuse.prefills}", step.prefills!! > reuse.prefills!!)
        assertTrue(reuse.reused!! >= 1)
        // Why: the first step opens the conversation; without the reuse every shortened older screen reads it all again.
        assertEquals(listOf(Reopen.NEW) + List(step.prefills!! - 1) { Reopen.SHORTENED }, step.reopens.map { it.code })
        assertEquals(listOf(Reopen.NEW), reuse.reopens.map { it.code })
        // Tokens: in (prefilled) and out estimates; the reuse reads less.
        assertTrue(step.tokensIn!! > reuse.tokensIn!!)
        assertTrue(step.tokensOut!! > 0)
        // Prefill and generation apart, by the stream: 0,3 s to the first piece, 0,7 s after it, per call.
        val t = step.timing!!
        assertFalse(t.engine)
        assertEquals(4, t.turns)
        assertEquals(300, t.prefillPerTurn)
        assertEquals(700, t.decodePerTurn)
    }

    @Test fun theReportHasTheSixWaysAndTheFastestOneThatDidTheTask() {
        val runs = mapOf(
            SpeedBench.Way.MODEL to SpeedBench.Run(
                30_500, 29_800, 4, 4, true, prefills = 4, reused = 0, tokensIn = 8_900, tokensOut = 160, timing = SpeedBench.Timing(4, 12_400, 17_000, true, 8_900, 160),
                reopens = listOf(Reopen.Why(Reopen.NEW), Reopen.Why(Reopen.CHANGED, 1, "model"), Reopen.Why(Reopen.SHORTENED), Reopen.Why(Reopen.SHORTENED)),
            ),
            SpeedBench.Way.MODEL_REUSE to SpeedBench.Run(21_000, 20_100, 4, 4, true, prefills = 1, reused = 2, tokensIn = 2_600, tokensOut = 160),
            SpeedBench.Way.MODEL_SHORT to SpeedBench.Run(22_000, 21_000, 4, 4, true, prefills = 4, tokensIn = 9_000, tokensOut = 72),
            SpeedBench.Way.SKILL to SpeedBench.Run(50, 0, 3, 0, true),
            SpeedBench.Way.PLAN to SpeedBench.Run(14_000, 13_500, 2, 2, true, prefills = 2),
            SpeedBench.Way.PLAN_REUSE to SpeedBench.Run(12_000, 11_500, 2, 2, false, prefills = 1, failure = "timeout"),
            SpeedBench.Way.CODE to SpeedBench.Run(30, 0, 4, 0, false, failure = "test"),
        )
        val entries = SpeedBench.Way.entries.map { SpeedBench.Entry(it, runs[it]) }
        val text = SpeedBench.text(entries, null, reuse = false, short = false, engineNote = "GPU")
        assertTrue(text, text.contains("одна задача всеми способами"))
        for (w in SpeedBench.Way.entries) assertTrue(w.label, text.contains(w.label + ": "))
        assertTrue(text, text.contains("(а) модель на каждом шаге: 30,5 с · шагов 4 · обращений к модели 4 · полных prefill 4 · токены вход/выход ≈8900/160"))
        assertTrue(text, text.contains("prefill ≈3,1 с, генерация ≈4,3 с (≈40 токенов на выходе); счётчики движка"))
        assertTrue(text, text.contains("полные prefill из-за: новый разговор, сообщение изменилось (model, №1), старый вывод стал короче (повтор выкл.) ×2"))
        assertTrue(text, text.contains("(в1) готовый навык: 0,1 с · шагов 3 · обращений к модели 0 · задача выполнена"))
        assertTrue(text, text.contains("(в2) run_plan: модель планирует весь путь один раз: 14,0 с · шагов 2 · обращений к модели 2"))
        // The code was faster but did not do the task (here): the skill is the fastest way that did it.
        assertTrue(text, text.contains("Самый быстрый способ, выполнивший задачу: (в1) готовый навык — 0,1 с"))
        assertTrue(text, text.contains("Короткие ответы: вывод на обращение ≈40 → ≈18 токенов"))
        assertTrue(text, text.contains("Повторное использование контекста: полных prefill 4 → 1"))
        assertTrue(text, text.contains("повторное использование контекста выкл., короткие ответы выкл."))
        val none = SpeedBench.text(entries.map { if (it.run!!.modelCalls > 0) it.copy(run = null, note = "на телефоне нет модели") else it }, null, false, false)
        assertTrue(none, none.contains("(а) модель на каждом шаге: пропущено — на телефоне нет модели"))
        assertNull(SpeedBench.fastest(entries.map { it.copy(run = it.run!!.copy(ok = false)) }))
    }

    @Test fun shortRepliesCapActionStepsAndShortenTheOutput() {
        val long = SandboxEngine(wordy = true)
        val short = SandboxEngine(wordy = true)
        val a = model(long)
        val k = model(short, short = true)
        assertTrue(a.ok && k.ok)
        assertTrue("out ${a.tokensOut} vs ${k.tokensOut}", k.tokensOut!! < a.tokensOut!!)
        // Off: the engine's defaults and the prompt as it is.
        assertTrue(long.limits.all { it == LocalLimits.NONE })
        assertTrue(long.systems.none { ShortReplies.RULE in it })
        // On: no thinking at all; the first reply uncapped, every step after a tool's answer capped at 96 tokens.
        assertTrue(short.limits.all { it.noThinking })
        assertNull(short.limits.first().maxTokens)
        assertTrue(short.limits.drop(1).all { it.maxTokens == ShortReplies.ACTION_TOKENS })
        assertTrue(short.systems.all { ShortReplies.RULE in it })
        // A run that offers run_plan gets the plan's cap.
        val planEngine = SandboxEngine()
        assertTrue(model(planEngine, short = true, plans = true).ok)
        assertTrue(planEngine.limits.drop(1).all { it.maxTokens == ShortReplies.PLAN_TOKENS })
    }

    @Test fun theEngineCountsSplitPrefillAndGeneration() {
        val stats = LocalStats(prefillTokens = 2_000, prefillTokensPerSecond = 500.0, decodeTokens = 40, decodeTokensPerSecond = 12.5, timeToFirstTokenSeconds = 4.0)
        val r = model(SandboxEngine(stats = stats))
        val t = r.timing!!
        assertTrue(t.engine)
        assertEquals(4_000, t.prefillPerTurn)
        assertEquals(3_200, t.decodePerTurn)
        assertEquals(160, r.tokensOut)
        assertEquals(8_000, r.tokensIn)
        // By the stream when the engine does not measure; nothing when no turn was timed.
        val stream = SpeedBench.Timing.of(listOf(LocalTurn(true, 9_000, 2_500, 6_000, 120), LocalTurn(false, 600, null, null, 30)))
        assertNotNull(stream)
        assertEquals(1, stream!!.turns)
        assertEquals(2_500, stream.prefillMs)
        assertEquals(3_500, stream.decodeMs)
        assertNull(SpeedBench.Timing.of(listOf(LocalTurn(true, 10, null, null, 1))))
        assertNull(SpeedBench.Timing.of(emptyList()))
    }

    @Test fun theSkillOfTheSandboxReadsTheVersion() {
        assertEquals("14", SpeedBench.version("[3] \"Версия Android: 14\""))
        assertNull(SpeedBench.version("[3] \"Версия Android\""))
        assertEquals(SpeedBench.SKILL_ID, SpeedBench.skill.id)
        assertEquals(3, SpeedBench.skill.steps.size)
    }

    private companion object {
        const val PLAN = """{"steps":[{"do":"open_app","app":"Настройки"},{"do":"tap","find":{"any":["О телефоне"]}},{"do":"tap","find":{"any":["Версия Android"]}}]}"""
    }
}

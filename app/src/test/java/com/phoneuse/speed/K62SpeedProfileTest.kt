package com.phoneuse.speed

import com.phoneuse.agent.StepTimings
import com.phoneuse.agent.TaskStatus
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** GOLOS K62: a task's profile is put together from the moments the runner tells, and kept without any task text. */
class K62SpeedProfileTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() {
        Lang.choose(null)
        SpeedLog.reset()
    }

    /** A clock the test moves by hand. */
    private class Clock(var now: Long = 1_000) {
        fun pass(ms: Long) {
            now += ms
        }
    }

    private fun step(n: Int, model: Long, tool: Long, settle: Long, read: Long, shot: Long = 0, first: Long? = null, chars: Int = 0, tokens: Int? = null) =
        StepTimings(n, model, firstOutputMs = first, inputTokens = tokens, inputChars = chars, tools = listOf("tap"), toolMs = tool, settleMs = settle, readMs = read, shotMs = shot)

    @Test fun aModelTaskIsSplitIntoItsStages() {
        val clock = Clock()
        var mb = 900L
        val p = TaskProfiler(clock = { clock.now }, memoryMb = { mb }, chargeUah = { 4_000_000L - clock.now })
        p.asr(700)
        clock.pass(300)
        p.routed()
        clock.pass(10_000)
        mb = 2_400
        p.step(step(1, model = 9_000, tool = 1_000, settle = 400, read = 150, shot = 50, first = 2_500, chars = 9_000))
        clock.pass(9_500)
        mb = 2_100
        p.step(step(2, model = 9_000, tool = 500, settle = 300, read = 100, chars = 12_000))
        p.status(TaskStatus.VERIFYING)
        clock.pass(1_200)
        p.finished(TaskStatus.COMPLETED)
        p.brain("GPU")
        val profile = p.finish(RouteKind.PHONE, cancelled = false, at = 42)

        assertEquals(RouteKind.PHONE, profile.route)
        assertEquals(TaskEnd.DONE, profile.end)
        assertEquals(21_000L, profile.totalMs)
        assertEquals(700L, profile.stages[Stage.ASR])
        assertEquals(300L, profile.stages[Stage.ROUTE])
        assertEquals(18_000L, profile.stages[Stage.MODEL])
        assertEquals(300L, profile.stages[Stage.READ]) // read + screenshot of both steps
        assertEquals(700L, profile.stages[Stage.SETTLE])
        assertEquals(500L, profile.stages[Stage.ACTION]) // tool time less settle and read: 400 + 100
        assertEquals(1_200L, profile.stages[Stage.CHECK])
        assertEquals(Stage.MODEL, profile.slowest)
        assertEquals(2, profile.steps)
        assertEquals(2, profile.modelCalls)
        assertEquals(2_500L, profile.ttftMs)
        assertTrue(profile.tokensEstimated)
        assertEquals(9_000 / 3 + 1 + 12_000 / 3 + 1, profile.tokensIn)
        assertNull(profile.tokensOut)
        assertEquals(2_400L, profile.peakMb)
        assertEquals(21_000L, profile.chargeUah) // the counter fell by the task's 21 s in this fake
        assertTrue(profile.voice)
        assertEquals("GPU", profile.brain)
        assertNull(profile.phrase)
    }

    @Test fun aQuickCommandIsOneActionWithoutTheModel() {
        val clock = Clock()
        val p = TaskProfiler(clock = { clock.now })
        clock.pass(40)
        p.routed()
        clock.pass(120)
        p.finished(TaskStatus.COMPLETED)
        clock.pass(30)
        val profile = p.finish(RouteKind.QUICK, cancelled = false)
        assertEquals(0, profile.modelCalls)
        assertEquals(0, profile.steps)
        assertEquals(120L, profile.stages[Stage.ACTION])
        assertEquals(40L, profile.stages[Stage.ROUTE])
        assertFalse(profile.voice)
    }

    @Test fun theCloudsUsageReplacesTheEstimateAndAStopIsCancelled() {
        val clock = Clock()
        val p = TaskProfiler(clock = { clock.now })
        p.routed()
        p.step(step(1, model = 2_000, tool = 0, settle = 0, read = 0, chars = 30_000))
        p.usage(8_000, 120)
        p.step(StepTimings(2, 1_500, firstByteMs = 300, inputTokens = 9_000))
        p.usage(9_000, 80)
        val profile = p.finish(RouteKind.CLOUD, cancelled = true)
        assertEquals(TaskEnd.CANCELLED, profile.end)
        assertFalse(profile.tokensEstimated)
        assertEquals(17_000, profile.tokensIn)
        assertEquals(200, profile.tokensOut)
        assertEquals(2, profile.modelCalls)
        assertEquals(300L, profile.ttftMs)
    }

    @Test fun aProfileGoesThroughItsLineUnchanged() {
        val p = TaskProfile(
            at = 1_700_000_000_000, route = RouteKind.COMPUTER, end = TaskEnd.PARTIAL, totalMs = 33_000,
            stages = mapOf(Stage.ROUTE to 2_000L, Stage.MODEL to 25_000L, Stage.TTS to 900L), modelCalls = 4, steps = 4,
            ttftMs = 1_100, tokensIn = 20_000, tokensOut = 400, brain = "Lucirion Voice PC (qwen3:14b)", chargeUah = 12_000,
            peakMb = 1_800, voice = true, phrase = "открой\tнастройки\nи",
        )
        val back = TaskProfile.decode(p.encode())!!
        assertEquals(p.copy(phrase = "открой настройки и"), back)
        assertNull(TaskProfile.decode("v=2\tat=1\ttotal=2"))
        assertNull(TaskProfile.decode("мусор"))
        assertEquals(TaskProfile.PHRASE_CHARS, TaskProfile.phraseOf("Напиши маме в телеграме что я задержусь на час").length)
    }

    private fun profile(route: RouteKind, model: Long, read: Long, settle: Long, phrase: String? = null, end: TaskEnd = TaskEnd.DONE) =
        TaskProfile(
            at = 1, route = route, end = end, totalMs = model + read + settle + 100,
            stages = mapOf(Stage.MODEL to model, Stage.READ to read, Stage.SETTLE to settle), modelCalls = if (model > 0) 3 else 0,
            steps = if (model > 0) 3 else 0, phrase = phrase,
        )

    @Test fun averagesByKindAndTheBottleneck() {
        val list = listOf(
            profile(RouteKind.PHONE, model = 30_000, read = 1_000, settle = 2_000),
            profile(RouteKind.PHONE, model = 50_000, read = 3_000, settle = 2_000, end = TaskEnd.FAILED),
            profile(RouteKind.QUICK, model = 0, read = 200, settle = 300),
            profile(RouteKind.CLOUD, model = 6_000, read = 500, settle = 1_500),
        )
        val avg = SpeedReport.averages(list)
        assertEquals(listOf(RouteKind.QUICK, RouteKind.PHONE, RouteKind.CLOUD), avg.map { it.route })
        val phone = avg.first { it.route == RouteKind.PHONE }
        assertEquals(2, phone.tasks)
        assertEquals(1, phone.done)
        assertEquals(40_000L, phone.stages[Stage.MODEL])
        assertEquals(3.0, phone.modelCalls, 0.0)
        assertEquals(Stage.MODEL, phone.slowest)
        val b = SpeedReport.bottleneck(list)!!
        assertEquals(Stage.MODEL, b.stage)
        assertEquals(86_000L, b.ms)
        assertEquals(Math.round(86_000 * 100.0 / 96_500).toInt(), b.percent)
        assertNull(SpeedReport.bottleneck(emptyList()))
        // A task's bar: the parts add up to (about) the whole, largest first, other time included.
        val parts = SpeedReport.parts(list[0])
        assertEquals(Stage.MODEL, parts.first().stage)
        assertTrue(parts.any { it.stage == null })
        assertTrue(parts.sumOf { it.percent } in 99..101)
    }

    @Test fun theSharedReportHasNoWordsOfATaskUnlessAllowed() {
        val list = listOf(
            profile(RouteKind.PHONE, model = 30_000, read = 1_000, settle = 2_000, phrase = "Напиши маме что я задержусь"),
            profile(RouteKind.QUICK, model = 0, read = 200, settle = 300, phrase = "Позвони Ивану Петрову"),
        )
        val plain = SpeedReport.text(list, includePhrase = false, header = listOf("0.6.14 (614)"))
        assertFalse(plain.contains("маме"))
        assertFalse(plain.contains("Ивану"))
        assertTrue(plain.contains("Lucirion Voice · Скорость"))
        assertTrue(plain.contains("Узкое место: Модель"))
        assertTrue(plain.contains("Модель телефона"))
        assertTrue(plain.contains("Быстрые команды"))
        assertTrue(plain.contains("Задач измерено: 2"))
        assertTrue(plain.contains("0.6.14 (614)"))
        val worded = SpeedReport.text(list, includePhrase = true)
        assertTrue(worded.contains("«Напиши маме что я задержусь»"))
    }

    @Test fun theLogKeepsTheLastFiftyOnThePhoneAndTakesTheVoiceReply() {
        val dir = java.nio.file.Files.createTempDirectory("k62").toFile()
        try {
            val f = File(dir, SpeedLog.FILE)
            SpeedLog.attach(f)
            repeat(SpeedLog.MAX + 5) { i -> SpeedLog.add(profile(RouteKind.PHONE, model = 1_000L + i, read = 0, settle = 0).copy(at = 10_000L + i)) }
            assertEquals(SpeedLog.MAX, SpeedLog.profiles.value.size)
            assertEquals(1_000L + SpeedLog.MAX + 4, SpeedLog.profiles.value.first().stages[Stage.MODEL])
            // Read again from the file: the same, newest first.
            assertEquals(SpeedLog.profiles.value, SpeedLog.read(f))
            val newest = SpeedLog.profiles.value.first().at
            // A reading asked for before the task ended (a question read aloud mid-run) is not its reply.
            assertFalse(SpeedLog.attachTts(800, now = newest + 500))
            assertTrue(SpeedLog.attachTts(800, now = newest + 2_000))
            assertEquals(800L, SpeedLog.read(f).first().stages[Stage.TTS])
            // Only once, and not long after the task.
            assertFalse(SpeedLog.attachTts(900, now = newest + 3_000))
            SpeedLog.clear()
            assertTrue(SpeedLog.read(f).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun aRecognitionCountsOnlyForTheTaskRightAfterIt() {
        SpeedMarks.heard(endOfSpeech = 1_000, now = 1_600)
        assertEquals(600L, SpeedMarks.takeAsr(now = 2_000))
        assertNull(SpeedMarks.takeAsr(now = 2_100)) // taken once
        SpeedMarks.heard(endOfSpeech = 1_000, now = 1_600)
        assertNull(SpeedMarks.takeAsr(now = 1_600 + SpeedMarks.ASR_WINDOW_MS + 1))
        SpeedMarks.heard(endOfSpeech = null, now = 5_000)
        assertNull(SpeedMarks.takeAsr(now = 5_100))
    }
}

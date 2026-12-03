package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.RiskCategory
import com.phoneuse.risk.SystemSwitch
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers with [turns] in order (then an empty reply) and keeps each request's input. */
private class ScriptedModel(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        inputs += input.toList()
        return queue.removeFirstOrNull() ?: ModelTurn("", emptyList(), null)
    }
}

/**
 * GOLOS K35: the run stops when the goal is reached (a one-goal «открой …» is done by the code), circling stops it,
 * system switches ask on a SECURITY card, the lock screen is never touched.
 */
class K35GoalAndSwitchTest {
    private var seq = 0
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(InputItem.FunctionCall("k${seq++}", name, args)), null)

    private fun row(text: String, i: Int, checkable: Boolean = false, cls: String = "android.widget.TextView") = UiNode(
        windowId = 0, path = listOf(i), className = cls, text = text, contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(0, 100 + i * 120, 1080, 200 + i * 120), clickable = true, checkable = checkable,
    )

    private fun screen(pkg: String, vararg labels: String) = ScreenSnapshot(pkg, 1080, 2400, labels.mapIndexed { i, t -> row(t, i) })

    private val home = screen("com.android.launcher3", "Телефон", "Камера")

    /** ColorOS Settings as the owner's phone showed it: the lock screen hint and "Связь с Windows" among the rows. */
    private val colorSettings = screen(
        "com.android.settings", "Экран и яркость", "Связь с Windows", "Bluetooth", "Сеть и интернет",
    )

    /** A device whose screen is [home] until an app or link was opened, then [opened]. */
    private fun device(opened: ScreenSnapshot): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo("com.android.settings", "Настройки"), AppInfo("org.telegram.messenger", "Telegram"), AppInfo("com.android.contacts", "Контакты"))
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("launchApp(") || it.startsWith("openUri(") }) opened else home }
        return dev
    }

    private fun loop(model: ModelClient, dev: FakeDeviceController, gate: FakeUserGate = FakeUserGate()) =
        AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false)

    // ---- 1. one goal: parse ------------------------------------------------------------------

    @Test fun oneGoalRequestsAreRecognizedAndLongerOnesAreNot() {
        assertEquals("настройки", GoalGuard.parse("Открой настройки")?.target)
        assertTrue(GoalGuard.parse("Открой настройки")!!.settings)
        assertEquals("контакты", GoalGuard.parse("Открой Контакты")?.target)
        assertEquals("telegram", GoalGuard.parse("открой приложение Telegram.")?.target)
        assertEquals("телеграм", GoalGuard.parse("Запусти телеграм")?.target)
        assertNotNull(GoalGuard.parse("Открой ссылку example.com")?.uri)
        // More than opening: never a one-goal request.
        assertNull(GoalGuard.parse("Открой телеграм и прочитай последнее сообщение"))
        assertNull(GoalGuard.parse("Открой калькулятор и посчитай, сколько будет сто двадцать восемь на семь."))
        assertNull(GoalGuard.parse("Открой настройки и зайди в «Сеть и интернет»"))
        assertNull(GoalGuard.parse("Открой в настройках пункт «Несуществующий раздел»"))
        assertNull(GoalGuard.parse("Открой настройки Wi-Fi"))
        assertNull(GoalGuard.parse("Открой чат с мамой"))
        assertNull(GoalGuard.parse("t"))
        assertNull(GoalGuard.parse("Поставь будильник на семь"))
    }

    @Test fun theAppIsJudgedByTheToolItsTargetAndTheScreenNotByWords() {
        val settings = TreeCompressor.compress(colorSettings)
        val g = GoalGuard.parse("Открой настройки")!!
        assertTrue(g.reachedBy("open_app", mapOf("name" to "Настройки"), "com.android.settings", "Настройки", settings))
        // The screen read after the launch is another app: not reached.
        assertFalse(g.reachedBy("open_app", mapOf("name" to "Настройки"), "com.android.settings", "Настройки", TreeCompressor.compress(home)))
        // A page inside Settings is another place than «настройки»; the start page is.
        assertFalse(g.reachedBy("open_uri", mapOf("uri" to "android.settings.DISPLAY_SETTINGS"), null, null, settings))
        assertTrue(g.reachedBy("open_uri", mapOf("uri" to "android.settings.SETTINGS"), null, null, settings))
        val tg = GoalGuard.parse("Открой телеграм")!!
        val tgScreen = TreeCompressor.compress(screen("org.telegram.messenger", "Чаты"))
        assertTrue(tg.reachedBy("open_app", mapOf("name" to "Telegram"), "org.telegram.messenger", "Telegram", tgScreen))
        // Another app opened: not the goal.
        assertFalse(tg.reachedBy("open_app", mapOf("name" to "WhatsApp"), "com.whatsapp", "WhatsApp", TreeCompressor.compress(screen("com.whatsapp", "Чаты"))))
    }

    // ---- 1 + 5. the phone's run replayed -----------------------------------------------------

    @Test fun thePhoneRunOfOpenSettingsNowEndsOnStepTwoAsDone() = runTest {
        // realme GT 6, 0.4.2: the twelve steps the local model took for «Открой настройки».
        val model = ScriptedModel(
            listOf(
                turn("open_uri", """{"uri":"android.settings.DISPLAY_SETTINGS"}"""),
                turn("open_app", """{"name":"Настройки"}"""),
                turn("tap", """{"index":1}"""), turn("get_screen"),
                turn("open_app", """{"name":"Настройки"}"""), turn("tap", """{"index":2}"""), turn("get_screen"),
                turn("tap", """{"index":3}"""), turn("get_screen"),
                turn("open_app", """{"name":"Настройки"}"""),
                turn("tap", """{"target":"Чтобы использовать устройство, проведите пальцем"}"""),
                turn("tap", """{"target":"Связь с Windows"}"""),
            ),
        )
        val dev = device(colorSettings)
        val events = loop(model, dev).run(emptyList(), "Открой настройки", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertTrue(done.stayInApp)
        assertTrue(done.summary, done.summary.contains("Настройки"))
        // Two model steps; nothing was tapped.
        assertEquals(2, model.inputs.size)
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("tap(") })
    }

    @Test fun openContactsIsDoneOnTheFirstStepWithTheNameTheUserSaid() = runTest {
        val model = ScriptedModel(listOf(turn("open_app", """{"name":"Контакты"}"""), turn("finish", """{"summary":"x"}""")))
        val events = loop(model, device(screen("com.android.contacts", "Анна"))).run(emptyList(), "Открой Контакты", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals(1, model.inputs.size)
        assertEquals(GoalGuard.parse("Открой Контакты")!!.summary(), done.summary)
        assertTrue(done.summary, done.summary.contains("«Контакты»"))
    }

    @Test fun aRequestWithMoreThanOpeningIsNotCutShortOnTheOpening() = runTest {
        val model = ScriptedModel(
            listOf(
                turn("open_app", """{"name":"Telegram"}"""),
                turn("get_screen"),
                turn("finish", """{"summary":"Последнее сообщение: «Привет»."}"""),
            ),
        )
        val dev = device(screen("org.telegram.messenger", "Мама", "Привет"))
        val events = loop(model, dev).run(emptyList(), "Открой телеграм и прочитай последнее сообщение", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(3, model.inputs.size)
        assertEquals("Последнее сообщение: «Привет».", done.summary)
    }

    // ---- 2. circling -------------------------------------------------------------------------

    @Test fun aOneGoalRequestThatNeverReachesItsAppStopsAfterSixSteps() = runTest {
        // The opened app is not the one asked for; the model then only looks at the screen.
        val model = ScriptedModel(listOf(turn("open_app", """{"name":"Контакты"}""")) + List(20) { turn("get_screen") })
        val events = loop(model, device(screen("com.android.contacts", "Анна"))).run(emptyList(), "Открой телеграм", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(GoalGuard.ONE_GOAL_STEPS, model.inputs.size)
        // Something was opened, the goal was not: partly, with the honest note.
        assertEquals(TaskStatus.PARTIAL, done.status)
        assertTrue(done.note!!.contains("${GoalGuard.ONE_GOAL_STEPS}"))
        assertEquals(GoalGuard.stepsNote(), done.note)
        assertTrue(TaskReply.text(done.status, done.summary, done.note).endsWith(done.note!!))
    }

    @Test fun reopeningTheAppThatIsAlreadyOpenStopsTheRun() {
        val settings = TreeCompressor.compress(colorSettings)
        val homeScreen = TreeCompressor.compress(home)
        val one = GoalGuard.Circling(oneGoal = true)
        assertNull(one.record("open_app", "OK", homeScreen, settings, true))
        assertNotNull(one.record("open_app", "OK", settings, settings, true))
        // Another request may reopen once (fresh); the second time it stops.
        val other = GoalGuard.Circling(oneGoal = false)
        assertNull(other.record("open_app", "OK", homeScreen, settings, true))
        assertNull(other.record("open_app", "OK", settings, settings, true))
        assertNotNull(other.record("open_uri", "OK", settings, settings, true))
    }

    @Test fun threeTouchesThatChangeNothingStopTheRunAndFailedOnesAreK24s() {
        val s = TreeCompressor.compress(colorSettings)
        val c = GoalGuard.Circling(oneGoal = false)
        assertNull(c.record("tap", "OK", s, s, false))
        assertNull(c.record("tap", "OK", s, s, false))
        assertNotNull(c.record("tap", "OK", s, s, false))
        // Errors (no such element) are counted by RepeatGuard, not here: K24's 8a still ends with the model's own finish.
        val e = GoalGuard.Circling(oneGoal = false)
        repeat(5) { assertNull(e.record("tap", "ERROR: no element [999]", s, s, false)) }
        // A change of screen in between starts the count again.
        val m = GoalGuard.Circling(oneGoal = false)
        val other = TreeCompressor.compress(home)
        assertNull(m.record("tap", "OK", s, s, false))
        assertNull(m.record("tap", "OK", s, other, true))
        assertNull(m.record("tap", "OK", other, other, false))
        assertNull(m.record("tap", "OK", other, other, false))
    }

    @Test fun anOrdinaryRunTappingInPlaceStopsWithAnHonestStatus() = runTest {
        val dev = FakeDeviceController(listOf(colorSettings))
        val model = ScriptedModel(List(3) { turn("tap", """{"index":4}""") } + List(5) { turn("tap", """{"index":1}""") })
        val events = loop(model, dev).run(emptyList(), "Найди в настройках что-нибудь", observeFirst = true).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertTrue(done.note!!, done.note!!.startsWith(GoalGuard.stopNote("").substringBefore("(")))
        assertEquals(3, dev.calls.count { it.startsWith("tap(") })
    }

    // ---- 3. system switches and the lock screen ----------------------------------------------

    @Test fun systemFeaturesInSettingsAskOnASecurityCard() = runTest {
        for ((label, index) in listOf("Связь с Windows" to 2, "Bluetooth" to 3)) {
            val dev = FakeDeviceController(listOf(colorSettings))
            val gate = FakeUserGate().apply { confirmResult = false }
            val r = ToolExecutor(dev, gate).execute(InputItem.FunctionCall("c", "tap", """{"index":$index}"""), TreeCompressor.compress(colorSettings))
            assertEquals(label, listOf(RiskCategory.SECURITY), gate.confirms.map { it.first })
            assertTrue(r.output, r.output.contains("CANCELLED"))
            assertTrue(dev.calls.none { it.startsWith("tap(") })
        }
        // An ordinary row of Settings asks nothing.
        val dev = FakeDeviceController(listOf(colorSettings))
        val gate = FakeUserGate()
        ToolExecutor(dev, gate).execute(InputItem.FunctionCall("c", "tap", """{"index":1}"""), TreeCompressor.compress(colorSettings))
        assertTrue(gate.confirms.isEmpty())
        assertTrue(dev.calls.any { it.startsWith("tap(") })
    }

    @Test fun aSwitchInASettingsAppAsksWhateverItsName() = runTest {
        val sw = ScreenSnapshot(
            "com.oplus.settings", 1080, 2400,
            listOf(row("Автоповорот", 0, checkable = true, cls = "android.widget.Switch"), row("Тёмная тема", 1)),
        )
        val gate = FakeUserGate()
        val dev = FakeDeviceController(listOf(sw))
        ToolExecutor(dev, gate).execute(InputItem.FunctionCall("c", "tap", """{"index":1}"""), TreeCompressor.compress(sw))
        assertEquals(listOf(RiskCategory.SECURITY), gate.confirms.map { it.first })
        assertTrue(SystemSwitch.isSettingsPackage("com.coloros.settings"))
        assertTrue(SystemSwitch.isSettingsPackage("com.samsung.android.settings.connection"))
        assertFalse(SystemSwitch.isSettingsPackage("org.telegram.messenger"))
        // In another app a switch is the app's own business.
        assertFalse(SystemSwitch.isSystemSwitch("org.telegram.messenger", row("Уведомления", 0, checkable = true), "Уведомления"))
        // Wi-Fi in the quick settings panel asks too.
        assertTrue(SystemSwitch.isSystemSwitch(SystemSwitch.SYSTEM_UI, row("Wi-Fi", 0), "Wi-Fi"))
    }

    @Test fun theLockScreenIsNeverTouched() = runTest {
        val lock = screen(SystemSwitch.SYSTEM_UI, "Чтобы использовать устройство, проведите пальцем вверх", "12:30")
        val dev = FakeDeviceController(listOf(lock))
        val gate = FakeUserGate()
        val r = ToolExecutor(dev, gate).execute(InputItem.FunctionCall("c", "tap", """{"index":1}"""), TreeCompressor.compress(lock))
        assertTrue(r.output, r.output.contains("lock screen"))
        assertTrue(dev.calls.none { it.startsWith("tap(") })
        assertTrue("no card: a refusal, not a question", gate.confirms.isEmpty())
    }
}

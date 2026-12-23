package com.phoneuse.privacy

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.AgentLoop
import com.phoneuse.agent.FakeDeviceController
import com.phoneuse.agent.FakeUserGate
import com.phoneuse.agent.ModelFault
import com.phoneuse.agent.SteeringQueue
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.UserGate
import com.phoneuse.app.AuthMode
import com.phoneuse.app.HybridCloud
import com.phoneuse.app.Source
import com.phoneuse.app.StandInCloud
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelException
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import com.phoneuse.ui.home.Brain
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Answers with [script] in order (a [ModelTurn], or a Throwable to throw); then an empty text. */
private class K42Model(script: List<Any>) : ModelClient {
    private val queue = ArrayDeque(script)
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        inputs += input.toList()
        return when (val item = queue.removeFirstOrNull()) {
            null -> ModelTurn("", emptyList(), null)
            is ModelTurn -> item
            is Throwable -> throw item
            else -> error("bad script item")
        }
    }
}

/** A gate nobody answers. */
private class SilentGate : UserGate {
    var asked = 0
    override suspend fun confirm(category: RiskCategory, summary: String): Boolean {
        asked++
        awaitCancellation()
    }
    override suspend fun ask(question: String, options: List<String>): String {
        awaitCancellation()
    }

    override suspend fun handToUser(reason: String) {
        awaitCancellation()
    }
}

/**
 * GOLOS K42: the "Auto (hybrid)" brain. A task starts on the phone; a run its model could not do (circling, the step
 * limit, no tool call, a model error) may go to the cloud only after a "yes" for that task; "no" or 30 s of silence
 * keep the local result; no provider, a simple request, a routine or another reason of the end: no question. The
 * cloud run gets only the words of the task, and messengers' and banks' screens never go, after the yes too.
 */
class K42HybridTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun source(path: String): String {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return File(src, "com/phoneuse/$path").readText()
    }

    private var seq = 0
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(InputItem.FunctionCall("h${seq++}", name, args)), null)
    private fun text(t: String) = ModelTurn(t, emptyList(), null)

    private fun row(text: String, i: Int) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = null, hint = null,
        viewId = null, bounds = Bounds(0, 100 + i * 120, 1080, 200 + i * 120), clickable = true,
    )

    private val settingsScreen = ScreenSnapshot("com.android.settings", 1080, 2400, listOf("Экран", "Батарея", "Сеть").mapIndexed { i, t -> row(t, i) })

    private fun loop(model: ModelClient, maxSteps: Int = 30, checkResults: Boolean = false, gate: FakeUserGate = FakeUserGate()) =
        AgentLoop(model, ToolExecutor(FakeDeviceController(listOf(settingsScreen)), gate), SteeringQueue(), maxSteps, checkResults = checkResults)

    private val task = "Открой настройки и найди раздел «Батарея»"

    private fun ended(fault: String?, place: RunPlace? = RunPlace.PHONE, cancelled: Boolean = false, completed: Boolean = false) =
        HybridBrain.Ended(place, cancelled, completed, fault)

    // ---- 1. the reasons of the model ---------------------------------------------------------------------------

    @Test fun goingRoundInCirclesIsAReasonOfTheModel() = runTest {
        // Touches that change nothing on the screen (K35), or the same failing one again (K24): both are circling.
        val l = loop(K42Model(List(8) { turn("tap", """{"index":1}""") }))
        val last = l.run(emptyList(), "Найди в настройках что-нибудь", observeFirst = true).toList().last()
        assertFalse(last.toString(), last is AgentEvent.Finished && last.status == TaskStatus.COMPLETED)
        assertEquals(ModelFault.CIRCLING, l.fault)
    }

    @Test fun theStepLimitIsAReasonOfTheModel() = runTest {
        val l = loop(K42Model(List(10) { turn("get_screen") }), maxSteps = 2)
        assertTrue(l.run(emptyList(), task, observeFirst = true).toList().last() is AgentEvent.Failed)
        assertEquals(ModelFault.STEP_LIMIT, l.fault)
    }

    @Test fun aModelErrorOrTimeoutIsAReasonOfTheModelButASignInIsNot() = runTest {
        val l = loop(K42Model(listOf(ModelException(504, "timeout", retryable = false))))
        assertTrue(l.run(emptyList(), task, observeFirst = true).toList().last() is AgentEvent.Failed)
        assertEquals(ModelFault.MODEL_ERROR, l.fault)
        val auth = loop(K42Model(listOf(ModelException(401, "expired"))))
        auth.run(emptyList(), task, observeFirst = true).toList()
        assertNull(auth.fault)
    }

    @Test fun wordsInsteadOfAToolCallThatTheCheckDidNotConfirmAreAReasonOfTheModel() = runTest {
        // One tap, then a claim in words only; the check's answer is empty: not confirmed.
        val l = loop(K42Model(listOf(turn("tap", """{"index":1}"""), text("Готово: раздел «Батарея» открыт и заряд показан."), text(""))), checkResults = true)
        val done = l.run(emptyList(), task, observeFirst = true).toList().last() as AgentEvent.Finished
        assertNotEquals(TaskStatus.COMPLETED, done.status)
        assertEquals(ModelFault.NO_TOOL_CALL, l.fault)
    }

    @Test fun aDoneRunOrAnHonestNoIsNotAReasonOfTheModel() = runTest {
        val ok = loop(K42Model(listOf(turn("finish", """{"summary":"Готово"}"""))))
        assertEquals(TaskStatus.COMPLETED, (ok.run(emptyList(), task, observeFirst = true).toList().last() as AgentEvent.Finished).status)
        assertNull(ok.fault)
        val no = loop(K42Model(listOf(turn("finish", """{"summary":"Не нашёл раздел.","success":false}"""))))
        assertEquals(TaskStatus.FAILED, (no.run(emptyList(), task, observeFirst = true).toList().last() as AgentEvent.Finished).status)
        assertNull(no.fault)
    }

    // ---- 2. when the question is asked ------------------------------------------------------------------------

    @Test fun theQuestionComesOnlyForAReasonOfTheModelWithAProviderSetUp() {
        val app = HybridBrain.interactive(Source.APP, suggested = false, routine = false, attachments = false)
        for (f in ModelFault.ALL) assertEquals(f, HybridBrain.Offer.ASK, HybridBrain.decide(true, app, task, ended(f), cloudReady = true))
        // The hybrid brain off, a done run, a stopped run, no model reached, a cloud run, another reason: nothing.
        assertEquals(HybridBrain.Offer.NONE, HybridBrain.decide(false, app, task, ended(ModelFault.CIRCLING), true))
        assertEquals(HybridBrain.Offer.NONE, HybridBrain.decide(true, app, task, ended(null, completed = true), true))
        assertEquals(HybridBrain.Offer.NONE, HybridBrain.decide(true, app, task, ended(ModelFault.CIRCLING, cancelled = true), true))
        assertEquals(HybridBrain.Offer.NONE, HybridBrain.decide(true, app, task, ended(ModelFault.CIRCLING, place = null), true))
        assertEquals(HybridBrain.Offer.NONE, HybridBrain.decide(true, app, task, ended(ModelFault.CIRCLING, place = RunPlace.CLOUD), true))
        assertEquals(HybridBrain.Offer.NONE, HybridBrain.decide(true, app, task, ended(null), true))
        assertEquals(HybridBrain.Offer.NONE, HybridBrain.decide(true, app, task, ended("subscription_sharing_usage_limit_exceeded"), true))
        // The paired computer counts as local here: it may be offered the cloud as well.
        assertEquals(HybridBrain.Offer.ASK, HybridBrain.decide(true, app, task, ended(ModelFault.STEP_LIMIT, place = RunPlace.COMPUTER), true))
        assertTrue(HybridBrain.interactive(Source.ASSIST, false, false, false))
    }

    @Test fun withoutAProviderThereIsNoQuestionButAHint() {
        assertEquals(HybridBrain.Offer.SUGGEST_SETUP, HybridBrain.decide(true, true, task, ended(ModelFault.CIRCLING), cloudReady = false))
        assertTrue(HybridBrain.SETUP_HINT, HybridBrain.SETUP_HINT.startsWith("Можно подключить облако в настройках"))
        assertTrue(CloudTextHolder.autoCloud(null).startsWith("Облако не подключено"))
        assertEquals("Облако для помощи: Claude", CloudTextHolder.autoCloud("Claude"))
    }

    @Test fun simpleRequestsTheCodeDoesItselfAreNeverSentToTheCloud() {
        for (t in listOf("Открой Контакты", "Открой настройки", "Поставь будильник на семь", "Заведи таймер на 5 минут", "Разбуди меня в 6:30",
            "Прочитай новые сообщения", "Что мне пишут?", "Прочитай последнее SMS и скажи, что в нём")) {
            assertTrue(t, HybridBrain.simple(t))
            assertEquals(t, HybridBrain.Offer.NONE, HybridBrain.decide(true, true, t, ended(ModelFault.CIRCLING), true))
        }
        for (t in listOf(task, "Создай контакт Тест Тестов с номером +7 900 123-45-67", "Найди в настройках пункт про экран")) assertFalse(t, HybridBrain.simple(t))
    }

    @Test fun backgroundWorkIsNeverSentToTheCloud() {
        // Routines (and reports, which run as routines or background jobs), card buttons, suggestions, attachments.
        assertFalse(HybridBrain.interactive(Source.ROUTINE, false, false, false))
        assertFalse(HybridBrain.interactive(Source.APP, false, routine = true, attachments = false))
        assertFalse(HybridBrain.interactive(Source.CARD, false, false, false))
        assertFalse(HybridBrain.interactive(Source.ASSIST, suggested = true, routine = false, attachments = false))
        assertFalse(HybridBrain.interactive(Source.APP, false, false, attachments = true))
        assertEquals(HybridBrain.Offer.NONE, HybridBrain.decide(true, interactive = false, task = task, ended = ended(ModelFault.CIRCLING), cloudReady = true))
        // Work nobody asked for just now never gets a cloud backend, hybrid or not (K08).
        assertNull(PrivacyPolicy.background(StandInCloud { error("never called") }))
        assertTrue(source("app/AgentRunner.kt").contains("internal suspend fun automaticBackend(): ModelBackend? = PrivacyPolicy.background("))
    }

    // ---- 3. the question: yes, no, silence ---------------------------------------------------------------------

    @Test fun theQuestionSaysWhatGoesToTheCloudAndOnlyYesSaysYes() = runTest {
        val yes = FakeUserGate()
        assertTrue(HybridBrain.ask(yes, RunPlace.PHONE, "Claude"))
        val (category, summary) = yes.confirms.single()
        assertEquals(RiskCategory.SEND, category)
        assertEquals(
            "Не справился на телефоне. Выполнить через облако Claude? В облако уйдёт текст поручения и экраны приложений по ходу задачи (кроме мессенджеров и банков).",
            summary,
        )
        val no = FakeUserGate().apply { confirmResult = false }
        assertFalse(HybridBrain.ask(no, RunPlace.COMPUTER, "Gemini"))
        assertTrue(no.confirms.single().second.startsWith("Не справился на компьютере."))
    }

    @Test fun noAnswerInThirtySecondsKeepsTheLocalResult() = runTest {
        val gate = SilentGate()
        assertFalse(HybridBrain.ask(gate, RunPlace.PHONE, "Claude"))
        assertEquals(1, gate.asked)
        assertEquals(HybridBrain.ASK_TIMEOUT_MS, currentTime)
        assertEquals(30_000L, HybridBrain.ASK_TIMEOUT_MS)
        assertEquals("Облако не использовалось: это результат с телефона.", HybridBrain.KEPT_LOCAL)
    }

    @Test fun theRunnerAsksBeforeTheCloudRunAndAYesIsForThisTaskOnly() {
        val runner = source("app/AgentRunner.kt")
        val hybrid = runner.substring(runner.indexOf("private suspend fun hybridCloudRun("), runner.indexOf("private suspend fun keepLocalPart("))
        // The question comes before the cloud run; "no" and silence return before it.
        assertTrue(hybrid.indexOf("HybridBrain.ask(") in 0 until hybrid.indexOf("runBody("))
        assertTrue(hybrid.indexOf("HybridBrain.KEPT_LOCAL") in 0 until hybrid.indexOf("runBody("))
        // The yes allows this run only: the K08 switch is never written, and still refuses a "Cloud" brain without it.
        for (s in listOf(runner, source("privacy/HybridBrain.kt"), source("app/HybridCloud.kt"))) assertFalse(s.contains("setCloudAllowed("))
        assertTrue(runner.contains("PrivacyPolicy.refusal(backend.mode, forced != null || settings.cloudAllowed.first(),"))
        assertEquals(PrivacyPolicy.CLOUD_OFF, PrivacyPolicy.refusal(AuthMode.CLAUDE, cloudAllowed = false))
        // A routine quoting a notification never goes, even forced (it is never forced: routine runs are not offered).
        assertEquals(PrivacyPolicy.ROUTINE_LOCAL_ONLY, PrivacyPolicy.refusal(AuthMode.CLAUDE, cloudAllowed = true, routineQuotesPersonal = true))
    }

    // ---- 4. what the cloud run gets ----------------------------------------------------------------------------

    @Test fun theLocalContextIsNotCarriedToTheCloud() {
        val t = HybridBrain.cloudTask(task)
        assertNull("a new conversation: no history of the local run (K09)", t.conversationId)
        assertEquals(task, t.text)
        assertTrue(t.attachments.isEmpty())
        val runner = source("app/AgentRunner.kt")
        assertTrue(runner.contains("runBody(cloud, task.conversationId, task.text, source, overlay, task.attachments, null, false, offer)"))
        // A cloud model gets no memories in its prompt (K08), forced or not.
        assertTrue(runner.contains("val chosen = if (policy.inject && onPhone)"))
    }

    @Test fun messengersAndBanksScreensNeverGoAfterTheYesEither() = runTest {
        val cloud = HybridBrain.cloudForTask("Claude (stand-in)")
        assertTrue(cloud.allowed())
        val gate = FakeUserGate() // says yes to everything
        val guard = CloudScreenGuard(cloud, gate)
        for (pkg in listOf("com.whatsapp", "org.telegram.messenger", "com.viber.voip", "com.google.android.apps.messaging", "com.bancolombia.app", "bg.dsk.mobilebank", "com.android.systemui")) {
            assertEquals(pkg, CloudScreenGuard.CLOSED, guard.refusal(pkg) { pkg })
        }
        assertTrue(gate.confirms.isEmpty())
        // Any other app still asks on its own card: the yes for the task is no blanket pass for screens.
        assertNull(guard.refusal("com.android.settings") { "Настройки" })
        assertEquals(1, gate.confirms.size)
        assertTrue(source("app/AgentRunner.kt").contains("screenPrivacy = cloudModel?.let { CloudScreenGuard(it, runGate) }"))
    }

    // ---- 5. where it ran, the count, the brain ----------------------------------------------------------------

    @Test fun theResultSaysWhereTheTaskRan() {
        assertEquals(RunPlace.PHONE, RunPlace.of(AuthMode.LOCAL, computer = false))
        assertEquals(RunPlace.COMPUTER, RunPlace.of(AuthMode.COMPATIBLE, computer = true))
        assertEquals(RunPlace.COMPUTER, RunPlace.of(AuthMode.COMPATIBLE, computer = false))
        assertEquals(RunPlace.CLOUD, RunPlace.of(AuthMode.CLAUDE, computer = false))
        assertEquals("📱 Выполнялось на телефоне", RunPlace.PHONE.line())
        assertEquals("💻 Выполнялось на компьютере", RunPlace.COMPUTER.line())
        assertEquals("☁️ Выполнялось в облаке · Claude", RunPlace.CLOUD.line("Claude"))
        assertEquals("В облако ушло задач", HybridBrain.COUNTER_TITLE)
        val runner = source("app/AgentRunner.kt")
        assertTrue(runner.contains("if (place == RunPlace.CLOUD) guarded(\"cloud count\") { settings.addCloudTask() }"))
        assertTrue(source("ui/settings/SettingsScreen.kt").contains("ValueRow(com.phoneuse.privacy.HybridBrain.COUNTER_TITLE, cloudTasks.toString()"))
    }

    @Test fun autoIsAFourthBrainNextToThePhoneTheComputerAndTheCloud() {
        assertEquals(listOf(Brain.PHONE, Brain.COMPUTER, Brain.CLOUD, Brain.AUTO), Brain.entries.toList())
        assertEquals("Авто (гибрид)", Brain.AUTO.title)
        assertEquals(Brain.AUTO, Brain.of(AuthMode.LOCAL, hybrid = true))
        assertEquals(Brain.PHONE, Brain.of(AuthMode.LOCAL, hybrid = false))
        // A cloud provider chosen later wins: the hybrid setting counts with the phone only.
        assertEquals(Brain.CLOUD, Brain.of(AuthMode.CLAUDE, hybrid = true))
        assertTrue(HybridCloud.active(true, AuthMode.LOCAL))
        assertFalse(HybridCloud.active(true, AuthMode.CLAUDE))
        assertFalse(HybridCloud.active(false, AuthMode.LOCAL))
        assertEquals("Авто (гибрид) · Gemma 4 E2B", Brain.chip(AuthMode.LOCAL, "Gemma 4 E2B", cloudAllowed = false, hybrid = true))
        assertEquals("Мозг: Авто (гибрид) · готов", Brain.summary(AuthMode.LOCAL, ready = true, cloudAllowed = false, hybrid = true))
        // The provider offered: the one chosen for the hybrid brain, then the cloud page's order; never the phone or a server.
        assertEquals(listOf(AuthMode.GEMINI, AuthMode.CHATGPT, AuthMode.API_KEY, AuthMode.CLAUDE, AuthMode.GROK), HybridCloud.order(AuthMode.GEMINI))
        assertEquals(Brain.CLOUD_MODES, HybridCloud.order(AuthMode.LOCAL))
        assertEquals(Brain.CLOUD_MODES, HybridCloud.order(null))
    }

    @Test fun onlyTheRunnerAsksForTheHybridCloudAndOnlyForATaskTheOwnerStarted() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val text = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }
        assertEquals(setOf("com/phoneuse/app/AgentRunner.kt"), text.filterValues { "HybridCloud.provider(" in it }.keys)
        assertEquals(
            setOf("com/phoneuse/app/ModelBackend.kt", "com/phoneuse/app/HybridCloud.kt", "com/phoneuse/app/AgentRunner.kt"),
            text.filterValues { "backendFor(" in it }.keys,
        )
        // K80: the phone's own model, taken when the trusted computer does not answer; K92: whether there is one, for the banner.
        val runnerCalls = Regex("""backendFor\(([^,)]*)""").findAll(text.getValue("com/phoneuse/app/AgentRunner.kt")).map { it.groupValues[1].trim() }.toList()
        assertEquals(listOf("AuthMode.LOCAL", "AuthMode.LOCAL"), runnerCalls)
        // Background work (understand, brief, suggestions, weather) never reaches it: it has automaticBackend only.
        assertTrue(text.filter { (k, v) -> k != "com/phoneuse/app/AgentRunner.kt" && "automaticBackend()" in v }.values.none { "HybridCloud" in it })
    }

    @Test fun noKeyOrSignInIsEnteredOrKeptByTheHybridBrain() {
        // The provider is built from what the owner entered in Settings › Cloud; the stand-in is read in debug builds only.
        val cloud = source("app/HybridCloud.kt")
        assertTrue(cloud.contains("if (com.phoneuse.BuildConfig.DEBUG) debugCloud?.let"))
        assertFalse(Regex("""(?i)(sk-|api[_-]?key\s*=\s*")""").containsMatchIn(cloud + source("privacy/HybridBrain.kt")))
    }
}

/** Settings' Auto card words, reached from this package. */
private object CloudTextHolder {
    fun autoCloud(name: String?): String = com.phoneuse.ui.settings.CloudText.autoCloud(name)
}

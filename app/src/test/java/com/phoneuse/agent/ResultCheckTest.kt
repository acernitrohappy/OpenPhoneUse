package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers with [turns] in order and records each request; the result check's request is the one with no tools. */
private class K24Model(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    val requests = mutableListOf<Pair<String, List<String>>>()
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        requests += instructions to tools.map { it.name }
        inputs += input.toList()
        return queue.removeFirstOrNull() ?: ModelTurn("", emptyList(), null)
    }

    /** The result check's requests: no tools, the check's own instructions. */
    val checks get() = requests.filter { it.second.isEmpty() && it.first == ResultCheck.CHECK_INSTRUCTIONS }
}

/**
 * GOLOS K24 F1 (K24-1): a claimed result is reported as done only when it was confirmed. K22 scenario 6: the model
 * opened Contacts and said "Готово: контакт … создан", and the engine reported that as success.
 */
class ResultCheckTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = InputItem.FunctionCall("k$seq", name, args).also { seq++ }
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(call(name, args)), null)
    private fun text(s: String) = ModelTurn(s, emptyList(), null)

    private fun label(text: String, y: Int, editable: Boolean = false) = UiNode(
        windowId = 0, path = listOf(y), className = if (editable) "android.widget.EditText" else "android.widget.TextView",
        text = text, contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(100, y, 900, y + 60), clickable = true, editable = editable,
    )

    private fun screen(pkg: String, vararg lines: String) =
        ScreenSnapshot(pkg, 1080, 2400, lines.mapIndexed { i, l -> label(l, 100 + i * 100) })

    private val contactsList = screen("com.google.android.contacts", "Поиск контактов", "Анна", "Борис", "Создать контакт")
    private val contactCard = screen("com.google.android.contacts", "Тест Тестов", "+7 900 123-45-67", "Мобильный")

    /** Screens: [first] until a tap or a launch happened, then [after]. */
    private fun device(first: ScreenSnapshot, after: ScreenSnapshot = first) = FakeDeviceController(listOf(first)).apply {
        snapshotHook = { s -> if (calls.any { it.startsWith("tap") || it.startsWith("launchApp") }) after else s }
    }

    private suspend fun run(model: K24Model, dev: FakeDeviceController, observeFirst: Boolean = true): List<AgentEvent> =
        AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue()).run(emptyList(), "задача", observeFirst = observeFirst).toList()

    @Test fun aDoneClaimThatTheScreenDoesNotShowIsNotCompleted() = runTest {
        val claim = "Готово: контакт **Призрак Призраков** (555-00-00) создан."
        val model = K24Model(
            listOf(
                turn("open_app", """{"package":"com.google.android.contacts","fresh":true}"""),
                turn("finish", """{"summary":"$claim","success":true}"""),
                text("NOT_CONFIRMED: the list has no such contact"),
            ),
        )
        val events = run(model, device(contactsList), observeFirst = false)
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.PARTIAL, done.status)
        assertEquals(claim, done.summary)
        // The note says what was not seen; the model was asked once, with the last screen and no tools.
        assertTrue(done.note, done.note!!.contains("Призрак Призраков") && done.note!!.contains("555-00-00"))
        assertEquals(1, model.checks.size)
        val question = (model.inputs.last().single() as InputItem.UserText).text
        assertTrue(question, question.contains("Поиск контактов") && question.contains(claim))
        assertTrue(events.contains(AgentEvent.Status(TaskStatus.VERIFYING)))
        // What the user reads is not the claim alone: the status comes first, the claim is quoted after it.
        val reply = TaskReply.text(done.status, done.summary, done.note)
        assertFalse(reply, reply.startsWith("Готово"))
        assertTrue(reply, reply.contains(claim) && reply.contains(done.note!!))
        assertFalse(done.stayInApp)
    }

    @Test fun anUnansweredOrVagueCheckIsNotASuccessEither() = runTest {
        for (answer in listOf("", "Probably yes", "НЕ подтверждено")) {
            val model = K24Model(listOf(turn("tap", """{"index":1}"""), turn("finish", """{"summary":"Готово"}"""), text(answer)))
            val done = run(model, device(contactsList, contactCard)).last() as AgentEvent.Finished
            assertEquals(answer, TaskStatus.PARTIAL, done.status)
            assertEquals(answer, 1, model.checks.size)
        }
    }

    @Test fun aClaimTheLastScreenShowsIsCompletedWithoutAskingTheModel() = runTest {
        val claim = "Контакт **Тест Тестов** (+7 900 123-45-67) создан."
        val model = K24Model(listOf(turn("tap", """{"index":4}"""), turn("finish", """{"summary":"$claim"}""")))
        val events = run(model, device(contactsList, contactCard))
        assertEquals(AgentEvent.Finished(claim, status = TaskStatus.COMPLETED), events.last())
        assertTrue(model.checks.isEmpty())
        // A completed result reads as the model's words, unchanged.
        assertEquals(claim, TaskReply.text(TaskStatus.COMPLETED, claim))
    }

    @Test fun aScreenStillChangingAfterTheLastActionIsReadAgainBeforeTheModelIsAsked() = runTest {
        // K22 scenario 2 on the emulator: the screen after Save was still the form (the number only in a text field);
        // a moment later the saved card shows it.
        val form = screen("com.google.android.contacts", "Создать контакт", "Тест Тестов")
            .let { it.copy(roots = it.roots + label("+79001234567", 900, editable = true)) }
        val claim = "Контакт **Тест Тестов** (+7 900 123-45-67) создан."
        val model = K24Model(listOf(turn("tap", """{"index":4}"""), turn("finish", """{"summary":"$claim"}""")))
        // The form until the model has finished; the saved card after that.
        val dev = FakeDeviceController(listOf(contactsList)).apply {
            snapshotHook = { s ->
                when {
                    calls.none { it.startsWith("tap") } -> s
                    model.requests.size < 2 -> form
                    else -> contactCard
                }
            }
        }
        val done = run(model, dev).last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertTrue(model.checks.isEmpty())
    }

    @Test fun aVagueDoneIsCompletedOnlyWhenTheCheckConfirmsIt() = runTest {
        val model = K24Model(listOf(turn("tap", """{"index":4}"""), turn("finish", """{"summary":"Готово, сохранил."}"""), text("CONFIRMED: the card shows the contact")))
        val done = run(model, device(contactsList, contactCard)).last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertNull(done.note)
        assertEquals(1, model.checks.size)
    }

    @Test fun openingAnAppByItsNameIsConfirmedByTheAppThatOpened() = runTest {
        // K22 scenario 1: "Открыл «Контакты»" after open_app by that name stays the model's words and keeps the app.
        val model = K24Model(listOf(turn("open_app", """{"name":"Контакты"}"""), turn("finish", """{"summary":"Открыл «Контакты».","stay_in_app":true}""")))
        val dev = device(screen("com.android.launcher", "Телефон", "Контакты"), contactsList).apply {
            apps = listOf(AppInfo("com.google.android.contacts", "Контакты"))
        }
        assertEquals(AgentEvent.Finished("Открыл «Контакты».", stayInApp = true, status = TaskStatus.COMPLETED), run(model, dev).last())
        assertTrue(model.checks.isEmpty())
    }

    @Test fun partialSaysWhatWasDoneAndWhatFailed() = runTest {
        // The last step did not go through (no such element): PARTIAL without asking, naming the step done before it.
        val model = K24Model(listOf(turn("tap", """{"index":4}"""), turn("tap", """{"index":999}"""), turn("finish", """{"summary":"Контакт **Тест Тестов** создан."}""")))
        val done = run(model, device(contactsList, contactCard)).last() as AgentEvent.Finished
        assertEquals(TaskStatus.PARTIAL, done.status)
        assertTrue(model.checks.isEmpty())
        val ev = RunEvidence().apply {
            action("Нажатие: Создать контакт", ok = true)
            action("Нажатие: Сохранить", ok = false)
        }
        val v = ResultCheck.precheck("Контакт создан.", success = true, ev).verdict!!
        assertEquals(TaskStatus.PARTIAL, v.status)
        assertTrue(v.note, v.note!!.contains("Нажатие: Создать контакт") && v.note!!.contains("Нажатие: Сохранить"))
        assertTrue(done.note, done.note!!.isNotBlank())
    }

    @Test fun textTypedIntoAFieldIsADraftNotAResult() = runTest {
        // The message is still in the input box: "sent" is not confirmed by it.
        val draft = screen("com.google.android.apps.messaging", "5551234", "Привет, ты где?")
            .let { it.copy(roots = it.roots + label("Я дома", 900, editable = true)) }
        val model = K24Model(listOf(turn("tap", """{"index":2}"""), turn("finish", """{"summary":"Ответ «Я дома» отправлен на 5551234."}""")))
        val done = run(model, device(contactsList, draft)).last() as AgentEvent.Finished
        assertEquals(TaskStatus.PARTIAL, done.status)
        assertTrue(done.note, done.note!!.contains("Я дома"))
    }

    @Test fun aSendErrorOnTheScreenIsNotASuccess() = runTest {
        val failed = screen("com.google.android.apps.messaging", "5551234", "Я дома", "Не отправлено. Нажмите, чтобы повторить")
        val model = K24Model(listOf(turn("tap", """{"index":2}"""), turn("finish", """{"summary":"Ответ «Я дома» отправлен на 5551234."}""")))
        val done = run(model, device(contactsList, failed)).last() as AgentEvent.Finished
        assertEquals(TaskStatus.PARTIAL, done.status)
        assertTrue(model.checks.isEmpty())
    }

    @Test fun aFinishThatSaysItCouldNotIsFailed() = runTest {
        val model = K24Model(listOf(turn("tap", """{"index":1}"""), turn("finish", """{"summary":"Не нашёл пункт.","success":false}""")))
        val done = run(model, device(contactsList, contactCard)).last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertTrue(model.checks.isEmpty())
        val reply = TaskReply.text(done.status, done.summary)
        assertTrue(reply, reply.endsWith("Не нашёл пункт.") && reply != done.summary)
    }

    @Test fun anAnswerWithoutActionsOnThePhoneNeedsNoCheck() = runTest {
        val model = K24Model(listOf(text("Столица Франции — Париж.")))
        val events = run(model, device(contactsList), observeFirst = false)
        assertEquals(AgentEvent.Finished("Столица Франции — Париж."), events.last())
        assertEquals(1, model.requests.size)
        assertTrue(events.none { it is AgentEvent.Status })
    }

    @Test fun aToolAnswerThatDoesNotCarryTheClaimIsNotASuccess() {
        // K22 level B (qwen2.5:3b): remember saved a memory, the model said the contact "Тест Тестов" was saved.
        val ev = RunEvidence().apply { tool("remember", "OK: 기억했어요 [1]. 채팅에 취소 버튼과 함께 보여요.", ok = true) }
        val pre = ResultCheck.precheck("Контакт \"Тест Тестов +7 900 123-45-67\" сохранен.", success = true, ev)
        assertTrue(pre.needsModel)
        val v = ResultCheck.afterModel("NOT_CONFIRMED: only a memory was saved", pre, ev)
        assertEquals(TaskStatus.PARTIAL, v.status)
        // A tool that answers with what is claimed confirms it; an answer with no tool at all claims nothing.
        val found = RunEvidence().apply { tool("sms_search", "5551234: Привет, ты где?", ok = true) }
        assertEquals(TaskStatus.COMPLETED, ResultCheck.precheck("Последнее SMS от 5551234: «Привет, ты где?»", true, found).verdict?.status)
        assertEquals(TaskStatus.COMPLETED, ResultCheck.precheck("Столица — «Париж».", true, RunEvidence()).verdict?.status)
    }

    @Test fun theClaimsCheckablePartsAndHowTheyAreFound() {
        assertEquals(
            listOf("Тест Тестов", "Я дома", "+7 900 123-45-67", "5551234"),
            ResultCheck.claimParts("Контакт **Тест Тестов** и «Я дома» (+7 900 123-45-67), ответ на 5551234, 12 шт."),
        )
        assertTrue(ResultCheck.found("+7 900 123-45-67", "Мобильный\n+79001234567"))
        assertFalse(ResultCheck.found("5551234", "555\n1234"))
        assertTrue(ResultCheck.found("Привет, ты где?", "[3] TextView \"привет ты где\""))
        assertTrue(ResultCheck.found("Ёлка", "елка"))
        assertTrue(ResultCheck.confirmed("CONFIRMED: shown"))
        assertTrue(ResultCheck.confirmed("**Да**, видно"))
        for (no in listOf("NOT_CONFIRMED", "No", "Нет", "не видно", "maybe", "")) assertFalse(no, ResultCheck.confirmed(no))
    }
}

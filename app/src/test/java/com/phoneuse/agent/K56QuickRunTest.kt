package com.phoneuse.agent

import com.phoneuse.diagnostics.PhoneInfo
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.CallMarkers
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Answers with [turns] in order (then words) and keeps each request's input. */
private class K56Model(turns: List<ModelTurn>) : ModelClient {
    private val queue = ArrayDeque(turns)
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        inputs += input.toList()
        return queue.removeFirstOrNull() ?: ModelTurn("Ответ модели.", emptyList(), null)
    }
}

/**
 * GOLOS K56 in the loop: the phone's facts and the Settings pages without the model, a compound request whose rest is a
 * quick command (the owner's (а) and (б)), and D10: a broken tool call in the model's words is asked again once with
 * the format, and its service marks never reach the user.
 */
class K56QuickRunTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private var seq = 0
    private fun turn(name: String, args: String = "{}") = ModelTurn(null, listOf(InputItem.FunctionCall("k56-${seq++}", name, args)), null)

    private fun row(text: String, i: Int) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(0, 100 + i * 120, 1080, 200 + i * 120), clickable = true,
    )

    private fun screen(pkg: String, vararg labels: String) = ScreenSnapshot(pkg, 1080, 2400, labels.mapIndexed { i, t -> row(t, i) })

    private val home = screen("com.android.launcher3", "Телефон", "Камера")
    private val settings = screen("com.android.settings", "Сеть и интернет", "Батарея", "О телефоне")
    private val realme = PhoneInfo("realme", "RMX3851", "16", 36, skin = "ColorOS 16.0")
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 7, 14, 5, 30, 0, ZoneId.of("Europe/Sofia"))

    private fun device(apps: List<AppInfo> = listOf(AppInfo("com.android.settings", "Настройки"), AppInfo("org.telegram.messenger", "Telegram"))): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = apps
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("openUri(") || it.startsWith("launchApp(com.android.settings") }) settings else home }
        return dev
    }

    private fun loop(model: ModelClient, dev: FakeDeviceController, phone: PhoneInfo? = realme, quick: Boolean = true) =
        AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue(), checkResults = false, quickCommands = quick, quickClock = { now }, quickPhone = { phone })

    private fun texts(input: List<InputItem>) = input.filterIsInstance<InputItem.UserText>().map { it.text }

    // ---- 1. the phone's facts and the Settings pages ----------------------------------------------------------------

    @Test fun theAndroidVersionIsToldAtOnceWithoutTheModelOrATool() = runTest {
        for (phrase in listOf("Какая версия андроида?", "Сведения о телефоне", "Открой настройки и найди сведения о телефоне", "открой настройки, потом найди версию андроида")) {
            val model = K56Model(emptyList())
            val dev = device()
            val l = loop(model, dev)
            val done = l.run(emptyList(), phrase, observeFirst = false).toList().last() as AgentEvent.Finished
            assertEquals(phrase, TaskStatus.COMPLETED, done.status)
            assertEquals(phrase, "Этот телефон: realme RMX3851, Android 16 (SDK 36), ColorOS 16.0.", done.summary)
            assertEquals(phrase, 0, model.inputs.size)
            assertTrue(phrase, l.quick)
            assertTrue(phrase, dev.calls.none { it.startsWith("launchApp(") || it.startsWith("openUri(") || it.startsWith("tap(") })
        }
    }

    @Test fun withoutThePhonesFactsTheAboutPageIsOpened() = runTest {
        val model = K56Model(emptyList())
        val dev = device()
        val done = loop(model, dev, phone = null).run(emptyList(), "Какая версия андроида?", observeFirst = false).toList().last() as AgentEvent.Finished
        assertTrue(dev.calls.toString(), dev.calls.contains("openUri(android.settings.DEVICE_INFO_SETTINGS)"))
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals("Открыл настройки: О телефоне.", done.summary)
        assertEquals(0, model.inputs.size)
    }

    @Test fun aSettingsPageIsOpenedByItsActionAndNothingIsSwitched() = runTest {
        for ((phrase, action) in listOf(
            "Открой вай-фай" to "android.settings.WIFI_SETTINGS",
            "Открой блютуз" to "android.settings.BLUETOOTH_SETTINGS",
            "Открой сведения о телефоне" to "android.settings.DEVICE_INFO_SETTINGS",
            "Зайди в настройки и найди Bluetooth" to "android.settings.BLUETOOTH_SETTINGS",
            "Открой геолокацию" to "android.settings.LOCATION_SOURCE_SETTINGS",
        )) {
            val model = K56Model(emptyList())
            val dev = device()
            val l = loop(model, dev)
            val events = l.run(emptyList(), phrase, observeFirst = false).toList()
            val done = events.last() as AgentEvent.Finished
            assertTrue(phrase, dev.calls.contains("openUri($action)"))
            assertEquals(phrase, TaskStatus.COMPLETED, done.status)
            assertTrue(phrase, done.summary.startsWith("Открыл настройки: "))
            assertEquals(phrase, 0, model.inputs.size)
            assertTrue(phrase, l.quick)
            // Only opened: no touch on the page.
            assertTrue(phrase, dev.calls.none { it.startsWith("tap(") || it.startsWith("click(") || it.startsWith("launchApp(") })
            assertTrue(phrase, events.any { it is AgentEvent.Acting && it.description.startsWith("⚡") })
        }
    }

    @Test fun aPageThatDidNotComeUpIsNotReportedAsDone() = runTest {
        val dev = device()
        dev.snapshotHook = { home }
        val done = loop(K56Model(emptyList()), dev).run(emptyList(), "Открой вай-фай", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.PARTIAL, done.status)
    }

    /** K93: «включи вайфай» only opens the page and says that the switch is the user's: nothing is tapped, no model. */
    @Test fun switchingOnOpensThePageAndSwitchesNothing() = runTest {
        val model = K56Model(emptyList())
        val dev = device()
        val done = loop(model, dev).run(emptyList(), "Включи вай-фай", observeFirst = false).toList().last() as AgentEvent.Finished
        assertTrue(model.inputs.isEmpty())
        assertTrue(dev.calls.any { it.startsWith("openUri(") && "WIFI_SETTINGS" in it })
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("tap(") })
        assertTrue(done.summary, done.status != TaskStatus.COMPLETED || "Сам не переключаю" in done.summary)
    }

    @Test fun switchingOnStaysWithTheModel() = runTest {
        for (phrase in listOf("Открой настройки и включи режим разработчика")) {
            val model = K56Model(emptyList())
            val dev = device()
            loop(model, dev).run(emptyList(), phrase, observeFirst = false).toList()
            assertTrue(phrase, model.inputs.isNotEmpty())
            assertTrue(phrase, dev.calls.none { it.startsWith("openUri(") })
        }
    }

    // ---- 2. a compound request whose rest is a quick command (D9) ---------------------------------------------------

    @Test fun aNoteToSavedMessagesAfterOpeningTelegramTakesTheSelfRouteNotTheModel() = runTest {
        // Telegram not installed: the SELF route says so honestly; the model is never asked and no chat is touched.
        val model = K56Model(emptyList())
        val dev = device(apps = listOf(AppInfo("com.android.settings", "Настройки")))
        val l = loop(model, dev)
        val done = l.run(emptyList(), "открой телеграм и напиши привет в избранное", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertTrue(done.note, done.note.orEmpty().contains("Ничего не отправлено"))
        assertEquals(0, model.inputs.size)
        assertTrue(l.quick)
        assertTrue(dev.calls.none { it.startsWith("tap(") || it.startsWith("launchApp(") })
    }

    @Test fun theRestOfACompoundRequestThatIsAQuickCommandIsDoneByTheCode() = runTest {
        val model = K56Model(emptyList())
        val dev = device()
        val l = loop(model, dev)
        val done = l.run(emptyList(), "Открой настройки и скажи, который час", observeFirst = false).toList().last() as AgentEvent.Finished
        assertTrue(dev.calls.toString(), dev.calls.any { it.startsWith("launchApp(com.android.settings") })
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals("Сейчас 14:05.", done.summary)
        assertEquals(0, model.inputs.size)
        assertTrue(l.quick)
    }

    // ---- 3. D10: a broken tool call in the words --------------------------------------------------------------------

    private val broken = "<|call>call:tap{index:tap{index:3,x:…78}<tool_call|>"

    @Test fun aBrokenCallIsAskedAgainOnceWithTheFormatAndNeverShown() = runTest {
        val model = K56Model(listOf(ModelTurn(broken, emptyList(), null), turn("finish", """{"summary":"Готово."}""")))
        val dev = device()
        val events = loop(model, dev, quick = false).run(emptyList(), "Найди что-нибудь в настройках", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(2, model.inputs.size)
        val hint = texts(model.inputs[1]).last()
        assertTrue(hint, hint.contains("<|tool_call>call:tap{index:3}<tool_call|>"))
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals("Готово.", done.summary)
        for (e in events) {
            if (e is AgentEvent.Log) assertFalse(e.text, CallMarkers.has(e.text))
        }
        assertTrue(events.any { it == AgentEvent.TextReset })
    }

    @Test fun aBrokenCallTwiceEndsHonestlyAndTheReplyHasNoMarks() = runTest {
        val model = K56Model(listOf(ModelTurn(broken, emptyList(), null), ModelTurn(broken, emptyList(), null)))
        val events = loop(model, device(), quick = false).run(emptyList(), "Найди что-нибудь в настройках", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(2, model.inputs.size)
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals(AgentLoop.BROKEN_CALL_NOTE, done.note)
        val reply = TaskReply.text(done.status, done.summary, done.note)
        assertFalse(reply, CallMarkers.has(reply))
        assertTrue(reply, reply.contains("сломанную команду"))
    }

    @Test fun wordsAroundABrokenCallReachTheUserWithoutTheMarks() = runTest {
        val model = K56Model(listOf(ModelTurn("Готово. $broken", emptyList(), null), ModelTurn("Готово. $broken", emptyList(), null)))
        val done = loop(model, device(), quick = false).run(emptyList(), "Найди что-нибудь в настройках", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals("Готово.", done.summary)
        // The phone's reply as it was: «Помощник сообщил: <|call>…» never again.
        val reply = TaskReply.text(TaskStatus.PARTIAL, "Помощник: $broken", null)
        assertFalse(reply, CallMarkers.has(reply))
    }
}

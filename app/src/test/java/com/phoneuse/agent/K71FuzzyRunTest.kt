package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Counts the model's calls and finishes at once. */
private class K71Model : ModelClient {
    var calls = 0

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        return ModelTurn("", listOf(InputItem.FunctionCall("end$calls", "finish", """{"summary":"готово"}""")), null)
    }
}

/**
 * GOLOS K71 in the runner: a live phrase the exact rules miss is done by the same quick ways without the model; a
 * phrase it is not sure of asks «да / нет» first; two requests in one, a send and a bank stay as they were.
 */
class K71FuzzyRunTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        FuzzyAsk.clear()
    }

    @After fun restore() {
        Lang.choose(null)
        FuzzyAsk.clear()
    }

    private val yt = "com.google.android.youtube"

    private fun node(text: String?, top: Int, i: Int, desc: String? = null, hint: String? = null, editable: Boolean = false, cls: String = "android.widget.TextView", id: String? = null, left: Int = 0) =
        UiNode(windowId = 0, path = listOf(i), className = cls, text = text, contentDescription = desc, hint = hint, viewId = id, bounds = Bounds(left, top, 1080, top + 120), clickable = true, editable = editable)

    private fun screen(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(pkg, 1080, 2400, nodes.toList())

    private val home = screen("com.android.launcher3", node("YouTube", 400, 0))

    /** YouTube: home → main → search field → typed → results, by what was done so far (as K59's). */
    private fun youtube(): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(yt, "YouTube"), AppInfo("com.instagram.android", "Instagram"), AppInfo("ru.sberbankmobile", "СберБанк"))
        dev.snapshotHook = {
            val typed = dev.calls.lastOrNull { it.startsWith("setText(") }?.removePrefix("setText(")?.removeSuffix(")")
            val launched = dev.calls.lastOrNull { it.startsWith("launchApp(") }
            when {
                launched == null -> home
                "instagram" in launched -> screen("com.instagram.android", node("Instagram", 80, 0), node("Лента", 2200, 1))
                dev.calls.none { it.startsWith("tap(") } -> screen(yt, node(null, 80, 0, desc = "Поиск", cls = "android.widget.ImageButton", id = "$yt:id/menu_item_1", left = 900), node("Главная", 2200, 1))
                typed == null -> screen(yt, node("", 80, 0, hint = "Поиск на YouTube", editable = true, cls = "android.widget.EditText", id = "$yt:id/search_edit_text"))
                "imeEnter()" !in dev.calls -> screen(yt, node(typed, 80, 0, hint = "Поиск на YouTube", editable = true, cls = "android.widget.EditText", id = "$yt:id/search_edit_text"))
                else -> screen(yt, node(typed, 80, 0), node("$typed — лучшие видео", 400, 1))
            }
        }
        return dev
    }

    private fun loop(dev: FakeDeviceController, model: ModelClient, gate: FakeUserGate = FakeUserGate()) =
        AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false, quickCommands = true, skills = SkillBook())

    private suspend fun say(dev: FakeDeviceController, model: K71Model, text: String): AgentEvent.Finished =
        loop(dev, model).run(emptyList(), text, observeFirst = false).toList().last() as AgentEvent.Finished

    @Test fun aSearchSaidAnotherWayIsDoneByTheSkillWithoutTheModel() = runTest {
        val dev = youtube()
        val model = K71Model()
        val done = say(dev, model, "Эй голос, найди пожалуйста кофе в ю тубе")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals(0, model.calls)
        assertTrue(dev.calls.toString(), dev.calls.any { it.startsWith("launchApp(") && yt in it })
        assertTrue(dev.calls.toString(), "setText(кофе)" in dev.calls)
    }

    @Test fun aSlipInAnAppNameOpensItWithoutTheModel() = runTest {
        val dev = youtube()
        val model = K71Model()
        // The exact rule reads «открой инстограм» but finds no such app; the fuzzy layer knows the slip.
        val done = say(dev, model, "открой инстограм")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals(0, model.calls)
        assertTrue(dev.calls.toString(), dev.calls.any { it.startsWith("launchApp(") && "instagram" in it })
    }

    @Test fun anUnsureGuessAsksAndOnlyAYesDoesIt() = runTest {
        val dev = youtube()
        val model = K71Model()
        val asked = say(dev, model, "включи ютуб")
        assertEquals("Открыть «YouTube»? Да или нет.", asked.summary)
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("launchApp(") })
        val no = say(dev, model, "нет")
        assertEquals("Хорошо, не делаю.", no.summary)
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("launchApp(") })
        say(dev, model, "включи ютуб")
        val yes = say(dev, model, "да")
        assertEquals(yes.toString(), TaskStatus.COMPLETED, yes.status)
        assertTrue(dev.calls.toString(), dev.calls.any { it.startsWith("launchApp(") && yt in it })
        assertEquals(0, model.calls)
        // Without a question waiting, «да» is the model's as before.
        say(dev, model, "да")
        assertEquals(1, model.calls)
    }

    @Test fun twoRequestsASendAndABankStayAsTheyWere() = runTest {
        for (p in listOf("открой инстограм и найди платье", "напиши маме привет", "найди в сбере перевод", "открой сбербанк")) {
            val dev = youtube()
            val model = K71Model()
            say(dev, model, p)
            assertEquals(p, 1, model.calls)
            assertTrue("$p: ${dev.calls}", dev.calls.none { it.startsWith("launchApp(") && ("sber" in it || "instagram" in it) })
        }
    }
}

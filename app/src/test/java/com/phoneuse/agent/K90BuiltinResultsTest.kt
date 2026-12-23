package com.phoneuse.agent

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

/** GOLOS K90 (E1, emulator scenario 8a): a built-in skill never says it opened or found what is not on the screen. */
class K90BuiltinResultsTest {
    /** Ends every task as not done, as the model does in 8a. */
    private class GivesUp : ModelClient {
        var calls = 0
        val inputs = ArrayList<List<InputItem>>()
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            calls++
            inputs += input.toList()
            return ModelTurn("", listOf(InputItem.FunctionCall("e$calls", "finish", """{"summary":"Не нашёл пункт","success":false}""")), null)
        }
    }

    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun restore() = Lang.choose(null)

    private val st = "com.android.settings"
    private val wa = "com.whatsapp"
    private val yt = "com.google.android.youtube"
    private var path = 0
    private var inRow = false

    /** A list's row: its title and its second line are elements inside it. */
    private fun row(title: String, line: String, top: Int): UiNode {
        inRow = true
        val inside = listOf(node(title, top), node(line, top))
        inRow = false
        return node(null, top, children = inside)
    }

    private fun node(text: String?, top: Int, desc: String? = null, hint: String? = null, editable: Boolean = false, id: String? = null, left: Int = 0, children: List<UiNode> = emptyList()) = UiNode(
        windowId = 0, path = listOf(path++), className = if (editable) "android.widget.EditText" else "android.widget.TextView", text = text,
        contentDescription = desc, hint = hint, viewId = id, bounds = Bounds(left, top, 1080, top + 120), clickable = children.isNotEmpty() || !inRow, editable = editable,
        children = children,
    )

    private fun screen(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(pkg, 1080, 2400, nodes.toList())
    private val home = screen("com.android.launcher3", node("Настройки", 400))

    /** An app with a search: its first screen, the typed search with [found] under it, and what a touch on a result opens. */
    private fun phone(pkg: String, label: String, hint: String, found: List<UiNode>, opens: ScreenSnapshot? = null): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(pkg, label))
        dev.snapshotHook = {
            val typed = dev.calls.firstOrNull { it.startsWith("setText(") }?.removePrefix("setText(")?.removeSuffix(")")
            val taps = dev.calls.count { it.startsWith("tap(") }
            val field = node(typed.orEmpty(), 80, hint = hint, editable = true, id = "$pkg:id/search_src_text")
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps == 0 -> screen(pkg, node(null, 80, desc = "Поиск", left = 900), node("Главная", 600))
                typed == null -> screen(pkg, field)
                taps == 1 || opens == null -> screen(pkg, field, *found.toTypedArray())
                else -> opens
            }
        }
        return dev
    }

    private suspend fun say(dev: FakeDeviceController, text: String, model: ModelClient = GivesUp(), noModel: (suspend () -> String)? = { "НЕТ МОДЕЛИ" }): AgentEvent.Finished =
        AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue(), checkResults = false, quickCommands = true, skills = SkillBook(), noModel = noModel)
            .run(emptyList(), text, observeFirst = false).toList().last() as AgentEvent.Finished

    private val missing = "Найди в настройках Несуществующий раздел"
    private fun settings(vararg found: UiNode, opens: ScreenSnapshot? = null) = phone(st, "Настройки", "Поиск настроек", found.toList(), opens)

    @Test fun e1AMessageThatNothingWasFoundIsNotTheSection() = runTest {
        for (said in listOf("Нет результатов по запросу «Несуществующий раздел»", "По запросу «Несуществующий раздел» ничего не найдено", "No results for Несуществующий раздел")) {
            val dev = settings(node(said, 400), opens = screen(st, node("Настройки", 100), node("Несуществующий раздел?", 500)))
            val done = say(dev, missing)
            assertEquals("$said: $done", TaskStatus.FAILED, done.status)
            assertEquals("only the search was touched", 1, dev.calls.count { it.startsWith("tap(") })
        }
    }

    @Test fun e1ARowOfTheSearchHistoryOpensNothing() = runTest {
        val done = say(settings(node("Несуществующий раздел", 400)), missing)
        assertEquals(done.toString(), TaskStatus.FAILED, done.status)
        assertTrue(done.note, "открылся не «Несуществующий раздел»" in done.note.orEmpty())
        val other = say(settings(node("Несуществующий раздел", 400), opens = screen(st, node("Экран", 100), node("Яркость", 400))), missing)
        assertEquals(other.toString(), TaskStatus.FAILED, other.status)
    }

    @Test fun e1WithAModelTheTaskGoesToItAndEndsNotDone() = runTest {
        val model = GivesUp()
        val done = say(settings(node("Нет результатов по запросу «Несуществующий раздел»", 400)), "Открой в настройках пункт «Несуществующий раздел»", model, noModel = null)
        assertEquals(1, model.calls)
        assertEquals(done.toString(), TaskStatus.FAILED, done.status)
        assertTrue(model.inputs.single().any { it is InputItem.UserText && "did not open it" in it.text })
    }

    @Test fun aSectionOnAnotherPageIsOpened() = runTest {
        val done = say(settings(node("Размер шрифта", 400), opens = screen(st, node("Экран", 100), node("Размер шрифта", 700))), "Найди в настройках Размер шрифта")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
    }

    @Test fun aChatThatOnlyMentionsTheNameIsNotHis() = runTest {
        val group = screen(wa, node("Работа", 100), node("Иван приедет завтра", 1200), node("", 2200, hint = "Сообщение", editable = true, id = "$wa:id/entry"))
        for (found in listOf(node("Работа: Иван приедет завтра", 400), row("Работа", "Иван приедет завтра", 400))) {
            val done = say(phone(wa, "WhatsApp", "Поиск", listOf(found), group), "Открой чат с Иваном в ватсапе")
            assertEquals(done.toString(), TaskStatus.FAILED, done.status)
        }
    }

    @Test fun aSearchWithoutResultsIsNotFound() = runTest {
        val nothing = say(phone(yt, "YouTube", "Поиск", listOf(node("Ничего не найдено", 700))), "Найди в ютубе котиков")
        assertEquals(nothing.toString(), TaskStatus.FAILED, nothing.status)
        assertTrue(nothing.note, "ничего не нашлось" in nothing.note.orEmpty())
        val empty = say(phone(yt, "YouTube", "Поиск", emptyList()), "Найди в ютубе котиков")
        assertEquals(empty.toString(), TaskStatus.FAILED, empty.status)
    }

    @Test fun musicThatPlayedBeforeIsNotTheVideo() = runTest {
        // The touch on the video changes nothing, and something else is playing.
        val dev = phone(yt, "YouTube", "Поиск", listOf(node(null, 400, desc = "Котики – 10 минут – воспроизвести видео")))
        dev.playing = true
        val done = say(dev, "Найди в ютубе котиков и включи")
        assertEquals(done.toString(), TaskStatus.FAILED, done.status)
    }

    @Test fun aMapOrABrowserThatDidNotComeUpIsNotOpened() = runTest {
        for (phrase in listOf("Найди ближайшую аптеку", "Найди в гугле погода в Софии")) {
            val done = say(FakeDeviceController(listOf(home)), phrase)
            assertEquals(done.toString(), TaskStatus.PARTIAL, done.status)
        }
        val dev = FakeDeviceController(listOf(home))
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("openUri(") }) screen("com.google.android.apps.maps", node("Ничего не найдено", 500)) else home }
        val nothing = say(dev, "Найди ближайшую аптеку")
        assertEquals(nothing.toString(), TaskStatus.FAILED, nothing.status)
    }
}

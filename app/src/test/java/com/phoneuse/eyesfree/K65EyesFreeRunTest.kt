package com.phoneuse.eyesfree

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.AgentLoop
import com.phoneuse.agent.AppInfo
import com.phoneuse.agent.FakeDeviceController
import com.phoneuse.agent.FakeUserGate
import com.phoneuse.agent.SteeringQueue
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.ScreenSnapshot
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Counts the model's calls; answers with words. */
private class K65Model : ModelClient {
    var calls = 0

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        return ModelTurn("Ответ модели.", emptyList(), null)
    }
}

/**
 * GOLOS K65 in the loop: the screen commands are done by the code through the run's executor, without the model:
 * the description, «открой третий» counted in the list said last, «нажми X» (found, not found, a send button that asks,
 * a banking app refused), «прочитай всё» / «читай дальше», «листай вниз», «назад», «домой», «что на фото».
 */
class K65EyesFreeRunTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        EyesFreeMemory.reset()
    }

    @After fun restore() {
        Lang.choose(null)
        EyesFreeMemory.reset()
    }

    private val apps = listOf(
        AppInfo("org.telegram.messenger", "Telegram"), AppInfo("com.android.settings", "Настройки"),
        AppInfo("com.example.gallery", "Галерея"), AppInfo("ru.sberbankmobile", "СберБанк"),
    )

    private fun device(vararg screens: ScreenSnapshot) = FakeDeviceController(screens.toList()).also { it.apps = apps }

    private suspend fun run(
        dev: FakeDeviceController,
        message: String,
        gate: FakeUserGate = FakeUserGate(),
        options: EyesFreeOptions? = EyesFreeOptions(),
        quick: Boolean = true,
        model: K65Model = K65Model(),
    ): AgentEvent.Finished {
        val loop = AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false, quickCommands = quick, eyesFree = options)
        val events = loop.run(emptyList(), message, observeFirst = false).toList()
        val end = events.filterIsInstance<AgentEvent.Finished>().single()
        if (options != null && quick && end.summary != "Ответ модели.") {
            assertEquals("no model call for «$message»", 0, model.calls)
            assertTrue(loop.eyesFreeDone)
        }
        return end
    }

    private fun taps(dev: FakeDeviceController) = dev.calls.filter { it.startsWith("tap(") || it.startsWith("click(") }

    @Test fun describeWithoutTheModel() = runTest {
        val dev = device(K65Screens.telegram)
        val end = run(dev, "Что на экране?")
        assertEquals(TaskStatus.COMPLETED, end.status)
        assertTrue(end.summary, end.summary.startsWith("Telegram, Все чаты. Список: 1. Мама, новых: 2;"))
        assertTrue(taps(dev).isEmpty())
    }

    @Test fun openTheThirdCountsInTheListSaidLast() = runTest {
        val dev = device(K65Screens.telegram)
        run(dev, "что на экране")
        // «открой третий»: Вася, the third chat of the list just said (not the third element of the screen).
        dev.snapshotHook = { s -> if (dev.calls.any { it.startsWith("tap(") }) K65Screens.telegramChat else s }
        val end = run(dev, "открой третий")
        assertEquals(TaskStatus.COMPLETED, end.status)
        assertEquals(listOf("tap(540,790)"), taps(dev))
        assertEquals("Нажал «Вася, новых: 5». Сейчас на экране: Telegram, Работа.", end.summary)
    }

    @Test fun openNthWithoutAListAsksForOneFirst() = runTest {
        val dev = device(K65Screens.telegram)
        val end = run(dev, "открой второй")
        assertEquals(TaskStatus.FAILED, end.status)
        assertEquals("Сначала скажите «что на экране» или «прочитай всё»: тогда я пронумерую пункты.", end.note)
        assertTrue(taps(dev).isEmpty())
        // A number past the list.
        run(dev, "что на экране")
        val past = run(dev, "открой десятый")
        assertEquals("В последнем списке нет пункта 10.", past.note)
    }

    @Test fun pressNotFoundSaysWhatThereIs() = runTest {
        val dev = device(K65Screens.telegram)
        val end = run(dev, "нажми профиль")
        assertEquals(TaskStatus.FAILED, end.status)
        assertEquals("Не нашёл «профиль». Есть: Меню, Поиск, Личные, Новое сообщение, Мама, новых: 2.", end.note)
        assertTrue(taps(dev).isEmpty())
    }

    @Test fun pressFoundTapsThroughTheExecutor() = runTest {
        val dev = device(K65Screens.telegram)
        val end = run(dev, "нажми поиск")
        assertEquals(TaskStatus.COMPLETED, end.status)
        assertEquals(listOf("tap(1010,150)"), taps(dev))
        assertTrue(end.summary, end.summary.startsWith("Нажал «Поиск». Сейчас на экране: Telegram"))
    }

    @Test fun aSendButtonStillAsksAndADeclineIsHonest() = runTest {
        val dev = device(K65Screens.telegramChat)
        val gate = FakeUserGate().apply { confirmResult = false }
        val end = run(dev, "нажми отправить", gate)
        assertEquals(1, gate.confirms.size)
        assertTrue(taps(dev).isEmpty())
        assertEquals(TaskStatus.FAILED, end.status)
        assertEquals("Нажатие «Отправить»: вы не подтвердили, ничего не сделано.", end.note)
    }

    @Test fun aBankingAppIsNeitherReadNorPressed() = runTest {
        val dev = device(K65Screens.bank)
        val look = run(dev, "что на экране")
        assertTrue(look.summary, look.summary.contains("банковское или платёжное приложение"))
        assertFalse(look.summary.contains("Перевести"))
        val press = run(dev, "нажми перевести")
        assertEquals(TaskStatus.FAILED, press.status)
        assertTrue(taps(dev).isEmpty())
    }

    @Test fun readAllInPortionsThenFurther() = runTest {
        val dev = device(K65Screens.telegram)
        val first = run(dev, "прочитай всё")
        assertTrue(first.summary, first.summary.startsWith("Telegram, Все чаты. 1. Меню, кнопка. 2. Telegram. 3. Поиск, кнопка. 4. Все чаты, кнопка. 5. Личные, кнопка."))
        assertTrue(first.summary.endsWith("Скажите «дальше», чтобы слушать ещё."))
        val next = run(dev, "читай дальше")
        assertTrue(next.summary, next.summary.startsWith("6. Мама, новых: 2. 7. Работа."))
        assertFalse(next.summary.contains("1. Меню"))
        // While reading, a bare «дальше» goes on too.
        val bare = run(dev, "дальше")
        assertTrue(bare.summary, bare.summary.startsWith("11. "))
        // «открой 7» counts in what was read: Работа.
        dev.snapshotHook = { s -> if (dev.calls.any { it.startsWith("tap(") }) K65Screens.telegramChat else s }
        val open = run(dev, "открой седьмой")
        assertEquals(listOf("tap(540,610)"), taps(dev))
        assertTrue(open.summary, open.summary.startsWith("Нажал «Работа»."))
    }

    @Test fun scrollSaysWhatCameIntoView() = runTest {
        val dev = device(K65Screens.telegram)
        dev.snapshotHook = { s -> if (dev.calls.any { it.startsWith("scroll(") }) K65Screens.telegramScrolled else s }
        val end = run(dev, "листай вниз")
        assertEquals(TaskStatus.COMPLETED, end.status)
        assertTrue(dev.calls.contains("scroll(node,down)"))
        assertEquals("Появилось: 5. Соседи; 6. Клуб.", end.summary)
        // The numbers are the new list's: «открой пятый» is Соседи.
        dev.snapshotHook = { K65Screens.telegramScrolled }
        run(dev, "открой пятый")
        assertEquals(listOf("tap(540,1150)"), taps(dev))
    }

    @Test fun backAndHomeArePressedAndSayWhere() = runTest {
        val dev = device(K65Screens.telegramChat)
        dev.snapshotHook = { s -> if (dev.calls.any { it.startsWith("globalAction(") }) K65Screens.telegram else s }
        val back = run(dev, "назад")
        assertTrue(dev.calls.contains("globalAction(BACK)"))
        assertEquals("Сейчас на экране: Telegram, Все чаты.", back.summary)
        val home = run(dev, "домой")
        assertTrue(dev.calls.contains("globalAction(HOME)"))
        assertEquals(TaskStatus.COMPLETED, home.status)
    }

    @Test fun withoutTheScreenModeABriefLookFollowsAnAction() = runTest {
        val dev = device(K65Screens.telegramChat)
        dev.snapshotHook = { s -> if (dev.calls.any { it.startsWith("globalAction(") }) K65Screens.telegram else s }
        val back = run(dev, "назад", options = EyesFreeOptions(mode = true))
        assertEquals("Сейчас на экране: Telegram, Все чаты. Первое: Мама, новых: 2; Работа.", back.summary)
        // …and «открой второй» right after counts in that look.
        dev.snapshotHook = { K65Screens.telegram }
        run(dev, "открой второй", options = EyesFreeOptions(mode = true))
        assertTrue(taps(dev).contains("tap(540,610)"))
    }

    @Test fun photoWithoutVisionSaysTheCaptionAndTheWayToMore() = runTest {
        val dev = device(K65Screens.photo)
        val end = run(dev, "что на фото")
        assertEquals(
            "Подпись картинки: «Закат над морем». Без нейросети подробно описать фото я не могу; это умеют «Мой компьютер» или облако, если разрешите в настройках.",
            end.summary,
        )
        // A model that sees takes it, as before (nothing is read by the code).
        val model = K65Model()
        val seen = run(device(K65Screens.photo), "что на фото", options = EyesFreeOptions(vision = true), model = model)
        assertEquals("Ответ модели.", seen.summary)
        assertEquals(1, model.calls)
    }

    @Test fun theExecutorKeepsTheLastScreenForTheWhereLine() = runTest {
        // K65 item 3: the runner says «где я сейчас» from the last screen any tool of the run returned.
        val executor = ToolExecutor(device(K65Screens.settings), FakeUserGate())
        assertEquals(null, executor.lastScreen)
        executor.execute(InputItem.FunctionCall("c1", "get_screen", "{}"), null)
        val last = executor.lastScreen!!
        assertEquals("com.android.settings", last.packageName)
        assertEquals("Сейчас на экране: Настройки.", ScreenDescriber.nowLine(ScreenDescriber.read(last, "Настройки")))
    }

    @Test fun aBareFurtherWithoutAReadingIsTheModels() = runTest {
        // «ещё» in a conversation («расскажи анекдот» — «ещё») is not a screen command.
        val model = K65Model()
        val end = run(device(K65Screens.telegram), "ещё", model = model)
        assertEquals("Ответ модели.", end.summary)
        assertEquals(1, model.calls)
    }

    @Test fun offWithoutQuickCommandsOrOptions() = runTest {
        val model = K65Model()
        val end = run(device(K65Screens.telegram), "что на экране", quick = false, model = model)
        assertEquals("Ответ модели.", end.summary)
        val model2 = K65Model()
        run(device(K65Screens.telegram), "что на экране", options = null, model = model2)
        assertEquals(1, model2.calls)
    }
}

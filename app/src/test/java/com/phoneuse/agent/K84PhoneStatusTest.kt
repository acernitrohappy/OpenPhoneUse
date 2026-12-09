package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyIntent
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class K84Model : ModelClient {
    val inputs = mutableListOf<List<InputItem>>()

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        inputs += input.toList()
        return ModelTurn("Ответ модели.", emptyList(), null)
    }
}

/**
 * GOLOS K84 (D1, the owner's phone 09.12): «открой настройки и найди сколько свободной памяти» took the computer's model 24
 * steps (~90 s) of scrolling Settings and found nothing; the phone's model answered wrong too. Storage, battery and RAM
 * are told from the system at once, in human units, without the screen or the model.
 */
class K84PhoneStatusTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private val storage = QuickIntent.PhoneStatus(StatusFact.STORAGE)
    private val battery = QuickIntent.PhoneStatus(StatusFact.BATTERY)
    private val ram = QuickIntent.PhoneStatus(StatusFact.RAM)

    @Test fun thePhrasesOfTheLevels() {
        val cases = mapOf(
            "Сколько свободной памяти?" to storage,
            "сколько памяти" to storage,
            "Сколько места осталось на телефоне" to storage,
            "сколько у меня свободного места" to storage,
            "свободная память" to storage,
            "Покажи сколько свободно памяти" to storage,
            "сколько процентов памяти свободно" to storage,
            "how much storage is left" to storage,
            "Сколько заряда?" to battery,
            "какой заряд батареи" to battery,
            "уровень заряда" to battery,
            "заряд батареи" to battery,
            "сколько процентов зарядки" to battery,
            "процент зарядки" to battery,
            "Телефон заряжается?" to battery,
            "сколько осталось батареи" to battery,
            "battery level" to battery,
            "how much battery" to battery,
            "сколько оперативки" to ram,
            "сколько свободной оперативной памяти" to ram,
            "Сколько ОЗУ" to ram,
            "how much ram is free" to ram,
        )
        for ((phrase, want) in cases) assertEquals(phrase, want, QuickIntent.parse(phrase))
        // «какой у меня телефон» stays the phone's facts (K56).
        assertEquals(QuickIntent.AboutPhone, QuickIntent.parse("какой у меня телефон"))
        // Not a question about a level: the other rules and the model, as before.
        for (phrase in listOf(
            "сколько памяти занимает телеграм", "очисти память", "память", "батарея", "проценты", "сколько процентов по вкладу",
            "открой настройки батареи", "сколько памяти и заряда", "не заряжается", "сколько времени",
        )) {
            assertFalse(phrase, QuickIntent.parse(phrase) is QuickIntent.PhoneStatus)
        }
        assertEquals(QuickIntent.SettingsPage(QuickSettings.BATTERY), QuickIntent.parse("открой настройки батареи"))
        assertEquals(QuickIntent.Time, QuickIntent.parse("сколько времени"))
    }

    @Test fun insideSettingsTheFactIsToldAndSettingsAreNotNeeded() {
        for (phrase in listOf(
            "открой настройки и найди сколько свободной памяти", "Открой настройки и найди, сколько памяти",
            "зайди в настройки и посмотри сколько места", "в настройках найди сколько свободной памяти",
        )) {
            assertEquals(phrase, QuickIntent.PhoneStatus(StatusFact.STORAGE, viaSettings = true), QuickIntent.parse(phrase))
        }
        assertEquals(QuickIntent.PhoneStatus(StatusFact.BATTERY, viaSettings = true), QuickIntent.parse("открой настройки и узнай какой заряд"))
        // «найди память» in Settings is still the Storage page (K56).
        assertEquals(QuickIntent.SettingsPage(QuickSettings.STORAGE), QuickIntent.parse("открой настройки и найди память"))
    }

    @Test fun theAnswerInHumanUnits() {
        val l = DeviceLevels(41_300_000_000, 256_000_000_000, 78, true, 3_400_000_000, 8_000_000_000)
        assertEquals("Свободно 41 ГБ из 256 ГБ.", QuickFacts.statusText(StatusFact.STORAGE, l))
        assertEquals("Заряд 78%, заряжается.", QuickFacts.statusText(StatusFact.BATTERY, l))
        assertEquals("Заряд 78%, не заряжается.", QuickFacts.statusText(StatusFact.BATTERY, l.copy(charging = false)))
        assertEquals("Заряд 5%.", QuickFacts.statusText(StatusFact.BATTERY, l.copy(batteryPercent = 5, charging = null)))
        // 3.4e9 bytes are 3.2 GiB; 8e9 bytes (7.45 GiB) is an 8 GB phone.
        assertEquals("Оперативная память: свободно 3,2 ГБ из 8 ГБ.", QuickFacts.statusText(StatusFact.RAM, l))
        assertEquals("Свободно 3,5 ГБ из 64 ГБ.", QuickFacts.statusText(StatusFact.STORAGE, l.copy(storageFreeBytes = 3_490_000_000, storageTotalBytes = 64_000_000_000)))
        assertEquals("Свободно 0,1 ГБ.", QuickFacts.statusText(StatusFact.STORAGE, DeviceLevels(storageFreeBytes = 20_000_000)))
        assertEquals(
            "Свободно 41 ГБ из 256 ГБ. Настройки не открывал: это видно и без них.",
            QuickFacts.statusText(StatusFact.STORAGE, l, viaSettings = true),
        )
        assertNull(QuickFacts.statusText(StatusFact.BATTERY, DeviceLevels()))
        Lang.choose(AppLanguage.ENGLISH)
        assertEquals("Free: 3.5 GB of 64 GB.", QuickFacts.statusText(StatusFact.STORAGE, l.copy(storageFreeBytes = 3_490_000_000, storageTotalBytes = 64_000_000_000)))
    }

    @Test fun theFuzzyLayerHearsTheSlips() {
        val g = FuzzyIntent.understand("сколько свабодной памяти")
        assertNotNull(g)
        assertEquals(FuzzyIntent.Kind.STORAGE_LEVEL, g!!.kind)
        assertEquals("сколько свободной памяти", g.phrase)
        assertEquals(storage, QuickIntent.parse(g.phrase))
        val b = FuzzyIntent.understand("сколко зарядки")
        assertEquals(FuzzyIntent.Kind.BATTERY_LEVEL, b?.kind)
        assertEquals(FuzzyIntent.Kind.RAM_LEVEL, FuzzyIntent.understand("сколко оперативной памяти")?.kind)
        // Harmless: a medium guess asks first, it never changes anything.
        assertEquals(FuzzyIntent.Level.MEDIUM, b!!.level)
        assertNotNull(b.question)
        // The exact rules' own phrase is theirs.
        assertNull(FuzzyIntent.understand("сколько свободной памяти"))
    }

    // ---- in the loop ------------------------------------------------------------------------------------------------

    private fun row(text: String, i: Int) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(0, 100 + i * 120, 1080, 200 + i * 120), clickable = true,
    )

    private val home = ScreenSnapshot("com.android.launcher3", 1080, 2400, listOf(row("Телефон", 0)))
    private val settings = ScreenSnapshot("com.android.settings", 1080, 2400, listOf(row("Память", 0), row("Батарея", 1)))

    private fun device(): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo("com.android.settings", "Настройки"))
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("openUri(") || it.startsWith("launchApp(") }) settings else home }
        return dev
    }

    private fun loop(model: ModelClient, dev: FakeDeviceController, levels: DeviceLevels?) =
        AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue(), checkResults = false, quickCommands = true, quickLevels = { levels })

    @Test fun theOwnersPhraseIsAnsweredAtOnceWithoutSettingsOrTheModel() = runTest {
        val model = K84Model()
        val dev = device()
        val l = loop(model, dev, DeviceLevels(41_000_000_000, 256_000_000_000, 78, true, 3_400_000_000, 8_000_000_000))
        val done = l.run(emptyList(), "открой настройки и найди сколько свободной памяти", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals("Свободно 41 ГБ из 256 ГБ. Настройки не открывал: это видно и без них.", done.summary)
        assertEquals(0, model.inputs.size)
        assertTrue(l.quick)
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("launchApp(") || it.startsWith("openUri(") || it.startsWith("tap(") || it.startsWith("swipe(") })
        for ((phrase, want) in listOf("сколько заряда" to "Заряд 78%, заряжается.", "сколько оперативки" to "Оперативная память: свободно 3,2 ГБ из 8 ГБ.")) {
            val m = K84Model()
            val d = loop(m, device(), DeviceLevels(41_000_000_000, 256_000_000_000, 78, true, 3_400_000_000, 8_000_000_000))
                .run(emptyList(), phrase, observeFirst = false).toList().last() as AgentEvent.Finished
            assertEquals(phrase, want, d.summary)
            assertEquals(phrase, 0, m.inputs.size)
        }
    }

    @Test fun withoutTheLevelsTheStoragePageIsOpenedAndRamGoesToTheModel() = runTest {
        val dev = device()
        val model = K84Model()
        val done = loop(model, dev, null).run(emptyList(), "сколько свободной памяти", observeFirst = false).toList().last() as AgentEvent.Finished
        assertTrue(dev.calls.toString(), dev.calls.contains("openUri(android.settings.INTERNAL_STORAGE_SETTINGS)"))
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals(0, model.inputs.size)
        val m2 = K84Model()
        loop(m2, device(), null).run(emptyList(), "сколько оперативки", observeFirst = false).toList()
        assertTrue(m2.inputs.isNotEmpty())
    }
}

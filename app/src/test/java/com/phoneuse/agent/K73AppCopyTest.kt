package com.phoneuse.agent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import com.phoneuse.voice.headset.LockedHandsFree
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K73: two copies of one app (ColorOS app clones: the same package in another profile) and the two WhatsApps.
 * Which copy a phrase names, when GOLOS asks and how the answer is read, that a bank's copy is refused as the bank is,
 * and runs of the quick «открой …» through the executor.
 */
class K73AppCopyTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        LockedHandsFree.end()
    }

    // ---- the words ----------------------------------------------------------------------------------------------------

    @Test fun `copy words are taken out of the app's name`() {
        assertEquals(AppCopy.Named("инстаграм", AppCopy.Want.COPY), AppCopy.parse("второй инстаграм"))
        assertEquals(AppCopy.Named("инстаграм", AppCopy.Want.COPY), AppCopy.parse("инстаграм копию"))
        assertEquals(AppCopy.Named("инстаграм", AppCopy.Want.COPY), AppCopy.parse("клон инстаграм"))
        assertEquals(AppCopy.Named("instagram", AppCopy.Want.MAIN), AppCopy.parse("основной Instagram"))
        assertEquals(AppCopy.Named("инстаграм", AppCopy.Want.ANY), AppCopy.parse("инстаграм"))
        // Only copy words, or both kinds: nothing is taken out.
        assertEquals(AppCopy.Want.ANY, AppCopy.parse("копия").want)
        assertEquals(AppCopy.Want.ANY, AppCopy.parse("первый второй").want)
    }

    @Test fun `the answer to the question`() {
        for (a in listOf("основной", "Первый", "обычный", "Основной")) assertEquals(a, AppCopy.Want.MAIN, AppCopy.answer(a))
        for (a in listOf("копию", "второй", "клон", "двойник", "Копию")) assertEquals(a, AppCopy.Want.COPY, AppCopy.answer(a))
        assertNull(AppCopy.answer("не знаю"))
        assertEquals("Какой Instagram: основной или копию?", AppCopy.question("Instagram"))
        assertEquals(listOf("Основной", "Копию"), AppCopy.options)
        // The buttons themselves are read back.
        assertEquals(listOf(AppCopy.Want.MAIN, AppCopy.Want.COPY), AppCopy.options.map { AppCopy.answer(it) })
    }

    @Test fun `which copy - two asks, a named one opens, one copy never asks, the task's choice is kept`() {
        val two = listOf(AppCopy.MAIN, 1)
        assertEquals(AppCopy.Choice.Ask, AppCopy.choose(two, AppCopy.Want.ANY, null))
        assertEquals(AppCopy.Choice.Open(1), AppCopy.choose(two, AppCopy.Want.COPY, null))
        assertEquals(AppCopy.Choice.Open(AppCopy.MAIN), AppCopy.choose(two, AppCopy.Want.MAIN, null))
        assertEquals(AppCopy.Choice.Open(AppCopy.MAIN), AppCopy.choose(listOf(AppCopy.MAIN), AppCopy.Want.ANY, null))
        assertEquals(AppCopy.Choice.Open(1), AppCopy.choose(two, AppCopy.Want.ANY, remembered = 1))
        // A copy asked for that is not there: the phone's own.
        assertEquals(AppCopy.Choice.Open(AppCopy.MAIN), AppCopy.choose(listOf(AppCopy.MAIN), AppCopy.Want.COPY, null))
        // The model's open_app: its number, its words, the task's choice.
        assertEquals(1, AppCopy.forCall(1, AppCopy.Want.ANY, null))
        assertEquals(1, AppCopy.forCall(null, AppCopy.Want.COPY, null))
        assertEquals(AppCopy.MAIN, AppCopy.forCall(null, AppCopy.Want.MAIN, 1))
        assertEquals(1, AppCopy.forCall(null, AppCopy.Want.ANY, 1))
        assertEquals(AppCopy.MAIN, AppCopy.forCall(null, AppCopy.Want.ANY, null))
    }

    @Test fun `a bank's copy is the same package, refused as the bank is`() {
        // K26 judges by the package: the copy in the clone profile has the same one.
        val pkg = "ru.sberbankmobile"
        assertTrue(BankAppPolicy.isBlocked(pkg, "СберБанк"))
        assertTrue(BankAppPolicy.isBlocked(pkg, "СберБанк (2)"))
    }

    // ---- WhatsApp and WhatsApp Business -------------------------------------------------------------------------------

    private val wa = AppInfo(AppPick.WHATSAPP, "WhatsApp")
    private val wab = AppInfo(AppPick.WHATSAPP_BUSINESS, "WhatsApp Business")

    @Test fun `«бизнес» names WhatsApp Business, «вотсап» with both installed is a question`() {
        val apps = listOf(wa, wab, AppInfo("org.telegram.messenger", "Telegram"))
        for (name in listOf("бизнес", "вотсап бизнес", "ватсап бизнес", "whatsapp business", "WhatsApp Бизнес")) {
            assertEquals(name, QuickApps.Found.One(wab), QuickApps.resolve(QuickIntent.OpenApp(name), apps))
        }
        val both = QuickApps.resolve(QuickIntent.OpenApp("вотсап"), apps)
        assertTrue(both.toString(), both is QuickApps.Found.Many && AppPick.isWhatsAppPair(both.apps))
        // Only one installed: no question.
        assertEquals(QuickApps.Found.One(wa), QuickApps.resolve(QuickIntent.OpenApp("вотсап"), listOf(wa)))
        assertEquals("Обычный WhatsApp или Business?", AppPick.question(listOf(wa, wab)))
    }

    @Test fun `the answer picks one WhatsApp`() {
        val pair = listOf(wa, wab)
        assertEquals(wab, AppPick.pick("бизнес", pair))
        assertEquals(wab, AppPick.pick("WhatsApp Business", pair))
        assertEquals(wa, AppPick.pick("обычный", pair))
        assertEquals(wa, AppPick.pick("Обычный WhatsApp", pair))
        assertEquals(wa, AppPick.pick("простой", pair))
        assertNull(AppPick.pick("не знаю", pair))
        // The buttons are read back.
        assertEquals(listOf(wa, wab), AppPick.options(pair).map { AppPick.pick(it, pair) })
    }

    // ---- the quick «открой …» through the executor ----------------------------------------------------------------

    private class Model : ModelClient {
        var calls = 0
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            calls++
            return ModelTurn("Ответ модели.", emptyList(), null)
        }
    }

    private fun row(text: String, i: Int) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(0, 100 + i * 120, 1080, 200 + i * 120), clickable = true,
    )

    private fun screen(pkg: String, vararg labels: String) = ScreenSnapshot(pkg, 1080, 2400, labels.mapIndexed { i, t -> row(t, i) })

    private val home = screen("com.android.launcher3", "Телефон", "Камера")

    /** A phone whose launcher shows [copies]; a launch of a copy is recorded as «launchApp(pkg, copy N)». */
    private class Phone(val inner: FakeDeviceController, private val copies: Map<String, List<Int>>) : DeviceController by inner {
        override suspend fun appCopies(packageName: String): List<Int> = copies[packageName] ?: listOf(AppCopy.MAIN)
        override suspend fun launchApp(packageName: String, fresh: Boolean, copy: Int): Boolean {
            if (copy == AppCopy.MAIN) return inner.launchApp(packageName, fresh)
            inner.calls += "launchApp($packageName, copy $copy)"
            return true
        }
    }

    private fun phone(copies: Map<String, List<Int>>): Phone {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(
            AppInfo("com.instagram.android", "Instagram"), wa, wab,
            AppInfo("ru.sberbankmobile", "СберБанк"), AppInfo("org.telegram.messenger", "Telegram"),
        )
        dev.snapshotHook = {
            val launched = dev.calls.lastOrNull { c -> c.startsWith("launchApp(") }?.removePrefix("launchApp(")?.substringBefore(')')?.substringBefore(',')
            if (launched != null) screen(launched, "Лента", "Профиль") else home
        }
        return Phone(dev, copies)
    }

    private val gate = FakeUserGate()

    private suspend fun say(p: Phone, text: String, model: Model = Model()): List<AgentEvent> =
        AgentLoop(model, ToolExecutor(p, gate), SteeringQueue(), checkResults = false, quickCommands = true)
            .run(emptyList(), text, observeFirst = false).toList()

    private fun launches(p: Phone) = p.inner.calls.filter { it.startsWith("launchApp(") }

    private val twoInstagrams = mapOf("com.instagram.android" to listOf(AppCopy.MAIN, 1))

    @Test fun `two Instagrams and nothing said - one short question, «копию» opens the clone`() = runTest {
        val p = phone(twoInstagrams)
        gate.askResult = "копию"
        val done = say(p, "Открой инстаграм").last() as AgentEvent.Finished
        assertEquals(listOf("Какой Instagram: основной или копию?" to listOf("Основной", "Копию")), gate.asks)
        assertEquals(listOf("launchApp(com.instagram.android, copy 1)"), launches(p))
        assertEquals(done.summary, TaskStatus.COMPLETED, done.status)
    }

    @Test fun `«основной» opens the phone's own`() = runTest {
        val p = phone(twoInstagrams)
        gate.askResult = "Основной"
        say(p, "Открой инстаграм")
        assertEquals(listOf("launchApp(com.instagram.android)"), launches(p))
    }

    @Test fun `«второй инстаграм» and «инстаграм копию» open the clone at once`() = runTest {
        for (phrase in listOf("Открой второй инстаграм", "Открой инстаграм копию")) {
            val p = phone(twoInstagrams)
            gate.asks.clear()
            say(p, phrase)
            assertTrue(phrase, gate.asks.isEmpty())
            assertEquals(phrase, listOf("launchApp(com.instagram.android, copy 1)"), launches(p))
        }
    }

    @Test fun `one copy - no question`() = runTest {
        val p = phone(emptyMap())
        say(p, "Открой инстаграм")
        assertTrue(gate.asks.isEmpty())
        assertEquals(listOf("launchApp(com.instagram.android)"), launches(p))
    }

    @Test fun `a bank with a clone is not opened by the quick path, neither copy`() = runTest {
        val p = phone(mapOf("ru.sberbankmobile" to listOf(AppCopy.MAIN, 1)))
        val model = Model()
        say(p, "Открой второй сбербанк", model)
        assertTrue(launches(p).toString(), launches(p).isEmpty())
        assertTrue(gate.asks.isEmpty())
        assertEquals("left to the model and its bank policy", 1, model.calls)
    }

    @Test fun `«вотсап» with both WhatsApps asks, «бизнес» opens Business`() = runTest {
        val p = phone(emptyMap())
        gate.askResult = "бизнес"
        say(p, "Открой вотсап")
        assertEquals(listOf("Обычный WhatsApp или Business?"), gate.asks.map { it.first })
        assertEquals(listOf("launchApp(${AppPick.WHATSAPP_BUSINESS})"), launches(p))

        val q = phone(emptyMap())
        gate.asks.clear()
        say(q, "Открой вотсап бизнес")
        assertTrue("named: no question", gate.asks.isEmpty())
        assertEquals(listOf("launchApp(${AppPick.WHATSAPP_BUSINESS})"), launches(q))
    }
}

package com.phoneuse.risk

import com.phoneuse.agent.AppInfo
import com.phoneuse.agent.FakeDeviceController
import com.phoneuse.agent.FakeUserGate
import com.phoneuse.agent.ScreenPrivacy
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.ToolResult
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** GOLOS K26: banking and payment apps are opened on request, never read for a model and never operated. */
class BankAppPolicyTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    // ---- the list and the heuristic ----------------------------------------------------------------

    @Test fun knownBankPackagesAreBlocked() {
        listOf(
            "ru.sberbankmobile", "com.idamob.tinkoff.android", "ru.vtb24.mobilebanking.android", "ru.alfabank.mobile.android",
            "ua.privatbank.ap24", "com.ftband.mono", "com.fuib.android.spot.online",
            "com.todo1.mobile", "com.davivienda.daviviendaapp", "com.davivienda.daviplataapp", "com.nequi.MobileApp",
            "com.bbva.bbvacontigo", "es.bancosantander.apps", "es.lacaixa.mobile.android.newwapicon",
            "com.revolut.revolut", "com.transferwise.android", "com.paypal.android.p2pmobile",
            "com.google.android.apps.walletnfcrel", "com.samsung.android.spay",
            "com.binance.dev", "com.wallet.crypto.trustapp", "io.metamask", "com.coinbase.android",
        ).forEach { assertTrue(it, BankAppPolicy.isBlocked(it, null)) }
        // Case and spacing do not matter.
        assertTrue(BankAppPolicy.isBlocked(" RU.SberbankMobile ", null))
    }

    @Test fun labelOrPackageThatReadsAsABankIsBlocked() {
        // By the launcher label: the package says nothing.
        assertTrue(BankAppPolicy.isBlocked("bg.example.smart", "DSK Smart"))
        assertTrue(BankAppPolicy.isBlocked("com.example.m", "Bulbank Mobile"))
        assertTrue(BankAppPolicy.isBlocked("com.example.r", "Райффайзен Банк"))
        assertTrue(BankAppPolicy.isBlocked("com.example.o", "Ozon Банк"))
        assertTrue(BankAppPolicy.isBlocked("com.example.w", "Мой кошелёк"))
        assertTrue(BankAppPolicy.isBlocked("com.example.u", "Гаманець"))
        assertTrue(BankAppPolicy.isBlocked("com.example.b", "Banco de Bogotá"))
        assertTrue(BankAppPolicy.isBlocked("com.example.mi", "Mi Pay"))
        assertTrue(BankAppPolicy.isBlocked("com.example.crypto", "Crypto Wallet"))
        // By the package.
        assertTrue(BankAppPolicy.isBlocked("ru.example.mobilebank", null))
        assertTrue(BankAppPolicy.isBlocked("bg.dsk.mobilebank", null))
        assertTrue(BankAppPolicy.isBlocked("com.example.payments", null))
        assertTrue(BankAppPolicy.isBlocked("com.example.applepay", null))
        assertTrue(BankAppPolicy.looksLikeBank("com.bancolombia.app", null))
    }

    @Test fun ordinaryAppsAreNotBlocked() {
        listOf(
            "com.whatsapp" to "WhatsApp",
            "org.telegram.messenger" to "Telegram",
            "com.android.chrome" to "Chrome",
            "com.google.android.youtube" to "YouTube",
            "com.google.android.apps.maps" to "Maps",
            "com.android.vending" to "Google Play Store",
            "com.android.settings" to "Settings",
            "com.spotify.music" to "Spotify",
            "com.ebay.mobile" to "eBay",
            "com.samsung.android.app.display" to "Display",
            "com.kakao.talk" to "KakaoTalk",
            "com.android.systemui" to "System UI",
        ).forEach { (pkg, label) -> assertFalse("$pkg $label", BankAppPolicy.isBlocked(pkg, label)) }
        assertFalse(BankAppPolicy.isBlocked(null, null))
    }

    @Test fun deciderRefusesEveryScreenToolInABankAndAllowsOpening() {
        val bank = "ru.sberbankmobile"
        listOf("tap", "long_press", "type_text", "scroll", "swipe", "pinch", "rotate", "two_finger_swipe", "batch",
            "get_screen", "screenshot").forEach { assertFalse(it, BankAppPolicy.allows(it, null, bank, null)) }
        assertFalse(BankAppPolicy.allows("press_key", "back", bank, null))
        assertTrue(BankAppPolicy.allows("press_key", "home", bank, null))
        assertTrue(BankAppPolicy.allows("open_app", null, bank, null))
        assertTrue(BankAppPolicy.allows("open_uri", null, bank, null))
        assertTrue(BankAppPolicy.allows("wait", null, bank, null))
        // Nothing changes outside a bank.
        listOf("tap", "type_text", "swipe", "get_screen", "batch").forEach {
            assertTrue(it, BankAppPolicy.allows(it, null, "com.whatsapp", "WhatsApp"))
        }
        assertTrue(BankAppPolicy.allows("press_key", "back", "org.telegram.messenger", "Telegram"))
    }

    @Test fun userLineIsLocalized() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Это банковское приложение. Lucirion Voice не управляет им — дальше сам пользователь.", BankAppPolicy.userMessage())
        Lang.choose(AppLanguage.ENGLISH)
        assertEquals("This is a banking app. Lucirion Voice does not operate it — the user takes it from here.", BankAppPolicy.userMessage())
    }

    /** K3: the list lives in the code; the policy reaches nothing on the network and reports nothing. */
    @Test fun policyHasNoNetworkOrTelemetry() {
        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val source = File(root, "java/com/phoneuse/risk/BankAppPolicy.kt").readText()
        listOf("http", "URL(", "Socket", "OkHttp", "HttpClient", "analytics", "Analytics", "Log.", "import android")
            .forEach { assertFalse(it, it in source) }
    }

    // ---- the executor (the point every agent screen step passes) ----------------------------------

    private fun node(path: List<Int>, bounds: Bounds, text: String, clickable: Boolean = false, editable: Boolean = false) = UiNode(
        windowId = 0, path = path, className = if (editable) "android.widget.EditText" else "android.widget.Button",
        text = text, contentDescription = null, hint = null, viewId = null, bounds = bounds,
        clickable = clickable, editable = editable,
    )

    private fun screenOf(pkg: String) = ScreenSnapshot(
        pkg, 1080, 2400,
        listOf(
            node(listOf(0), Bounds(0, 200, 1080, 400), "Баланс 125 000 ₽"),
            node(listOf(1), Bounds(0, 600, 1080, 800), "Сумма перевода", editable = true),
            node(listOf(2), Bounds(0, 1000, 1080, 1200), "Перевести", clickable = true),
        ),
        density = 2.75f,
    )

    private val bankScreen = screenOf("ru.sberbankmobile")
    private val chatScreen = screenOf("com.whatsapp")

    private fun index(screen: CompressedScreen, label: String) = screen.fullLabels.entries.first { label in it.value }.key

    private fun call(name: String, args: String) = InputItem.FunctionCall("c1", name, args)

    /** The chat until the bank app is launched, the bank's screen after. */
    private fun launchingBank() = FakeDeviceController(listOf(chatScreen)).also { dev ->
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("launchApp(") }) bankScreen else it }
    }

    /** Nothing of the bank's screen reached the result: no text, no element, no picture. */
    private fun assertWithheld(result: ToolResult) {
        assertTrue(result.output, BankAppPolicy.userMessage() in result.output)
        assertFalse(result.output, "Баланс" in result.output || "125 000" in result.output || "Перевести" in result.output)
        assertNull(result.screenshot)
        assertTrue(result.screen!!.elements.isEmpty())
        assertTrue(result.screen!!.fullLabels.isEmpty())
    }

    private fun assertNothingDone(dev: FakeDeviceController) {
        val acts = listOf("tap(", "longPress(", "swipe(", "pinch(", "setText(", "imeEnter(", "scroll(", "executeTwoFinger(", "globalAction(")
        assertTrue(dev.calls.toString(), dev.calls.none { c -> acts.any { c.startsWith(it) } })
    }

    @Test fun tapTypeSwipeAndScrollInABankAreRefused() = runTest {
        val current = TreeCompressor.compress(bankScreen)
        val calls = listOf(
            call("tap", """{"index":${index(current, "Перевести")}}"""),
            call("tap", """{"x":540,"y":1100}"""),
            call("long_press", """{"index":${index(current, "Перевести")}}"""),
            call("type_text", """{"index":${index(current, "Сумма")},"text":"5000"}"""),
            call("swipe", """{"x1":100,"y1":1100,"x2":1000,"y2":1100}"""),
            call("scroll", """{"direction":"down"}"""),
            call("batch", """{"actions":[{"tool":"tap","args":{"target":"Перевести"}}]}"""),
            call("press_key", """{"key":"back"}"""),
        )
        for (c in calls) {
            val dev = FakeDeviceController(listOf(bankScreen))
            val gate = FakeUserGate()
            // Both with the model's last screen and with none (the executor reads the live one).
            for (seen in listOf(current, null)) {
                val result = ToolExecutor(dev, gate).execute(c, seen)
                assertTrue("${c.name}: ${result.output}", result.output.startsWith("STOPPED") || "BANK APP" in result.output)
                assertWithheld(result)
            }
            assertNothingDone(dev)
            assertTrue(gate.confirms.isEmpty())
        }
    }

    @Test fun bankScreenGoesToNoModelLocalOrCloud() = runTest {
        // A cloud run whose privacy guard would let every screen go: the bank screen still does not.
        val openGuard = object : ScreenPrivacy {
            override suspend fun refusal(packageName: String?, label: suspend () -> String): String? = null
        }
        for (privacy in listOf(null, openGuard)) {
            val dev = FakeDeviceController(listOf(bankScreen))
            val executor = ToolExecutor(dev, FakeUserGate(), screenPrivacy = privacy)
            assertWithheld(executor.observe())
            assertWithheld(executor.execute(call("get_screen", "{}"), null))
            assertWithheld(executor.execute(call("screenshot", "{}"), null))
            assertTrue(dev.calls.toString(), "screenshot()" !in dev.calls)
            assertNothingDone(dev)
        }
    }

    @Test fun openingABankOnRequestWorksAndThenItsScreenIsWithheld() = runTest {
        val dev = launchingBank()
        val executor = ToolExecutor(dev, FakeUserGate())
        val result = executor.execute(call("open_app", """{"package":"ru.sberbankmobile"}"""), TreeCompressor.compress(chatScreen))
        assertTrue(dev.calls.toString(), "launchApp(ru.sberbankmobile)" in dev.calls)
        assertWithheld(result)
        // The model may still go home.
        val home = executor.execute(call("press_key", """{"key":"home"}"""), result.screen)
        assertTrue(dev.calls.toString(), "globalAction(HOME)" in dev.calls)
        assertTrue(home.output, home.output.startsWith("OK"))
    }

    @Test fun aBatchStopsWhenItReachesABank() = runTest {
        // Open the bank, then tap in it: the open runs, the tap does not.
        val dev = launchingBank()
        val current = TreeCompressor.compress(chatScreen)
        val result = ToolExecutor(dev, FakeUserGate()).execute(
            call("batch", """{"actions":[{"tool":"open_app","args":{"package":"ru.sberbankmobile"}},{"tool":"tap","args":{"x":540,"y":1100}}]}"""),
            current,
        )
        assertTrue(dev.calls.toString(), "launchApp(ru.sberbankmobile)" in dev.calls)
        assertNothingDone(dev)
        assertWithheld(result)
    }

    @Test fun anAppNamedAsABankIsRefusedByItsLabel() = runTest {
        val screen = screenOf("bg.example.smart")
        val dev = FakeDeviceController(listOf(screen)).apply { apps = listOf(AppInfo("bg.example.smart", "DSK Smart")) }
        val result = ToolExecutor(dev, FakeUserGate()).execute(call("tap", """{"x":540,"y":1100}"""), TreeCompressor.compress(screen))
        assertWithheld(result)
        assertNothingDone(dev)
    }

    @Test fun ordinaryAppsAreStillOperated() = runTest {
        for (pkg in listOf("com.whatsapp", "org.telegram.messenger", "com.android.chrome")) {
            val screen = screenOf(pkg)
            val dev = FakeDeviceController(listOf(screen))
            val current = TreeCompressor.compress(screen)
            val result = ToolExecutor(dev, FakeUserGate()).execute(call("tap", """{"x":540,"y":300}"""), current)
            assertTrue(dev.calls.toString(), dev.calls.any { it.startsWith("tap(") })
            assertTrue(result.output, "Баланс" in result.output)
            assertFalse(result.output, "BANK APP" in result.output)
        }
    }
}

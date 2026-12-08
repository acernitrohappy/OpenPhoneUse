package com.phoneuse.privacy

import com.phoneuse.agent.FakeUserGate
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.pc.PcPairing
import com.phoneuse.pc.PcTrust
import com.phoneuse.risk.RiskCategory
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
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * GOLOS K80, "a trusted personal computer" (the owner's decision, variant B). The paired GOLOS PC is not a cloud: after
 * the owner's one "yes" (tied to the bridge's certificate and code) ordinary screens go to it without the per-app card.
 * Banks, payment apps, password managers, SMS, the shade and any screen with a password or code field or a one-time
 * code never go, trusted or not; action confirmations are not touched at all.
 */
class K80TrustedPcTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private val pairing = PcPairing("https://192.168.1.20:11500/", "ABCDEFGHJKLMNPQRSTUV", "ab".repeat(32), "qwen2.5:7b")
    private val label = "Мой компьютер (qwen2.5:7b)"

    private fun computer(trusted: () -> Boolean) = CloudModel(label, computer = true, trusted = { trusted() }) { true }

    private fun node(text: String? = null, hint: String? = null, editable: Boolean = false, password: Boolean = false, viewId: String? = null, y: Int = 100) =
        UiNode(
            windowId = 0, path = listOf(y), className = if (editable) "android.widget.EditText" else "android.widget.TextView",
            text = text, contentDescription = null, hint = hint, viewId = viewId, bounds = Bounds(0, y, 1080, y + 100),
            editable = editable, clickable = editable, password = password,
        )

    private fun screen(pkg: String, vararg nodes: UiNode): CompressedScreen =
        TreeCompressor.compress(ScreenSnapshot(pkg, 1080, 2400, nodes.toList()))

    private val settingsScreen get() = screen("com.android.settings", node("Wi-Fi"), node("Bluetooth", y = 300))

    // ---- 1. off by default: the card, as before, without the word "cloud"

    @Test fun trustIsOffByDefaultAndTheCardAsksWithoutTheWordCloud() = runTest {
        assertFalse(PcTrust.trusted(pairing))
        assertEquals("", pairing.trustedFor)
        val gate = FakeUserGate()
        val guard = CloudScreenGuard(computer { PcTrust.trusted(pairing) }, gate)
        assertNull(guard.refusal(settingsScreen) { "Настройки" })
        assertEquals(1, gate.confirms.size)
        val (category, card) = gate.confirms.single()
        assertEquals(RiskCategory.SEND, category)
        assertEquals(
            "Отправить экран приложения «Настройки» на Мой компьютер (qwen2.5:7b)?\n" +
                "Чтобы не спрашивать каждый раз: Настройки → Мой компьютер → «Доверять моему компьютеру».",
            card,
        )
        assertFalse(card.contains("облачн"))
        // A "no" keeps that app's screens on the phone, as for the cloud.
        gate.confirmResult = false
        assertEquals(CloudScreenGuard.REFUSED, guard.refusal(screen("com.android.chrome", node("Новости"))) { "Chrome" })
        // Untrusted, the computer keeps the cloud's closed list (messengers too).
        assertEquals(CloudScreenGuard.CLOSED, guard.refusal(screen("com.whatsapp", node("Мама: буду в семь"))) { "WhatsApp" })
        // The cloud model's own card is unchanged.
        assertEquals("Отправить экран приложения «Chrome» облачной модели Claude (x)?", CloudScreenGuard.ask("Chrome", "Claude (x)"))
        // Personal data cards for the computer say "my computer", not "cloud".
        assertEquals("Отправить ваши контакты на $label?", PrivacyPolicy.ask(PersonalData.CONTACTS, label, computer = true))
        assertEquals("Отправить ваши контакты облачной модели Claude (x)?", PrivacyPolicy.ask(PersonalData.CONTACTS, "Claude (x)"))
    }

    // ---- 2. trusted: ordinary screens go without a card, the owner's messengers too

    @Test fun aTrustedComputerGetsOrdinaryScreensWithoutACard() = runTest {
        val trusted = PcTrust.set(pairing, true)
        assertTrue(PcTrust.trusted(trusted))
        val gate = FakeUserGate()
        gate.confirmResult = false // any card would be a "no": none may be shown
        val guard = CloudScreenGuard(computer { PcTrust.trusted(trusted) }, gate)
        assertNull(guard.refusal(settingsScreen) { "Настройки" })
        for (pkg in listOf(
            "com.android.chrome", "com.whatsapp", "org.telegram.messenger", "com.viber.voip", "com.google.android.contacts",
            "com.google.android.dialer", "com.google.android.apps.photos", "com.google.android.gm", "com.instagram.android",
        )) {
            assertNull(pkg, guard.refusal(screen(pkg, node("Привет, как дела? Заказ 12345 доставлен"))) { pkg })
        }
        assertTrue(gate.confirms.isEmpty())
        // A cloud model is never "trusted", whatever its lambda says: it still asks, and messengers stay closed.
        val cloud = CloudScreenGuard(CloudModel("Claude (x)", trusted = { true }) { true }, gate)
        assertEquals(CloudScreenGuard.CLOSED, cloud.refusal(screen("com.whatsapp", node("Мама"))) { "WhatsApp" })
        assertEquals(CloudScreenGuard.REFUSED, cloud.refusal(settingsScreen) { "Настройки" })
        assertEquals(1, gate.confirms.size)
    }

    // ---- 3. never, even trusted: banks, payments, password managers, SMS, the shade

    @Test fun banksPaymentsPasswordsSmsAndTheShadeNeverGoEvenTrusted() = runTest {
        val gate = FakeUserGate() // says yes to everything: the yes must not matter
        for (trust in listOf(true, false)) {
            val guard = CloudScreenGuard(computer { trust }, gate)
            for (pkg in listOf(
                "ru.sberbankmobile", "com.idamob.tinkoff.android", "com.todo1.mobile", "com.bancolombia.app", "bg.dsk.mobilebank",
                "com.kbstar.kbbank", "com.nequi.MobileApp", "com.revolut.revolut", "com.paypal.android.p2pmobile",
                "com.samsung.android.spay", "com.google.android.apps.walletnfcrel", "com.android.vending", "com.binance.dev",
                "com.x8bit.bitwarden", "com.agilebits.onepassword", "com.google.android.apps.authenticator2", "com.authy.authy",
                "com.example.passwordsafe", "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms",
                "com.android.systemui",
            )) {
                assertEquals("$pkg trusted=$trust", CloudScreenGuard.CLOSED_COMPUTER, guard.refusal(screen(pkg, node("Баланс"))) { pkg })
                assertTrue(CloudScreenGuard.neverToComputer(pkg))
            }
        }
        assertTrue(gate.confirms.isEmpty())
        assertFalse(CloudScreenGuard.neverToComputer("com.whatsapp"))
        assertFalse(CloudScreenGuard.neverToComputer("com.android.settings"))
        assertFalse(CloudScreenGuard.neverToComputer("com.android.chrome"))
    }

    @Test fun passwordAndCodeScreensNeverGoEvenTrustedOrWithAYes() = runTest {
        val gate = FakeUserGate()
        for (trust in listOf(true, false)) {
            val guard = CloudScreenGuard(computer { trust }, gate)
            val secrets = listOf(
                screen("com.android.chrome", node("Вход"), node(password = true, editable = true, y = 300)),
                screen("com.example.shop", node(hint = "Пароль", editable = true)),
                screen("com.example.shop", node(hint = "Enter password", editable = true)),
                screen("com.example.shop", node(hint = "Код из SMS", editable = true)),
                screen("com.example.shop", node(editable = true, viewId = "com.example.shop:id/pin_entry")),
                screen("com.example.shop", node(hint = "CVV", editable = true)),
                screen("org.telegram.messenger", node("Telegram: Код для входа: 48291. Никому не сообщайте его.")),
                screen("com.whatsapp", node("Ваш код подтверждения: 529113")),
                screen("com.google.android.gm", node("123456 is your verification code")),
                screen("com.android.chrome", node("Your OTP: 7730")),
            )
            for (s in secrets) assertEquals("trusted=$trust ${s.text}", CloudScreenGuard.SECRET_SCREEN, guard.refusal(s) { "app" })
        }
        assertTrue("no card for a secret screen, and no yes opens it", gate.confirms.isEmpty())
        // Not secrets: numbers without a code word, a zip code or promo code field, a search box.
        for (s in listOf(
            screen("com.example.shop", node("Заказ 12345 доставлен"), node("Итого 2490 ₽", y = 300)),
            screen("com.example.shop", node(hint = "ZIP code", editable = true)),
            screen("com.example.shop", node(hint = "Промокод", editable = true)),
            screen("com.example.shop", node(hint = "Поиск", editable = true)),
            screen("com.android.settings", node("Номер сборки 2024.11")),
        )) {
            assertFalse(s.text, SecretScreen.shows(s))
        }
        // The cloud's own rules do not change with this (no content check there).
        val cloud = CloudScreenGuard(CloudModel("Claude (x)") { true }, FakeUserGate())
        assertNull(cloud.refusal(screen("com.example.shop", node(hint = "Поиск", editable = true))) { "Shop" })
    }

    // ---- 4. the trust belongs to one certificate and one code

    @Test fun aNewCertificateOrCodeOrPairingEndsTheTrust() {
        val trusted = PcTrust.set(pairing, true)
        assertTrue(PcTrust.trusted(trusted))
        // The model or the switch "Use the computer" changes keep it.
        assertTrue(PcTrust.trusted(trusted.copy(model = "qwen3:8b", enabled = false, models = listOf("a"))))
        // Another certificate (a reinstall, a stand-in) or a new code: not trusted, asked again.
        assertFalse(PcTrust.trusted(trusted.copy(pin = "cd".repeat(32))))
        assertFalse(PcTrust.trusted(trusted.copy(code = "BCDEFGHJKLMNPQRSTUVW")))
        assertFalse(PcTrust.trusted(trusted.copy(pin = "")))
        // A new pairing starts untrusted, even with the same certificate and code.
        assertFalse(PcTrust.trusted(PcPairing(pairing.base, pairing.code, pairing.pin, pairing.model)))
        // The switch off.
        assertFalse(PcTrust.trusted(PcTrust.set(trusted, false)))
        assertFalse(PcTrust.trusted(null))
        // The run checks the stored pairing against the computer it runs on.
        assertTrue(PcTrust.trustedNow(trusted, pairing))
        assertFalse(PcTrust.trustedNow(trusted, pairing.copy(pin = "cd".repeat(32))))
        assertFalse(PcTrust.trustedNow(null, pairing))
        assertFalse(PcTrust.trustedNow(pairing, pairing))
        // The key is no copy of the code or the certificate.
        assertFalse(trusted.trustedFor.contains(pairing.code))
        assertEquals(64, trusted.trustedFor.length)
    }

    @Test fun turningTheTrustOffStopsTheNextScreenAtOnce() = runTest {
        var trust = true
        val gate = FakeUserGate()
        val guard = CloudScreenGuard(computer { trust }, gate)
        assertNull(guard.refusal(settingsScreen) { "Настройки" })
        assertTrue(gate.confirms.isEmpty())
        trust = false
        assertNull(guard.refusal(settingsScreen) { "Настройки" })
        assertEquals(1, gate.confirms.size)
        assertEquals(CloudScreenGuard.CLOSED, guard.refusal(screen("com.whatsapp", node("Мама"))) { "WhatsApp" })
        // Allow the cloud model off: nothing goes, trusted or not.
        assertEquals(CloudScreenGuard.CLOUD_OFF, CloudScreenGuard(CloudModel(label, computer = true, trusted = { true }) { false }, gate).refusal(settingsScreen) { "Настройки" })
    }

    // ---- 5. actions are not this decision's business

    @Test fun actionConfirmationsDoNotKnowAboutTheTrust() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val users = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.readText().let { "PcTrust" in it || "cloud.trusted()" in it || "trusted = {" in it } }
            .map { it.relativeTo(dir).path.replace('\\', '/') }.toSet()
        assertEquals(
            setOf(
                "com/phoneuse/pc/PcTrust.kt", "com/phoneuse/pc/PcLink.kt", "com/phoneuse/privacy/CloudScreenGuard.kt",
                "com/phoneuse/privacy/PrivacyGuard.kt", "com/phoneuse/app/AgentRunner.kt", "com/phoneuse/app/PcBackend.kt",
                "com/phoneuse/ui/settings/PcBrainScreen.kt", "com/phoneuse/ui/settings/PcPairLinkActivity.kt",
            ),
            users,
        )
        // The personal-data cards still ask on the computer (the trust is for screens only).
        val guard = File(dir, "com/phoneuse/privacy/PrivacyGuard.kt").readText()
        assertFalse(guard.substring(guard.indexOf("suspend fun check(")).substringBefore("fun wrap(").contains("trusted"))
        // The executor still hands every screen to the gate, and judges every action with its own gate.
        val executor = File(dir, "com/phoneuse/agent/ToolExecutor.kt").readText()
        assertTrue(executor.contains("return guard.refusal(screen) { appLabel(pkg) }"))
        assertFalse(executor.contains("trusted"))
        val runner = File(dir, "com/phoneuse/app/AgentRunner.kt").readText()
        assertTrue(runner.contains("screenPrivacy = cloudModel?.let { CloudScreenGuard(it, runGate) }"))
        assertTrue(runner.contains("trusted = { pcInUse != null && com.phoneuse.pc.PcTrust.trustedNow(PcBrain.load(settings), pcInUse) }"))
    }
}

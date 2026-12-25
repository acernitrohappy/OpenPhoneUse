package com.phoneuse.agent

import com.phoneuse.diagnostics.PhoneInfo
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K56, from the phone (realme RMX3851, ColorOS 16, Gemma 4 E4B, 0.6.13):
 * (а) «Открой настройки и найди сведения о телефоне»: the model took ten steps and never reached «Об устройстве»;
 * (б) «открой телеграм и напиши привет в избранное»: the model tapped in the chat list (D9), the guard was off.
 * The table: the phone's facts and the Settings pages without the model, the compound requests whose rest is a quick
 * command of its own, and what still goes to the model (negations, switching something on, the unknown).
 */
class K56QuickSettingsTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun describe(i: QuickIntent?): String = when (i) {
        null -> "model"
        QuickIntent.AboutPhone -> "about"
        is QuickIntent.SettingsPage -> "page:${i.page.name.lowercase()}"
        is QuickIntent.SendSelf -> "self:${i.text}"
        is QuickIntent.OpenApp -> if (i.settings) "settings" else "open:${i.name}"
        else -> "other:${i::class.simpleName}"
    }

    private val table = listOf(
        // The phone's facts, told at once.
        "Какая версия андроида?" to "about",
        "какая у меня версия андроида" to "about",
        "Какой у меня андроид" to "about",
        "Какой андроид на телефоне?" to "about",
        "Версия Android" to "about",
        "Сведения о телефоне" to "about",
        "О телефоне" to "about",
        "Модель телефона" to "about",
        "Какая модель телефона?" to "about",
        "Что за телефон?" to "about",
        "Что у меня за телефон" to "about",
        "Слушай, найди сведения о телефоне" to "about",
        "Покажи версию андроида, пожалуйста" to "about",
        "What Android version do I have?" to "about",
        "About phone" to "about",
        // The Settings pages: opened only.
        "Открой сведения о телефоне" to "page:device_info",
        "Открой вай-фай" to "page:wifi",
        "открой вайфай" to "page:wifi",
        "Открой Wi-Fi" to "page:wifi",
        "Открой настройки Wi-Fi" to "page:wifi",
        "Открой блютуз" to "page:bluetooth",
        "Открой Bluetooth" to "page:bluetooth",
        "Открой батарею" to "page:battery",
        "Зайди в настройки батареи" to "page:battery",
        "Открой аккумулятор" to "page:battery",
        "Открой экран" to "page:display",
        "Открой яркость" to "page:display",
        "Открой звук" to "page:sound",
        "Открой уведомления" to "page:notifications",
        "Открой приложения" to "page:apps",
        "Открой память" to "page:storage",
        "Открой хранилище" to "page:storage",
        "Открой местоположение" to "page:location",
        "Открой геолокацию" to "page:location",
        "Open Bluetooth settings" to "page:bluetooth",
        // Compound requests whose rest is a quick command: before K54's compound path.
        "Открой настройки и найди сведения о телефоне" to "about",
        "открой настройки, потом найди версию андроида" to "about",
        "Open settings and find the Android version" to "about",
        "Открой настройки и затем зайди в «О телефоне»" to "page:device_info",
        "Зайди в настройки и найди Bluetooth" to "page:bluetooth",
        "В настройках найди раздел «Батарея»" to "page:battery",
        "Открой настройки и найди раздел «Батарея»" to "page:battery",
        "открой телеграм и напиши привет в избранное" to "self:привет",
        "Открой Телеграм и отправь себе Привет" to "self:Привет",
        "Открой телеграм, напиши мне самому купить хлеб" to "self:купить хлеб",
        // As before: the model (K43, K54), the switches stay with the model and its cards.
        "Открой приложение Калькулятор" to "open:калькулятор",
        "Открой настройки" to "settings",
        // K93: a switch asked for opens its page (the change stays with the user); inside a compound request, the model.
        "Включи вай-фай" to "page:wifi",
        "Выключи блютуз" to "page:bluetooth",
        "Открой настройки и включи wi-fi" to "model",
        "Не открывай вай-фай" to "model",
        "Открой настройки и не трогай блютуз" to "model",
        "Открой настройки и найди номер сборки" to "model",
        "Открой телеграм и напиши маме привет" to "model",
        "Открой телеграм и не пиши себе привет" to "model",
        "Открой ватсап и напиши себе привет" to "model",
        "Какой андроид лучше купить" to "model",
        "Что такое погода" to "model",
        "Открой в настройках пункт «Несуществующий раздел»" to "model",
        "Какая погода" to "other:Extra", // K100: offered as a search, only when there is no model
    )

    @Test fun everyPhraseOfTheTableIsReadAsExpected() {
        val wrong = table.mapNotNull { (phrase, want) -> describe(QuickIntent.parse(phrase)).takeIf { it != want }?.let { "«$phrase»: $it, want $want" } }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
        assertTrue("negatives too", table.count { it.second == "model" } >= 10)
    }

    @Test fun aCompoundRequestThatIsAQuickCommandIsNotK54sCompound() {
        for ((phrase, want) in table) if (want != "model") assertNull(phrase, QuickIntent.compound(phrase))
        // What is not a quick command of its own is still K54's: the code opens Settings, the model does the rest.
        assertEquals("найди номер сборки", QuickIntent.compound("Открой настройки и найди номер сборки")?.rest)
    }

    @Test fun everySettingsPageOpensByABareSettingsActionOrAnIntentWithoutExtras() {
        for (page in QuickSettings.values()) {
            assertTrue(page.name, page.actions.isNotEmpty())
            for (uri in page.actions) {
                assertNull(uri, UriRisk.refusal(uri))
                assertFalse(uri, UriRisk.needsConfirm(uri, tainted = false))
            }
            assertTrue(page.title.isNotBlank())
        }
        assertEquals(listOf("android.settings.DEVICE_INFO_SETTINGS"), QuickSettings.DEVICE_INFO.actions)
        assertEquals("android.settings.WIFI_SETTINGS", QuickSettings.WIFI.actions.first())
        assertEquals("О телефоне", QuickSettings.DEVICE_INFO.title)
        assertEquals("Батарея", QuickSettings.BATTERY.title)
    }

    @Test fun thePhoneIsToldInOneLine() {
        val realme = PhoneInfo("realme", "RMX3851", "16", 36, skin = "ColorOS 16.0")
        assertEquals("Этот телефон: realme RMX3851, Android 16 (SDK 36), ColorOS 16.0.", QuickFacts.aboutText(realme))
        // No skin, no comma; the maker is not said twice.
        assertEquals("Этот телефон: Google Pixel 8, Android 15 (SDK 35).", QuickFacts.aboutText(PhoneInfo("Google", "Pixel 8", "15", 35)))
        assertEquals("Этот телефон: Samsung SM-S918B, Android 14 (SDK 34), One UI 6.1.", QuickFacts.aboutText(PhoneInfo("samsung", "Samsung SM-S918B", "14", 34, "One UI 6.1")))
        Lang.choose(AppLanguage.ENGLISH)
        assertEquals("This phone: realme RMX3851, Android 16 (SDK 36), ColorOS 16.0.", QuickFacts.aboutText(realme))
    }

    // ---- criterion 4: the messenger guard in a compound send (D9) --------------------------------------------------

    private val tg = "org.telegram.messenger"

    private fun node(text: String?, top: Int, i: Int, desc: String? = null) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = desc, hint = null, viewId = null,
        bounds = Bounds(0, top, 1080, top + 140), clickable = true,
    )

    private val chatList = TreeCompressor.compress(
        ScreenSnapshot(
            tg, 1080, 2400,
            listOf(
                node(null, 80, 0, desc = "Поиск"),
                node("Все", 240, 1),
                node("SportsCamp 134 непрочитанных", 400, 2),
                node("Иван Петров, привет, 12:30", 560, 3),
                node("Избранное, тест, 11:00", 720, 4),
            ),
        ),
    )

    private fun index(label: String): Int = chatList.fullLabels.entries.first { it.value.contains(label) }.key

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json) as JsonObject

    @Test fun aCompoundSendToSavedMessagesIsGuardedAndAnotherChatIsNotTouched() {
        for (phrase in listOf("открой телеграм и напиши привет в избранное", "Открой Телеграм и отправь себе привет")) {
            val task = MessengerGuard.parse(phrase)
            assertNotNull(phrase, task)
            assertTrue(phrase, task!!.self)
            assertEquals(MessengerGuard.App.TELEGRAM, task.app)
            val watch = MessengerGuard.Watch(task)
            assertTrue(phrase, watch.check("tap", args("""{"index":${index("Иван Петров")}}"""), chatList) is MessengerGuard.Verdict.Block)
            assertTrue(phrase, watch.check("tap", args("""{"index":${index("SportsCamp")}}"""), chatList) is MessengerGuard.Verdict.Stop)
            val fresh = MessengerGuard.Watch(task)
            assertEquals(phrase, MessengerGuard.Verdict.Allow, fresh.check("tap", args("""{"index":${index("Избранное")}}"""), chatList))
        }
        // A compound send to someone else was guarded already, by that name.
        val mom = MessengerGuard.parse("Открой телеграм и напиши маме привет")!!
        assertFalse(mom.self)
        assertTrue(mom.matches("Мама"))
        // Not a send at all: no task.
        assertNull(MessengerGuard.parse("Открой телеграм и найди чат с Анной"))
    }
}

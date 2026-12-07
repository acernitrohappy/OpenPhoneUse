package com.phoneuse.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K54 (D8): «открой <приложение> и <остаток>» and «в <приложении> найди …» ([QuickIntent.compound]): the code opens
 * the app, the model does the rest. The table: what is split and how, and what goes to the model whole as before (a
 * single «открой …» stays K43's quick command; negations, sends, deletions, corrections, a part of an app).
 */
class K54CompoundIntentTest {
    private fun describe(c: QuickCompound?): String = when {
        c == null -> "model"
        c.app.settings -> "settings | ${c.rest}"
        else -> "open:${c.app.name} | ${c.rest}"
    }

    private val table = listOf(
        // The owner's phrase from the phone (D8).
        "Открой настройки и найди сведения о телефоне" to "settings | найди сведения о телефоне",
        "открой настройки, потом найди версию андроида" to "settings | найди версию андроида",
        "Открой настройки и затем зайди в «О телефоне»" to "settings | зайди в о телефоне",
        "Зайди в настройки и найди Bluetooth" to "settings | найди bluetooth",
        "Слушай, открой камеру и сделай фото" to "open:камеру | сделай фото",
        "Запусти телеграм и найди чат с Анной" to "open:телеграм | найди чат с анной",
        "Открой калькулятор и посчитай сто на семь" to "open:калькулятор | посчитай сто на семь",
        "Open settings and find the Android version" to "settings | find the android version",
        "Open Telegram, then show my chats" to "open:telegram | show my chats",
        // «в <приложении> найди …»
        "В настройках найди раздел «Батарея»" to "settings | найди раздел батарея",
        "в телеграме найди канал новостей" to "open:телеграме | найди канал новостей",
        "В ютубе покажи мои подписки" to "open:ютубе | покажи мои подписки",
        // An app the parser cannot know: split here, and the quick path finds no such app (then the model, as before).
        "Открой фываолдж и найди отчёт" to "open:фываолдж | найди отчет",
        // Left to the model whole, as before K54.
        "Открой настройки" to "model",
        "открой телеграм" to "model",
        "Не открывай настройки и найди Wi-Fi" to "model",
        "Открой телеграм и напиши маме привет" to "model",
        "Открой настройки и удали аккаунт" to "model",
        "Открой Тест Банк и переведи маме пятьсот рублей" to "model",
        "Открой настройки… нет, телеграм и найди чат" to "model",
        "Открой настройки, нет, лучше телеграм и найди чат" to "model",
        "Открой чат с мамой и прочитай последнее" to "model",
        "Открой настройки Wi-Fi и включи его" to "model",
        "Открой в настройках пункт «Батарея» и посмотри заряд" to "model",
        "Найди сведения о телефоне" to "model",
        "Позвони маме и открой телеграм" to "model",
        "Открой настройки и" to "model",
        "Разбуди меня в 7 и открой телеграм" to "model",
        "В 7 утра разбуди меня" to "model",
        "в настройках" to "model",
    )

    @Test fun everyPhraseOfTheTableIsSplitAsExpected() {
        val wrong = table.mapNotNull { (phrase, want) ->
            describe(QuickIntent.compound(phrase)).takeIf { it != want }?.let { "«$phrase»: $it, want $want" }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
        assertTrue("negatives too", table.count { it.second == "model" } >= 15)
    }

    @Test fun aCompoundRequestIsNeverAQuickCommandOfItsOwn() {
        // K43's table is unchanged: the whole request is not done by rule; only its first part is (K54).
        for ((phrase, want) in table) if (want != "model") assertNull(phrase, QuickIntent.parse(phrase))
        // The single opening stays K43's own quick command.
        assertTrue(QuickIntent.parse("Открой настройки") is QuickIntent.OpenApp)
        assertTrue((QuickIntent.parse("Открой настройки") as QuickIntent.OpenApp).settings)
    }

    @Test fun theOwnersPhraseOpensTheSettingsApp() {
        val c = QuickIntent.compound("Открой настройки и найди сведения о телефоне")!!
        assertEquals(QuickIntent.OpenApp("настройки", settings = true), c.app)
        assertEquals("найди сведения о телефоне", c.rest)
    }

    @Test fun aLongMessageIsLeftToTheModel() {
        assertNull(QuickIntent.compound("Открой настройки и найди " + "очень ".repeat(40) + "длинное"))
    }
}

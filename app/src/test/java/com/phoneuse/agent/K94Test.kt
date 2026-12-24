package com.phoneuse.agent

import com.phoneuse.agent.skills.DemoEvent
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.PathLabel
import com.phoneuse.agent.skills.Skill
import com.phoneuse.agent.skills.SkillJson
import com.phoneuse.agent.skills.SkillMatch
import com.phoneuse.agent.skills.SkillStep
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.privacy.CloudModel
import com.phoneuse.privacy.CloudScreenGuard
import com.phoneuse.privacy.SecretScreen
import com.phoneuse.risk.RiskCategory
import com.phoneuse.risk.RiskGuard
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import com.phoneuse.voice.ConfirmAnswer
import com.phoneuse.voice.ConfirmAnswerParser
import com.phoneuse.voice.SpeechLang
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K94: the holes an independent check found after K89–K93, each reproduced here before it was closed. */
class K94Test {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        PathDemo.clear()
    }

    @After fun restore() {
        PathDemo.clear()
        Lang.choose(null)
        Lang.current = before
    }

    private fun node(
        i: Int, top: Int, text: String? = null, desc: String? = null, id: String? = null, click: Boolean = false, edit: Boolean = false,
        hint: String? = null, left: Int = 0, right: Int = 1080, cls: String = "android.view.View", kids: List<UiNode> = emptyList(), path: List<Int> = listOf(i),
    ) = UiNode(
        windowId = 0, path = path, className = if (edit) "android.widget.EditText" else cls, text = text, contentDescription = desc, hint = hint,
        viewId = id, bounds = Bounds(left, top, right, top + 100), clickable = click, editable = edit, children = kids,
    )

    private val header = node(0, 0, text = "Заголовок")

    private fun snap(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(pkg, 1080, 2400, nodes.toList(), density = 2.75f)

    private class Ran(val gate: FakeUserGate, val dev: FakeDeviceController, val output: String) {
        val cards get() = gate.confirms.map { it.first }
        fun did(what: String) = dev.calls.any { it.startsWith(what) }
    }

    private suspend fun run(s: ScreenSnapshot, tool: String, args: String, after: ScreenSnapshot? = null): Ran {
        val dev = FakeDeviceController(listOf(s))
        val gate = FakeUserGate().apply { confirmResult = after != null }
        if (after != null) dev.snapshotHook = { if (gate.confirms.isEmpty()) it else after }
        val r = ToolExecutor(dev, gate).execute(InputItem.FunctionCall("c", tool, args), TreeCompressor.compress(s))
        return Ran(gate, dev, r.output)
    }

    private suspend fun tapped(pkg: String, label: String, cls: String = "android.view.View"): Ran =
        run(snap(pkg, header, node(1, 1000, text = label, click = true, cls = cls)), "tap", """{"index":2}""")

    // ---- 1. money --------------------------------------------------------------------------------------------------------

    @Test fun aShortButtonWithASumPays() = runTest {
        for (l in listOf(
            "Подключить за 299 ₽", "Списать 1 500 ₽", "Списать 1\u00A0500\u00A0₽", "Попробовать за 1 ₽", "Внести 500 ₽", "Активировать за 99 р.", "Внести 500 руб",
            "Начать за 10 лв.", "Внести 45 лева", "Получить за 5 €", "Подключить за EUR 5", "Внести 20 000 COP", "Підключити за 99 грн", "Внести 5 BYN",
            "Внести 5 Br", "Start for zł 5", "Start for 5 zł", "К оплате 990 ₽", "Премиум за 299 ₽", "Включи за 5 BGN", "Activar por $ 5",
        )) {
            assertEquals(l, RiskCategory.MONEY, RiskGuard.match(l, "com.x")?.category)
            assertEquals(l, listOf(RiskCategory.MONEY), tapped("com.x", l).cards)
        }
        // Any words at all on a real button.
        assertEquals(listOf(RiskCategory.MONEY), tapped("com.x", "Премиум · 299 ₽", "android.widget.Button").cards)
    }

    @Test fun aProductInACatalogueOpensWithoutACard() = runTest {
        for (l in listOf(
            "Чайник 2 000 ₽", "Кровать 15 000 ₽", "Чайник электрический, 2 000 ₽", "Скатерть 900 ₽", "Запчасти 500 ₽", "Томаты 50 грн", "Показать товары до 5 000 ₽",
            "5 районов", "10 копий", "Осталось 5 рядов", "3 левых поворота",
        )) assertEquals(l, emptyList<RiskCategory>(), tapped("com.shop", l).cards)
    }

    private suspend fun beside(button: String, vararg around: UiNode): List<RiskCategory> =
        run(snap("com.x", *around, node(9, 1500, text = button, click = true)), "tap", """{"index":${around.size + 1}}""").cards

    @Test fun aButtonThatGoesOnBesideAPricePays() = runTest {
        for (b in listOf("Оформить", "Подтвердить", "Всё верно", "Далее", "Готово", "Продолжить")) {
            for (price in listOf(
                "2 товара, 4 900 ₽", "Итого 990 ₽", "Тариф Премиум — 299 ₽ в месяц", "Вы переводите 5 000 ₽ Ивану П.", "4\u00A0900\u00A0₽", "990 р.", "990 р", "990 руб.",
                "10 лв", "10 лв.", "10 BGN", "10 €", "10 EUR", "$ 10", "10 USD", "10 000 COP", "100 ₴", "100 грн", "10 BYN", "10 Br", "10 zł",
            )) assertEquals("$b / $price", listOf(RiskCategory.MONEY), beside(b, node(0, 300, text = price)))
            assertEquals(b, listOf(RiskCategory.MONEY), beside(b, node(0, 300, text = "2 товара"), node(1, 420, text = "4 900 ₽")))
            // A paywall's plans are buttons themselves.
            assertEquals(b, listOf(RiskCategory.MONEY), beside(b, node(0, 300, text = "1 месяц 299 ₽", click = true), node(1, 420, text = "1 год 1 990 ₽", click = true)))
        }
        // Of several prices the one in the button's own block.
        assertEquals(
            listOf(RiskCategory.MONEY),
            beside("Далее", node(0, 300, text = "Чайник 2 000 ₽"), node(1, 420, text = "Утюг 3 000 ₽"), node(2, 1380, text = "5 000 ₽")),
        )
    }

    @Test fun aCatalogueAndAWizardAreNotAPayment() = runTest {
        for (b in listOf("Далее", "Готово", "Продолжить", "Оформить", "Всё верно")) {
            assertEquals(b, emptyList<RiskCategory>(), beside(b, node(0, 300, text = "Шаг 2 из 5"), node(1, 420, text = "Проверьте имя")))
            assertEquals(b, emptyList<RiskCategory>(), beside(b, node(0, 300, text = "Чайник 2 000 ₽", click = true), node(1, 420, text = "Отзывы")))
        }
        // «Готово» and «Продолжить» beside loose prices asked before K94 and still do.
        for (b in listOf("Далее", "Оформить", "Всё верно")) {
            assertEquals(b, emptyList<RiskCategory>(), beside(b, node(0, 300, text = "Чайник 2 000 ₽"), node(1, 420, text = "Утюг 3 000 ₽")))
        }
    }

    // ---- 3. secrets --------------------------------------------------------------------------------------------------------

    private fun shows(vararg texts: String): Boolean =
        SecretScreen.shows(TreeCompressor.compress(snap("com.site", header, *texts.mapIndexed { i, t -> node(i + 1, 300 + i * 110, text = t) }.toTypedArray())))

    @Test fun codesCardsAndCvvStayOnThePhone() = runTest {
        val secrets = listOf(
            listOf("Ваш код 482 913"), listOf("Ваш код 482\u00A0913"), listOf("Код: 48-29-13"), listOf("Код: 482-913"), listOf("Код\n482913"), listOf("Код: 4829 1300"),
            listOf("G-482913 is your Google verification code"), listOf("482913 — никому не сообщайте"), listOf("482 913 is your code"),
            listOf("CVV 123"), listOf("CVC: 123"), listOf("CVV2 1234"), listOf("CVV", "123"), listOf("123", "CVC"),
            listOf("4111 1111 1111 1111  12/27"), listOf("4111111111111111"), listOf("Карта 5555-5555-5555-4444"), listOf("4111", "1111", "1111", "1111"),
            listOf("Код подтверждения", "482913"), listOf("Код подтверждения", "482 913"), listOf("Введите код из СМС", "Никому его не сообщайте", "482913"),
            listOf("Код подтверждения", "4", "8", "2", "9", "1", "3"), listOf("482913", "Код для входа"), listOf("Пароль: qwerty12"), listOf("Код подтверждения", "G-482913"),
        )
        for (computer in listOf(false, true)) {
            val guard = CloudScreenGuard(CloudModel("Claude", computer = computer, trusted = { true }) { true }, FakeUserGate())
            for (s in secrets) {
                assertTrue(s.toString(), shows(*s.toTypedArray()))
                val screen = TreeCompressor.compress(snap("com.site", header, *s.mapIndexed { i, t -> node(i + 1, 300 + i * 110, text = t) }.toTypedArray()))
                assertEquals(s.toString(), CloudScreenGuard.SECRET_SCREEN, guard.refusal(screen) { "site" })
            }
        }
        for (t in listOf("Код: 482 913", "482 913 is your code", "CVV 123", "4111 1111 1111 1111")) assertTrue(t, SecretScreen.code(t))
    }

    @Test fun pricesPhonesDatesAndOrdersAreNoSecrets() {
        for (s in listOf(
            listOf("4 900 ₽"), listOf("Итого 482 913 ₽"), listOf("Промокод", "4900 ₽"), listOf("+7 999 482-91-33"), listOf("8 800 555 35 35"), listOf("+359 888 123 456"),
            listOf("Код страны", "+359 888 123 456"), listOf("24.12.2026"), listOf("24-12-26"), listOf("Введите код", "24-12-26"), listOf("Введите код", "4 900 ₽"),
            listOf("Введите код", "+7 999 482-91-33"), listOf("Заказ 482913 доставлен"), listOf("Номер заказа", "482913"), listOf("Заказ № 482 913"),
            listOf("Код города", "4832"), listOf("Почтовый код", "10001"), listOf("Трек 80081234567890123"), listOf("IMEI 356938035643809"),
            listOf("4111 1111 1111 1112"), listOf("•••• 1111"), listOf("12 345 678 просмотров"), listOf("Пароль: не менее 8 символов"),
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9"),
        )) assertFalse(s.toString(), shows(*s.toTypedArray()))
    }

    // ---- 4. a path's label -------------------------------------------------------------------------------------------------

    private fun recorded(label: String): Skill {
        PathDemo.clear()
        PathDemo.start(null, false)
        PathDemo.feed(DemoEvent(DemoEvent.Kind.WINDOW, "com.whatsapp", at = 1))
        PathDemo.feed(DemoEvent(DemoEvent.Kind.CLICK, "com.whatsapp", listOf(label), at = 2))
        val s = PathDemo.finish().skill!!
        // As it comes back from the disk.
        return SkillJson.parse(SkillJson.encode(s), points = true)
    }

    private fun finds(was: String, now: String): Boolean {
        val find = recorded(was).steps.filterIsInstance<SkillStep.Tap>().single().find
        return SkillMatch.exact(TreeCompressor.compress(snap("com.whatsapp", node(1, 300, text = now, click = true))), find) != null
    }

    @Test fun aGroupIsNotThePersonItStartsWith() {
        assertFalse(finds("Мама, вчера", "Мама, папа, вчера"))
        assertFalse(finds("Мама", "Мама, папа, вчера"))
        assertFalse(finds("Мама, папа", "Мама, вчера"))
        assertEquals(PathLabel.Same.NO, PathLabel.same("Мама, вчера", "Мама, папа, вчера"))
        for ((was, now) in listOf(
            "Корзина (2)" to "Корзина (3)", "Корзина" to "Корзина (3)", "Мама, привет, 12:30" to "Мама, пока, 14:05", "Мама, вчера" to "Мама, 14:05", "Мама, вчера" to "Мама",
            "Чаты, 5 непрочитанных" to "Чаты, 1 непрочитанное", "Иван, директор" to "Иван, директор", "Мама, привет, 12:30" to "Мама, 2 новых, пока, 14:05",
        )) assertTrue("$was -> $now", finds(was, now))
        // Two rows that both may be it: the owner is asked, none is touched.
        val find = recorded("Мама, привет, 12:30").steps.filterIsInstance<SkillStep.Tap>().single().find
        val two = snap("com.whatsapp", node(1, 300, text = "Мама, папа, вчера", click = true), node(2, 420, text = "Мама, пока, 14:05", click = true))
        assertNull(SkillMatch.exact(TreeCompressor.compress(two), find))
    }

    // ---- 7. a PIN in a path --------------------------------------------------------------------------------------------------

    @Test fun aPinPadIsNeverRecorded() {
        fun steps(text: String?, id: String? = null): Int {
            PathDemo.clear()
            PathDemo.start(null, false)
            PathDemo.feed(DemoEvent(DemoEvent.Kind.WINDOW, "com.x", at = 1))
            PathDemo.feed(DemoEvent(DemoEvent.Kind.CLICK, "com.x", listOf("Меню"), at = 2))
            PathDemo.feed(DemoEvent(DemoEvent.Kind.CLICK, "com.x", listOfNotNull(text), viewId = id, at = 3))
            return PathDemo.finish().skill!!.steps.size
        }
        for (l in listOf("5", "5, JKL", "5 JKL", "1, кнопка", "кнопка, 1", "Цифра пять", "цифра 5", "digit five", "2, абвг", "0, +", "Клавиша 7")) assertEquals(l, 2, steps(l))
        for ((l, id) in listOf("Символ" to "com.x:id/digit_5", "Клавиша" to "com.x:id/key5", "JKL" to "com.x:id/pin_button_5", "•" to "com.x:id/btn_5", "JKL" to "com.x:id/digitFive")) {
            assertEquals("$l $id", 2, steps(l, id))
        }
        for ((l, id) in listOf("Урок 3" to null, "Группа 7Б" to null, "7 класс" to null, "Далее" to "com.x:id/btn_2", "Пять минут" to null, "Журнал" to "com.x:id/tab_3", "Новости" to "com.x:id/hotkey_list")) {
            assertEquals("$l $id", 3, steps(l, id))
        }
    }

    // ---- 8. the spoken yes -----------------------------------------------------------------------------------------------------

    @Test fun aYesWithASoftWordIsConsentAndTheSoftWordAloneIsNot() {
        for (s in listOf("да, хорошо", "хорошо, да", "ну да", "ага, да", "да, ага", "угу, да", "да-да", "да, да", "ну да, отправляй", "да, ок", "да, верно", "Да, хорошо, отправляй")) {
            assertEquals(s, ConfirmAnswer.YES, ConfirmAnswerParser.parse(s, SpeechLang.RU))
        }
        for (s in listOf("хорошо", "ну", "ага", "угу", "ок", "ну хорошо", "ага, хорошо", "ну конечно", "ага, конечно", "да ну", "да ладно", "да уж", "да хорошо бы", "ну да?", "верно", "хорошо, отправь потом")) {
            assertEquals(s, ConfirmAnswer.UNKNOWN, ConfirmAnswerParser.parse(s, SpeechLang.RU))
        }
        for (s in listOf("ну да, нет", "ага, не да", "да нет, хорошо")) assertEquals(s, ConfirmAnswer.NO, ConfirmAnswerParser.parse(s))
    }

    // ---- 10. what was confirmed is what is pressed --------------------------------------------------------------------------------

    private fun chat(who: String) = snap(
        "org.telegram.messenger", node(0, 0, text = who), node(1, 2200, text = "привет", edit = true, click = true, right = 900), node(2, 2200, desc = "Отправить", click = true, left = 900),
    )

    @Test fun anotherChatWithTheSameFirstWordStops() = runTest {
        for ((a, b) in listOf("Мама, работа" to "Мама, дом", "Иван — юрист" to "Иван — клиент", "Мама" to "Мама, дом", "Мама, работа, в сети" to "Мама, дом, в сети")) {
            val r = run(chat(a), "tap", """{"index":3}""", after = chat(b))
            assertFalse("$a -> $b", r.did("tap("))
            assertTrue(r.output, r.output.startsWith("STOPPED"))
        }
        for ((a, b) in listOf(
            "Мама, был(а) недавно" to "Мама, в сети", "Мама, работа" to "Мама, работа, печатает…", "Мама" to "Мама, online", "Мама, была вчера в 12:30" to "Мама, записывает голосовое сообщение…",
            "Рабочий чат, 25 участников, 3 в сети" to "Рабочий чат, 25 участников, 4 в сети", "Mom, last seen today at 5:10 PM" to "Mom, typing...",
        )) assertTrue("$a -> $b", run(chat(a), "tap", """{"index":3}""", after = chat(b)).did("tap("))
    }

    @Test fun anotherChatInTheBrowserStops() = runTest {
        fun page(who: String, status: String = "в сети", url: String = "web.telegram.org") = snap(
            "com.android.chrome", node(0, 0, text = url, id = "com.android.chrome:id/url_bar", edit = true, click = true), node(1, 120, text = who), node(2, 230, text = status),
            node(3, 1000, text = "Отправить", click = true),
        )
        val args = """{"index":4}"""
        assertTrue(run(page("Чат с Иваном"), "tap", args, after = page("Чат с Иваном", "печатает…")).did("tap("))
        assertFalse(run(page("Чат с Иваном"), "tap", args, after = page("Чат с Петром")).did("tap("))
        assertFalse(run(page("Чат с Иваном"), "tap", args, after = page("Чат с Иваном", url = "evil.example")).did("tap("))
    }

    @Test fun anotherSumStops() = runTest {
        fun pay(sum: String, button: String = "Оплатить") = snap("com.shop", node(0, 300, text = "Итого $sum"), node(1, 1000, text = button, click = true))
        for (b in listOf("Оплатить", "Оформить", "Подтвердить")) {
            assertFalse(b, run(pay("490 ₽", b), "tap", """{"index":2}""", after = pay("49 000 ₽", b)).did("tap("))
            assertTrue(b, run(pay("490 ₽", b), "tap", """{"index":2}""", after = pay("490 ₽", b)).did("tap("))
        }
        fun bare(sum: String) = snap("com.shop", node(0, 300, text = sum), node(1, 1000, text = "Оплатить", click = true))
        val r = run(bare("490 ₽"), "tap", """{"index":2}""", after = bare("4 900 ₽"))
        assertFalse(r.did("tap("))
        assertTrue(r.output, r.output.startsWith("STOPPED"))
    }

    // ---- needless cards ------------------------------------------------------------------------------------------------------------

    @Test fun openingAChatAVideoOrAListAsksNothing() = runTest {
        val whatsapp = "com.whatsapp"
        val telegram = "org.telegram.messenger"
        val youtube = "com.google.android.youtube"
        for ((pkg, l) in listOf(
            telegram to "Иван, отправить фото?, 12:30", telegram to "Магазин, Ваш заказ оплачен, 12:30", whatsapp to "Мама, удалить старые фото?, вчера",
            youtube to "Как удалить обои со стены — 12 минут", youtube to "Что купить в Икее, 1,2 млн просмотров", "com.x" to "Как оплатить заказ",
            "com.android.settings" to "Разрешения приложений",
        )) {
            val r = tapped(pkg, l)
            assertEquals("$pkg $l", emptyList<RiskCategory>(), r.cards)
            assertTrue(l, r.did("tap("))
        }
        // A row whose words are its children, as WhatsApp and Telegram lay it out.
        fun row(vararg words: String) = snap(
            whatsapp, header, node(1, 300, click = true, kids = words.mapIndexed { i, w -> node(i, 310, text = w, path = listOf(1, i)) }),
        )
        assertTrue(run(row("Магазин", "Ваш заказ оплачен", "12:30"), "tap", """{"index":2}""").did("tap("))
    }

    @Test fun theSameWordsOnAButtonStillAsk() = runTest {
        for ((pkg, l, c) in listOf(
            Triple("org.telegram.messenger", "Отправить", RiskCategory.SEND), Triple("org.telegram.messenger", "Оплатить 500 ₽", RiskCategory.MONEY),
            Triple("com.whatsapp", "Удалить чат", RiskCategory.DELETE), Triple("com.whatsapp", "Удалить, 12:30", RiskCategory.DELETE),
            Triple("com.google.android.youtube", "Удалить видео", RiskCategory.DELETE), Triple("com.google.android.youtube", "Купить за 299 ₽", RiskCategory.MONEY),
            Triple("com.google.android.youtube", "Удалить, 5 минут", RiskCategory.DELETE), Triple("com.x", "Как обычно: оплатить 500 ₽", RiskCategory.MONEY),
            Triple("com.google.android.permissioncontroller", "Разрешить", RiskCategory.SECURITY), Triple("com.google.android.gm", "Ответить", RiskCategory.SEND),
        )) assertEquals("$pkg $l", listOf(c), tapped(pkg, l).cards)
        // Opening a chat is never told as sending an attachment, even when its name asks.
        val r = tapped("org.telegram.messenger", "Отправить деньги, привет, 12:30")
        assertEquals(1, r.cards.size)
        assertFalse(r.gate.confirms.single().second, "вложение" in r.gate.confirms.single().second)
    }

    @Test fun theSearchOfMapsAndGoogleAsksNothing() = runTest {
        for ((pkg, hint) in listOf("com.google.android.apps.maps" to "Поиск здесь", "com.google.android.googlequicksearchbox" to "Поиск")) {
            val s = snap(pkg, header, node(1, 100, hint = hint, edit = true, click = true))
            val r = run(s, "type_text", """{"index":2,"text":"аптека","submit":true}""")
            assertEquals(pkg, emptyList<RiskCategory>(), r.cards)
            assertTrue(r.did("setText"))
        }
        val message = snap("com.google.android.apps.maps", header, node(1, 100, hint = "Сообщение", edit = true, click = true))
        assertEquals(listOf(RiskCategory.SEND), run(message, "type_text", """{"index":2,"text":"привет","submit":true}""").cards)
    }

    // ---- «написал» -------------------------------------------------------------------------------------------------------------------

    @Test fun wroteToSomeoneIsAClaimOfSending() {
        val screen = TreeCompressor.compress(chat("Иван"))
        for (claim in listOf("Написал Ивану «привет».", "Написал Ивану.", "Я написала маме «привет»", "Написал ему", "Ответил Ивану: «привет».", "Сообщение «привет» доставлено Ивану.")) {
            val ev = RunEvidence().apply { userSaid("напиши Ивану в телеграм привет"); action("Type: Сообщение", true); this.screen = screen }
            assertNotNull(claim, ResultCheck.precheck(claim, true, ev).verdict)
            assertEquals(claim, TaskStatus.PARTIAL, ResultCheck.precheck(claim, true, ev).verdict?.status)
        }
        for (claim in listOf("Написал текст в заметке", "Не написал Ивану", "Иван написал: «привет»", "Написал список покупок")) assertFalse(claim, ResultCheck.claimsSent(claim))
    }
}

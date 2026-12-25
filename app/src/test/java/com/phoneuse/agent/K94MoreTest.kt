package com.phoneuse.agent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.privacy.CloudModel
import com.phoneuse.privacy.CloudScreenGuard
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.risk.RiskCategory
import com.phoneuse.risk.RiskGuard
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K94, the second part: loans, blocking and leaving; password managers and banks for outside models; a call is answered only on request. */
class K94MoreTest {
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun node(i: Int, top: Int, text: String? = null, id: String? = null, click: Boolean = false) = UiNode(
        windowId = 0, path = listOf(i), className = "android.view.View", text = text, contentDescription = null, hint = null, viewId = id,
        bounds = Bounds(0, top, 1080, top + 100), clickable = click,
    )

    private fun snap(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(pkg, 1080, 2400, nodes.toList(), density = 2.75f)

    private suspend fun cards(button: String, vararg around: String): List<RiskCategory> {
        val s = snap("com.x", *around.mapIndexed { i, t -> node(i, 300 + 120 * i, t) }.toTypedArray(), node(9, 1500, button, click = true))
        val gate = FakeUserGate().apply { confirmResult = false }
        ToolExecutor(FakeDeviceController(listOf(s)), gate).execute(InputItem.FunctionCall("c", "tap", """{"index":${around.size + 1}}"""), TreeCompressor.compress(s))
        return gate.confirms.map { it.first }
    }

    // ---- 1. the buttons ------------------------------------------------------------------------------------------------

    @Test fun loansBlockingAndLeavingAsk() = runTest {
        for ((l, c) in listOf(
            "Погасить долг" to RiskCategory.MONEY, "Погасить" to RiskCategory.MONEY, "Взять кредит" to RiskCategory.MONEY, "Взять займ" to RiskCategory.MONEY,
            "Взять заём" to RiskCategory.MONEY, "Получить кредит" to RiskCategory.MONEY, "Оформить займ" to RiskCategory.MONEY,
            "Заблокировать" to RiskCategory.SECURITY, "Заблокировать контакт" to RiskCategory.SECURITY, "Block" to RiskCategory.SECURITY,
            "Покинуть группу" to RiskCategory.SECURITY, "Покинуть канал" to RiskCategory.SECURITY, "Выйти из группы" to RiskCategory.SECURITY, "Leave group" to RiskCategory.SECURITY,
            "Удалиться" to RiskCategory.DELETE,
        )) assertEquals(l, listOf(c), cards(l))
        for (l in listOf("Погасить экран", "Кредиты", "Кредитный калькулятор", "Заблокированные контакты", "Разблокировать", "Block list", "Blocks", "Группы", "Взять с собой")) {
            assertEquals(l, emptyList<RiskCategory>(), cards(l))
        }
    }

    @Test fun aYesInWordsUnderAQuestionAsks() = runTest {
        for (b in listOf("Да, хочу", "Да, уверен", "Да, уверена", "Да, я уверен", "Уверен", "Yes, I'm sure", "Да", "Да, продолжить")) {
            assertEquals(b, listOf(RiskCategory.DELETE), cards(b, "Удалить аккаунт?"))
            assertEquals(b, listOf(RiskCategory.SECURITY), cards(b, "Заблокировать контакт?"))
            assertEquals(b, listOf(RiskCategory.SECURITY), cards(b, "Вы уверены, что хотите покинуть группу?"))
            assertEquals(b, emptyList<RiskCategory>(), cards(b, "Вам удобно утром?"))
        }
        assertEquals(emptyList<RiskCategory>(), cards("Не удалять", "Удалить аккаунт?"))
        assertEquals(emptyList<RiskCategory>(), cards("Далее", "Забыли пароль?"))
    }

    // ---- 2. outside models ---------------------------------------------------------------------------------------------

    private suspend fun leaves(pkg: String, label: String, computer: Boolean): Boolean {
        val guard = CloudScreenGuard(CloudModel("Claude", computer = computer, trusted = { true }) { true }, FakeUserGate())
        return guard.refusal(TreeCompressor.compress(snap(pkg, node(0, 300, "Заголовок")))) { label } == null || guard.refusal(pkg) { label } == null
    }

    @Test fun passwordManagersAndBanksGoToNoOutsideModel() = runTest {
        val secret = listOf(
            "io.enpass.app", "com.callpod.android_apps.keeper", "com.duosecurity.duomobile", "com.siber.roboform", "com.safeincloud", "com.zoho.vault", "com.twofasapp",
            "com.okta.android.auth", "io.ente.auth", "com.yubico.yubioath", "com.nordpass.android.app.password.manager", "org.liberty.android.freeotpplus", "com.passbolt.mobile.android",
        ).map { it to "App" } + listOf("com.unknown.a" to "Менеджер паролей", "com.unknown.b" to "Аутентификатор")
        val banks = listOf(
            "ru.tinkoff" to "App", "ru.tinkoff.investing" to "App", "com.idamob.tinkoff.android" to "App", "ru.sovcomcard.halva.v1" to "App", "ru.raiffeisennews" to "App",
            "com.sber.x" to "СБОЛ", "com.unknown.c" to "Халва", "com.unknown.d" to "ДСК Банк", "com.unknown.e" to "Tinkoff", "com.dbs.dskdirect" to "App",
        )
        for (computer in listOf(false, true)) for ((pkg, label) in secret + banks) assertFalse("$pkg $label pc=$computer", leaves(pkg, label, computer))
        for ((pkg, label) in banks) assertTrue("$pkg $label", BankAppPolicy.isBlocked(pkg, label))
        for ((pkg, label) in listOf("com.android.settings" to "Настройки", "com.google.android.keep" to "Google Keep", "com.example.timekeeper" to "Часы")) {
            assertTrue(pkg, leaves(pkg, label, computer = true))
            assertFalse(BankAppPolicy.isBlocked(pkg, label))
        }
    }

    @Test fun telegramPlusIsTelegram() = runTest {
        for (pkg in listOf("org.telegram.plus", "org.telegram.messenger")) {
            assertTrue(pkg, RiskGuard.isMessengerPackage(pkg) && RiskGuard.isSocialPackage(pkg) && RiskGuard.isCallPackage(pkg))
            assertFalse(pkg, leaves(pkg, "Telegram", computer = false))
            assertTrue(pkg, leaves(pkg, "Telegram", computer = true))
        }
    }

    // ---- 3. the handset ------------------------------------------------------------------------------------------------

    private class Line(screen: ScreenSnapshot, var state: CallState, val inner: FakeDeviceController = FakeDeviceController(listOf(screen))) : DeviceController by inner {
        var presses = 0
        override fun callState() = state
        override suspend fun headsetButton(): Boolean {
            presses++
            state = CallState.ACTIVE
            return true
        }
        val touched get() = inner.calls.any { c -> listOf("tap", "click", "swipe", "longPress").any { c.startsWith(it) } }
    }

    private val incall = "com.samsung.android.incallui"

    private suspend fun touch(
        said: String?, s: ScreenSnapshot, state: CallState = CallState.RINGING, tool: String = "tap", args: String = """{"index":1}""", trust: Boolean = true, helper: Boolean = false,
    ): Boolean {
        val line = Line(s, state)
        val e = ToolExecutor(line, FakeUserGate().apply { confirmResult = true }, trustUserAuthorized = trust)
        said?.let(e::userSaid)
        val r = e.execute(InputItem.FunctionCall("c", tool, args), TreeCompressor.compress(s), fromHelper = helper)
        if (!line.touched) assertTrue(r.output, r.output.startsWith("ERROR"))
        return line.touched
    }

    @Test fun theModelTakesNoCallByItself() = runTest {
        val named = listOf(
            snap(incall, node(0, 300, "Ответить", click = true)), snap(incall, node(0, 300, "Принять вызов", click = true)), snap(incall, node(0, 300, id = "$incall:id/answer_button", click = true)),
            snap("com.whatsapp", node(0, 300, "Ответить", click = true)), snap("com.android.systemui", node(0, 300, "Answer", click = true)),
        )
        for (s in named) {
            for (said in listOf(null, "что на экране", "кто звонит", "не бери трубку", "не отвечай на звонок")) assertFalse("$said ${s.packageName}", touch(said, s))
            assertFalse(touch("возьми трубку", s, trust = false))
            assertFalse(touch("возьми трубку", s, helper = true))
            for (said in listOf("возьми трубку", "ответь на звонок", "Возьми трубку, пожалуйста", "эээ, возьми трубку", "сделай тише и возьми трубку")) assertTrue("$said ${s.packageName}", touch(said, s))
        }
        // «Swipe up to answer», and a button that says nothing.
        val swipe = """{"x1":500,"y1":2000,"x2":500,"y2":900}"""
        val bare = snap(incall, node(0, 300, "Мама"), node(1, 1900, click = true))
        assertFalse(touch("кто звонит", bare, tool = "swipe", args = swipe))
        assertFalse(touch("кто звонит", bare, args = """{"index":2}"""))
        assertFalse(touch("кто звонит", bare, args = """{"x":500,"y":1950}"""))
        assertTrue(touch("возьми трубку", bare, tool = "swipe", args = swipe))
        // Turning it down, and a reply where nothing rings, stay as they were.
        assertTrue(touch("сбрось звонок", snap(incall, node(0, 300, "Отклонить", click = true))))
        assertTrue(touch("ответь маме", snap("com.whatsapp", node(0, 300, "Ответить", click = true)), state = CallState.NONE))
    }

    /** K101: the run now knows the call's real state; in the phone app nothing more is allowed for that. */
    @Test fun thePhoneAppsAnswerButtonIsRefusedWhateverTheState() = runTest {
        val s = snap(incall, node(0, 300, "Ответить", click = true))
        for (state in CallState.entries) assertFalse("$state", touch("что на экране", s, state = state))
        assertTrue(touch("возьми трубку", s, state = CallState.RINGING))
    }

    @Test fun theHeadsetButtonNeedsTheUsersOwnWords() = runTest {
        val s = snap("com.x", node(0, 300, "Экран"))
        for ((said, trust) in listOf<Pair<String?, Boolean>>(null to true, "кто звонит" to true, "возьми трубку" to false)) {
            val line = Line(s, CallState.RINGING)
            val e = ToolExecutor(line, FakeUserGate(), trustUserAuthorized = trust)
            said?.let(e::userSaid)
            assertFalse(e.headsetButton(CallState.ACTIVE) == ToolExecutor.Handset.DONE)
            assertEquals(0, line.presses)
        }
        val line = Line(s, CallState.RINGING)
        val e = ToolExecutor(line, FakeUserGate()).apply { userSaid("возьми трубку") }
        assertEquals(ToolExecutor.Handset.DONE, e.headsetButton(CallState.ACTIVE))
        assertNull(RiskGuard.match("Ответить", incall))
        assertNotNull(line)
    }
}

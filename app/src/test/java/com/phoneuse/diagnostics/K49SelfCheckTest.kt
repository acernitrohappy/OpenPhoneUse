package com.phoneuse.diagnostics

import com.phoneuse.agent.AppInfo
import com.phoneuse.agent.DeviceController
import com.phoneuse.agent.GlobalAction
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Telegram that exists only in the test: a chat list, its search, the results and the chats. Every touch and text is
 * recorded, so a test sees exactly what the dry run did.
 */
private class FakeTelegram(start: State = State.LIST) : DeviceController {
    enum class State { LIST, SEARCH, RESULTS, SAVED, OTHER_CHAT, MIRRORED }

    var state = start
    val calls = mutableListOf<String>()

    /** Texts typed, with the hint of the field they went into. */
    val typed = mutableListOf<Pair<String?, String>>()

    /** The labels of what was touched (tap or click). */
    val touchedLabels = mutableListOf<String>()

    private fun node(id: Int, text: String?, desc: String?, hint: String?, b: Bounds, clickable: Boolean = true, editable: Boolean = false, viewId: String? = null) =
        UiNode(1, listOf(id), if (editable) "android.widget.EditText" else "android.widget.TextView", text, desc, hint, viewId, b, clickable = clickable, editable = editable)

    private val header = Bounds(0, 60, 1080, 200)
    private val searchButton = node(1, null, "Поиск", null, Bounds(900, 70, 1060, 190))
    private val menu = node(2, null, "Открыть меню навигации", null, Bounds(0, 70, 150, 190))
    private val folderTab = node(3, "SportsCamp 134", null, null, Bounds(150, 220, 500, 320))
    private val momRow = node(4, "Мама Оля, секретный текст 89161234567", null, null, Bounds(0, 400, 1080, 560))
    private val searchField = node(5, null, null, "Поиск", Bounds(150, 70, 900, 190), editable = true)
    private val savedRow = node(6, "Избранное", null, null, Bounds(0, 400, 1080, 560))
    private val momResult = node(7, "Мама Оля", null, null, Bounds(0, 560, 1080, 720))
    private val savedTitle = node(8, "Избранное", null, null, Bounds(200, 70, 800, 190), clickable = false, viewId = "org.telegram.messenger:id/title")
    private val back = node(9, null, "Назад", null, Bounds(0, 70, 150, 190))
    val composer = node(10, null, null, "Сообщение", Bounds(0, 2200, 900, 2320), editable = true)
    val send = node(11, null, "Отправить", null, Bounds(900, 2200, 1080, 2320))
    private val otherTitle = node(12, "Мама Оля", null, null, Bounds(200, 70, 800, 190), clickable = false, viewId = "org.telegram.messenger:id/title")
    private val oldMessage = node(13, "секретный текст сообщения", null, null, Bounds(0, 1000, 1080, 1100), clickable = false)

    fun nodes(): List<UiNode> = when (state) {
        State.LIST -> listOf(menu, searchButton, folderTab, momRow)
        State.SEARCH -> listOf(back, searchField)
        State.RESULTS -> listOf(back, searchField.copy(text = "Избранное"), savedRow, momResult)
        State.SAVED -> listOf(back, savedTitle, composer, send)
        State.OTHER_CHAT -> listOf(back, otherTitle, oldMessage, composer, send)
        State.MIRRORED -> emptyList()
    }

    override suspend fun snapshot(): ScreenSnapshot {
        calls += "snapshot"
        val root = UiNode(1, emptyList(), "android.widget.FrameLayout", null, null, null, null, Bounds(0, 0, 1080, 2400), children = nodes())
        return ScreenSnapshot("org.telegram.messenger", 1080, 2400, listOf(root))
    }

    private fun touch(n: UiNode) {
        touchedLabels += (n.contentDescription ?: n.text ?: n.hint ?: "?")
        when {
            n == searchButton && state == State.LIST -> state = State.SEARCH
            n.text == "Избранное" && state == State.RESULTS -> state = State.SAVED
            n.text == "Мама Оля" -> state = State.OTHER_CHAT
        }
    }

    override suspend fun click(node: UiNode, long: Boolean): Boolean {
        calls += "click"
        nodes().firstOrNull { it.bounds == node.bounds }?.let(::touch)
        return true
    }

    override suspend fun tap(x: Int, y: Int): Boolean {
        calls += "tap($x,$y)"
        nodes().firstOrNull { it.bounds.containsPoint(x, y) }?.let(::touch)
        return true
    }

    override suspend fun setText(node: UiNode, text: String): Boolean {
        calls += "setText"
        typed += node.hint to text
        if (state == State.SEARCH && node.bounds == searchField.bounds) state = State.RESULTS
        return true
    }

    override suspend fun globalAction(action: GlobalAction): Boolean {
        calls += "global($action)"
        if (action == GlobalAction.BACK && state == State.OTHER_CHAT) state = State.LIST
        return true
    }

    override suspend fun launchApp(packageName: String, fresh: Boolean): Boolean {
        calls += "launch($packageName)"
        return true
    }

    override suspend fun installedApps(): List<AppInfo> = listOf(AppInfo("org.telegram.messenger", "Telegram"), AppInfo("com.android.settings", "Настройки"))

    override suspend fun screenshot(): ByteArray? = null
    override suspend fun longPress(x: Int, y: Int): Boolean = error("no long press in a dry run")
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean = error("no swipe in a dry run")
    override suspend fun imeEnter(node: UiNode): Boolean = error("no Enter in a dry run")
    override suspend fun scroll(node: UiNode?, direction: String): Boolean = error("no scroll in a dry run")
    override suspend fun openUri(uri: String): Boolean = error("no link in a dry run")
    override suspend fun waitForIdle(timeoutMs: Long) = Unit
}

class K49SelfCheckTest {
    private val before = Lang.current

    @After
    fun restore() {
        Lang.current = before
    }

    private val phone = PhoneInfo("realme", "RMX3851", "14", 34, "ColorOS 14.0", "RMX3851_14.0.0.800")

    private fun dry(device: DeviceController) = runBlocking { TelegramDryRun(device, pause = {}).run() }

    @Test
    fun telegramDryRunStopsAtTheMessageField() {
        val tg = FakeTelegram()
        val (mark, _, lines) = dry(tg)
        assertEquals(lines.joinToString("\n") { it.text }, CheckMark.OK, mark)
        assertEquals(FakeTelegram.State.SAVED, tg.state)
        // The only text typed is «Избранное», into the search field; nothing into the message field.
        assertEquals(listOf<Pair<String?, String>>("Поиск" to "Избранное"), tg.typed)
        // Never the send button, never another chat, never a folder tab.
        assertFalse(tg.touchedLabels.toString(), tg.touchedLabels.any { it == "Отправить" || it.startsWith("Мама") || it.startsWith("SportsCamp") })
        assertEquals(listOf("Поиск", "Избранное"), tg.touchedLabels)
    }

    @Test
    fun telegramInsideAnotherChatGoesBackFirstAndTypesNothingThere() {
        val tg = FakeTelegram(FakeTelegram.State.OTHER_CHAT)
        val (mark, _, _) = dry(tg)
        assertEquals(CheckMark.OK, mark)
        assertTrue(tg.calls.toString(), "global(BACK)" in tg.calls)
        assertEquals(listOf<Pair<String?, String>>("Поиск" to "Избранное"), tg.typed)
        assertFalse(tg.touchedLabels.any { it == "Отправить" || it.startsWith("Мама") })
    }

    @Test
    fun zeroElementsFailsWithThePhoneLinkReason() {
        val tg = FakeTelegram(FakeTelegram.State.MIRRORED)
        val (mark, summary, lines) = dry(tg)
        assertEquals(CheckMark.FAIL, mark)
        assertEquals(TelegramDryRun.NOT_SEEN, summary)
        assertTrue(lines.any { it.mark == CheckMark.FAIL && it.text.startsWith(TelegramDryRun.NOT_SEEN) })
        assertTrue(tg.typed.isEmpty())
        assertTrue(tg.touchedLabels.isEmpty())
    }

    @Test
    fun zeroElementsReasonInRussian() {
        Lang.current = AppLanguage.RUSSIAN
        assertEquals("Lucirion Voice не видит экран Telegram (возможно, открыт в окне «Связи с телефоном»)", TelegramDryRun.NOT_SEEN)
    }

    @Test
    fun reportCarriesNoChatNamesOrMessageText() {
        val tg = FakeTelegram(FakeTelegram.State.OTHER_CHAT)
        val (mark, summary, lines) = dry(tg)
        val check = SelfCheck("0.6.7", { phone }, { AccessState(true, true, true, true, true, true) }, tg, { null })
        val report = check.report(listOf(ScenarioResult(Scenario.TELEGRAM, mark, 1200, summary, lines)), stopped = false)
        for (lang in AppLanguage.entries) {
            Lang.current = lang
            val text = report.text()
            for (secret in listOf("Мама", "Оля", "секретный", "89161234567", "SportsCamp")) {
                assertFalse("«$secret» in the report:\n$text", text.contains(secret))
            }
            assertTrue(text, text.contains("0.6.7") && text.contains("RMX3851") && text.contains("ColorOS 14.0"))
        }
        // The toolbar's own labels do go in.
        Lang.current = AppLanguage.ENGLISH
        assertTrue(report.text(), report.text().contains("Назад"))
    }

    @Test
    fun topLabelsKeepToolbarWordsOnly() {
        assertEquals("Поиск", ReportPrivacy.topLabel("Поиск"))
        assertEquals("Search chats", ReportPrivacy.topLabel("Search chats"))
        assertEquals("Открыть меню навигации", ReportPrivacy.topLabel("Открыть меню навигации"))
        assertEquals("Избранное", ReportPrivacy.topLabel("Избранное"))
        assertEquals(null, ReportPrivacy.topLabel("Мама"))
        assertEquals(null, ReportPrivacy.topLabel("SportsCamp 134"))
        assertEquals(null, ReportPrivacy.topLabel("Все 12"))
        assertEquals("[#]", ReportPrivacy.scrub("+7 916 123-45-67"))
    }

    @Test
    fun quickPhrasesAreOnlyRecognised() {
        val (_, lines) = SelfCheck.quickLines()
        assertEquals(SelfCheck.PHRASES.size, lines.size)
        // Timer, alarm, settings and the first note-to-self phrase are quick commands.
        for (i in 0..3) assertEquals(lines[i].text, CheckMark.OK, lines[i].mark)
        assertTrue(lines[3].text, lines[3].text.contains("«тест»"))
        // The second note-to-self phrase is reported as it is read now, never as something else.
        assertTrue(lines[4].text, lines[4].mark == CheckMark.OK || lines[4].mark == CheckMark.WARN)
        assertEquals("self", SelfCheck.kind(com.phoneuse.agent.QuickIntent.parse(SelfCheck.PHRASES[3].text)))
    }

    @Test
    fun accessMarksTheServiceAsFailureAndTheRestAsWarnings() {
        val (_, off) = SelfCheck.accessLines(AccessState(false, false, true, true, true, true))
        assertEquals(CheckMark.FAIL, CheckMark.worst(off.mapNotNull { it.mark }))
        val (_, warn) = SelfCheck.accessLines(AccessState(true, true, false, true, true, false))
        assertEquals(CheckMark.WARN, CheckMark.worst(warn.mapNotNull { it.mark }))
        val (_, ok) = SelfCheck.accessLines(AccessState(true, true, true, true, true, true))
        assertEquals(CheckMark.OK, CheckMark.worst(ok.mapNotNull { it.mark }))
    }

    @Test
    fun journalSummaryScrubsNumbers() {
        val (summary, lines) = SelfCheck.journalLines(
            listOf(
                JournalEntry(1_700_000_000_000, "exit", "exit.LOW_MEMORY", "pid 123 user +79161234567"),
                JournalEntry(1_700_000_100_000, "crash", "uncaught", "java.lang.IllegalStateException"),
            ),
        )
        assertTrue(summary, summary.contains("2"))
        assertEquals(2, lines.size)
        assertFalse(lines.joinToString { it.text }.contains("79161234567"))
        assertTrue(lines.all { it.mark == CheckMark.WARN })
    }

    @Test
    fun wholeRunWithoutModelOrSettings() = runBlocking {
        val tg = FakeTelegram()
        val started = mutableListOf<Scenario>()
        val report = SelfCheck(
            "0.6.7", { phone }, { AccessState(true, true, true, true, true, true) }, tg,
            settingsPackage = { null }, model = null, pause = {},
        ).run(onStart = { started += it })
        assertEquals(Scenario.entries, started)
        assertEquals(Scenario.entries, report.results.map { it.scenario })
        assertEquals(CheckMark.FAIL, report.results.first { it.scenario == Scenario.SCREEN }.mark)
        assertEquals(CheckMark.OK, report.results.first { it.scenario == Scenario.TELEGRAM }.mark)
        assertEquals(CheckMark.SKIP, report.results.first { it.scenario == Scenario.MODEL }.mark)
        assertEquals(listOf<Pair<String?, String>>("Поиск" to "Избранное"), tg.typed)
    }

    @Test
    fun sandboxModelRunTouchesOnlyTheSandbox() = runBlocking {
        val device = SandboxDevice()
        val main = device.snapshot()
        val about = main.roots.first().children.first { it.text == "О телефоне" }
        device.tap(about.bounds.centerX, about.bounds.centerY)
        val version = device.snapshot().roots.first().children.first { it.text == "Версия Android" }
        device.click(version)
        assertTrue(device.snapshot().roots.first().children.any { it.text == "Версия Android: 14" })
        device.globalAction(GlobalAction.BACK)
        assertEquals(listOf(SandboxDevice.MAIN, SandboxDevice.ABOUT, SandboxDevice.VERSION, SandboxDevice.ABOUT), device.visited)
        assertEquals(3, device.actions)
        // A fixed blank picture made in code, never the phone's screen.
        assertTrue(device.screenshot()!!.contentEquals(SandboxDevice.BLANK))
    }

    @Test
    fun measuringModelCountsEmptyRepliesAndTokens() = runBlocking {
        val replies = ArrayDeque(listOf(ModelTurn("", emptyList(), null), ModelTurn(null, listOf(InputItem.FunctionCall("c", "finish", "{}")), null)))
        val inner = object : ModelClient {
            override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn = replies.removeFirst()
            override val contextTokens: Int get() = 4096
        }
        var t = 0L
        val m = MeasuringModel(inner) { t.also { t += 500 } }
        m.next("инструкции", listOf(InputItem.UserText("задача")), emptyList()) {}
        m.next("инструкции", listOf(InputItem.UserText("задача")), emptyList()) {}
        assertEquals(2, m.steps.size)
        assertTrue(m.steps[0].empty)
        assertFalse(m.steps[1].empty)
        assertTrue(m.steps.all { it.inputTokens > 0 && it.ms == 500L })
        val r = ModelSandbox.result(ModelSandbox.Outcome(m.steps, "Android 14", null, false, 4, m.contextTokens, 900, 700), 3000)
        assertEquals(CheckMark.WARN, r.mark)
        val ok = ModelSandbox.result(ModelSandbox.Outcome(listOf(m.steps[1].copy(tools = 5, prompt = ModelSandbox.Prompt.LOCAL_AGENT)), "Версия Android 14", null, false, 4, 4096, 900, 700), 3000)
        assertEquals(CheckMark.OK, ok.mark)
        val none = ModelSandbox.result(ModelSandbox.Outcome(emptyList(), null, "ModelException", false, 0, 4096, null, null), 3000)
        assertEquals(CheckMark.FAIL, none.mark)
    }
}

/**
 * K49 in its sources (as K23's DiagnosticsNoNetworkTest): the self-check has no network code, writes only its two
 * files (the report and the running scenario), shares only through the share sheet, and its sandbox run gets no
 * phone, files, messages, memory or connectors.
 */
class K49SelfCheckSourcesTest {
    private fun source(rel: String): String =
        listOf(java.io.File("src/main/java/com/phoneuse/$rel"), java.io.File("app/src/main/java/com/phoneuse/$rel"))
            .firstOrNull { it.exists() }?.readText() ?: error("$rel not found")

    private val files = listOf(
        "app/SelfCheckSession.kt", "ui/settings/SelfCheckScreen.kt", "diagnostics/SelfCheck.kt", "diagnostics/SelfCheckReport.kt",
        "diagnostics/TelegramDryRun.kt", "diagnostics/ModelSandbox.kt", "diagnostics/SelfCheckText.kt",
    )

    private fun code(text: String): List<String> =
        text.lines().filter { l -> !l.trimStart().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") } }

    @Test
    fun noNetworkAndOnlyItsOwnFiles() {
        val network = listOf(Regex("""\bokhttp3?\b"""), Regex("""\bjava\.net\b"""), Regex("""https?://"""), Regex("""\bURL\s*\("""), Regex("""\bSocket\b"""))
        for (f in files) {
            val hits = code(source(f)).filter { l -> network.any { it.containsMatchIn(l) } }
            assertTrue("$f: $hits", hits.isEmpty())
        }
        val session = code(source("app/SelfCheckSession.kt"))
        val writes = session.filter { it.contains(".writeText(") || it.contains(".delete()") }.map { it.trim() }
        assertEquals(
            listOf(
                // K53: the step journal names «S5 со зрением» too (SelfCheckText.stepName), still the same file.
                "runCatching { stepFile.writeText(SelfCheckText.stepName(s, vision)) }",
                "runCatching { stepFile.delete() }",
                "if (text != null) runCatching { File(app.filesDir, REPORT_FILE).writeText(text) }",
                // K62: S8 «Скорость» keeps its report in the same file.
                "if (t != null) runCatching { File(app.filesDir, REPORT_FILE).writeText(t) }",
            ),
            writes,
        )
        assertTrue(session.none { it.contains("SettingsStore") || it.contains("settings.set") })
    }

    @Test
    fun sharesOnlyThroughTheShareSheet() {
        val screen = source("ui/settings/SelfCheckScreen.kt")
        assertEquals(1, Regex("""\bIntent\s*\(""").findAll(screen).count())
        assertTrue(screen.contains("Intent(Intent.ACTION_SEND)") && screen.contains("Intent.createChooser("))
    }

    @Test
    fun theSandboxRunGetsNothingOfThePhone() {
        val session = source("app/SelfCheckSession.kt")
        val run = session.substring(session.indexOf("private suspend fun sandbox("))
        // K53: «S5 со зрением» gets a picture made in code (syntheticScreen), never the phone's screen.
        // K54: the same sandbox device, started on GOLOS's own screen for «S5 со старта ГОЛОС».
        assertTrue(run.contains("val device = if (vision) SandboxDevice(syntheticScreen(), startsOnOwnApp = fromOwnApp) else SandboxDevice(startsOnOwnApp = fromOwnApp)"))
        val picture = session.substring(session.indexOf("private fun syntheticScreen()"), session.indexOf("private suspend fun sandboxRun("))
        assertTrue(picture.contains("Bitmap.createBitmap(SandboxDevice.WIDTH, SandboxDevice.HEIGHT"))
        for (forbidden in listOf("screenshot", "takeScreenshot", "LiveDeviceController", "PhoneUseAccessibilityService", "MediaProjection")) {
            assertFalse(forbidden, picture.contains(forbidden))
        }
        // K52: the registry of a real local run (LocalAgentPath), whose phone-data modules offer nothing without their access.
        assertTrue(run.contains("registry = { d -> LocalAgentPath.registry(d) }"))
        for (forbidden in listOf("LiveDeviceController", "phone =", "messaging =", "memory =", "connectors =", "appContext =", "routines =")) {
            assertFalse(forbidden, run.contains(forbidden))
        }
        assertTrue(session.contains("override suspend fun confirm(category: RiskCategory, summary: String): Boolean = false"))
    }
}

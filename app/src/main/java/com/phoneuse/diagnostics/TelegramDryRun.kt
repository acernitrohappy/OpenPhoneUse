package com.phoneuse.diagnostics

import com.phoneuse.agent.DeviceController
import com.phoneuse.agent.GlobalAction
import com.phoneuse.agent.MessengerGuard
import com.phoneuse.agent.ServiceUnavailableException
import com.phoneuse.agent.SettleKind
import com.phoneuse.i18n.tr
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One window of a read screen, for the report: its type («app», «system»…), its package and how many nodes it has. */
data class WindowLine(val type: String, val packageName: String?, val nodes: Int)

/**
 * GOLOS K49, scenario S4: the «Избранное» route of K45 ([com.phoneuse.agent.QuickPath]'s note to oneself) run dry on
 * the phone, without the model. K84: the result is the user's own «Избранное» under «Чаты», never a bot or a channel of the
 * global search that goes by the same name ([MessengerGuard.isRecipient]). Telegram is opened, its screen read (windows, nodes, elements after compression, the
 * top bar's button labels), «назад» to the chat list when it reopened inside a chat, the search opened, «Избранное»
 * typed into the search field, the result found and opened, the message field found — and there it stops.
 *
 * What it may touch, and nothing else: the search button, the search field (only a field named as search, never the
 * message field: [MessengerGuard.composer] must not be it), the row whose title is «Избранное» / «Saved Messages»,
 * and the system Back. Every touch is first judged by [MessengerGuard.Watch] as a model's would be; nothing is typed
 * into the message field and the send button is never touched. The report gets only counts, package names, the
 * stage and toolbar labels that [ReportPrivacy.topLabel] lets through.
 */
class TelegramDryRun(
    private val device: DeviceController,
    /** Waits between looks at the screen (tests pass a no-op). */
    private val pause: suspend (Long) -> Unit,
    /** The windows of the screen as the system lists them; null derives them from the snapshot. */
    private val windows: (suspend () -> List<WindowLine>?)? = null,
) {
    /** What the dry run did, for the tests: every touch and every text it typed, by kind. */
    val touched = mutableListOf<String>()

    private val lines = mutableListOf<CheckLine>()

    /** The chat's title as it is typed into the search: «Избранное». */
    private val saved: String = MessengerGuard.SELF_TITLES.first()
    private val watch = MessengerGuard.Watch(MessengerGuard.Task.self())

    private fun ok(text: String) { lines += CheckLine(text, CheckMark.OK) }
    private fun info(text: String) { lines += CheckLine(text) }

    private fun fail(stage: String, why: String = ""): Pair<CheckMark, String> {
        lines += CheckLine(stage + if (why.isNotEmpty()) " — $why" else "", CheckMark.FAIL)
        return CheckMark.FAIL to stage
    }

    /** Runs it; returns the scenario's mark, its one-line summary and its lines. */
    suspend fun run(): Triple<CheckMark, String, List<CheckLine>> {
        val (mark, summary) = try {
            route()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServiceUnavailableException) {
            fail(tr("The accessibility service is off", "접근성 서비스가 꺼져 있어요"))
        } catch (e: Exception) {
            fail(tr("Error: ${e.javaClass.simpleName}", "오류: ${e.javaClass.simpleName}"))
        }
        return Triple(mark, summary, lines.toList())
    }

    private suspend fun read(): Pair<ScreenSnapshot, CompressedScreen> {
        val s = device.snapshot()
        return s to TreeCompressor.compress(s)
    }

    private suspend fun look(): Pair<ScreenSnapshot, CompressedScreen> {
        pause(LOOK_MS)
        return read()
    }

    private suspend fun route(): Pair<CheckMark, String> {
        val apps = device.installedApps()
        val app = apps.firstOrNull { MessengerGuard.isTelegram(it.packageName) }
            ?: run {
                lines += CheckLine(tr("Telegram is not installed: skipped", "텔레그램이 설치되어 있지 않아 건너뛰었어요"), CheckMark.SKIP)
                return CheckMark.SKIP to tr("Telegram is not installed", "텔레그램이 없어요")
            }
        info(tr("Telegram: ${app.packageName}", "텔레그램: ${app.packageName}"))
        touched += "launch"
        if (!device.launchApp(app.packageName)) return fail(tr("Telegram did not open", "텔레그램이 열리지 않았어요"))
        device.settleAfterAction(null, SettleKind.APP)
        var (snap, screen) = read()
        // Telegram draws its list a moment after it opens.
        var looks = 0
        while (looks < OPEN_LOOKS && !visible(snap, screen)) {
            looks++
            val next = look()
            snap = next.first
            screen = next.second
        }
        describe(snap, screen)
        if (!visible(snap, screen)) {
            return fail(NOT_SEEN, tr("package: ${snap.packageName ?: "none"}, elements: ${screen.elements.size}", "패키지: ${snap.packageName ?: "없음"}, 요소: ${screen.elements.size}"))
        }
        watch.seen("open_app", "", screen)

        // Reopened inside a chat (or a group's topics): back to the chat list, as QuickPath does.
        var backs = 0
        while (backs < BACK_LOOKS && !MessengerGuard.chatOpen(watch.task, screen) && MessengerGuard.insideChat(screen)) {
            backs++
            touched += "back"
            device.globalAction(GlobalAction.BACK)
            val next = look()
            snap = next.first
            screen = next.second
            if (!visible(snap, screen)) return fail(NOT_SEEN, tr("after Back", "뒤로 간 뒤"))
        }
        if (backs > 0) ok(tr("Back to the chat list: $backs", "채팅 목록으로 뒤로: $backs"))

        if (!MessengerGuard.chatOpen(watch.task, screen)) {
            val search = MessengerGuard.searchButton(screen) ?: return fail(tr("Search button not found", "검색 버튼을 찾지 못했어요"))
            ok(tr("Search button found", "검색 버튼을 찾았어요"))
            screen = touch(search, screen, "search") ?: return fail(tr("The search did not open", "검색이 열리지 않았어요"))
            val field = MessengerGuard.searchField(screen)
            // Only a field named as search: never the message field of a chat.
            if (field == null || field == MessengerGuard.composer(screen)) return fail(tr("Search field not recognised", "검색 칸을 알아보지 못했어요"))
            val node = screen.elements.getValue(field)
            touched += "type:$saved"
            if (!device.setText(node, saved)) return fail(tr("Could not type into the search field", "검색 칸에 입력하지 못했어요"))
            ok(tr("Typed «$saved» into the search", "검색에 «$saved» 입력"))
            device.settleAfterAction(screen.text)
            var row: Int? = null
            var tries = 0
            while (row == null && tries <= RESULT_LOOKS) {
                if (tries > 0) pause(LOOK_MS)
                tries++
                screen = read().second
                row = MessengerGuard.row(watch.task, screen)
            }
            if (row == null) {
                // K84: what the results held, for the owner to send back: counts and the section only, never a name.
                val global = if (MessengerGuard.foreignFrom(screen) != null) tr("yes", "예") else tr("no", "아니요")
                val others = MessengerGuard.lookalikes(watch.task, screen)
                return fail(
                    tr("No «$saved» in the results", "결과에 «$saved»이(가) 없어요"),
                    tr(
                        "elements: ${screen.elements.size}, global search section: $global, same name but someone else's: $others",
                        "요소: ${screen.elements.size}, 전체 검색 구역: $global, 같은 이름의 다른 대화: $others",
                    ),
                )
            }
            ok(tr("Result «$saved» found", "결과 «$saved»을(를) 찾았어요"))
            screen = touch(row, screen, "row") ?: return fail(tr("The chat did not open", "채팅이 열리지 않았어요"))
            // The chat draws a moment after the tap.
            var waits = 0
            while (!MessengerGuard.chatOpen(watch.task, screen) && waits < RESULT_LOOKS) {
                waits++
                screen = look().second
            }
            if (!MessengerGuard.chatOpen(watch.task, screen)) return fail(tr("The chat «$saved» did not open", "«$saved» 채팅이 열리지 않았어요"))
        }
        ok(tr("Chat «$saved» is open", "«$saved» 채팅이 열렸어요"))
        watch.seen("tap", "", screen)
        MessengerGuard.composer(screen) ?: return fail(tr("Message field not found", "메시지 칸을 찾지 못했어요"))
        ok(tr("Message field found", "메시지 칸을 찾았어요"))
        info(tr("Stopped here: nothing typed into the message field, the send button not pressed.", "여기서 멈췄어요: 메시지 칸에 아무것도 입력하지 않았고 보내기 버튼도 누르지 않았어요."))
        return CheckMark.OK to tr("Reached the message field of «$saved» and stopped", "«$saved»의 메시지 칸까지 가서 멈췄어요")
    }

    /**
     * Touches element [index] of [on] ([what]: "search" or "row", the only two this run touches) once the guard allows
     * it; returns the screen after, or null when it did not go through.
     */
    private suspend fun touch(index: Int, on: CompressedScreen, what: String): CompressedScreen? {
        val args = buildJsonObject { put("index", index) }
        if (watch.check("tap", args, on) != MessengerGuard.Verdict.Allow) return null
        val node: UiNode = on.elements[index] ?: return null
        // Never anything else: the message field's screen, the send button, another chat.
        if (MessengerGuard.sendButton(on) == index || node.editable && MessengerGuard.composer(on) == index) return null
        touched += what
        val done = device.click(node) || run {
            val (x, y) = on.tapPoint(index)
            device.tap(x, y)
        }
        if (!done) return null
        device.settleAfterAction(on.text)
        val after = read().second
        watch.seen("tap", "", after)
        return after
    }

    /** Whether GOLOS sees Telegram: its package in front and some elements to work with. */
    private fun visible(s: ScreenSnapshot, c: CompressedScreen): Boolean =
        MessengerGuard.isTelegram(s.packageName) && c.elements.isNotEmpty()

    /** The read screen in the report: windows, nodes, elements after compression and the top bar's button labels. */
    private suspend fun describe(s: ScreenSnapshot, c: CompressedScreen) {
        val ws = windows?.let { runCatching { it() }.getOrNull() } ?: s.roots.map { r ->
            val system = r.windowId in s.systemWindowIds
            WindowLine(if (system) "system" else "app", if (system) null else s.packageName, count(r))
        }
        val shown = ws.joinToString("; ") { w -> "${w.type} ${w.packageName ?: "?"} (${w.nodes})" }.ifEmpty { tr("none", "없음") }
        info(tr("Windows: $shown", "창: $shown"))
        info(tr("Package in front: ${s.packageName ?: "none"} · elements after compression: ${c.elements.size}", "앞의 패키지: ${s.packageName ?: "없음"} · 압축 뒤 요소: ${c.elements.size}"))
        val (kept, hidden) = topLabels(c)
        val list = kept.joinToString(", ").ifEmpty { tr("no labels", "이름 없음") }
        val more = if (hidden > 0) tr(" (hidden: $hidden)", " (숨김: $hidden)") else ""
        info(tr("Top bar buttons: $list$more", "위쪽 버튼: $list$more"))
    }

    companion object {
        const val LOOK_MS = 700L
        const val OPEN_LOOKS = 4
        const val BACK_LOOKS = 3
        const val RESULT_LOOKS = 3

        /** The reason of a Telegram screen GOLOS cannot read (a virtual display such as Phone Link's mirror). */
        val NOT_SEEN: String
            get() = tr(
                "Lucirion Voice cannot see the Telegram screen (maybe it is open in the Phone Link window)",
                "Lucirion Voice가 텔레그램 화면을 보지 못해요 (휴대폰과 연결 창에서 열려 있을 수 있어요)",
            )

        fun count(n: UiNode): Int = 1 + n.children.sumOf { count(it) }

        /**
         * The labels of the buttons in the top 15% of [c] that the report may show ([ReportPrivacy.topLabel]), and how
         * many others there were (a chat's title, a folder's name: hidden).
         */
        fun topLabels(c: CompressedScreen): Pair<List<String>, Int> {
            val top = c.displayHeight * 0.15
            val labels = c.elements.values
                .filter { !it.editable && it.bounds.bottom < top && (it.clickable || it.contentDescription != null) }
                .mapNotNull { (it.contentDescription ?: it.text)?.trim()?.takeIf(String::isNotEmpty) }
                .distinct()
            val kept = labels.mapNotNull(ReportPrivacy::topLabel).distinct().take(MAX_LABELS)
            return kept to (labels.size - labels.count { ReportPrivacy.topLabel(it) != null })
        }

        private const val MAX_LABELS = 10
    }
}

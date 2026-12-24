package com.phoneuse.agent.skills

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.AppInfo
import com.phoneuse.agent.ChatList
import com.phoneuse.agent.MessengerGuard
import com.phoneuse.agent.QuickApps
import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.RunEvidence
import com.phoneuse.agent.ServiceUnavailableException
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.ToolResult
import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.screen.CompressedScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * GOLOS K59: runs a [Skill] (a built-in, a saved one, or the model's run_plan) step by step with no model between the
 * steps. Each step is a call of the run's own [ToolExecutor], the same as the model's call would be: the executor's
 * RiskGuard asks on its card before a send, a call, a payment or a deletion (a messenger's send button is always a
 * strong SEND), BankAppPolicy refuses a banking app's screen, the screen-privacy and capture checks apply, and every
 * action settles ([com.phoneuse.agent.DeviceController.settleAfterAction]) before the screen it returns is checked. A
 * send task's chat is also watched by [MessengerGuard] ([watch]), as in the model's run.
 *
 * Each step: find its element on the latest screen ([SkillMatch], by text, description, view id and role; two more
 * looks when it is not there yet), act, then check its [Expect]. Anything else stops the skill at that step with an
 * honest [Outcome]: what was done, the step that did not pass and why. A «no» on a card stops it too; nothing after it
 * is done.
 */
internal class SkillEngine(
    private val executor: ToolExecutor,
    private val evidence: RunEvidence? = null,
    private val watch: MessengerGuard.Watch? = null,
    /** How long a look waits for an app that draws late (tests pass 0). */
    private val lookWaitMs: Int = LOOK_WAIT_MS,
    /**
     * K90: a path the owner showed or kept, gone through with nobody looking: its app starts at its first screen, only the
     * very button that was shown is touched ([SkillMatch.exact]; a close one only on the owner's «да»), a way back that
     * the recording could not see is found again, and what the last touch did is looked at ([Outcome.unchanged], [Outcome.trouble]).
     */
    private val recorded: Boolean = false,
) {
    enum class Why {
        /** The step's element was not on the screen. */
        NOT_FOUND,

        /** The step ran, but the screen after it was not the expected one. */
        EXPECT,

        /** The user said no on the confirmation card. */
        CANCELLED,

        /** The executor or a guard refused the step, or it failed. */
        REFUSED,

        /** The app is not installed, or the name fits several. */
        NO_APP,

        /** A banking or payment app: GOLOS does not operate it. */
        BANK,
    }

    /**
     * How the run went: [ok] when every step passed; else [failedAt] (1-based) of [total] did not, for [why], with
     * [detail] (the element or the check, in the user's language). [done] lists the steps that passed, [screen] and
     * [output] are the last screen read and the last tool output (the model's view of it).
     */
    class Outcome(
        val ok: Boolean,
        val total: Int,
        val done: List<String>,
        val failedAt: Int? = null,
        val why: Why? = null,
        val detail: String = "",
        val screen: CompressedScreen? = null,
        val output: String = "",
        val app: AppInfo? = null,
        /** The user confirmed a card during the run (a send went through its card). */
        val confirmed: Boolean = false,
        /** K90: the last step was a touch and the screen after it is the same as before. */
        val unchanged: Boolean = false,
        /** K90: what the screen says went wrong after the last step («Нет сети»), or null. */
        val trouble: String? = null,
    ) {
        /** Whether nothing at all was done (a step 1 that did not start): the request may go its usual way. */
        val nothingRan: Boolean get() = !ok && done.isEmpty() && (why == Why.NO_APP)
    }

    private var seq = 0
    private var screen: CompressedScreen? = null
    private var output = ""
    private var opened: AppInfo? = null
    private val done = ArrayList<String>()

    /** K90: the screens this path touched something on since it opened its app or typed: where «назад» leads. */
    private class Behind(val screen: CompressedScreen, val touched: Selector)
    private val behind = ArrayList<Behind>()
    private var started = false

    /** K96: the skill looks for a chat: its messenger is brought to the list of chats first. */
    private var chats = false

    /** K90: the screen the last touch was made on. */
    private var touchedOn: CompressedScreen? = null

    /** K90 (E1): what the last touch was on, and the screen the last text was typed on: what an [Expect] is held against. */
    private var touched: Selector? = null
    private var touchedLabel: String? = null
    private var typedOn: CompressedScreen? = null

    private class Stop(val why: Why, val detail: String) : Exception(detail)

    suspend fun FlowCollector<AgentEvent>.run(skill: Skill, params: Map<String, String> = emptyMap(), start: CompressedScreen? = null): Outcome {
        screen = start
        done.clear()
        behind.clear()
        started = false
        touchedOn = null
        touched = null
        touchedLabel = null
        typedOn = null
        chats = skill.id in CHAT_SEARCHES
        val total = skill.steps.size
        val sendsBefore = executor.sendsConfirmed
        // The app a step opened is a parameter of the steps after it ({app_package}).
        val p = params.toMutableMap()
        skill.steps.forEachIndexed { i, step ->
            val shown = describe(step, p)
            try {
                act(step, p, shown)
                step.expect?.let { check(it.with(p)) }
                done += shown
            } catch (e: Stop) {
                if (TRACE_ON) TRACE.info("skill=${skill.id} step=${i + 1}/$total stop=${e.why}")
                return Outcome(false, total, done.toList(), i + 1, e.why, e.detail, screen, output, opened, executor.sendsConfirmed > sendsBefore)
            }
        }
        if (TRACE_ON) TRACE.info("skill=${skill.id} done steps=$total")
        val before = touchedOn.takeIf { recorded && skill.steps.lastOrNull() is SkillStep.Tap }
        val still = before != null && stillThere(before)
        return Outcome(
            true, total, done.toList(), screen = screen, output = output, app = opened, confirmed = executor.sendsConfirmed > sendsBefore,
            unchanged = still, trouble = if (recorded) trouble(screen, before) else null,
        )
    }

    /** Whether the last touch changed nothing on the screen (looked at again: an app may answer late). */
    private suspend fun FlowCollector<AgentEvent>.stillThere(before: CompressedScreen): Boolean {
        fun same() = screen?.let { it.packageName == before.packageName && it.text == before.text } == true
        repeat(LOOKS) {
            if (!same()) return false
            look()
        }
        // A play or a call button may leave the screen as it is.
        return same() && !executor.playingOrInCall()
    }

    // ---- the steps -------------------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.act(step: SkillStep, params: MutableMap<String, String>, shown: String) {
        when (step) {
            is SkillStep.OpenApp -> openOrStay(fill(step.app, params), shown).let { params[APP_PACKAGE] = it.packageName }
            is SkillStep.Tap -> if (step.byPoint) tapAt(step.x!!, step.y!!, shown) else tap(step.find.with(params), step.optional, shown)
            is SkillStep.Type -> type(step.find.with(params), fill(step.text, params), step.submit, step.search, shown)
            is SkillStep.ScrollUntil -> scrollUntil(step.find.with(params), step.direction, step.max, shown)
            is SkillStep.Back -> {
                val r = tool("press_key", buildJsonObject { put("key", "back") }, shown, null)
                ending(r)
                evidence?.action(shown, true)
                r.screen?.let { screen = it } ?: look()
                behind.removeLastOrNull()
            }
            is SkillStep.Check -> Unit
        }
    }

    /** K90: a recorded path's later app that its own touch has already brought to the front is not launched over. */
    private suspend fun FlowCollector<AgentEvent>.openOrStay(name: String, shown: String): AppInfo {
        val front = opened?.takeIf { recorded && started }?.let { screen?.packageName }
        if (front != null && front.equals(name, ignoreCase = true)) {
            refuseBank()
            return AppInfo(front, executor.labelOf(front) ?: front).also { opened = it }
        }
        return open(name, shown)
    }

    private suspend fun FlowCollector<AgentEvent>.open(name: String, shown: String): AppInfo {
        val apps = try {
            executor.installedApps()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        val byPackage = apps.firstOrNull { it.packageName.equals(name, ignoreCase = true) }
        val app = byPackage ?: when (val r = QuickApps.resolve(QuickIntent.OpenApp(name, settings = isSettings(name)), apps)) {
            is QuickApps.Found.One -> r.app
            is QuickApps.Found.Many -> throw Stop(Why.NO_APP, tr("several apps fit «$name»: ${r.apps.joinToString(", ") { it.label }}", "«$name»에 맞는 앱이 여러 개예요: ${r.apps.joinToString(", ") { it.label }}"))
            QuickApps.Found.None -> throw Stop(Why.NO_APP, tr("the app «$name» is not on this phone", "«$name» 앱이 이 휴대폰에 없어요"))
        }
        // K26: a banking or payment app is never operated by a skill, not even opened.
        if (BankAppPolicy.isBlocked(app.packageName, app.label)) throw Stop(Why.BANK, BankAppPolicy.userMessage())
        // K90: a recorded path begins at its app's first screen, not where the last run left it; the apps after it go on as they are.
        val fresh = recorded && !started
        val args = buildJsonObject {
            put("package", app.packageName)
            put("name", app.label)
            if (fresh) put("fresh", true)
        }
        val r = tool("open_app", args, shown, null)
        ending(r)
        started = true
        behind.clear()
        opened = app
        evidence?.action(shown, true)
        evidence?.opened(app.label, app.packageName)
        screen = r.screen
        var looks = 0
        while (screen?.packageName != app.packageName && looks < LOOKS) {
            looks++
            look()
        }
        if (screen?.packageName != app.packageName) throw Stop(Why.EXPECT, tr("«${app.label}» did not open", "«${app.label}»이(가) 열리지 않았어요"))
        if (chats) {
            screen = ChatList.reach(app, screen!!, lookWaitMs) { n, a, s, on -> tool(n, a, s, on) }
                ?: throw Stop(Why.EXPECT, tr("could not get to the list of chats", "채팅 목록으로 가지 못했어요"))
        }
        return app
    }

    private suspend fun FlowCollector<AgentEvent>.tap(find: Selector, optional: Boolean, shown: String) {
        var again: (CompressedScreen) -> Int? = { s -> pick(s, find) }
        val index = locate(find, if (optional) 0 else LOOKS) ?: when {
            optional -> return
            recorded -> backTo(find) ?: closeOne(find).let { c ->
                again = { s -> SkillMatch.named(s, c.label, find.role) }
                c.index
            }
            else -> throw Stop(Why.NOT_FOUND, notFound(find))
        }
        val on = screen!!
        val args = buildJsonObject { put("index", index) }
        guard("tap", args, on)
        var r = tool("tap", args, shown, on)
        // The screen moved between the read and the tap (StaleTarget): find it again on the fresh one, once.
        if (r.output.startsWith("STOPPED") && r.screen != null && "BANK APP" !in r.output) {
            screen = r.screen
            val now = again(r.screen!!) ?: throw Stop(Why.NOT_FOUND, notFound(find))
            val retry = buildJsonObject { put("index", now) }
            guard("tap", retry, r.screen!!)
            r = tool("tap", retry, shown, r.screen)
        }
        ending(r)
        watch?.seen("tap", r.output, r.screen)
        evidence?.action(shown, true)
        behind += Behind(on, find)
        touchedOn = on
        touched = find
        touchedLabel = on.elements[index]?.let { n -> n.text?.takeIf { it.isNotBlank() } ?: PathLabel.title(n) ?: on.fullLabels[index] }
        screen = r.screen ?: on
    }

    /** [find] on [s]: a recorded path's very element, a plan's or a built-in path's best one. */
    private fun pick(s: CompressedScreen, find: Selector): Int? = when {
        recorded -> SkillMatch.exact(s, find)
        // K90 (E1): a row to open is a result, never «Нет результатов по запросу …» or the search bar itself.
        find.role == Selector.Role.ROW -> SkillMatch.result(s, find)
        else -> SkillMatch.find(s, find)
    }

    /**
     * K90: «назад» (a gesture) sends no event, so a demonstration may lack it: «Оценки», back, «Журнал». When the step's
     * element is not here but was on a screen this path has already been on, the path goes back to it. Never for an
     * element just touched («Далее» of a wizard whose next page is slow), never out of the app.
     */
    private suspend fun FlowCollector<AgentEvent>.backTo(find: Selector): Int? {
        val at = behind.indexOfLast { SkillMatch.exact(it.screen, find) != null }
        if (at < 0 || behind.drop(at).any { it.touched == find }) return null
        val pkg = behind[at].screen.packageName
        val back = tr("Back", "뒤로")
        while (behind.size > at) {
            if (screen?.packageName != pkg) return null
            val r = tool("press_key", buildJsonObject { put("key", "back") }, back, null)
            ending(r)
            evidence?.action(back, true)
            r.screen?.let { screen = it } ?: look()
            behind.removeAt(behind.size - 1)
            locate(find, 1)?.let { return it }
        }
        return null
    }

    /** K90: the exact element is not there, a close one is: pressed only when the owner says «да». */
    private suspend fun FlowCollector<AgentEvent>.closeOne(find: Selector): SkillMatch.Close {
        if (PathDemo.permissionWindow(screen?.packageName)) {
            throw Stop(Why.EXPECT, tr("the phone asks for a permission: answer it yourself, then repeat the path", "휴대폰이 권한을 물어봐요: 직접 답한 뒤 경로를 다시 해 주세요"))
        }
        val close = screen?.let { SkillMatch.close(it, find) }
        if (close == null || "ask_user" in executor.unavailable || executor.specs.none { it.name == "ask_user" }) throw Stop(Why.NOT_FOUND, notFound(find))
        val yes = tr("Yes", "예")
        val args = buildJsonObject {
            put("question", tr("There is no button «${find.shown}», but there is «${close.label}». Press it?", "«${find.shown}» 버튼은 없고 «${close.label}»이(가) 있어요. 누를까요?"))
            put("options", JsonArray(listOf(JsonPrimitive(yes), JsonPrimitive(tr("No", "아니요")))))
        }
        val answer = tool("ask_user", args, null, null).output.removePrefix("User answered:").trim()
        if (!answer.equals(yes, ignoreCase = true) && PathPhrases.parse(answer, answering = true) != PathPhrases.Ask.Yes) {
            throw Stop(Why.CANCELLED, tr("there is no button «${find.shown}», and nothing else was pressed", "«${find.shown}» 버튼이 없어서 다른 것은 누르지 않았어요"))
        }
        return close
    }

    /**
     * K86: a recorded touch on an element with nothing to find it by: its point, through the same executor and checks
     * (the point's element is classified by RiskGuard as a tap by index would be).
     */
    private suspend fun FlowCollector<AgentEvent>.tapAt(x: Int, y: Int, shown: String) {
        if (screen == null) look()
        refuseBank()
        val on = screen ?: throw Stop(Why.NOT_FOUND, tr("the screen could not be read", "화면을 읽지 못했어요"))
        val args = buildJsonObject { put("x", x); put("y", y) }
        guard("tap", args, on)
        val r = tool("tap", args, shown, on)
        ending(r)
        watch?.seen("tap", r.output, r.screen)
        evidence?.action(shown, true)
        // Nothing to know the element by: no way back past it.
        behind.clear()
        touchedOn = on
        screen = r.screen ?: on
    }

    private suspend fun FlowCollector<AgentEvent>.type(find: Selector, text: String, submit: Boolean, search: Boolean, shown: String) {
        val field = if (find.role == Selector.Role.ANY) find.copy(role = Selector.Role.FIELD) else find
        val index = if (search) {
            locateBy { s -> searchField(s, field) } ?: throw Stop(
                Why.NOT_FOUND,
                if (screen?.let { SkillMatch.find(it, field) } != null) notFound(Selector(any = listOf(tr("search field", "검색창")))) else notFound(field),
            )
        } else {
            locate(field) ?: throw Stop(Why.NOT_FOUND, notFound(field))
        }
        val on = screen!!
        // K67: a search's Enter only where the executor takes it as a search's; elsewhere the query goes by its own
        // suggestion or the search button (sendQuery), so a search never meets «Ввести и отправить».
        val byEnter = submit && (!search || on.elements[index]?.let(SkillMatch::quietSubmit) == true)
        val args = buildJsonObject {
            put("index", index)
            put("text", text)
            if (byEnter) put("submit", true)
        }
        guard("type_text", args, on)
        val r = tool("type_text", args, shown, on)
        ending(r)
        watch?.seen("type_text", r.output, r.screen)
        typedOn = on
        screen = r.screen ?: on
        if (submit && !byEnter) sendQuery(text, shown)
        evidence?.action(shown, true)
        // «Назад» after typing would lose the text: no way back past it.
        behind.clear()
    }

    /** A search field among [field]'s matches on [s]: one that reads as a search, or the one the search button focused. */
    private fun searchField(s: CompressedScreen, field: Selector): Int? =
        SkillMatch.candidates(s, field).firstOrNull { i ->
            s.elements[i]?.let { n -> SkillMatch.searchy(s, i, n) || (n.focused || chats) && !(chats && MessengerGuard.messageField(s, i, n)) } == true
        }

    /**
     * K67: the typed query started without Enter: its own suggestion row (the query itself), else the search button by
     * its words. Neither there: an honest stop (the query stays typed, nothing was sent).
     */
    private suspend fun FlowCollector<AgentEvent>.sendQuery(text: String, shown: String) {
        val suggestion = Selector(text = listOf(text), desc = listOf(text), role = Selector.Role.ROW)
        val button = Selector(text = SEARCH_GO, desc = SEARCH_GO, role = Selector.Role.BUTTON)
        val go = locateBy { s -> exact(s, suggestion, text) ?: SkillMatch.find(s, button) }
            ?: throw Stop(Why.NOT_FOUND, notFound(Selector(any = listOf(tr("search button", "검색 버튼")))))
        val on = screen!!
        val args = buildJsonObject { put("index", go) }
        guard("tap", args, on)
        val r = tool("tap", args, shown, on)
        ending(r)
        screen = r.screen ?: on
    }

    /** A row of [s] whose label is [text] itself (a suggestion), not one that only holds it. */
    private fun exact(s: CompressedScreen, sel: Selector, text: String): Int? =
        SkillMatch.candidates(s, sel).firstOrNull { i -> listOfNotNull(s.fullLabels[i], s.elements[i]?.text, s.elements[i]?.contentDescription).any { SkillMatch.words(text, listOf(it)) == 100 } }

    private suspend fun FlowCollector<AgentEvent>.scrollUntil(find: Selector, direction: String, max: Int, shown: String) {
        if (screen == null) look()
        var scrolls = 0
        // K90: how many flings a demonstration took says little of how far the element is now: to the list's end.
        val limit = if (recorded) max.coerceIn(SkillJson.MAX_SCROLLS, SkillJson.MAX_PATH_SCROLLS) else max.coerceIn(1, SkillJson.MAX_SCROLLS)
        while (pick(screen!!, find) == null) {
            if (scrolls >= limit) throw Stop(Why.NOT_FOUND, notFound(find))
            scrolls++
            val before = screen!!
            val r = tool("scroll", buildJsonObject { put("direction", direction) }, shown, before)
            ending(r)
            val after = r.screen ?: before
            screen = after
            // The end of the list: the same screen again.
            if (after.packageName == before.packageName && after.text == before.text && pick(after, find) == null) {
                // K90: a close label at the end of the list is the next touch's question.
                if (recorded && SkillMatch.close(after, find) != null) return
                throw Stop(Why.NOT_FOUND, notFound(find))
            }
        }
        evidence?.action(shown, true)
    }

    // ---- helpers -----------------------------------------------------------------------------------------------------

    /** [find] on the latest screen; read when there is none, and looked at [looks] more times when it is not there yet. */
    private suspend fun FlowCollector<AgentEvent>.locate(find: Selector, looks: Int = LOOKS): Int? = locateBy(looks) { s -> pick(s, find) }

    /** As [locate], with any rule [pick] for the element. */
    private suspend fun FlowCollector<AgentEvent>.locateBy(looks: Int = LOOKS, pick: (CompressedScreen) -> Int?): Int? {
        if (screen == null) look()
        refuseBank()
        screen?.let { s -> pick(s)?.let { return it } }
        repeat(looks) {
            look()
            refuseBank()
            screen?.let { s -> pick(s)?.let { return it } }
        }
        return null
    }

    private suspend fun FlowCollector<AgentEvent>.check(expect: Expect) {
        var miss = missing(expect) ?: return
        // Playback takes longer to start than a screen to draw.
        repeat(if (expect.playing) PLAY_LOOKS else LOOKS) {
            look()
            miss = missing(expect) ?: return
        }
        if (miss == NOTHING) throw Stop(Why.EXPECT, tr("the search found nothing", "검색 결과가 없어요"))
        if (miss == NO_RESULTS) throw Stop(Why.EXPECT, tr("no results came up on the screen", "화면에 결과가 나타나지 않았어요"))
        if (miss == NOT_OPENED) {
            val what = touched?.shown.orEmpty()
            throw Stop(Why.EXPECT, tr("the page that came up is not «$what»", "열린 화면이 «$what»이(가) 아니에요"))
        }
        if (miss == NOT_PLAYING) throw Stop(Why.EXPECT, tr("the video did not start playing", "동영상이 재생되지 않았어요"))
        throw Stop(Why.EXPECT, tr("the screen after it is not the expected one ($miss)", "그 뒤 화면이 예상과 달라요 ($miss)"))
    }

    /** What of [expect] does not hold now: the screen's part ([SkillMatch.miss]), then the playback (K67). */
    private fun missing(expect: Expect): String? =
        SkillMatch.miss(screen, expect) ?: when {
            // K90: music that played before is not this video: its page must have come up too.
            expect.playing && (!executor.playingOrInCall() || screen?.text == touchedOn?.text) -> NOT_PLAYING
            expect.opened && !openedPage(expect.titled) -> NOT_OPENED
            expect.results -> noResults()
            else -> null
        }

    /** K90 (E1): the touched row led to its page: another screen, no search field on it, and the name of what was looked for. */
    private fun openedPage(titled: Boolean): Boolean {
        val s = screen ?: return false
        val find = touched ?: return false
        if (s.text == touchedOn?.text) return false
        if (s.elements.any { (i, n) -> n.editable && !n.covered && SkillMatch.searchy(s, i, n) }) return false
        // A chat is known by the name asked for, not by its row's title: a group's row may only quote that name.
        val said = find.any + find.text + find.desc + listOfNotNull(touchedLabel.takeIf { !titled })
        val names = Selector(any = said.filter { it.isNotBlank() }, role = Selector.Role.ROW)
        return SkillMatch.candidates(s, names).any { i ->
            !SkillMatch.nothingFound(s.fullLabels[i].orEmpty()) && (!titled || s.elements.getValue(i).bounds.top < s.displayHeight * TITLE_SHARE)
        }
    }

    /** K90: what is wrong with the results of the search just typed; null: something new is on the screen. */
    private fun noResults(): String? {
        val s = screen ?: return NO_RESULTS
        fun lines(c: CompressedScreen?) = c?.elements?.filter { (_, n) -> !n.editable && !n.covered }?.keys?.map { c.fullLabels[it].orEmpty().trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val now = lines(s)
        if (now.any(SkillMatch::nothingFound)) return NOTHING
        val before = lines(typedOn).toSet()
        val query = s.elements.values.filter { it.editable }.mapNotNull { it.text?.trim() }.toSet()
        return if (now.any { it !in before && it !in query }) null else NO_RESULTS
    }

    /** A short wait for the app, then the screen read again. */
    private suspend fun FlowCollector<AgentEvent>.look() {
        if (lookWaitMs > 0) tool("wait", buildJsonObject { put("ms", lookWaitMs) }, null, null)
        val r = tool("get_screen", JsonObject(emptyMap()), null, null)
        r.screen?.let { screen = it }
    }

    /** A banking app in front: stop before any step on it (the executor would refuse it too). */
    private suspend fun refuseBank() {
        val pkg = screen?.packageName ?: return
        if (BankAppPolicy.isBlocked(pkg, executor.labelOf(pkg))) throw Stop(Why.BANK, BankAppPolicy.userMessage())
    }

    /** The messenger guard's judgment of a touch in a send task, as in the model's run. */
    private fun guard(tool: String, args: JsonObject, on: CompressedScreen) {
        when (val v = watch?.check(tool, args, on)) {
            is MessengerGuard.Verdict.Block -> throw Stop(Why.REFUSED, watch.notFoundNote())
            is MessengerGuard.Verdict.Stop -> throw Stop(Why.REFUSED, v.note)
            else -> Unit
        }
    }

    /** Stops on the endings of a step that did not go through: declined on the card, refused, an error. */
    private fun ending(r: ToolResult) {
        val out = r.output.trimStart()
        r.screen?.let { screen = it }
        when {
            out.startsWith("CANCELLED") -> throw Stop(Why.CANCELLED, tr("you did not confirm it", "확인하지 않았어요"))
            "BANK APP" in out -> throw Stop(Why.BANK, BankAppPolicy.userMessage())
            out.startsWith("ERROR: LOCKED") || out.startsWith("LOCKED") -> throw Stop(Why.REFUSED, tr("the phone is locked", "휴대폰이 잠겨 있어요"))
            out.startsWith("ERROR") || out.startsWith("STOPPED") || out.startsWith("REFUSED") ->
                throw Stop(Why.REFUSED, out.lineSequence().first().take(160))
        }
    }

    private suspend fun FlowCollector<AgentEvent>.tool(name: String, args: JsonObject, shown: String?, on: CompressedScreen?): ToolResult {
        if (name in ToolExecutor.DEVICE_TOOLS) emit(AgentEvent.DeviceUse)
        shown?.let { emit(AgentEvent.Acting("⚡ $it")) }
        val call = InputItem.FunctionCall("skill${seq++}", name, args.toString())
        val r = executor.execute(call, on)
        if (TRACE_ON) TRACE.info("skill call=$name args=${call.argumentsJson.take(300)} -> ${r.output.take(600).replace('\n', '|')}")
        r.card?.let { emit(AgentEvent.Card(it)) }
        output = r.output
        return r
    }

    companion object {
        /** K96: the built-in paths to a chat by the messenger's search. */
        private val CHAT_SEARCHES = setOf(SkillBook.Builtin.WHATSAPP_CHAT, SkillBook.Builtin.TELEGRAM_SELF)

        /** Extra looks for an element (or an app, or an expected screen) that is not there yet. */
        const val LOOKS = 2

        /** The parameter a step after open_app may name: the opened app's package. */
        const val APP_PACKAGE = "app_package"
        const val LOOK_WAIT_MS = 700

        /** K67: looks for playback to start after a tap on a video. */
        const val PLAY_LOOKS = 5
        private const val NOT_PLAYING = "nothing is playing"
        private const val NOT_OPENED = "not opened"
        private const val NOTHING = "nothing found"
        private const val NO_RESULTS = "no results"

        /** A page's title is in this top part of the screen. */
        private const val TITLE_SHARE = 0.2

        /** K67: the button that starts a typed search («Поиск» right of TikTok's field). */
        val SEARCH_GO = listOf("Поиск", "Search", "Найти", "Искать", "검색")

        private val TRACE: java.util.logging.Logger = java.util.logging.Logger.getLogger("PU_TRACE")
        private val TRACE_ON: Boolean get() = com.phoneuse.BuildConfig.PU_TRACE

        private val SETTINGS_NAMES = setOf("настройки", "settings", "параметры", "설정")

        fun isSettings(name: String): Boolean = SkillMatch.norm(name) in SETTINGS_NAMES

        /** No connection: the touch did not go through, even when the line was there before it. */
        private val OFFLINE = Regex(
            "(?iu)нет (?:сети|интернета|соединения|подключения|связи)|отсутствует (?:сеть|интернет|соединение|подключение)|проверьте (?:подключение|соединение|интернет)|" +
                "no (?:internet|network|connection)|you.re offline|인터넷에 연결|네트워크 연결",
        )
        private val WRONG = Regex(
            "(?iu)(?<!без )ошибк[аи]|не удалось|не получилось|что-то пошло не так|попробуйте (?:ещ[её] раз|снова|позже)|повторите попытку|" +
                "(?<!no )\\berror\\b|\\bfailed\\b|couldn.t|could not|unable to|something went wrong|try again|오류|실패했|못했",
        )

        /** K90: the line of [screen] that says the last step went wrong; one that was there [before] it is not its doing. */
        fun trouble(screen: CompressedScreen?, before: CompressedScreen?): String? {
            val lines = screen?.fullLabels?.values?.map { it.trim() }?.filter { it.length in 3..200 } ?: return null
            val old = before?.fullLabels?.values?.map { it.trim() }?.toSet().orEmpty()
            return (lines.firstOrNull { OFFLINE.containsMatchIn(it) } ?: lines.firstOrNull { it !in old && WRONG.containsMatchIn(it) })?.take(100)
        }

        fun notFound(find: Selector): String = tr("«${find.shown}» was not found", "«${find.shown}»을(를) 찾지 못했어요")

        /** A step for the user, in their language («Нажать «Поиск»»). */
        fun describe(step: SkillStep, params: Map<String, String>): String = when (step) {
            is SkillStep.OpenApp -> tr("Open app: ${fill(step.app, params)}", "앱 열기: ${fill(step.app, params)}")
            is SkillStep.Tap -> if (step.byPoint) {
                tr("Tap the point ${step.x}, ${step.y}", "${step.x}, ${step.y} 지점 누르기")
            } else {
                tr("Tap «${step.find.with(params).shown}»", "«${step.find.with(params).shown}» 누르기")
            }
            is SkillStep.Type -> tr("Type «${fill(step.text, params)}»", "«${fill(step.text, params)}» 입력")
            is SkillStep.ScrollUntil -> tr("Scroll to «${step.find.with(params).shown}»", "«${step.find.with(params).shown}»까지 스크롤")
            is SkillStep.Back -> tr("Back", "뒤로")
            is SkillStep.Check -> tr("Check the screen", "화면 확인")
        }
    }
}

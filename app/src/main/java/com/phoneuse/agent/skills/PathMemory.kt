package com.phoneuse.agent.skills

import com.phoneuse.agent.intent.Aligner
import com.phoneuse.agent.intent.Fuzzy
import com.phoneuse.agent.intent.Spoken
import com.phoneuse.i18n.tr
import com.phoneuse.privacy.SecretScreen
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.screen.CompressedScreen
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * GOLOS K86 «Память путей», without a model: a path gone once (the model's run that ended done, or the owner's own
 * hands shown with «смотри и запомни») becomes a [Skill] the code repeats by its phrase. One step of such a path as
 * seen, before it is cleaned ([PathBuild.compress]). A typed value is never kept: only where it was typed.
 */
internal sealed interface PathRaw {
    /** An app came to the front: [app] its package (or the name the model gave when the package is not known). */
    data class Open(val app: String) : PathRaw

    /**
     * A touch on an element found by [find]; a bare point ([x], [y]) only when the element has no words and no id. K90
     * [over]: made in a system window over the app (a file picker).
     */
    data class Tap(val find: Selector, val x: Int? = null, val y: Int? = null, val field: Boolean = false, val over: Boolean = false) : PathRaw

    /** Text typed into the field [find]; the value itself is never held. */
    data class Type(val find: Selector, val submit: Boolean = false) : PathRaw

    data class Scroll(val direction: String) : PathRaw

    data object Back : PathRaw

    /** The steps of a run_plan that passed whole. */
    data class Steps(val steps: List<SkillStep>) : PathRaw
}

/** GOLOS K86: how the raw steps of a path become a [Skill], and what of it is kept on save. */
object PathBuild {
    /** The parameter a typed step of a path takes: the owner's text, said with the phrase («<путь> <текст>»). */
    const val TEXT = "текст"
    const val TEXT_MARK = "{$TEXT}"

    /** The element [index] of [screen] as a path step finds it: by its words, else its view id; null: none of these. */
    internal fun selectorOf(screen: CompressedScreen, index: Int): Selector? {
        val n = screen.elements[index] ?: return null
        if (n.editable) {
            return Selector(
                any = listOfNotNull(n.hint?.trim()?.takeIf { it.isNotEmpty() }),
                desc = listOfNotNull(n.contentDescription?.trim()?.takeIf { it.isNotEmpty() }),
                id = if (n.hint.isNullOrBlank() && n.contentDescription.isNullOrBlank()) listOfNotNull(n.viewId) else emptyList(),
                role = Selector.Role.FIELD,
            )
        }
        // K90: a row by its title, not by all its words; its id only when no other element has the same.
        val only = n.viewId != null && screen.elements.values.count { it.viewId == n.viewId } == 1
        val title = if (n.text.isNullOrBlank() && n.contentDescription.isNullOrBlank()) PathLabel.title(n) else null
        return selectorOf(listOfNotNull(n.text, title, screen.fullLabels[index]), n.contentDescription, n.viewId, spare = only)
    }

    /**
     * A selector from what a touched element says: its first text, its description, without what changes by itself
     * ([PathLabel.stable]); its view id only when it says nothing. K90 [spare]: with words, the id is kept too as a spare
     * mark (not for a list's rows, where every row has the same). Null: nothing to find it by.
     */
    internal fun selectorOf(texts: List<String?>, desc: String?, viewId: String?, spare: Boolean = true): Selector? {
        val named = texts.mapNotNull { label(it) }
        val text = named.firstOrNull { t -> t.any { it.isLetter() } } ?: named.firstOrNull()
        val d = label(desc)
        if (text == null && d == null) {
            val id = viewId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return Selector(id = listOf(id))
        }
        return Selector(text = listOfNotNull(text), desc = listOfNotNull(d)).withSpare(viewId.takeIf { spare }, tail = (texts + desc).any(PathLabel::hasTail))
    }

    /** A label as a step keeps it. */
    private fun label(s: String?): String? = s?.takeIf { it.isNotBlank() }?.let(PathLabel::stable)?.takeIf { it.isNotEmpty() }

    /**
     * K90: whether an element with these names is a key of a PIN pad or a code: one digit always, whatever the screen;
     * more digits only where [secretScreen].
     */
    internal fun secretKey(names: List<String?>, viewId: String?, secretScreen: Boolean): Boolean {
        val said = names.filterNotNull().filter { it.isNotBlank() }
        return said.any(PathLabel::pinKey) || (secretScreen && said.any(::digits)) || PathLabel.pinKeyId(viewId, said.joinToString(" "))
    }

    /** K90: whether [steps] (a model's plan) touch a PIN pad's keys: such a plan is not kept. */
    internal fun hasPins(steps: List<SkillStep>): Boolean = steps.any { s ->
        val find = (s as? SkillStep.Tap)?.find ?: (s as? SkillStep.ScrollUntil)?.find ?: return@any false
        secretKey(find.text + find.desc + find.any, find.id.firstOrNull(), secretScreen = false)
    }

    /** Whether [s] is a digit or a few (a PIN pad's key, a code): never recorded. */
    internal fun digits(s: String?): Boolean = s != null && s.trim().let { it.isNotEmpty() && it.length <= 8 && it.all { c -> c.isDigit() || c == ' ' } }

    /**
     * The steps worth keeping: looks are not recorded at all; a run of open_app keeps its last; a touch and back at once
     * (a look into something and out) go; scrolls up and down cancel, and the ones left lead the next touch as
     * «прокрутить до …» (a scroll with nothing touched after it goes); a touch on a field before typing in it goes.
     */
    internal fun compress(raw: List<PathRaw>): List<PathRaw> = compressed(withoutBlindRuns(raw))

    /** K90: four and more bare points in a row are a pad without words (a PIN's, a pattern's): never kept. */
    private fun withoutBlindRuns(raw: List<PathRaw>): List<PathRaw> {
        val out = ArrayList<PathRaw>()
        var i = 0
        while (i < raw.size) {
            var j = i
            while (j < raw.size && (raw[j] as? PathRaw.Tap)?.let { it.find.empty && it.x != null } == true) j++
            if (j - i in 1..3) out += raw.subList(i, j)
            if (j == i) out += raw[j++]
            i = j
        }
        return out
    }

    private fun compressed(raw: List<PathRaw>): List<PathRaw> {
        val out = ArrayList<PathRaw>()
        var scrolls = 0
        var axis: String? = null
        for (r in raw) {
            when (r) {
                is PathRaw.Scroll -> {
                    val (a, sign) = when (r.direction) {
                        "down" -> "v" to 1
                        "up" -> "v" to -1
                        "right" -> "h" to 1
                        else -> "h" to -1
                    }
                    if (axis != null && axis != a) scrolls = 0
                    axis = a
                    scrolls += sign
                    continue
                }
                is PathRaw.Open -> {
                    if (out.lastOrNull() is PathRaw.Open) out.removeAt(out.size - 1)
                    if (lastApp(out) == r.app) {
                        scrolls = 0
                        continue
                    }
                }
                is PathRaw.Type -> {
                    // The field is found by the type step itself.
                    val last = out.lastOrNull()
                    if (last is PathRaw.Tap && last.field) out.removeAt(out.size - 1)
                    // Keystrokes into one field: one step.
                    if (last is PathRaw.Type && last.find == r.find) {
                        if (r.submit && !last.submit) out[out.size - 1] = last.copy(submit = true)
                        scrolls = 0
                        continue
                    }
                }
                else -> Unit
            }
            if (r is PathRaw.Tap && scrolls != 0 && !r.find.empty) {
                val dir = when (axis) {
                    "h" -> if (scrolls > 0) "right" else "left"
                    else -> if (scrolls > 0) "down" else "up"
                }
                out += ScrollTo(r.find, dir, (kotlin.math.abs(scrolls) + 2).coerceAtMost(SkillJson.MAX_PATH_SCROLLS))
            }
            scrolls = 0
            out += r
        }
        // A touch, then back at once, with more of the way after it: a look into something and out (never a send,
        // a call, a payment or a deletion: their touch stays whatever follows).
        var i = 0
        while (i + 2 < out.size) {
            val t = out[i]
            if (t is PathRaw.Tap && out[i + 1] is PathRaw.Back && !weighty(t.find)) {
                out.removeAt(i + 1)
                out.removeAt(i)
                if (i > 0 && out[i - 1] is ScrollTo) {
                    out.removeAt(i - 1)
                    i--
                }
                i = maxOf(0, i - 1)
                continue
            }
            i++
        }
        return out
    }

    /** Words of a touch that does something by itself (a send, a call, a payment, a deletion): never dropped. */
    private fun weighty(find: Selector): Boolean {
        val words = (find.text + find.desc + find.any + find.id).joinToString(" ").lowercase()
        return WEIGHTY.any { it in words }
    }

    private val WEIGHTY = listOf(
        "отправ", "send", "удал", "delete", "оплат", "плат", "pay", "позвон", "звон", "call", "куп", "buy", "заказ", "order",
        "подтверд", "confirm", "перевес", "перевод", "transfer", "опублик", "post", "publish",
    )

    private fun lastApp(out: List<PathRaw>): String? = (out.lastOrNull { it is PathRaw.Open } as? PathRaw.Open)?.app

    /** «Прокрутить до [find]»: made by [compress] from the scrolls before a touch. */
    internal data class ScrollTo(val find: Selector, val direction: String, val max: Int) : PathRaw

    /**
     * The [Skill] of [raw] (cleaned first), or null when there is nothing past opening an app, too much to keep, or no
     * app to start in. Typed steps take [TEXT_MARK]; the skill then has the parameter [TEXT].
     */
    internal fun skill(raw: List<PathRaw>, title: String = ""): Skill? {
        val steps = steps(raw)
        if (steps.firstOrNull() !is SkillStep.OpenApp) return null
        if (steps.none { it !is SkillStep.OpenApp }) return null
        if (steps.size > SkillJson.MAX_PATH_STEPS) return null
        val typed = steps.any { it is SkillStep.Type && TEXT_MARK in it.text }
        return Skill(title, steps, if (typed) listOf(TEXT) else emptyList())
    }

    /** K90: whether [raw] makes no path only because it has too many steps. */
    internal fun tooLong(raw: List<PathRaw>): Boolean = steps(raw).size > SkillJson.MAX_PATH_STEPS

    /** The steps of [raw], cleaned; a path starts in its app, and trailing backs leave it and are not part of the way. */
    private fun steps(raw: List<PathRaw>): List<SkillStep> {
        val steps = ArrayList<SkillStep>()
        for (r in compress(raw)) {
            when (r) {
                is PathRaw.Open -> steps += SkillStep.OpenApp(r.app)
                is PathRaw.Tap -> steps += if (r.find.empty && r.x != null && r.y != null) SkillStep.Tap(Selector(), x = r.x, y = r.y) else SkillStep.Tap(r.find)
                is PathRaw.Type -> steps += SkillStep.Type(r.find, TEXT_MARK, r.submit)
                is ScrollTo -> steps += SkillStep.ScrollUntil(r.find, r.direction, r.max)
                is PathRaw.Back -> steps += SkillStep.Back()
                is PathRaw.Steps -> steps += r.steps.map(::placeholder)
                is PathRaw.Scroll -> Unit
            }
        }
        while (steps.lastOrNull() is SkillStep.Back) steps.removeAt(steps.size - 1)
        return steps
    }

    /** A plan's literal typed text becomes the placeholder too: a path keeps no value of the run it came from. */
    private fun placeholder(s: SkillStep): SkillStep = if (s is SkillStep.Type) s.copy(text = TEXT_MARK) else s

    /**
     * What is saved of [skill]: with [withText] (the owner said «с текстом») its typed steps stay with the placeholder;
     * without, the path ends before its first typed step. Null: nothing would be left past opening the app.
     */
    fun forSave(skill: Skill, withText: Boolean): Skill? {
        if (withText || skill.steps.none { it is SkillStep.Type }) return skill
        val upTo = skill.steps.takeWhile { it !is SkillStep.Type }
        if (upTo.none { it !is SkillStep.OpenApp }) return null
        return skill.copy(steps = upTo, params = skill.params - TEXT)
    }

    /** Whether saving [skill] without «с текстом» cuts it before a typed step. */
    fun typed(skill: Skill): Boolean = skill.steps.any { it is SkillStep.Type }

    /** The steps for the owner: «открыть «Telegram», нажать «Поиск», ввести текст» (the first [max]). */
    fun say(skill: Skill, labelOf: (String) -> String? = { null }, max: Int = 6): String {
        val parts = skill.steps.take(max).map { s ->
            when (s) {
                is SkillStep.OpenApp -> tr("open «${labelOf(s.app) ?: s.app}»", "«${labelOf(s.app) ?: s.app}» 열기")
                is SkillStep.Tap -> if (s.byPoint) tr("tap a point", "한 지점 누르기") else tr("tap «${s.find.shown}»", "«${s.find.shown}» 누르기")
                is SkillStep.Type -> tr("type the text", "텍스트 입력")
                is SkillStep.ScrollUntil -> tr("scroll to «${s.find.shown}»", "«${s.find.shown}»까지 스크롤")
                is SkillStep.Back -> tr("back", "뒤로")
                is SkillStep.Check -> tr("check the screen", "화면 확인")
            }
        }
        return parts.joinToString(", ") + if (skill.steps.size > max) ", …" else ""
    }
}

/**
 * GOLOS K86: what a model's run did on the phone, step by step, for the path it may become ([skill]). Only calls that
 * went through count. A run that touched a banking app, or did what a path cannot repeat by itself (a long press, a
 * gesture, a link, the helper, a batch, a plan that stopped on the way), leaves no path.
 */
internal class PathJournal(private val labelOf: (String) -> String? = { null }) {
    private val raw = ArrayList<PathRaw>()

    /** No path from this run (see the class). */
    var spoiled = false
        private set

    /** A value was typed on a secret screen (a password, a code): that step is not part of the path. */
    var secret = false
        private set

    fun record(tool: String, args: JsonObject?, before: CompressedScreen?, after: CompressedScreen?, ok: Boolean, launched: String? = null) {
        for (s in listOfNotNull(before, after)) {
            val pkg = s.packageName ?: continue
            if (BankAppPolicy.isBlocked(pkg, labelOf(pkg))) spoiled = true
        }
        if (!ok || spoiled) return
        when (tool) {
            "open_app" -> {
                val app = launched ?: str(args, "package") ?: str(args, "name") ?: return
                raw += PathRaw.Open(app)
            }
            "tap" -> {
                val index = int(args, "index")
                if (index != null && before != null) {
                    val n = before.elements[index]
                    val sel = PathBuild.selectorOf(before, index)
                    when {
                        n != null && pinKey(before, index, n) -> pinPressed(before)
                        sel != null -> raw += PathRaw.Tap(sel, field = n?.editable == true)
                        n != null -> before.tapPoint(index).let { (x, y) -> raw += PathRaw.Tap(Selector(), x, y) }
                        else -> spoiled = true
                    }
                } else {
                    val x = int(args, "x")
                    val y = int(args, "y")
                    // K90: a key of a PIN pad touched by its point is a key all the same.
                    val under = if (x == null || y == null) null else before?.elements?.entries
                        ?.filter { (_, e) -> e.bounds.containsPoint(x, y) }
                        ?.minByOrNull { (_, e) -> (e.bounds.right - e.bounds.left).toLong() * (e.bounds.bottom - e.bounds.top) }
                    when {
                        x == null || y == null -> spoiled = true
                        before != null && under != null && pinKey(before, under.key, under.value) -> pinPressed(before)
                        else -> raw += PathRaw.Tap(Selector(), x, y)
                    }
                }
            }
            "type_text" -> {
                val index = int(args, "index")
                val n = index?.let { before?.elements?.get(it) }
                val text = str(args, "text").orEmpty()
                if (n == null || before == null) {
                    spoiled = true
                    return
                }
                if (n.password || SecretScreen.secretField(n.hint, n.contentDescription, n.viewId) || SecretScreen.shows(before) || SecretScreen.code(text)) {
                    secret = true
                    return
                }
                raw += PathRaw.Type(PathBuild.selectorOf(before, index) ?: Selector(role = Selector.Role.FIELD), bool(args, "submit") == true)
            }
            "scroll" -> raw += PathRaw.Scroll(str(args, "direction")?.lowercase() ?: "down")
            "swipe" -> {
                val y1 = int(args, "y1")
                val y2 = int(args, "y2")
                val x1 = int(args, "x1")
                val x2 = int(args, "x2")
                if (y1 == null || y2 == null || x1 == null || x2 == null) return
                // A swipe up the screen moves the list down.
                raw += if (kotlin.math.abs(y2 - y1) >= kotlin.math.abs(x2 - x1)) {
                    PathRaw.Scroll(if (y2 < y1) "down" else "up")
                } else {
                    PathRaw.Scroll(if (x2 < x1) "right" else "left")
                }
            }
            "press_key" -> when (str(args, "key")?.lowercase()) {
                "back" -> raw += PathRaw.Back
                "enter", "search" -> (raw.lastOrNull() as? PathRaw.Type)?.let { raw[raw.size - 1] = it.copy(submit = true) }
                else -> Unit
            }
            in UNREPEATABLE -> spoiled = true
            else -> Unit
        }
    }

    /** A run_plan that passed whole. */
    fun plan(steps: List<SkillStep>) {
        if (spoiled) return
        if (PathBuild.hasPins(steps)) spoiled = true else raw += PathRaw.Steps(steps)
    }

    /** A digit's key: its step is never kept; outside a password's screen (a date, a calculator) the way without it leads elsewhere. */
    private fun pinPressed(on: CompressedScreen) {
        if (SecretScreen.shows(on)) secret = true else spoiled = true
    }

    private fun pinKey(screen: CompressedScreen, index: Int, n: com.phoneuse.screen.UiNode): Boolean =
        !n.editable && PathBuild.secretKey(listOf(n.text, n.contentDescription, screen.fullLabels[index]), n.viewId, SecretScreen.shows(screen))

    /** Something a path cannot repeat happened (a plan that stopped on the way, the helper). */
    fun spoil() {
        spoiled = true
    }

    /** The path of this run, or null. */
    fun skill(): Skill? = if (spoiled) null else PathBuild.skill(raw)

    /** The run's way was run_plan alone (K59 keeps such a plan as it is: [SkillBook.lastPlan] stays the model's). */
    val onlyPlans: Boolean get() = raw.isNotEmpty() && raw.all { it is PathRaw.Steps }

    private fun str(a: JsonObject?, k: String): String? = (a?.get(k) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun int(a: JsonObject?, k: String): Int? = (a?.get(k) as? JsonPrimitive)?.intOrNull

    private fun bool(a: JsonObject?, k: String): Boolean? = (a?.get(k) as? JsonPrimitive)?.booleanOrNull

    companion object {
        /** Tools whose effect a path cannot repeat by an element's words. */
        val UNREPEATABLE = setOf("long_press", "pinch", "rotate", "two_finger_swipe", "open_uri", "batch", "delegate")

        /** The one line a done run's reply gets when its path can be kept. */
        val OFFER: String get() = tr("Remember this path? Say: remember as <phrase>.", "이 경로를 기억할까요? «<문구>로 기억해»라고 말해 주세요.")
    }
}

/** GOLOS K86: one accessibility event of the owner's demonstration, as the service reads it (no Android types). */
data class DemoEvent(
    val kind: Kind,
    val pkg: String,
    /** The touched element's texts (the first one names it), its description, view id and hint. */
    val texts: List<String> = emptyList(),
    val desc: String? = null,
    val viewId: String? = null,
    val hint: String? = null,
    val editable: Boolean = false,
    val password: Boolean = false,
    /** The centre of the touched element (a point only for an element with no words and no id). */
    val x: Int? = null,
    val y: Int? = null,
    /** A scroll's direction (down, up, right, left). */
    val direction: String? = null,
    /** A text change's new text: looked at for a code, never kept. */
    val typed: String? = null,
    val at: Long = 0L,
    /** K90: other elements of the screen have the same view id (a list's row): the id says nothing about this one. */
    val sharedId: Boolean = false,
) {
    enum class Kind { CLICK, SCROLL, WINDOW, TEXT }
}

/**
 * GOLOS K86 «смотри и запомни»: the owner's own touches recorded from the accessibility events, until «готово», «стоп
 * запись» or the Stop button. Never recorded: anything in a banking app (the recording does not go there, and says
 * why), the value of any field (only where text was typed), a password field, a field or text that reads as a code, a
 * PIN pad's digits. Nothing is kept on the phone: the steps live in memory until the owner names the path.
 */
object PathDemo {
    /** How long a recording may go on unattended; then it stops by itself. */
    const val TTL_MS = 15 * 60_000L

    /** K90: how long after that (or after Stop) «готово» still means this recording; later only «запомни как …» does. */
    const val HOLD_MS = 15 * 60_000L

    /** Steps held at most (the scrolls of one fling are one). */
    private const val MAX_ACTIONS = 400

    /** Scroll events closer than this in one direction are one scroll (a fling sends many). */
    private const val SCROLL_MERGE_MS = 400L

    class Result(
        val skill: Skill?,
        val title: String?,
        val withText: Boolean,
        /** Banking apps the recording did not go into (packages). */
        val banks: List<String>,
        /** A password, code or PIN was left out. */
        val secret: Boolean,
        /** Text was typed (where is kept; the value never). */
        val typed: Boolean,
        /** K90: the recording ended by itself before the owner said so. */
        val cut: Cut? = null,
        /** K90: more steps than a path may have. */
        val tooLong: Boolean = false,
        /** K90: touches on digits were left out. */
        val digits: Boolean = false,
    )

    /** K90: why a recording stopped by itself: too many actions, or too long. */
    enum class Cut { ACTIONS, TIME }

    private val lock = Any()
    private var raw = ArrayList<PathRaw>()
    private val banks = LinkedHashSet<String>()
    private var secret = false
    private var typed = false
    private var digits = false
    private var current: String? = null
    private var lastScroll: Pair<String, Long>? = null
    private var startedAt = 0L
    private var endedAt = 0L
    private var cut: Cut? = null

    /** K90: the packages with a launcher icon (null: not known) and the home screens, read when the recording starts. */
    private var launchable: Set<String>? = null
    private var homeApps: Set<String> = emptySet()

    /** K90: the home screen was shown since the last step: what comes next is opened anew, not over the app. */
    private var viaHome = false

    /** The phrase given at the start («смотри и запомни как …»), and «с текстом». */
    private var title: String? = null
    private var withText = false

    @Volatile private var state = State.OFF

    private enum class State { OFF, RECORDING, HALTED }

    /** The clock (tests set their own). */
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    /** Said to the owner while recording (a bank app not recorded); the service shows it. Null: not shown. */
    @Volatile var onNote: ((String) -> Unit)? = null

    /** K90: a recording began (true) or ended (false): the service shows and takes away «Идёт запись пути». */
    @Volatile var onState: ((Boolean) -> Unit)? = null

    /** K90: the phone's home screens, asked from the system (CATEGORY_HOME) by the service. */
    @Volatile var homes: () -> Set<String> = { emptySet() }

    /** Whether events are taken now (the service asks before converting one). */
    val recording: Boolean get() = state == State.RECORDING && clock() - startedAt <= TTL_MS

    /** Whether a recording waits for «готово» (recording, or stopped not long ago). */
    val open: Boolean
        get() = when (state) {
            State.OFF -> false
            State.RECORDING -> clock() - startedAt <= TTL_MS + HOLD_MS
            State.HALTED -> clock() - endedAt <= HOLD_MS
        }

    /** K90: whether steps are held for «запомни как …», however long ago the recording ended. */
    val held: Boolean get() = state != State.OFF && raw.isNotEmpty()

    /** [launchable]: the packages of the apps with a launcher icon, or null when they are not known. */
    fun start(title: String?, withText: Boolean, launchable: Set<String>? = null) {
        val home = try {
            homes()
        } catch (e: Exception) {
            emptySet()
        }
        synchronized(lock) {
            raw = ArrayList()
            banks.clear()
            secret = false
            typed = false
            digits = false
            current = null
            lastScroll = null
            cut = null
            viaHome = false
            this.launchable = launchable
            homeApps = home
            this.title = title
            this.withText = withText
            startedAt = clock()
            state = State.RECORDING
        }
        onState?.invoke(true)
    }

    /** The Stop button: no more events; what was recorded waits for «готово» or «запомни как …». [note] is said if it was going. */
    fun halt(note: String? = null) {
        val was = synchronized(lock) {
            (state == State.RECORDING).also { going ->
                if (going) {
                    state = State.HALTED
                    endedAt = minOf(clock(), startedAt + TTL_MS)
                    if (clock() - startedAt > TTL_MS) cut = Cut.TIME
                }
            }
        }
        if (!was) return
        onState?.invoke(false)
        note?.let { n -> onNote?.invoke(n) }
    }

    /** K90: ends a recording left on for longer than [TTL_MS], and says so. */
    fun expire() {
        if (state == State.RECORDING && !recording) halt(TIME_NOTE)
    }

    /** Forgets the recording. */
    fun clear() {
        val was = synchronized(lock) {
            val going = state == State.RECORDING
            raw = ArrayList()
            banks.clear()
            state = State.OFF
            title = null
            going
        }
        if (was) onState?.invoke(false)
    }

    fun feed(e: DemoEvent) {
        expire()
        val before = state
        val note = synchronized(lock) { take(e) }
        if (before == State.RECORDING && state == State.HALTED) onState?.invoke(false)
        note?.let { n -> onNote?.invoke(n) }
    }

    /** Takes [e] into the recording (under [lock]); the note to say, if any. */
    private fun take(e: DemoEvent): String? {
        if (!recording) return null
        // K90: the system's «назад» button names itself (the gesture sends nothing: SkillEngine finds that way back itself).
        if (e.pkg == SYSTEM_UI && e.kind == DemoEvent.Kind.CLICK && e.viewId == SYSTEM_BACK) {
            return if (current != null && raw.isNotEmpty() && raw.last() !is PathRaw.Open) add(PathRaw.Back) else null
        }
        if (home(e.pkg)) {
            viaHome = true
            return null
        }
        if (ignored(e.pkg) || permissionWindow(e.pkg)) return null
        if (BankAppPolicy.isBlocked(e.pkg, null)) {
            current = null
            return if (banks.add(e.pkg)) BANK_NOTE else null
        }
        // K90: a window over the app (a file to pick, a share sheet), or a package that has no icon to open it by: its
        // touches belong to the app under it, and coming back from it opens nothing.
        val over = e.pkg != current && !opensByIcon(e.pkg)
        if (over && (current == null || viaHome)) return null
        if (!over && e.kind != DemoEvent.Kind.WINDOW && e.kind != DemoEvent.Kind.CLICK && e.pkg != current) return null
        when (e.kind) {
            DemoEvent.Kind.WINDOW -> return if (over) null else front(e.pkg)
            DemoEvent.Kind.CLICK -> {
                if (!over) front(e.pkg)?.let { return it }
                lastScroll = null
                // A PIN pad's key, a code: never.
                if (PathBuild.secretKey(e.texts.take(1) + e.desc, e.viewId, secretScreen = true)) {
                    digits = true
                    secret = true
                    return null
                }
                if (e.texts.any(SecretScreen::code)) {
                    secret = true
                    return null
                }
                if (e.editable) return add(PathRaw.Tap(Selector(role = Selector.Role.FIELD), field = true))
                val sel = PathBuild.selectorOf(e.texts, e.desc, e.viewId, spare = !e.sharedId)
                return when {
                    sel != null -> add(PathRaw.Tap(sel, over = over))
                    e.x != null && e.y != null -> add(PathRaw.Tap(Selector(), e.x, e.y, over = over))
                    else -> null
                }
            }
            DemoEvent.Kind.SCROLL -> {
                val dir = e.direction ?: return null
                val prev = lastScroll
                lastScroll = dir to e.at
                if (prev != null && prev.first == dir && e.at - prev.second in 0..SCROLL_MERGE_MS) return null
                return add(PathRaw.Scroll(dir))
            }
            DemoEvent.Kind.TEXT -> {
                if (e.password || SecretScreen.secretField(e.hint, e.desc, e.viewId) || e.typed?.let(SecretScreen::code) == true || PathBuild.digits(e.typed)) {
                    secret = true
                    // A field already taken for typing is left out too.
                    if (raw.lastOrNull() is PathRaw.Tap && (raw.last() as PathRaw.Tap).field) raw.removeAt(raw.size - 1)
                    return null
                }
                // K90: a field emptied (after «Отправить», by the app) is not typing.
                if (e.typed != null && e.typed.isBlank()) return null
                typed = true
                val find = Selector(
                    any = listOfNotNull(e.hint?.trim()?.takeIf { it.isNotEmpty() }),
                    desc = listOfNotNull(e.desc?.trim()?.takeIf { it.isNotEmpty() }),
                    id = if (e.hint.isNullOrBlank() && e.desc.isNullOrBlank()) listOfNotNull(e.viewId) else emptyList(),
                    role = Selector.Role.FIELD,
                )
                // Keystrokes into one field are one step.
                if ((raw.lastOrNull() as? PathRaw.Type)?.find == find) return null
                return add(PathRaw.Type(find))
            }
        }
    }

    /** Adds a step (under [lock]); past [MAX_ACTIONS] the recording ends, and the note says so. */
    private fun add(step: PathRaw): String? {
        if (raw.size >= MAX_ACTIONS) {
            state = State.HALTED
            endedAt = clock()
            cut = Cut.ACTIONS
            return ACTIONS_NOTE
        }
        raw += step
        return null
    }

    /** [pkg] is in front: a step that opens it, unless it already was. */
    private fun front(pkg: String): String? {
        viaHome = false
        if (pkg == current) return null
        // Touches over the app that led to another app (a side bar's icon) are the opening itself.
        while ((raw.lastOrNull() as? PathRaw.Tap)?.over == true) raw.removeAt(raw.size - 1)
        current = pkg
        lastScroll = null
        return add(PathRaw.Open(pkg))
    }

    /** Whether [pkg] is an app the owner opened, not a system window over one. */
    private fun opensByIcon(pkg: String): Boolean {
        // A file picker may have an icon of its own: over an app it is the app's window.
        if (PICKERS.any { it in pkg.lowercase() }) return (current == null || viaHome) && launchable?.contains(pkg) != false
        return launchable?.contains(pkg) ?: true
    }

    /** Ends the recording: the path it makes (or null), with what was left out. */
    fun finish(): Result {
        val was = state == State.RECORDING
        val r = synchronized(lock) {
            val end = if (state == State.RECORDING && clock() - startedAt > TTL_MS) Cut.TIME else cut
            val skill = PathBuild.skill(raw, title.orEmpty())
            val r = Result(skill, title, withText, banks.toList(), secret, typed, end, skill == null && PathBuild.tooLong(raw), digits)
            raw = ArrayList()
            banks.clear()
            state = State.OFF
            title = null
            r
        }
        if (was) onState?.invoke(false)
        return r
    }

    /** K90: whether [pkg] is a home screen now (for a check that something else came to the front). */
    fun homeScreen(pkg: String): Boolean = home(pkg) || try {
        pkg in homes()
    } catch (e: Exception) {
        false
    }

    /** K90: a home screen: one the system names as such, or by its package's name. */
    private fun home(pkg: String): Boolean = pkg in homeApps || HOME_WORDS.any { it in pkg.lowercase() }

    /** GOLOS's own app, the system bar and the keyboard: not part of a path. */
    private fun ignored(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p == OWN || p in SYSTEM || KEYBOARD_WORDS.any { it in p }
    }

    /** K90: the system's question about a permission or an installation: the owner answers it, a path never does. */
    fun permissionWindow(pkg: String?): Boolean = pkg != null && pkg.lowercase().let { "permissioncontroller" in it || "packageinstaller" in it }

    private const val OWN = com.phoneuse.BuildConfig.APPLICATION_ID
    private const val SYSTEM_UI = "com.android.systemui"
    private const val SYSTEM_BACK = "com.android.systemui:id/back"
    private val SYSTEM = setOf(SYSTEM_UI, "android", "com.google.android.googlequicksearchbox")
    private val HOME_WORDS = listOf("launcher", "com.miui.home")
    private val KEYBOARD_WORDS = listOf("inputmethod", "keyboard", "honeyboard", "swiftkey", "gboard")

    /** The system's windows for picking a file, a photo or an app to share to. */
    private val PICKERS = listOf("documentsui", "photopicker", "providers.media", "intentresolver")

    val TIME_NOTE: String
        get() = tr(
            "The path recording stopped by itself after 15 minutes. Say «done» or «remember as <phrase>».",
            "15분이 지나 경로 기록이 저절로 멈췄어요. «완료» 또는 «<문구>로 기억해»라고 말해 주세요.",
        )

    val ACTIONS_NOTE: String
        get() = tr(
            "The path recording stopped: there were too many actions. Say «done» or «remember as <phrase>».",
            "동작이 너무 많아 경로 기록이 멈췄어요. «완료» 또는 «<문구>로 기억해»라고 말해 주세요.",
        )

    /** Said when the notification's Stop is pressed. */
    val STOPPED_NOTE: String
        get() = tr(
            "The path recording is stopped. Say «done» or «remember as <phrase>».",
            "경로 기록을 멈췄어요. «완료» 또는 «<문구>로 기억해»라고 말해 주세요.",
        )

    /** Said when the quick commands are switched off while a path is recorded. */
    val QUICK_OFF_NOTE: String
        get() = tr(
            "The path recording is stopped: quick commands are off. To keep the path, switch them on and say «remember as <phrase>».",
            "빠른 명령이 꺼져서 경로 기록을 멈췄어요. 경로를 저장하려면 다시 켜고 «<문구>로 기억해»라고 말해 주세요.",
        )

    val BANK_NOTE: String
        get() = tr(
            "I don't record in banking apps: Lucirion Voice does not operate them. Do this part yourself.",
            "은행 앱에서는 기록하지 않아요: Lucirion Voice는 은행 앱을 조작하지 않아요. 이 부분은 직접 해 주세요.",
        )
}

/** GOLOS K86: a question about a path waiting for «да» or «нет». */
sealed interface PathPending {
    val at: Long

    /**
     * «Сохранить как «X»?» after a demonstration started with its name. K90: waits until the owner says no or shows
     * another path. [direct]: nothing else was said since the question, so a bare «да» or «нет» is its answer.
     */
    data class Keep(val skill: Skill, val withText: Boolean, override val at: Long, val direct: Boolean = true) : PathPending

    /** «Удалить путь «X»?». */
    data class Forget(val title: String, override val at: Long) : PathPending

    companion object {
        const val TTL_MS = 120_000L
    }
}

/** GOLOS K86: the owner's words about paths, read by rule (no model). Anything else is null and goes its usual way. */
object PathPhrases {
    sealed interface Ask {
        /** «Смотри и запомни», «запиши путь», «научись» (with the phrase already, and «с текстом»). */
        data class Teach(val title: String?, val withText: Boolean) : Ask

        /** «Готово», «стоп запись»: the end of a demonstration (only while one is open). */
        data object Finish : Ask

        /** «Запомни как <фраза>» (with «с текстом»). */
        data class Save(val title: String, val withText: Boolean) : Ask

        /** K93: «повтори путь», «сделай как я показывала»: the path kept last, asked about first. */
        data object Again : Ask

        /** «Какие пути ты знаешь». */
        data object List : Ask

        /** «Забудь путь <фраза>». */
        data class Forget(val title: String) : Ask

        data object Yes : Ask

        data object No : Ask
    }

    private val O = setOf(RegexOption.IGNORE_CASE)
    private const val TEXT_TAIL = "(?:\\s*,?\\s+(?:с|со|вместе\\s+с)\\s+(?:текстом|вводом(?:\\s+текста)?)|\\s*,?\\s+with\\s+(?:the\\s+)?text)"

    private val TEACH = listOf(
        Regex("^(?:смотри|посмотри|следи)\\s+и\\s+(?:запоминай|запомни|учись)(?:\\s+как\\s+(.+?))?($TEXT_TAIL)?$", O),
        // K93: «смотри, я покажу как надо».
        Regex("^(?:смотри|посмотри|гляди|запоминай|учись)\\s*,?\\s+(?:как\\s+)?(?:я\\s+)?(?:сейчас\\s+)?(?:(?:тебе\\s+)?(?:покажу|показываю|научу|делаю|сделаю))(?:\\s+(?:тебе|сейчас|как|что|это|надо|нужно|я|делаю|делать|правильно))*()()$", O),
        // K93: «запомни путь», «запомни как я это делаю».
        Regex("^запомни\\s+(?:этот\\s+|мой\\s+)?путь()()$|^запомни\\s*,?\\s+как\\s+(?:я\\s+)?(?:это\\s+)?(?:делаю|делать|делается)(?:\\s+это)?()()$", O),
        Regex("^(?:запиши|записывай|начни\\s+записывать|начни\\s+запись)\\s+(?:мой\\s+)?(?:путь|маршрут\\s+по\\s+телефону)(?:\\s+(?:как\\s+)?(.+?))?($TEXT_TAIL)?$", O),
        Regex("^(?:научись|учись)(?:\\s+(?:как\\s+)?(.+?))?($TEXT_TAIL)?$", O),
        Regex("^(?:watch\\s+and\\s+learn|record\\s+(?:a\\s+|the\\s+|my\\s+)?path|learn\\s+this)(?:\\s+as\\s+(.+?))?($TEXT_TAIL)?$", O),
    )
    /** K90: one of these, or several together («всё, хватит», «спасибо, готово»). */
    private const val END =
        "(?:готово|все|всё|я\\s+все|я\\s+всё|я\\s+(?:все\\s+|всё\\s+)?(?:закончил|закончила|сделал|сделала|показал|показала)|стоп|(?:стоп|останови|закончи|заверши|прекрати)\\s+запись|конец\\s+записи|закончил|закончила|закончили|" +
            "хватит|достаточно|конец|done|stop|stop\\s+recording|finished|enough|that'?s\\s+(?:it|all))"
    private const val AROUND = "(?:показывать|записывать|запись|это|ну|спасибо|пожалуйста|вот|и|на\\s+этом|ok|ок|окей|thanks|thank\\s+you)"
    private val FINISH = Regex("^(?:$AROUND[\\s,.!]+)*$END(?:[\\s,.!]+(?:$END|$AROUND))*$", O)
    private val SAVE = listOf(
        Regex("^(?:запомни|сохрани)(?:\\s+(?:это|этот\\s+путь|путь|так))?\\s*,?\\s+как\\s+(.+?)($TEXT_TAIL)?$", O),
        Regex("^(?:сохрани|запомни)\\s+путь\\s+(.+?)($TEXT_TAIL)?$", O),
        Regex("^(?:remember|save)(?:\\s+(?:this|it|this\\s+path|the\\s+path))?\\s+as\\s+(.+?)($TEXT_TAIL)?$", O),
    )
    private val LIST = listOf(
        Regex("^какие\\s+(?:у\\s+тебя\\s+)?(?:есть\\s+)?пути(?:\\s+ты\\s+знаешь)?$", O),
        Regex("^какие\\s+пути\\s+(?:ты\\s+)?(?:знаешь|помнишь)$", O),
        Regex("^(?:мои|покажи|покажи\\s+мои|все|список|(?:покажи|прочитай|назови)\\s+список|(?:перечисли|назови)(?:\\s+(?:мои|все))?)\\s+(?:пути|путей|маршруты)$", O),
        Regex("^какие\\s+пути\\s+(?:(?:ты|я)\\s+)?(?:запомнил|запомнила|записал|записала|сохранил|сохранила|сохранены|есть)$|^что\\s+ты\\s+(?:запомнил|запомнила)$", O),
        Regex("^(?:what|which)\\s+paths\\s+do\\s+you\\s+know$|^(?:my|list|show)\\s+(?:my\\s+)?paths$", O),
    )
    private val AGAIN = Regex(
        "^(?:повтори|пройди|выполни|запусти)\\s+(?:(?:этот|последний|мой|тот)\\s+)?путь$|^(?:сделай|повтори|делай)\\s+(?:(?:так|всё|все|то\\s+же|это)\\s*,?\\s+)*(?:как|что)\\s+я\\s+(?:тебе\\s+)?(?:показал[аи]?|показывал[аи]?|учил[аи]?|научил[аи]?|делал[аи]?)$",
        O,
    )
    private val FORGET = listOf(
        Regex("^(?:забудь|удали|сотри)\\s+(?:путь|маршрут)\\s+(.+)$", O),
        Regex("^(?:forget|delete|remove)\\s+(?:the\\s+)?path\\s+(.+)$", O),
    )
    private val YES = setOf(
        "да", "ага", "угу", "конечно", "давай", "да давай", "верно", "сохрани", "да сохрани", "удали", "да удали", "ок", "окей", "хорошо",
        "yes", "yeah", "sure", "ok", "okay",
    )
    private val DELETE_YES = setOf("удали", "да удали")
    private val NO = setOf("нет", "не", "не надо", "неа", "нет не надо", "отмена", "не нужно", "no", "nope", "cancel")

    /** K90: the answers to «Сохранить как «X»?» that say themselves what they mean, whenever they come. */
    private val KEEP_YES = Regex(
        "^(?:(?:да|ага|угу|ок|окей|хорошо|конечно|давай|yes|ok|okay)\\s+)*(?:сохрани|сохраняй|сохранить|сохраните|запомни|запоминай|запомнить|save|keep|remember)" +
            "(?:\\s+(?:его|это|этот|мой|it|this|the))?(?:\\s+(?:путь|path))?(?:\\s+(?:пожалуйста|please))?$",
    )
    private val KEEP_NO = Regex(
        "^(?:(?:нет|no)\\s+)?(?:не\\s+(?:надо\\s+|нужно\\s+)?(?:сохраняй|сохранять|запоминай|запоминать)|don t\\s+(?:save|keep|remember))(?:\\s+(?:его|это|этот|it|this))?(?:\\s+(?:путь|path))?$",
    )
    private val LEAD_YES = Regex("^(?:да|ага|ок|хорошо|yes|ok)[\\s,]+(?=(?:сохрани|запомни|remember|save))", O)

    private fun clean(message: String): String =
        Spoken.core(message).replace(Regex("[«»\"“”„]"), "").replace(Regex("\\s+"), " ").trimEnd('.', '!', '?', ' ')

    /** K95: [message] for a path's name: only what is plainly not a part of it goes («пожалуйста», «Люцирион», «…, голос»). */
    private fun asNamed(message: String): String {
        var t = Spoken.search(message)
        while (true) {
            val next = Spoken.search(CALLED.replace(t, ""))
            if (next == t) break
            t = next
        }
        return t.replace(Regex("[«»\"“”„]"), "").replace(Regex("\\s+"), " ").trimEnd('.', '!', '?', ',', ' ')
    }

    private val CALLED = Regex("(?:\\s+(?:л[юу]цирион|лусирион|lucirion)(?:\\s+(?:войс|voice))?|\\s*[,.;!]\\s*(?:голос|golos|спасибо|давай(?:те)?|ну|блин))[\\s,.!?;]*$", O)

    /** K93: «научись говорить быстрее» asks about the helper itself: not a path. */
    private val NOT_A_PATH = Regex("^(?:не\\s|говорить|читать|слушать|слышать|понимать|отвечать|разговаривать|молчать|быть|думать|работать|меня\\s)", O)

    private fun title(raw: String?): String? = raw?.trim()?.trimEnd('.', '!', '?', ',')?.takeIf { it.length in 1..60 }

    /**
     * [message] as a path ask. [recording]: a demonstration is open (only then is «готово» its end); [answering]: a
     * question waits for «да» / «нет» (only then is «да» its answer); [keep]: that question is «Сохранить как «X»?».
     */
    fun parse(message: String, recording: Boolean = false, answering: Boolean = false, keep: PathPending.Keep? = null): Ask? {
        val said = clean(message)
        val t = if (keep != null) LEAD_YES.replace(said, "") else said
        if (t.isEmpty() || t.length > 200) return null
        val plain = t.lowercase().replace('ё', 'е').replace(Regex("[^а-яa-z ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (keep != null) {
            if (KEEP_YES.matches(plain)) return Ask.Yes
            if (KEEP_NO.matches(plain) || plain in NO && keep.direct) return Ask.No
            if (keep.direct && plain !in DELETE_YES && plain in YES.map { it.replace('ё', 'е') }) return Ask.Yes
        } else if (answering) {
            if (plain in YES.map { it.replace('ё', 'е') }) return Ask.Yes
            if (plain in NO) return Ask.No
        }
        if (recording && FINISH.matches(t)) return Ask.Finish
        // K95: the name as it was said («включи голос»); [t] has lost its «голос», «давай», «спасибо».
        val full = LEAD_YES.takeIf { keep != null }?.replace(asNamed(message), "") ?: asNamed(message)
        TEACH.firstNotNullOfOrNull { it.find(t) }?.let { m ->
            val name = title(m.groupValues[1].takeIf { it.isNotBlank() })?.let { short ->
                title(TEACH.firstNotNullOfOrNull { it.find(full) }?.groupValues?.get(1)) ?: short
            }
            if (name != null && NOT_A_PATH.containsMatchIn(name)) return null
            return Ask.Teach(name, m.groupValues[2].isNotBlank())
        }
        SAVE.firstNotNullOfOrNull { it.find(full) ?: it.find(t) }?.let { m ->
            val name = title(m.groupValues[1]) ?: return null
            // «Запомни как навык …» is K59's.
            if (Regex("^(?:навык|skill)(?![а-яёa-z])", O).containsMatchIn(name)) return null
            return Ask.Save(name, m.groupValues[2].isNotBlank())
        }
        if (LIST.any { it.matches(t) }) return Ask.List
        if (AGAIN.matches(t)) return Ask.Again
        FORGET.firstNotNullOfOrNull { it.find(full) ?: it.find(t) }?.let { m -> return title(m.groupValues[1])?.let { Ask.Forget(it) } }
        return null
    }
}

/**
 * GOLOS K86: a saved path by the owner's phrase, without a model: its own phrase (and the phrase with the text for a
 * typed step after it), then close wordings by the K71 word closeness: [Match.sure] runs at once, a weaker one asks
 * «да / нет» first.
 */
object PathMatch {
    /** At this closeness and above the path runs without a question. */
    const val SURE = 0.9

    /** From this closeness the path is offered with a question. */
    const val ASK = 0.7

    class Match(val skill: Skill, val score: Double, val text: String?) {
        val sure: Boolean get() = score >= SURE
    }

    fun words(s: String): List<String> = SkillMatch.norm(s).split(' ').filter { it.isNotEmpty() }

    private fun meaning(s: String): List<String> = words(s).filter { it !in Aligner.FILLERS }

    /** The best saved path for [message], or null. */
    fun best(message: String, saved: List<Skill>): Match? {
        asSaid(message, saved)?.let { return it }
        val said = words(Spoken.core(message))
        if (said.isEmpty()) return null
        var best: Match? = null
        for (skill in saved) {
            val own = words(skill.title)
            if (own.isEmpty()) continue
            // K93: a refusal, a story or a question about the path («не отметь», «отметил», «надо ли отметить») never runs it.
            if (said != own && stray(said, own)) continue
            val m = when {
                said == own -> Match(skill, 1.0, null)
                // «<путь> <текст>»: the words after the phrase are the text of its typed step.
                PathBuild.TEXT in skill.params && said.size > own.size && said.subList(0, own.size) == own ->
                    Match(skill, 1.0, tail(Spoken.lead(message), own.size))
                else -> score(said, own).takeIf { it >= ASK }?.let { Match(skill, it, null) }
            } ?: continue
            if (best == null || m.score > best.score) best = m
        }
        return best
    }

    /**
     * K95: a path whose own phrase stands in [message] as it was said: «голос мамы», «слушай радио», «давай домой» begin
     * with words that are an address or a filler elsewhere. Around the phrase only such words may be (or, after it, the
     * text of its typed step). The longest phrase wins.
     */
    private fun asSaid(message: String, saved: List<Skill>): Match? {
        val said = words(message)
        for (skill in saved.sortedByDescending { words(it.title).size }) {
            val own = words(skill.title)
            if (own.isEmpty() || own.size > said.size) continue
            for (i in 0..said.size - own.size) {
                if (said.subList(i, i + own.size) != own) continue
                if (i > 0 && Spoken.lead(said.take(i).joinToString(" ") + " $MARK") != MARK) break
                val rest = said.drop(i + own.size)
                if (rest.isEmpty()) return Match(skill, 1.0, null)
                if (PathBuild.TEXT in skill.params) {
                    if (rest[0] in LATER) break
                    return Match(skill, 1.0, tail(message, i + own.size))
                }
                if (Spoken.core("$MARK " + rest.joinToString(" ")) == MARK) return Match(skill, 1.0, null)
            }
        }
        return null
    }

    private const val MARK = "ъъъ"

    /** K93: words of [said] (not of the path's own phrase) that make it anything but the request to do it now. */
    private fun stray(said: List<String>, own: List<String>): Boolean {
        val typed = own.size < said.size && said.subList(0, own.size) == own
        val rest = if (typed) emptyList() else said.filter { it !in own }
        return rest.any { it in STRAY || Spoken.past(it) } || typed && said[own.size] in LATER
    }

    private val LATER = setOf("завтра", "вчера", "потом", "позже", "послезавтра", "нельзя", "нет")
    private val STRAY = LATER + setOf("не", "ли", "почему", "зачем", "уже", "когда", "никогда", "отмена", "стоп", "don't", "not", "never")

    /** The words of [message] after the first [n] (as said, punctuation aside). */
    private fun tail(message: String, n: Int): String? {
        val tokens = message.trim().split(Regex("\\s+")).filter { t -> t.any { it.isLetterOrDigit() } }
        return tokens.drop(n).joinToString(" ").trim().takeIf { it.isNotEmpty() }
    }

    /** How close [said] is to the path's phrase [own]: each phrase word's best match, less for words too many. */
    fun score(said: List<String>, own: List<String>): Double {
        val s = said.filter { it !in Aligner.FILLERS }
        val o = own.filter { it !in Aligner.FILLERS }.ifEmpty { own }
        if (s.isEmpty()) return 0.0
        if (s == o) return 1.0
        // A one-word phrase only by itself or a slip in it.
        if (o.size == 1 && s.size > 1) return 0.0
        var sum = 0.0
        val used = HashSet<Int>()
        for (w in o) {
            var bestAt = -1
            var bestSim = 0.0
            for ((j, v) in s.withIndex()) {
                if (j in used) continue
                val sim = word(v, w)
                if (sim > bestSim) {
                    bestSim = sim
                    bestAt = j
                }
            }
            if (bestAt >= 0) used += bestAt
            sum += bestSim
        }
        val extra = s.size - used.size
        return (sum / o.size - EXTRA * extra).coerceIn(0.0, 1.0)
    }

    /** One word for another: K71's closeness, or a shared start of 5 letters and more («отметь» / «отметить»). */
    private fun word(a: String, b: String): Double {
        val f = Fuzzy.word(a, b)
        if (f > 0.0) return f
        val common = a.zip(b).takeWhile { (x, y) -> x == y }.size
        return if (common >= 5 && common * 4 >= minOf(a.length, b.length) * 3) 0.85 else 0.0
    }

    private const val EXTRA = 0.2
}

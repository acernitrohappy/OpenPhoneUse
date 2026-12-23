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

    /** A touch on an element found by [find]; a bare point ([x], [y]) only when the element has no words and no id. */
    data class Tap(val find: Selector, val x: Int? = null, val y: Int? = null, val field: Boolean = false) : PathRaw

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

    /** Labels longer than this are cut to their first part (a chat row's «Иван, привет, 12:30» → «Иван»). */
    private const val LABEL_CHARS = 60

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
        return selectorOf(listOfNotNull(n.text, screen.fullLabels[index]), n.contentDescription, n.viewId)
    }

    /**
     * A selector from what a touched element says: its first text, its description; its view id only when it says
     * nothing (an id alone is often the same for every row of a list). Null: nothing to find it by.
     */
    internal fun selectorOf(texts: List<String?>, desc: String?, viewId: String?): Selector? {
        val text = texts.firstNotNullOfOrNull { label(it) }
        val d = label(desc)
        if (text == null && d == null) {
            val id = viewId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return Selector(id = listOf(id))
        }
        return Selector(text = listOfNotNull(text), desc = listOfNotNull(d))
    }

    /** A label as a step keeps it: trimmed, a long one cut to its first part. */
    private fun label(s: String?): String? {
        val t = s?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (t.length <= LABEL_CHARS) return t
        val head = t.substringBefore(", ").trim()
        return (if (head.length in 2..LABEL_CHARS) head else t.take(LABEL_CHARS)).trim()
    }

    /** Whether [s] is a digit or a few (a PIN pad's key, a code): never recorded. */
    internal fun digits(s: String?): Boolean = s != null && s.trim().let { it.isNotEmpty() && it.length <= 8 && it.all { c -> c.isDigit() || c == ' ' } }

    /**
     * The steps worth keeping: looks are not recorded at all; a run of open_app keeps its last; a touch and back at once
     * (a look into something and out) go; scrolls up and down cancel, and the ones left lead the next touch as
     * «прокрутить до …» (a scroll with nothing touched after it goes); a touch on a field before typing in it goes.
     */
    internal fun compress(raw: List<PathRaw>): List<PathRaw> {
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
                out += ScrollTo(r.find, dir, (kotlin.math.abs(scrolls) + 2).coerceAtMost(SkillJson.MAX_SCROLLS))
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
        // A path starts in its app; trailing backs leave it and are not part of the way.
        while (steps.lastOrNull() is SkillStep.Back) steps.removeAt(steps.size - 1)
        if (steps.firstOrNull() !is SkillStep.OpenApp) return null
        if (steps.none { it !is SkillStep.OpenApp }) return null
        if (steps.size > SkillJson.MAX_PATH_STEPS) return null
        val typed = steps.any { it is SkillStep.Type && TEXT_MARK in it.text }
        return Skill(title, steps, if (typed) listOf(TEXT) else emptyList())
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
                        n != null && PathBuild.digits(n.text ?: n.contentDescription) && SecretScreen.shows(before) -> secret = true
                        sel != null -> raw += PathRaw.Tap(sel, field = n?.editable == true)
                        n != null -> before.tapPoint(index).let { (x, y) -> raw += PathRaw.Tap(Selector(), x, y) }
                        else -> spoiled = true
                    }
                } else {
                    val x = int(args, "x")
                    val y = int(args, "y")
                    if (x != null && y != null) raw += PathRaw.Tap(Selector(), x, y) else spoiled = true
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
        if (!spoiled) raw += PathRaw.Steps(steps)
    }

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
    private const val MAX_EVENTS = 400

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
    )

    private val lock = Any()
    private var raw = ArrayList<PathRaw>()
    private val banks = LinkedHashSet<String>()
    private var secret = false
    private var typed = false
    private var current: String? = null
    private var lastScroll: Pair<String, Long>? = null
    private var events = 0
    private var startedAt = 0L

    /** The phrase given at the start («смотри и запомни как …»), and «с текстом». */
    private var title: String? = null
    private var withText = false

    @Volatile private var state = State.OFF

    private enum class State { OFF, RECORDING, HALTED }

    /** The clock (tests set their own). */
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    /** Said to the owner while recording (a bank app not recorded); the service shows it. Null: not shown. */
    @Volatile var onNote: ((String) -> Unit)? = null

    /** Whether events are taken now (the service asks before converting one). */
    val recording: Boolean get() = state == State.RECORDING && clock() - startedAt <= TTL_MS

    /** Whether a recording waits to be built (recording, or stopped by the button). */
    val open: Boolean get() = state != State.OFF

    fun start(title: String?, withText: Boolean) = synchronized(lock) {
        raw = ArrayList()
        banks.clear()
        secret = false
        typed = false
        current = null
        lastScroll = null
        events = 0
        this.title = title
        this.withText = withText
        startedAt = clock()
        state = State.RECORDING
    }

    /** The Stop button: no more events; what was recorded waits for «готово» or «запомни как …». */
    fun halt() {
        synchronized(lock) { if (state == State.RECORDING) state = State.HALTED }
    }

    /** Forgets the recording. */
    fun clear() = synchronized(lock) {
        raw = ArrayList()
        banks.clear()
        state = State.OFF
        title = null
    }

    fun feed(e: DemoEvent) {
        val note = synchronized(lock) { take(e) }
        note?.let { n -> onNote?.invoke(n) }
    }

    /** Takes [e] into the recording (under [lock]); the note to say, if any. */
    private fun take(e: DemoEvent): String? {
        if (!recording) return null
        if (++events > MAX_EVENTS) {
            state = State.HALTED
            return null
        }
        if (ignored(e.pkg)) return null
        if (BankAppPolicy.isBlocked(e.pkg, null)) {
            current = null
            return if (banks.add(e.pkg)) BANK_NOTE else null
        }
        when (e.kind) {
            DemoEvent.Kind.WINDOW -> if (e.pkg != current) {
                raw += PathRaw.Open(e.pkg)
                current = e.pkg
            }
            DemoEvent.Kind.CLICK -> {
                if (e.pkg != current) {
                    raw += PathRaw.Open(e.pkg)
                    current = e.pkg
                }
                // A PIN pad's key, a code: never.
                if (PathBuild.digits(e.texts.firstOrNull()) || PathBuild.digits(e.desc) || e.texts.any(SecretScreen::code)) {
                    secret = true
                    return null
                }
                if (e.editable) {
                    raw += PathRaw.Tap(Selector(role = Selector.Role.FIELD), field = true)
                    return null
                }
                val sel = PathBuild.selectorOf(e.texts, e.desc, e.viewId)
                when {
                    sel != null -> raw += PathRaw.Tap(sel)
                    e.x != null && e.y != null -> raw += PathRaw.Tap(Selector(), e.x, e.y)
                }
            }
            DemoEvent.Kind.SCROLL -> {
                if (e.pkg != current) return null
                val dir = e.direction ?: return null
                val prev = lastScroll
                lastScroll = dir to e.at
                if (prev != null && prev.first == dir && e.at - prev.second in 0..SCROLL_MERGE_MS) return null
                raw += PathRaw.Scroll(dir)
            }
            DemoEvent.Kind.TEXT -> {
                if (e.pkg != current) return null
                if (e.password || SecretScreen.secretField(e.hint, e.desc, e.viewId) || e.typed?.let(SecretScreen::code) == true || PathBuild.digits(e.typed)) {
                    secret = true
                    // A field already taken for typing is left out too.
                    if (raw.lastOrNull() is PathRaw.Tap && (raw.last() as PathRaw.Tap).field) raw.removeAt(raw.size - 1)
                    return null
                }
                typed = true
                val find = Selector(
                    any = listOfNotNull(e.hint?.trim()?.takeIf { it.isNotEmpty() }),
                    desc = listOfNotNull(e.desc?.trim()?.takeIf { it.isNotEmpty() }),
                    id = if (e.hint.isNullOrBlank() && e.desc.isNullOrBlank()) listOfNotNull(e.viewId) else emptyList(),
                    role = Selector.Role.FIELD,
                )
                raw += PathRaw.Type(find)
            }
        }
        return null
    }

    /** Ends the recording: the path it makes (or null), with what was left out. */
    fun finish(): Result = synchronized(lock) {
        val r = Result(PathBuild.skill(raw, title.orEmpty()), title, withText, banks.toList(), secret, typed)
        raw = ArrayList()
        banks.clear()
        state = State.OFF
        title = null
        r
    }

    /** GOLOS's own app, the home screen, the system bar and the keyboard: not part of a path. */
    private fun ignored(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p == OWN || p in SYSTEM || HOME_WORDS.any { it in p }
    }

    private const val OWN = com.phoneuse.BuildConfig.APPLICATION_ID
    private val SYSTEM = setOf("com.android.systemui", "android", "com.google.android.googlequicksearchbox")
    private val HOME_WORDS = listOf("launcher", "com.miui.home", "inputmethod", "keyboard", "honeyboard", "swiftkey", "gboard")

    val BANK_NOTE: String
        get() = tr(
            "I don't record in banking apps: Lucirion Voice does not operate them. Do this part yourself.",
            "은행 앱에서는 기록하지 않아요: Lucirion Voice는 은행 앱을 조작하지 않아요. 이 부분은 직접 해 주세요.",
        )
}

/** GOLOS K86: a question about a path waiting for «да» or «нет». */
sealed interface PathPending {
    val at: Long

    /** «Сохранить как «X»?» after a demonstration started with its name. */
    data class Keep(val skill: Skill, val withText: Boolean, override val at: Long) : PathPending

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
        // K93: «запомни путь», «запомни как я это делаю».
        Regex("^запомни\\s+(?:этот\\s+|мой\\s+)?путь()()$|^запомни\\s*,?\\s+как\\s+(?:я\\s+)?(?:это\\s+)?(?:делаю|делать|делается)(?:\\s+это)?()()$", O),
        Regex("^(?:запиши|записывай|начни\\s+записывать|начни\\s+запись)\\s+(?:мой\\s+)?(?:путь|маршрут\\s+по\\s+телефону)(?:\\s+(?:как\\s+)?(.+?))?($TEXT_TAIL)?$", O),
        Regex("^(?:научись|учись)(?:\\s+(?:как\\s+)?(.+?))?($TEXT_TAIL)?$", O),
        Regex("^(?:watch\\s+and\\s+learn|record\\s+(?:a\\s+|the\\s+|my\\s+)?path|learn\\s+this)(?:\\s+as\\s+(.+?))?($TEXT_TAIL)?$", O),
    )
    private val FINISH = Regex(
        "^(?:готово|(?:все|всё|ну|вот)\\s+готово|все|всё|(?:(?:ну|вот)\\s+)+(?:и\\s+)?(?:все|всё)|и\\s+(?:все|всё)|я\\s+(?:все\\s+|всё\\s+)?(?:закончил|закончила|сделал|сделала|показал|показала)|я\\s+все|я\\s+всё|стоп|стоп\\s+запись|останови\\s+запись|закончи\\s+запись|конец\\s+записи|закончил|закончила|хватит|" +
            "done|stop|stop\\s+recording|finished|that'?s\\s+it)$",
        O,
    )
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
    private val FORGET = listOf(
        Regex("^(?:забудь|удали|сотри)\\s+(?:путь|маршрут)\\s+(.+)$", O),
        Regex("^(?:forget|delete|remove)\\s+(?:the\\s+)?path\\s+(.+)$", O),
    )
    private val YES = setOf(
        "да", "ага", "угу", "конечно", "давай", "да давай", "верно", "сохрани", "да сохрани", "удали", "да удали", "ок", "окей", "хорошо",
        "yes", "yeah", "sure", "ok", "okay",
    )
    private val NO = setOf("нет", "не", "не надо", "неа", "нет не надо", "отмена", "не нужно", "no", "nope", "cancel")

    private fun clean(message: String): String =
        Spoken.core(message).replace(Regex("[«»\"“”„]"), "").replace(Regex("\\s+"), " ").trimEnd('.', '!', '?', ' ')

    /** K93: «научись говорить быстрее» asks about the helper itself: not a path. */
    private val NOT_A_PATH = Regex("^(?:не\\s|говорить|читать|слушать|слышать|понимать|отвечать|разговаривать|молчать|быть|думать|работать|меня\\s)", O)

    private fun title(raw: String?): String? = raw?.trim()?.trimEnd('.', '!', '?', ',')?.takeIf { it.length in 1..60 }

    /**
     * [message] as a path ask. [recording]: a demonstration is open (only then is «готово» its end); [answering]: a
     * question waits for «да» / «нет» (only then is «да» its answer).
     */
    fun parse(message: String, recording: Boolean = false, answering: Boolean = false): Ask? {
        val t = clean(message)
        if (t.isEmpty() || t.length > 200) return null
        val plain = t.lowercase().replace('ё', 'е').replace(Regex("[^а-яa-z ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (answering) {
            if (plain in YES.map { it.replace('ё', 'е') }) return Ask.Yes
            if (plain in NO) return Ask.No
        }
        if (recording && FINISH.matches(t)) return Ask.Finish
        TEACH.firstNotNullOfOrNull { it.find(t) }?.let { m ->
            val name = title(m.groupValues[1].takeIf { it.isNotBlank() })
            if (name != null && NOT_A_PATH.containsMatchIn(name)) return null
            return Ask.Teach(name, m.groupValues[2].isNotBlank())
        }
        SAVE.firstNotNullOfOrNull { it.find(t) }?.let { m ->
            val name = title(m.groupValues[1]) ?: return null
            // «Запомни как навык …» is K59's.
            if (Regex("^(?:навык|skill)(?![а-яёa-z])", O).containsMatchIn(name)) return null
            return Ask.Save(name, m.groupValues[2].isNotBlank())
        }
        if (LIST.any { it.matches(t) }) return Ask.List
        FORGET.firstNotNullOfOrNull { it.find(t) }?.let { m -> return title(m.groupValues[1])?.let { Ask.Forget(it) } }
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

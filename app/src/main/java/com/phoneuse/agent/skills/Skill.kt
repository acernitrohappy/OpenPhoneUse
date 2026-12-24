package com.phoneuse.agent.skills

import com.phoneuse.i18n.tr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * GOLOS K59 (FAST CORE): a skill is a known path through apps, run by the code step by step without the model.
 * Every step names its target by the interface (a [Selector]: text, description, view id, role), never by a point,
 * and every step goes through the run's own ToolExecutor, so RiskGuard, the confirmation cards, BankAppPolicy and
 * the screen-privacy checks apply exactly as to a model's call ([SkillEngine]).
 *
 * The same shape is the model's whole-chain plan (run_plan, [RunPlan]) and the stored form of a skill the user asked
 * to keep ([SkillStore]). JSON (see [SkillJson]):
 * ```
 * {"title": "…", "params": ["query"],
 *  "steps": [{"do": "open_app", "app": "YouTube"},
 *            {"do": "tap", "find": {"any": ["Поиск", "Search"], "id": ["search"], "role": "button"}, "optional": true},
 *            {"do": "type", "find": {"role": "field"}, "text": "{query}", "submit": true},
 *            {"do": "scroll_until", "find": "Wi-Fi", "direction": "down", "max": 6},
 *            {"do": "expect", "app": ["com.whatsapp"], "has": {"role": "field"}},
 *            {"do": "back"}]}
 * ```
 * A "find" may be a plain string: "Поиск|Search" is any of these words in the element's text, description or hint.
 * `{name}` in a text or a selector is the skill's parameter of that name.
 */
data class Skill(
    /** The name the user says («навык <title>»); for the built-in ones also their [id]. */
    val title: String,
    val steps: List<SkillStep>,
    val params: List<String> = emptyList(),
    /** Built into the app (cannot be deleted); the others were saved by the user. */
    val builtin: Boolean = false,
    val id: String = SkillJson.slug(title),
)

/** What a step looks for on the screen. Every list holds synonyms (ru/en); an element matches any one of them. */
data class Selector(
    /** The element's text or label. */
    val text: List<String> = emptyList(),
    /** Its content description (an icon button's name). */
    val desc: List<String> = emptyList(),
    /** Its view id, whole («com.whatsapp:id/menuitem_search») or the part after the slash («menuitem_search»). */
    val id: List<String> = emptyList(),
    /** Text, description or hint: the form a plain-string "find" takes. */
    val any: List<String> = emptyList(),
    val role: Role = Role.ANY,
) {
    /**
     * K90: the view id of a recorded element that also has words: a spare mark, used only when its words are not on the
     * screen. Not part of equality: the words are what the step is.
     */
    var spareId: String? = null
        private set

    /** K94: the recorded row went on with a last message after its name ([PathLabel.hasTail]); only the mark, never its words. */
    var tail: Boolean = false
        private set

    fun withSpare(viewId: String?, tail: Boolean = this.tail): Selector = copy().also {
        it.spareId = viewId?.trim()?.takeIf(String::isNotEmpty)
        it.tail = tail
    }

    enum class Role(val json: String) {
        ANY("any"),

        /** Something to tap that is not a text field. */
        BUTTON("button"),

        /** A text field (editable). */
        FIELD("field"),

        /** A list row or a result: anything that is not a text field. */
        ROW("row"),
        ;

        companion object {
            fun of(s: String?): Role = entries.firstOrNull { it.json == s?.trim()?.lowercase() } ?: ANY
        }
    }

    /** Words of the selector, for the user and the model («Поиск»); a bare role by its name («поле ввода»). */
    val shown: String
        get() = (any + text + desc + id).firstOrNull { it.isNotBlank() } ?: when (role) {
            Role.FIELD -> tr("text field", "입력란")
            Role.BUTTON -> tr("button", "버튼")
            Role.ROW -> tr("list item", "목록 항목")
            Role.ANY -> tr("element", "요소")
        }

    /** [params] put in place of `{name}`. */
    fun with(params: Map<String, String>): Selector = copy(
        text = text.map { fill(it, params) }, desc = desc.map { fill(it, params) },
        id = id.map { fill(it, params) }, any = any.map { fill(it, params) },
    ).withSpare(spareId, tail)

    val empty: Boolean get() = text.isEmpty() && desc.isEmpty() && id.isEmpty() && any.isEmpty()
}

/** What the screen must show after a step (or at an expect step); every given part must hold. */
data class Expect(
    /** The app in front: a package («com.whatsapp») or part of one. */
    val app: List<String> = emptyList(),
    /** An element that must be there. */
    val has: Selector? = null,
    /** An element that must be gone. */
    val gone: Selector? = null,
    /** K67: sound or video must be playing (the phone's media state, not the screen): «включи» checked, not assumed. */
    val playing: Boolean = false,
    /** K90 (E1): the row just tapped opened its own page: the search is gone, and the page names what was looked for. */
    val opened: Boolean = false,
    /** K90: with [opened], the name must be in the page's title (a chat's header), not anywhere on it. */
    val titled: Boolean = false,
    /** K90: the typed search has shown something it did not show before, and not «ничего не найдено». */
    val results: Boolean = false,
) {
    val empty: Boolean get() = app.isEmpty() && has == null && gone == null && !playing && !opened && !results

    fun with(params: Map<String, String>): Expect = copy(app = app.map { fill(it, params) }, has = has?.with(params), gone = gone?.with(params))
}

sealed interface SkillStep {
    /** Checked on the screen after the step; a miss stops the skill there. */
    val expect: Expect?

    data class OpenApp(val app: String, override val expect: Expect? = null) : SkillStep

    /**
     * Taps the element [find]; [optional]: not there is not a failure (a dialog that may or may not come up). K86 [x], [y]:
     * a point, only for a recorded touch on an element with no text, description or id ([find] then empty); a step
     * with words is always found by them.
     */
    data class Tap(
        val find: Selector,
        val optional: Boolean = false,
        override val expect: Expect? = null,
        val x: Int? = null,
        val y: Int? = null,
    ) : SkillStep {
        /** K86: a bare point (no words to find the element by). */
        val byPoint: Boolean get() = find.empty && find.role == Selector.Role.ANY && x != null && y != null
    }

    /**
     * Types [text] into the field [find] (any text field when it says nothing); [submit] presses Enter after it.
     * K67 [search]: the field must be a search field (its hint, description or id reads as a search, or it is the one
     * the search button focused), never a message field; and when the executor would not take its Enter as a search's
     * (a Russian «Поиск» field without "search" in its id asks on a send card), the query is sent by its own suggestion
     * row or the search button instead of Enter ([SkillEngine]).
     */
    data class Type(
        val find: Selector,
        val text: String,
        val submit: Boolean = false,
        override val expect: Expect? = null,
        val search: Boolean = false,
    ) : SkillStep

    /** Scrolls [direction] until [find] is on the screen, at most [max] times. */
    data class ScrollUntil(val find: Selector, val direction: String = "down", val max: Int = 6, override val expect: Expect? = null) : SkillStep

    /** The system back key. */
    data class Back(override val expect: Expect? = null) : SkillStep

    /** Nothing is done: only [expect] is checked. */
    data class Check(override val expect: Expect) : SkillStep
}

internal fun fill(s: String, params: Map<String, String>): String =
    if ('{' !in s) s else params.entries.fold(s) { acc, (k, v) -> acc.replace("{$k}", v) }

/** The JSON form of skills and plans, read leniently (a model writes it) and written in one canonical shape. */
object SkillJson {
    /** Steps a plan or a skill may have (K59: a longer chain is a task for the model's own steps). */
    const val MAX_STEPS = 12

    /** K86: steps a path the owner kept may have (a recorded one is longer than a model's plan). */
    const val MAX_PATH_STEPS = 30

    /** Scrolls a scroll_until may take. */
    const val MAX_SCROLLS = 8

    /** K90: the same in a path the owner showed, where the list was seen to be that long. */
    const val MAX_PATH_SCROLLS = 30

    class Bad(message: String) : Exception(message)

    fun slug(title: String): String = title.trim().lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), "_").trim('_')

    /** A plan or a skill from [element] (an object, or a JSON string of one); throws [Bad] with the reason. */
    fun parse(element: JsonElement?, title: String? = null, builtin: Boolean = false, maxSteps: Int = MAX_STEPS, points: Boolean = false): Skill {
        val o = when {
            element is JsonObject -> element
            element is JsonPrimitive && element.isString -> try {
                Json.parseToJsonElement(element.content) as? JsonObject
            } catch (e: Exception) {
                null
            }
            else -> null
        } ?: throw Bad("the plan must be a JSON object with \"steps\"")
        val raw = o["steps"] as? JsonArray ?: throw Bad("\"steps\" must be a list")
        if (raw.isEmpty()) throw Bad("\"steps\" is empty")
        if (raw.size > maxSteps) throw Bad("at most $maxSteps steps (got ${raw.size}); plan the first part only")
        val steps = raw.mapIndexed { i, e -> step(e as? JsonObject ?: throw Bad("step ${i + 1} is not an object"), i + 1, points) }
        val name = title ?: str(o, "title") ?: ""
        val params = (o["params"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
        return Skill(name, steps, params, builtin)
    }

    /** [points]: a bare point may stand for a tap's element (K86: only in a path the owner kept, never in a model's plan). */
    private fun step(o: JsonObject, n: Int, points: Boolean): SkillStep {
        val kind = (str(o, "do") ?: str(o, "op") ?: str(o, "action") ?: throw Bad("step $n has no \"do\""))
            .lowercase().replace('-', '_')
        val expect = (o["expect"] as? JsonObject)?.let(::expect)
        return when (kind) {
            "open_app", "open" -> SkillStep.OpenApp(str(o, "app") ?: str(o, "name") ?: str(o, "package") ?: throw Bad("step $n: open_app needs \"app\""), expect)
            "tap", "find_tap", "click" -> {
                val x = (o["x"] as? JsonPrimitive)?.intOrNull
                val y = (o["y"] as? JsonPrimitive)?.intOrNull
                val find = selector(o["find"] ?: o["target"]) ?: if (points && x != null && y != null) Selector() else throw Bad("step $n: tap needs \"find\"")
                SkillStep.Tap(find, bool(o, "optional") == true, expect, x.takeIf { points }, y.takeIf { points })
            }
            "type", "type_text" -> SkillStep.Type(
                selector(o["find"] ?: o["field"]) ?: Selector(role = Selector.Role.FIELD),
                str(o, "text") ?: throw Bad("step $n: type needs \"text\""),
                bool(o, "submit") == true, expect, bool(o, "search") == true,
            )
            "scroll_until", "scroll" -> SkillStep.ScrollUntil(
                selector(o["find"] ?: o["until"]) ?: throw Bad("step $n: scroll_until needs \"find\""),
                (str(o, "direction") ?: "down").lowercase().takeIf { it in DIRECTIONS } ?: throw Bad("step $n: direction is up, down, left or right"),
                ((o["max"] as? JsonPrimitive)?.intOrNull ?: 6).coerceIn(1, if (points) MAX_PATH_SCROLLS else MAX_SCROLLS), expect,
            )
            "back" -> SkillStep.Back(expect)
            "expect", "check" -> SkillStep.Check(expect ?: expect(o))
            else -> throw Bad("step $n: unknown \"do\": $kind (open_app, tap, type, scroll_until, expect, back)")
        }.also {
            if (it is SkillStep.Check && it.expect.empty) {
                throw Bad("step $n: expect needs \"app\", \"has\", \"gone\" or \"playing\"")
            }
        }
    }

    private fun expect(o: JsonObject): Expect = Expect(
        app = list(o["app"]),
        has = selector(o["has"]),
        gone = selector(o["gone"]),
        playing = bool(o, "playing") == true,
        opened = bool(o, "opened") == true,
        titled = bool(o, "titled") == true,
        results = bool(o, "results") == true,
    )

    /** A selector from an object, or from a plain string ("Поиск|Search": any of the words). */
    fun selector(e: JsonElement?): Selector? = when (e) {
        is JsonPrimitive -> e.contentOrNull?.let { s -> words(s).takeIf { it.isNotEmpty() }?.let { Selector(any = it) } }
        is JsonObject -> Selector(
            text = list(e["text"]), desc = list(e["desc"] ?: e["description"]), id = list(e["id"] ?: e["view_id"]),
            any = list(e["any"]) + list(e["label"]), role = Selector.Role.of(str(e, "role")),
        ).withSpare(str(e, "spare_id"), tail = bool(e, "tail") == true).takeIf { !it.empty || it.role != Selector.Role.ANY }
        else -> null
    }

    private fun words(s: String): List<String> = s.split('|').map { it.trim() }.filter { it.isNotEmpty() }

    private fun list(e: JsonElement?): List<String> = when (e) {
        is JsonPrimitive -> e.contentOrNull?.let(::words).orEmpty()
        is JsonArray -> e.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        else -> emptyList()
    }

    private fun str(o: JsonObject, key: String): String? = (o[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun bool(o: JsonObject, key: String): Boolean? = (o[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.toBooleanStrictOrNull() }

    // ---- writing --------------------------------------------------------------------------------------------------

    fun encode(skill: Skill): JsonObject = buildJsonObject {
        put("title", skill.title)
        if (skill.params.isNotEmpty()) put("params", buildJsonArray { skill.params.forEach { add(JsonPrimitive(it)) } })
        put("steps", buildJsonArray { skill.steps.forEach { add(encode(it)) } })
    }

    fun encode(step: SkillStep): JsonObject = buildJsonObject {
        when (step) {
            is SkillStep.OpenApp -> { put("do", "open_app"); put("app", step.app) }
            is SkillStep.Tap -> {
                put("do", "tap"); put("find", encode(step.find)); if (step.optional) put("optional", true)
                if (step.x != null && step.y != null) { put("x", step.x); put("y", step.y) }
            }
            is SkillStep.Type -> {
                put("do", "type"); put("find", encode(step.find)); put("text", step.text)
                if (step.submit) put("submit", true)
                if (step.search) put("search", true)
            }
            is SkillStep.ScrollUntil -> { put("do", "scroll_until"); put("find", encode(step.find)); put("direction", step.direction); put("max", step.max) }
            is SkillStep.Back -> put("do", "back")
            is SkillStep.Check -> put("do", "expect")
        }
        val e = step.expect
        if (step is SkillStep.Check) {
            encodeExpect(e!!).forEach { (k, v) -> put(k, v) }
        } else if (e != null) {
            put("expect", encodeExpect(e))
        }
    }

    private fun encodeExpect(e: Expect): JsonObject = buildJsonObject {
        if (e.app.isNotEmpty()) put("app", strings(e.app))
        e.has?.let { put("has", encode(it)) }
        e.gone?.let { put("gone", encode(it)) }
        if (e.playing) put("playing", true)
        if (e.opened) put("opened", true)
        if (e.titled) put("titled", true)
        if (e.results) put("results", true)
    }

    fun encode(s: Selector): JsonObject = buildJsonObject {
        if (s.text.isNotEmpty()) put("text", strings(s.text))
        if (s.desc.isNotEmpty()) put("desc", strings(s.desc))
        if (s.id.isNotEmpty()) put("id", strings(s.id))
        if (s.any.isNotEmpty()) put("any", strings(s.any))
        if (s.role != Selector.Role.ANY) put("role", s.role.json)
        s.spareId?.let { put("spare_id", it) }
        if (s.tail) put("tail", true)
    }

    private fun strings(list: List<String>): JsonArray = buildJsonArray { list.forEach { add(JsonPrimitive(it)) } }

    private val DIRECTIONS = setOf("up", "down", "left", "right")
}

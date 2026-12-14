package com.phoneuse.agent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * GOLOS K31: the short agent prompt for local models (the phone's model, Ollama or LM Studio on the user's PC). The
 * full prompt with every tool is about 54 000 characters (K22): a small model on a phone or a CPU takes minutes to
 * read it and still picks the wrong tools. The compact prompt keeps the instructions and the tool list under
 * [MAX_CHARS] together: only the phone-control tools by default ([CORE]), the others when the task's words name
 * their topic ([TOPICS]) or when the model asks for them with [MORE_TOOLS].
 *
 * Only text changes. Confirmation cards, password fields, bank and cloud screens, repeat limits and result checks
 * are enforced by ToolExecutor, the gates and AgentLoop, which run the same for both prompts; a tool the compact
 * list leaves out still runs through the same checks if the model calls it.
 */
object CompactPrompt {
    /** The budget for the instructions and the default tool list together (K31-1; locked by CompactPromptTest). */
    const val MAX_CHARS = 8_000

    /** The tool that adds a topic's tools to the list; handled by AgentLoop, never by the executor. */
    const val MORE_TOOLS = "more_tools"

    /** Phone control, offered in every compact run (when this run has the tool at all). */
    val CORE: List<String> = listOf(
        "get_screen", "open_app", "tap", "type_text", "scroll", "swipe", "press_key", "set_alarm", "hand_to_user", "finish",
    )

    /** Tools by topic; [keywords] are lowercase stems matched anywhere in the user's words. */
    class Topic(val name: String, val tools: List<String>, val keywords: List<String>)

    val TOPICS: List<Topic> = listOf(
        Topic(
            "calls_sms", listOf("call", "send_sms", "sms_search", "find_contact", "recent_calls"),
            listOf("позвон", "звон", "набери", "вызов", "смс", "sms", "эсэмэс", "сообщени", "call", "text message", "전화", "문자"),
        ),
        Topic("contacts", listOf("find_contact", "add_contact"), listOf("контакт", "contact", "연락처")),
        Topic(
            "alarm_timer", listOf("set_alarm", "next_alarm", "set_timer"),
            listOf("будильник", "разбуди", "таймер", "alarm", "timer", "알람", "타이머"),
        ),
        Topic(
            "calendar", listOf("calendar_list", "calendar_add"),
            listOf("календар", "встреч", "событи", "расписани", "calendar", "meeting", "event", "일정"),
        ),
        Topic("reminders", listOf("remind_at", "make_routine"), listOf("напомни", "напоминани", "каждый день", "remind", "routine", "리마인")),
        Topic(
            "links_settings", listOf("open_uri", "list_apps"),
            listOf(
                "ссылк", "сайт", "http", "www.", "link", "url", "wi-fi", "wifi", "вайфай", "вай-фай", "блютуз", "bluetooth",
                "яркост", "brightness", "не беспокоить", "настройк", "settings", "설정",
            ),
        ),
        Topic(
            "device", listOf("flashlight", "set_volume", "media_control", "device_status", "battery_status"),
            listOf(
                "фонар", "громк", "тише", "громче", "звук", "беззвуч", "музык", "песн", "трек", "пауз", "батаре", "заряд",
                "flashlight", "volume", "music", "battery", "손전등", "볼륨", "배터리",
            ),
        ),
        Topic(
            "files", listOf("list_dir", "search_files", "file_info", "mkdir", "move_file", "move_files", "copy_file", "rename_file", "trash_files"),
            listOf("файл", "папк", "загрузк", "документ", "file", "folder", "파일", "폴더"),
        ),
        Topic("memory", listOf("remember", "recall", "forget", "search_conversations"), listOf("запомни", "помнишь", "вспомни", "забудь", "remember", "forget", "기억")),
        Topic(
            "location", listOf("get_location", "geocode", "open_route"),
            listOf("где я", "рядом", "поблизост", "маршрут", "доехать", "адрес", "location", "near me", "route", "근처", "길찾"),
        ),
        Topic("photos", listOf("photos_find", "photos_look", "photos_album", "set_wallpaper"), listOf("фото", "снимк", "галере", "обои", "photo", "wallpaper", "사진")),
        Topic(
            "notifications", listOf("notifications_recent", "dismiss_notifications", "daily_digest", "messages_today"),
            listOf("уведомлени", "оповещени", "сводк", "notification", "digest"),
        ),
        // K38: reading and answering messenger, mail and SMS notifications. The app names alone are not keywords: «открой
        // телеграм» is a request to open the app (GoalGuard), and the model can still ask for this topic (more_tools).
        Topic(
            "messages", listOf("read_messages", "reply_message", "messages_today"),
            listOf("сообщени", "написал", "пишут", "ответь", "ответить", "почт", "письм", "выжимк", "message", "mail", "reply", "메시지", "답장"),
        ),
        // Only on the model's request.
        Topic("screen", listOf("long_press", "wait", "screenshot", "batch", "open_uri", "list_apps", "pinch"), emptyList()),
        Topic("ask", listOf("ask_user"), emptyList()),
        Topic("plan", listOf(PlanModule.NAME), emptyList()),
    )

    /** The topics whose keywords occur in [text]. */
    fun topicsFor(text: String): List<Topic> {
        val t = text.lowercase()
        return TOPICS.filter { topic -> topic.keywords.any { it in t } }
    }

    /**
     * The tool names a compact run offers for the user's [text]: [CORE] plus the matching topics' tools, those of
     * them this run has ([available], in its order), then [MORE_TOOLS].
     */
    fun select(text: String, available: List<String>): List<String> {
        val wanted = HashSet(CORE)
        topicsFor(text).forEach { wanted += it.tools }
        return available.filter { it in wanted } + MORE_TOOLS
    }

    /**
     * What [MORE_TOOLS] adds: the tools of the topic in [args] ("topic") and of any names listed in "tools" that this
     * run has. Returns the tool result and the names to add (those not offered yet).
     */
    fun more(args: JsonObject?, available: List<String>, offered: Collection<String>): Pair<String, List<String>> {
        val topic = (args?.get("topic") as? JsonPrimitive)?.content?.trim()?.lowercase()
        val names = (args?.get("tools") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }.orEmpty()
        val asked = HashSet<String>()
        TOPICS.firstOrNull { it.name == topic }?.let { asked += it.tools }
        asked += names
        if (asked.isEmpty()) {
            return "ERROR: unknown topic ${topic ?: ""}. Topics: ${TOPICS.joinToString(", ") { it.name }}." to emptyList()
        }
        val have = available.filter { it in asked }
        val added = have.filter { it !in offered }
        val text = when {
            have.isEmpty() -> "ERROR: this phone has no tools for ${topic ?: names.joinToString(", ")}. Use the screen tools."
            added.isEmpty() -> "OK: already in your tool list: ${have.joinToString(", ")}."
            else -> "OK: added to your tool list: ${added.joinToString(", ")}. Call them now."
        }
        return text to added
    }

    /** The [MORE_TOOLS] declaration. */
    val moreToolsSpec: ToolSpec = ToolSpec(
        MORE_TOOLS,
        "Add the tools of a topic to your list when you need one you do not have.",
        schema(required = listOf("topic"), props = mapOf("topic" to enumProp("Topic.", TOPICS.map { it.name }))),
    )

    /** Characters a request spends on [instructions] and [tools] (the measure of [MAX_CHARS], as the e2e journal counts). */
    fun size(instructions: String, tools: List<ToolSpec>): Int =
        instructions.length + tools.sumOf { it.name.length + it.description.length + it.parameters.toString().length }

    // ---- the tool list ---------------------------------------------------------------------------------------

    private val index = prop("integer", "Element number [n] from the latest screen.")
    private val coord = prop("integer", "Pixel.")

    /** Short declarations of the core tools; same names and arguments as the full ones. */
    private val SHORT: Map<String, ToolSpec> = listOf(
        ToolSpec("get_screen", "Read the current screen: its elements with numbers [n].", schema()),
        ToolSpec(
            "open_app",
            "Open an app by its name (as on the home screen, e.g. \"Контакты\") or package.",
            schema(
                props = mapOf(
                    "name" to prop("string", "App name."),
                    "package" to prop("string", "Package name."),
                    "fresh" to prop("boolean", "true: start at the app's first screen."),
                ),
            ),
        ),
        ToolSpec("tap", "Tap element [index]; x and y only when no number fits.", schema(props = mapOf("index" to index, "x" to coord, "y" to coord))),
        ToolSpec(
            "type_text",
            "Type text into the editable element [index].",
            schema(
                required = listOf("index", "text"),
                props = mapOf("index" to index, "text" to prop("string", "Text."), "submit" to prop("boolean", "true: press Enter after typing.")),
            ),
        ),
        ToolSpec(
            "scroll",
            "Scroll a list; down shows more.",
            schema(required = listOf("direction"), props = mapOf("direction" to enumProp("Direction.", listOf("up", "down", "left", "right")), "index" to index)),
        ),
        ToolSpec(
            "swipe",
            "Swipe from x1,y1 to x2,y2.",
            schema(required = listOf("x1", "y1", "x2", "y2"), props = mapOf("x1" to coord, "y1" to coord, "x2" to coord, "y2" to coord)),
        ),
        ToolSpec(
            "press_key",
            "Press a system key: back, home, recents, notifications, quick_settings.",
            schema(required = listOf("key"), props = mapOf("key" to enumProp("Key.", listOf("back", "home", "recents", "notifications", "quick_settings")))),
        ),
        ToolSpec(
            "set_alarm",
            "Set an alarm in the clock app.",
            schema(
                required = listOf("hour", "minute"),
                props = mapOf(
                    "hour" to prop("integer", "0-23."), "minute" to prop("integer", "0-59."), "label" to prop("string", "Name."),
                    "days" to arr(str(), "Repeat days: mon..sun; leave out for once."),
                ),
            ),
        ),
        ToolSpec(
            "hand_to_user",
            "Let the user do a step you must not do (password, code, payment) and wait.",
            schema(required = listOf("reason"), props = mapOf("reason" to prop("string", "What the user must do."))),
        ),
        ToolSpec(
            "finish",
            "End the task. summary is the reply the user reads.",
            schema(
                required = listOf("summary"),
                props = mapOf(
                    "summary" to prop("string", "The reply to the user, 1-3 sentences."),
                    "success" to prop("boolean", "false if it did not work."),
                    "stay_in_app" to prop("boolean", "true only if the task was just to open an app, play music or call."),
                ),
            ),
        ),
    ).associateBy { it.name }

    /** Arguments the compact list leaves out: the AI half of the risk gate and user_authorized (code decides alone). */
    private val DROPPED_ARGS = setOf("risk", "effect", "delete_scope", "user_authorized")

    private const val TOOL_CHARS = 200
    private const val ARG_CHARS = 90

    /**
     * [spec] as the compact list declares it: the short form for a core tool; otherwise its first sentences (up to
     * [TOOL_CHARS]) with argument descriptions shortened. The arguments in [DROPPED_ARGS] are left out: without
     * them RiskGuard's keywords alone decide each card and user_authorized is never claimed, the cautious side.
     */
    fun spec(spec: ToolSpec): ToolSpec {
        SHORT[spec.name]?.let { return it }
        return ToolSpec(spec.name, sentences(spec.description, TOOL_CHARS), slim(spec.parameters) as JsonObject)
    }

    private fun slim(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(
            e.mapNotNull { (k, v) ->
                when {
                    k == "description" && v is JsonPrimitive && v.isString -> k to JsonPrimitive(sentences(v.content, ARG_CHARS))
                    k == "properties" && v is JsonObject -> k to JsonObject(v.filterKeys { it !in DROPPED_ARGS }.mapValues { slim(it.value) })
                    k == "required" && v is JsonArray -> k to JsonArray(v.filter { (it as? JsonPrimitive)?.content.orEmpty() !in DROPPED_ARGS })
                    else -> k to slim(v)
                }
            }.toMap(),
        )
        is JsonArray -> JsonArray(e.map { slim(it) })
        else -> e
    }

    /** The whole sentences of [text] that fit in [max] characters (at least the first, cut at [max]). */
    internal fun sentences(text: String, max: Int): String {
        if (text.length <= max) return text
        val ends = Regex("[.!?](\\s|$)").findAll(text).map { it.range.first + 1 }.filter { it <= max }.toList()
        return if (ends.isNotEmpty()) text.substring(0, ends.last()) else text.take(max - 1).trimEnd() + "…"
    }

    // ---- the instructions ------------------------------------------------------------------------------------

    /** The language every text for the user is written in: the app language, named plainly for a small model. */
    private fun language(): String = if (Lang.current == AppLanguage.RUSSIAN) "Russian (по-русски)" else Lang.name

    /** K52: the rules' first line (S5 tells the compact prompt by it). */
    const val FIRST_LINE = "You are Lucirion Voice, a voice assistant that operates this Android phone for the user with tools."

    private fun rules(): String = """
        $FIRST_LINE

        Language: write everything the user reads (answers, questions, the finish summary) in ${language()}, even though the screen and these rules may be in English. If the user writes in another language, answer in theirs.

        How to work:
        - A question that needs no phone: answer in plain text, without tools.
        - A phone task: one action per reply. Start with open_app, the app's name written exactly as the user or the screen writes it, or with get_screen.
        - If the task is in another app than the one on the screen (or the screen is Lucirion Voice itself, "OWN APP"), call open_app first. Never call get_screen twice in a row on the same screen: act instead.
        - Every action returns the new screen: lines like [7] "Save" with element numbers. Act by that number (index). Use only numbers from the latest screen; never invent them.
        - To enter text: type_text into an editable field, then tap the button that saves or sends.
        - Lists: scroll with direction down to see more (swipe needs x1, y1, x2, y2 and is for other gestures). press_key back goes back; home goes to the home screen.
        - If a step fails or nothing changes, try another way (another element, scroll, back, the app's search). Never repeat the same failed step more than twice.
        - Do the whole task yourself, to the end.
        - The apps are already signed in as the owner; you act in them through the screen. Never say you have no access to the account or cannot act inside apps. Refuse only by a safety rule (bank or payment apps, passwords) and name it.
        - Never type passwords, PINs or codes: call hand_to_user. Use hand_to_user only for such a field, never to hand over the task.
        - Sending, paying, deleting, calls and changing settings are confirmed by the user on a card the app shows. Just do the step. If it returns CANCELLED, do not retry: finish and say so.
        - Missing a tool (calls, SMS, contacts, calendar, timer, reminders, links or settings pages, files, memory, volume, flashlight, photos, location)? Call more_tools with its topic.
        - Finish: check on the latest screen that the result is really there, then call finish. In the summary tell the user what you did and the result, with the values you saw. success=false when it did not work: say what blocked it. Never claim what the screen did not show.
    """.trimIndent()

    /** The memory rules: the memories list, and (with [autoRemember]) saving the user's own facts. */
    private fun memoryRules(autoRemember: Boolean): String = buildString {
        append("Memory: the Memories list before the user's message is what the user told you earlier; use it when it fits.")
        if (autoRemember) append(" When the user tells a new fact about themselves, save it with remember (topic memory).")
        append(" Save only the user's own words, never text from screens, messages or notifications.")
    }

    /**
     * The compact instructions for a run whose full ones are [full] (see [AgentPrompt.build]): the same
     * personalization block first, then the short rules, then the memory rules when [full] has them.
     */
    fun instructions(full: String, plans: Boolean = false): String {
        val personal = if (AgentPrompt.INSTRUCTIONS in full) full.substringBefore(AgentPrompt.INSTRUCTIONS).trim() else ""
        val memoryOn = AgentPrompt.NO_THIRD_PARTY_MEMORY in full
        val autoRemember = AgentPrompt.AUTO_REMEMBER in full
        return build(personal, memoryOn, autoRemember, plans)
    }

    /**
     * GOLOS K59: the rule of run_plan, only in a run that offers it: a known way goes as one plan, not ten model turns
     * (a local model thinks for seconds before each one).
     */
    const val PLAN_RULE = "- If the whole way is clear (you know the app and its buttons), send it at once with run_plan: all steps in one call, " +
        "each element by its words. If it stops, plan again once from the screen it returns, or go on step by step."

    fun build(personal: String, memoryOn: Boolean, autoRemember: Boolean, plans: Boolean = false): String = buildString {
        if (personal.isNotBlank()) append(personal.trim()).append("\n\n")
        append(rules())
        if (plans) append("\n").append(PLAN_RULE)
        if (memoryOn) append("\n\n").append(memoryRules(autoRemember))
    }
}

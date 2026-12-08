package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.risk.RiskGuard
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * GOLOS K45 (defect D2 of the owner's acceptance run): «Отправь в телеграме мне самому слово тест» opened Telegram and
 * the model tapped the folder tabs («Все», «SportsCamp 134 непрочитанных») looking for «Избранное», until the owner
 * pressed Stop. A send task must never wander through the user's other chats.
 *
 * - [parse] reads the task from the user's own words: the messenger and the recipient ([Task.self]: the user's own
 *   «Избранное» / «Saved Messages»), or null when either is unclear (then nothing here applies).
 * - [Watch.check] runs before every screen action of such a run. While the messenger is in front and the recipient's
 *   chat is not open, a tap or a long press may touch only an element whose name, normalized, is the recipient's, the
 *   search and the back controls, or a text field. Anything else (a folder tab, another chat, an element without a
 *   name, a bare point) is not run: the step is refused with the reason for the model. [MAX_VIOLATIONS] refusals in a
 *   row stop the run: «Не нашёл чат X, остановился, ничего не отправлено».
 * - [Watch.chatOpened]: the recipient's chat was on the screen at some point. A run that claims success without it
 *   (and without a notification reply) is reported as not found, never as done.
 *
 * Inside the recipient's chat this guard steps aside: the send itself is RiskGuard's, always on its SEND card.
 */
object MessengerGuard {
    /** Refusals in a row after which the run stops. */
    const val MAX_VIOLATIONS = 2

    /** Saved Messages' title in Telegram, in the languages GOLOS speaks (and Ukrainian, Bulgarian). */
    val SELF_TITLES = listOf("Избранное", "Saved Messages", "Збережене", "Запазени съобщения")

    /** The messengers a task may name. */
    enum class App(val label: String) {
        TELEGRAM("Telegram"), WHATSAPP("WhatsApp"), VIBER("Viber");

        fun owns(pkg: String?): Boolean {
            val p = pkg?.lowercase() ?: return false
            return when (this) {
                TELEGRAM -> isTelegram(p)
                WHATSAPP -> p == "com.whatsapp" || p == "com.whatsapp.w4b"
                VIBER -> p == "com.viber.voip"
            }
        }
    }

    fun isTelegram(pkg: String?): Boolean {
        val p = pkg?.lowercase() ?: return false
        return p.startsWith("org.telegram.") || p == "org.thunderdog.challegram"
    }

    /**
     * A send task: [app], the recipient as the user said it ([said]) and the chat titles that are the recipient
     * ([names], normalized). [self]: the user's own Saved Messages.
     */
    data class Task(val app: App, val said: String, val names: List<String>, val self: Boolean = false) {
        /** The recipient for the user: «Избранное» in Russian, «Saved Messages» in English. */
        val shown: String get() = if (self) tr("Saved Messages", "저장된 메시지") else said

        /** Whether [label] (an element's text) names the recipient: its first part, normalized, is one of [names]. */
        fun matches(label: String?): Boolean {
            if (label.isNullOrBlank()) return false
            val whole = norm(label)
            val first = norm(label.split(PARTS, limit = 2).first())
            return names.any { n ->
                whole == n || first == n || (!self && n.length >= 3 && first.startsWith("$n "))
            }
        }

        companion object {
            fun self(app: App = App.TELEGRAM) = Task(app, SELF_TITLES.first(), SELF_TITLES.map(::norm), self = true)
        }
    }

    /** Where a chat row's title ends and its last message or time begins. */
    private val PARTS = Regex("""[,\n|·•—;]|\.\s""")

    /** Lower case, ё as е, anything but letters and digits as one space. */
    fun norm(s: String): String = s.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    // ---- the task from the user's words --------------------------------------------------------------------------

    private const val L = "а-яёa-z0-9"
    private const val B = "(?<![$L])"
    private const val E = "(?![$L])"

    private val TELEGRAM = Regex("$B(?:телеграм[а-я]*|телеграмм[а-я]*|телег[аеиу]|telegram|тг|tg)$E")
    private val WHATSAPP = Regex("$B(?:ватсап[а-я]*|вацап[а-я]*|вотсап[а-я]*|ватсапп[а-я]*|вотсапп[а-я]*|whatsapp|what's\\s+app)$E")
    private val VIBER = Regex("$B(?:вайбер[а-я]*|viber)$E")
    private val SEND = Regex(
        "$B(?:напиш[а-я]*|написать|отправ[а-я]*|пошли|послать|скинь|скинуть|перешли|переслать|ответь|сообщи|передай|" +
            "сохрани|запиши|send|write|text|message|save)$E",
    )
    private val APP_PHRASE = Regex("$B(?:в|во|по|через|на|in|on|via)\\s+(?:${TELEGRAM.pattern}|${WHATSAPP.pattern}|${VIBER.pattern})|${TELEGRAM.pattern}|${WHATSAPP.pattern}|${VIBER.pattern}")
    private val OBJECT = Regex("^(?:сообщение|сообщеньку|смс|текст|слово|фразу|message|a\\s+message|the\\s+word|text)\\s+")
    private val NOT_A_NAME = setOf(
        "что", "привет", "сообщение", "текст", "слово", "фразу", "ему", "ей", "им", "мне", "нам", "себе", "всем", "туда",
        "him", "her", "them", "me", "us", "that", "hello", "hi", "в", "по", "на", "через", "и", "а", "the", "to",
        "фото", "фотку", "фотографию", "картинку", "файл", "видео", "ссылку", "документ", "голосовое", "это", "его", "ее",
        "сообщеньку", "смску", "заметку", "письмо", "photo", "picture", "file", "video", "link", "this", "it",
    )

    /** A Russian recipient is said in the dative («Ивану», «маме», «Игорю», «Маше», «Ольге»): other forms are not taken. */
    private val DATIVE = Regex("[уюеи]$")

    /** The send task in the user's [message], or null (no messenger, no send, or a recipient that is not clear). */
    fun parse(message: String): Task? {
        val t = message.trim().lowercase().replace('ё', 'е').replace(Regex("[«»\"“”„!?]"), " ").replace(Regex("\\s+"), " ")
        if (t.isEmpty() || !SEND.containsMatchIn(t)) return null
        val app = when {
            TELEGRAM.containsMatchIn(t) -> App.TELEGRAM
            WHATSAPP.containsMatchIn(t) -> App.WHATSAPP
            VIBER.containsMatchIn(t) -> App.VIBER
            else -> null
        }
        QuickParser.self(message)?.let { return Task.self(App.TELEGRAM) }
        // K56 (D9): «открой телеграм и напиши привет в избранное»: the note to oneself is the rest of a compound request.
        // Before, the recipient was read from «привет» (not a name) and the run went unguarded through the chat list.
        if (QuickParser.chain(message) is QuickIntent.SendSelf) return Task.self(App.TELEGRAM)
        app ?: return null
        val name = recipient(t) ?: return null
        val forms = QuickParser.nameForms(name).map(::norm).filter { it.isNotEmpty() }.distinct()
        return Task(app, name.replaceFirstChar { it.uppercase() }, forms)
    }

    /** «напиши Ивану в телеграм привет» → «ивану»; «отправь в ватсап маме…» → «маме»; else null. */
    private fun recipient(t: String): String? {
        val verb = SEND.find(t) ?: return null
        var rest = t.substring(verb.range.last + 1).trim().replace(Regex("^[,:]\\s*"), "")
        rest = rest.replace(OBJECT, "")
        APP_PHRASE.find(rest)?.takeIf { it.range.first == 0 }?.let { rest = rest.substring(it.range.last + 1).trim() }
        rest = rest.replace(OBJECT, "")
        val word = Regex("^[а-яa-z][а-яa-z-]+").find(rest)?.value ?: return null
        if (word in NOT_A_NAME) return null
        if (word.first() in 'а'..'я' && !DATIVE.containsMatchIn(word)) return null
        return word
    }

    // ---- the screen ------------------------------------------------------------------------------------------------

    /** Search and back controls: they move toward the chat, never into another one. */
    private val NAV = setOf(
        "поиск", "искать", "search", "назад", "back", "navigate up", "перейти вверх", "закрыть", "close", "отмена", "cancel",
        "очистить", "clear", "пошук", "търсене",
    )
    private val BACK = setOf("назад", "back", "navigate up", "перейти вверх")
    private val SEARCH = setOf("поиск", "искать", "search", "пошук", "търсене")

    /** The name a screen element goes by: its full label, else its text or content description. */
    private fun labelOf(screen: CompressedScreen, index: Int): String? =
        screen.fullLabels[index]?.takeIf { it.isNotBlank() }
            ?: screen.elements[index]?.let { n -> n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription }

    /** The smallest element with a name under the point ([x], [y]), or null. */
    private fun at(screen: CompressedScreen, x: Int, y: Int): Int? = screen.elements.entries
        .filter { (i, n) -> x in n.bounds.left until n.bounds.right && y in n.bounds.top until n.bounds.bottom && labelOf(screen, i) != null }
        .minByOrNull { (_, n) -> (n.bounds.right - n.bounds.left).toLong() * (n.bounds.bottom - n.bounds.top) }?.key

    /** Whether the recipient's chat is open on [screen]: its title in the header, and a message field to write in. */
    fun chatOpen(task: Task, screen: CompressedScreen?): Boolean {
        if (screen == null || !task.app.owns(screen.packageName)) return false
        val titled = screen.elements.any { (i, n) ->
            !n.editable && FixedSend.isHeader(n.bounds.bottom, n.viewId, screen.displayHeight) &&
                listOfNotNull(labelOf(screen, i), n.text, n.contentDescription).any(task::matches)
        }
        return titled && composer(screen) != null
    }

    /** The message field: an editable element that is not a search box. */
    fun composer(screen: CompressedScreen): Int? = screen.elements.entries.firstOrNull { (i, n) ->
        n.editable && !isSearch(screen, i, n)
    }?.key

    /** The search box (editable, named or hinted as search), or null. */
    fun searchField(screen: CompressedScreen): Int? = screen.elements.entries.firstOrNull { (i, n) -> n.editable && isSearch(screen, i, n) }?.key
        ?: screen.elements.entries.singleOrNull { it.value.editable }?.key

    /** Telegram reopened inside a chat, a group or its topics (a back arrow or a message field): not the chat list. */
    fun insideChat(screen: CompressedScreen): Boolean = composer(screen) != null || screen.elements.entries.any { (i, n) ->
        !n.editable && listOfNotNull(labelOf(screen, i), n.contentDescription).any { norm(it) in BACK }
    }

    /** The search button of the chat list, or null. */
    fun searchButton(screen: CompressedScreen): Int? = screen.elements.entries.firstOrNull { (i, n) ->
        !n.editable && listOfNotNull(labelOf(screen, i), n.contentDescription).any { norm(it) in SEARCH }
    }?.key
        // Newer Telegram: a «Поиск чатов» / «Search chats» bar at the top instead of an icon (field check, 07.12).
        ?: screen.elements.entries.firstOrNull { (i, n) ->
            n.bounds.bottom < screen.displayHeight / 4 &&
                listOfNotNull(labelOf(screen, i), n.contentDescription, n.hint, n.text).any(::searchLabel)
        }?.key

    /** «Поиск», «Поиск чатов», «Search chats»: a short label that starts with a search word. */
    fun searchLabel(label: String): Boolean {
        val w = norm(label).split(' ')
        return w.size <= 3 && w.firstOrNull() in SEARCH
    }

    /** A row (not a text field) whose name is the recipient: a search result or the chat in the list. */
    fun row(task: Task, screen: CompressedScreen): Int? = screen.elements.entries
        .filter { (i, n) -> !n.editable && task.matches(labelOf(screen, i)) }
        .sortedBy { (_, n) -> if (n.clickable) 0 else 1 }
        .firstOrNull()?.key

    /** The send button in an open chat ([RiskGuard.messengerSend]: always a strong SEND, so it asks on its card). */
    fun sendButton(screen: CompressedScreen): Int? = screen.elements.entries.firstOrNull { (_, n) ->
        !n.editable && RiskGuard.messengerSend(screen.packageName, n.viewId, n.contentDescription, n.text)
    }?.key

    private fun isSearch(screen: CompressedScreen, i: Int, n: UiNode): Boolean =
        listOfNotNull(n.hint, n.contentDescription, n.viewId?.substringAfterLast('/'), screen.fullLabels[i]).any { l ->
            val s = norm(l)
            SEARCH.any { it in s }
        }

    // ---- the watch over a run --------------------------------------------------------------------------------------

    sealed interface Verdict {
        data object Allow : Verdict

        /** Not run; [reason] goes to the model as the tool's output. */
        data class Block(val reason: String) : Verdict

        /** The run ends: [note] for the user. */
        data class Stop(val note: String) : Verdict
    }

    class Watch(val task: Task) {
        /** Refusals in a row. */
        var violations = 0
            private set

        /** The recipient's chat was on the screen during this run. */
        var chatOpened = false
            private set

        /** A notification reply went through (reply_message): the message reached the chat without opening it. */
        var replied = false
            private set

        /** Judges [tool] with [args] before it runs, on [screen] (the one the model saw). */
        fun check(tool: String, args: JsonObject?, screen: CompressedScreen?): Verdict {
            if (tool !in TOUCHES && tool != "batch") return Verdict.Allow
            if (screen == null || !task.app.owns(screen.packageName) || chatOpen(task, screen)) return Verdict.Allow
            val touched = when (tool) {
                "batch" -> (args?.get("actions") as? JsonArray).orEmpty().mapNotNull { a ->
                    val step = a as? JsonObject ?: return@mapNotNull null
                    val name = (step["tool"] as? JsonPrimitive)?.content
                    if (name != null && name in TOUCHES) step["args"] as? JsonObject ?: JsonObject(emptyMap()) else null
                }
                else -> listOf(args ?: JsonObject(emptyMap()))
            }
            if (touched.isEmpty()) return Verdict.Allow
            var progress = false
            for (a in touched) {
                val (label, editable) = target(a, screen)
                when {
                    editable -> Unit
                    task.matches(label) -> progress = true
                    label != null && (norm(label) in NAV || searchLabel(label)) -> Unit
                    else -> return violation(label)
                }
            }
            if (progress) violations = 0
            return Verdict.Allow
        }

        /** After a tool ran: whether the chat is now open, whether a notification reply went out. */
        fun seen(tool: String, output: String, screen: CompressedScreen?) {
            if (chatOpen(task, screen)) chatOpened = true
            if (tool == MessengerModule.REPLY && output.startsWith("OK: SENT")) replied = true
        }

        /** A claim of success the run cannot back: the chat was never open and nothing went by notification. */
        fun unbacked(): Boolean = !chatOpened && !replied

        /** The note of a run stopped by this guard. */
        fun stopNote(): String = tr(
            "Could not find the chat «${task.shown}», stopped, nothing was sent.",
            "«${task.shown}» 채팅을 찾지 못해서 멈췄어요. 아무것도 보내지 않았어요.",
        )

        /** The note of a run that claimed success, or of the quick route, when the chat was not found. */
        fun notFoundNote(): String = tr(
            "Did not find the chat «${task.shown}»: nothing was sent.",
            "«${task.shown}» 채팅을 찾지 못했어요. 아무것도 보내지 않았어요.",
        )

        private fun violation(label: String?): Verdict {
            violations++
            if (violations >= MAX_VIOLATIONS) return Verdict.Stop(stopNote())
            val what = label?.let { "«${it.take(60)}»" } ?: "an element without a name (or a bare point)"
            val how = if (task.self) {
                "Open it by search: tap the search button, type «${SELF_TITLES[0]}» (or «${SELF_TITLES[1]}»), then tap the result with exactly that title."
            } else {
                "Open it by search: tap the search button, type the name «${task.said}», then tap the result with that name."
            }
            return Verdict.Block(
                "REFUSED by the messenger guard: $what is not the chat «${task.said}». In a send task do not tap folder " +
                    "tabs, other chats or unnamed elements. $how Nothing was tapped. One more such tap stops the task.",
            )
        }

        /** The label [a] touches on [screen] (a batch target, an element by index, or the element under a point). */
        private fun target(a: JsonObject, screen: CompressedScreen): Pair<String?, Boolean> {
            (a["target"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { return it to false }
            val index = (a["index"] as? JsonPrimitive)?.intOrNull
                ?: run {
                    val x = (a["x"] as? JsonPrimitive)?.intOrNull
                    val y = (a["y"] as? JsonPrimitive)?.intOrNull
                    if (x != null && y != null) at(screen, x, y) else null
                }
                ?: return null to false
            return labelOf(screen, index) to (screen.elements[index]?.editable == true)
        }
    }

    private val TOUCHES = setOf("tap", "long_press")
}

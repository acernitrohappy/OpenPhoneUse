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
    data class Task(val app: App, val said: String, val names: List<String>, val self: Boolean = false, val exact: Boolean = false) {
        /** The recipient for the user: «Избранное» in Russian, «Saved Messages» in English. */
        val shown: String get() = if (self) tr("Saved Messages", "저장된 메시지") else said

        /** Whether [label] (an element's text) names the recipient: its first part, normalized, is one of [names]. */
        fun matches(label: String?): Boolean {
            if (label.isNullOrBlank()) return false
            val whole = norm(label)
            val first = norm(label.split(PARTS, limit = 2).first())
            // K102: a contact's own name may hold a comma or a full stop («Сергей, сантехник»): the label up to any of them.
            if (exact && PARTS.findAll(label).any { p -> norm(label.substring(0, p.range.first)).let { it.isNotEmpty() && it in names } }) return true
            return names.any { n ->
                whole == n || first == n || (!self && !exact && n.length >= 3 && first.startsWith("$n "))
            }
        }

        /**
         * K96: whether [title], an open chat's or a row's own title, is the recipient's: the whole of it, without a status
         * («Мама, был(а) недавно»). «Мама, папа, я» is a group's name, not «Мама».
         */
        fun matchesTitle(title: String?): Boolean {
            if (title.isNullOrBlank()) return false
            if (self) return matches(title)
            val whole = norm(title)
            val key = ScreenSend.titleKey(title).orEmpty()
            if (names.any { it == whole || it == key }) return true
            if (exact || !matches(title)) return false
            return title.split(',').drop(1).all { ScreenSend.status(it) }
        }

        companion object {
            /** K93: the chat with exactly this title ([name], a contact's): «Мама» is not «Мама Оля», nor a bot or a channel of that name. */
            fun exact(app: App, name: String) = Task(app, name, listOf(norm(name)), exact = true)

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

    /**
     * Whether the recipient's chat is open on [screen]: its title in the header, and a message field to write in. K84: for
     * Saved Messages, never a bot's or a channel's chat that only goes by the same name («Избранное» @IzdranoeBot: its
     * header says «бот», a channel's its subscribers).
     */
    fun chatOpen(task: Task, screen: CompressedScreen?): Boolean {
        if (screen == null || !task.app.owns(screen.packageName)) return false
        val header = screen.elements.filter { (_, n) -> !n.editable && FixedSend.isHeader(n.bounds.bottom, n.viewId, screen.displayHeight) }
        val head = ChatHead.of(screen)
        // K96: a person's chat is known by its whole title, and a group or a channel is nobody's.
        val titled = when {
            task.self -> header.any { (i, n) -> (listOfNotNull(labelOf(screen, i), n.text, n.contentDescription) + title(n)).any(task::matches) }
            head.kind != ChatHead.Kind.PERSON -> false
            task.exact && head.title != null -> task.matchesTitle(head.title)
            else -> header.any { (i, n) -> (listOfNotNull(labelOf(screen, i), n.text, n.contentDescription) + title(n)).any(task::matchesTitle) }
        }
        if ((task.self || task.exact) && header.any { (i, n) -> foreignRow(screen, i, n) || listOfNotNull(n.text, n.contentDescription).any(::foreignMark) }) return false
        return titled && composer(screen) != null
    }

    /**
     * K96: why the chat on [screen] is not [task]'s, for the user, or null when no other chat is open there: «Мама» may be a
     * group, or the row led to «Мама, папа, я».
     */
    fun otherChat(task: Task, screen: CompressedScreen): String? {
        if (!task.app.owns(screen.packageName) || composer(screen) == null || chatOpen(task, screen)) return null
        val head = ChatHead.of(screen)
        val title = head.title ?: return null
        return notAPerson(title, head.kind) ?: tr(
            "The chat that opened is «$title», not «${task.shown}». Nothing was sent.",
            "열린 채팅은 «$title»이고 «${task.shown}»이(가) 아니에요. 아무것도 보내지 않았어요.",
        )
    }

    /** K96: the same from the search's results: only a group or a channel goes by that name. */
    fun otherRow(task: Task, screen: CompressedScreen): String? = screen.elements.entries.firstNotNullOfOrNull { (i, n) ->
        if (n.editable || (listOfNotNull(labelOf(screen, i), n.text, n.contentDescription) + title(n)).none(task::matches)) return@firstNotNullOfOrNull null
        val kind = ChatHead(null, lines(n) + labelOf(screen, i)?.split(PARTS).orEmpty().drop(1)).kind
        notAPerson(task.shown, if (foreignRow(screen, i, n)) kind else ChatHead.Kind.PERSON)
    }

    private fun notAPerson(title: String, kind: ChatHead.Kind): String? = when (kind) {
        ChatHead.Kind.GROUP -> tr("«$title» is a group, not a person. Nothing was sent.", "«$title»은(는) 사람이 아니라 그룹이에요. 아무것도 보내지 않았어요.")
        ChatHead.Kind.CHANNEL -> tr("«$title» is a channel, not a person. Nothing was sent.", "«$title»은(는) 사람이 아니라 채널이에요. 아무것도 보내지 않았어요.")
        ChatHead.Kind.PERSON -> null
    }

    /** The message field: an editable element that is not a search box. */
    fun composer(screen: CompressedScreen): Int? = screen.elements.entries.firstOrNull { (i, n) ->
        n.editable && !isSearch(screen, i, n)
    }?.key

    /**
     * K96: what stands in the message field, or null: a draft. The field's own name shown as its text («Сообщение») is
     * none.
     */
    fun draft(screen: CompressedScreen): String? = composer(screen)?.let { screen.elements[it] }?.let { n ->
        n.text?.trim()?.takeIf { it.isNotEmpty() && it != n.hint?.trim() && norm(it) !in FIELD_NAMES }
    }

    private val FIELD_NAMES = setOf(
        "сообщение", "введите сообщение", "напишите сообщение", "написать сообщение", "message", "type a message", "write a message", "повідомлення", "съобщение",
        "메시지", "메시지 입력",
    )

    /** K96: a field for a message, whatever else is on the screen: a search is never typed there. */
    fun messageField(screen: CompressedScreen, i: Int, n: UiNode): Boolean = n.editable && !isSearch(screen, i, n) &&
        (listOfNotNull(n.hint, n.contentDescription, n.text).any { norm(it) in FIELD_NAMES } || n.viewId?.substringAfterLast('/') == "entry" || n.bounds.top > screen.displayHeight / 3)

    /**
     * K96: WhatsApp's own «Чаты» when another of its tabs («Звонки», «Обновления») is in front: a search there is not a
     * search for a chat. Null: it is in front already, or there are no tabs.
     */
    fun chatsTab(screen: CompressedScreen): Int? {
        if (!App.WHATSAPP.owns(screen.packageName) || insideChat(screen)) return null
        val tab = screen.elements.entries.firstOrNull { (i, n) ->
            !n.editable && n.clickable && (n.bounds.top > screen.displayHeight * 4 / 5 || n.bounds.bottom < screen.displayHeight / 4) &&
                listOfNotNull(labelOf(screen, i), n.text, n.contentDescription).any { norm(it.split(PARTS, limit = 2).first()) in CHATS }
        } ?: return null
        val others = screen.elements.values.any { it.selected && it.bounds.top / 100 == tab.value.bounds.top / 100 && it !== tab.value }
        return tab.key.takeIf { !tab.value.selected && others }
    }

    private val CHATS = setOf("чаты", "chats", "чати", "чатове", "채팅")

    /** The search box (editable, named or hinted as search), or null. */
    fun searchField(screen: CompressedScreen): Int? = screen.elements.entries.firstOrNull { (i, n) -> n.editable && isSearch(screen, i, n) }?.key
        // K96: never a message field («Сообщение»): another chat's draft would be typed over.
        ?: screen.elements.entries.singleOrNull { it.value.editable }?.takeIf { (i, n) -> !messageField(screen, i, n) }?.key

    /** Telegram reopened inside a chat, a group or its topics (a back arrow or a message field): not the chat list. */
    fun insideChat(screen: CompressedScreen): Boolean = composer(screen) != null || screen.elements.entries.any { (i, n) ->
        !n.editable && listOfNotNull(labelOf(screen, i), n.contentDescription).any { norm(it) in BACK }
    }

    /** The search button of the chat list, or null. */
    fun searchButton(screen: CompressedScreen): Int? = screen.elements.entries.firstOrNull { (i, n) ->
        !n.editable && (listOfNotNull(labelOf(screen, i), n.contentDescription).any { norm(it) in SEARCH } ||
            // K96: WhatsApp's bar «Спросите Meta AI или ищите».
            App.WHATSAPP.owns(screen.packageName) && n.viewId?.substringAfterLast('/') in WHATSAPP_SEARCH)
    }?.key
        // Newer Telegram: a «Поиск чатов» / «Search chats» bar at the top instead of an icon (field check, 07.12).
        ?: screen.elements.entries.firstOrNull { (i, n) ->
            n.bounds.bottom < screen.displayHeight / 4 &&
                listOfNotNull(labelOf(screen, i), n.contentDescription, n.hint, n.text).any(::searchLabel)
        }?.key

    private val WHATSAPP_SEARCH = setOf("menuitem_search", "my_search_bar", "search_bar")

    /** «Поиск», «Поиск чатов», «Search chats»: a short label that starts with a search word. */
    fun searchLabel(label: String): Boolean {
        val w = norm(label).split(' ')
        return w.size <= 3 && w.firstOrNull() in SEARCH
    }

    /**
     * A row (not a text field) whose name is the recipient: a search result or the chat in the list ([isRecipient]).
     *
     * K84 (D3, from the phone 09.12): Telegram's newer search shows the user's own chats under «Чаты» and other people's
     * under «Глобальный поиск», where a bot may be called «Избранное» too (@IzdranoeBot). The first matching row above the
     * global section is taken; the name may be the row's text, its description or its first line of text inside it.
     */
    fun row(task: Task, screen: CompressedScreen): Int? = screen.elements.entries
        .filter { (i, _) -> isRecipient(task, screen, i) }
        .sortedWith(compareBy<Map.Entry<Int, UiNode>> { (_, n) -> if (n.clickable) 0 else 1 }.thenBy { (_, n) -> n.bounds.top })
        .firstOrNull()?.key

    /**
     * K84: whether element [index] of [screen] is the recipient's row: not a field; its name (its full label, text,
     * description, or the first text inside it, each up to its first separator) is the recipient's exactly; and it is
     * not below a section of other people's results («Глобальный поиск», «Сообщения»). For Saved Messages also never a
     * row that shows a username, a bot or a channel («Избранное, @IzdranoeBot», «бот», «подписчиков»): the user's own
     * chat has none of them. The same test judges a model's tap ([Watch.check]) and the quick route's.
     */
    fun isRecipient(task: Task, screen: CompressedScreen, index: Int): Boolean {
        val n = screen.elements[index] ?: return false
        if (n.editable) return false
        // K98: the first text inside too: WhatsApp may describe the picture («Фото профиля: Мама») before the name.
        val names = listOfNotNull(labelOf(screen, index), n.text, n.contentDescription) + title(n) + lines(n).take(1)
        if (names.none(task::matches)) return false
        // K96: a row that shows its title apart from the rest is known by the whole of it: «Мама, папа, я» is not «Мама».
        if (task.exact && n.text.isNullOrBlank()) lines(n).takeIf { it.isNotEmpty() }?.let { own -> if (own.none(task::matchesTitle)) return false }
        foreignFrom(screen)?.let { if (n.bounds.top >= it) return false }
        if ((task.self || task.exact) && foreignRow(screen, index, n)) return false
        return true
    }

    /** K93: how many separate rows of [screen] are the recipient's (a row and the texts inside it are one). */
    fun rows(task: Task, screen: CompressedScreen): Int = screen.elements.entries.filter { (i, _) -> isRecipient(task, screen, i) }
        .map { it.value.bounds }.sortedBy { it.top }
        .fold(ArrayList<com.phoneuse.screen.Bounds>()) { rows, b -> rows.also { if (it.none { r -> b.centerY in r.top until r.bottom }) it += b } }.size

    /** K84: an element on [screen] that goes by the recipient's name but is not the recipient's row ([isRecipient]). */
    fun lookalike(task: Task, screen: CompressedScreen): Boolean = lookalikes(task, screen) > 0

    /** K84: how many elements of [screen] go by the recipient's name without being its row (for the field report). */
    fun lookalikes(task: Task, screen: CompressedScreen): Int = screen.elements.entries.count { (i, n) ->
        !n.editable && (listOfNotNull(labelOf(screen, i), n.text, n.contentDescription) + title(n)).any(task::matches) && !isRecipient(task, screen, i)
    }

    /** K96: every text inside [n]. */
    private fun lines(n: UiNode): List<String> = n.children.filter { it.visibleToUser }.flatMap { c -> listOfNotNull(c.text?.trim()?.takeIf { it.isNotEmpty() }) + lines(c) }

    /** The first line of text inside [n] (its children, depth first): a row's title when the row itself has none. */
    private fun title(n: UiNode): List<String> {
        fun first(x: UiNode): String? {
            for (c in x.children) {
                if (!c.visibleToUser) continue
                c.text?.takeIf { it.isNotBlank() }?.let { return it }
                c.contentDescription?.takeIf { it.isNotBlank() }?.let { return it }
                first(c)?.let { return it }
            }
            return null
        }
        return listOfNotNull(first(n))
    }

    /**
     * K84: whether element [index] shows the marks of someone else's chat: right after its title («Избранное, @IzdranoeBot»,
     * «Избранное, бот», «Избранное, 1 204 подписчика») or as a line of its own inside it. Only those places: a last
     * message that merely mentions a bot or a @name does not count.
     */
    private fun foreignRow(screen: CompressedScreen, index: Int, n: UiNode): Boolean {
        val own = listOfNotNull(labelOf(screen, index), n.text, n.contentDescription)
        if (own.any { t -> t.split(PARTS).getOrNull(1)?.let(::foreignMark) == true }) return true
        fun walk(x: UiNode): Boolean = x.children.any { c -> listOfNotNull(c.text, c.contentDescription).any(::foreignMark) || walk(c) }
        return walk(n)
    }

    /** A username, a bot, a channel or a group, the whole of [text]: what the user's own Saved Messages never shows. */
    private fun foreignMark(text: String): Boolean {
        val t = text.trim()
        if (USERNAME.matches(t)) return true
        val w = norm(t)
        return w in FOREIGN_WORDS || MEMBERS.matches(w)
    }

    private val USERNAME = Regex("@[A-Za-z0-9_]{3,}")
    private val FOREIGN_WORDS = setOf("бот", "bot", "канал", "channel", "группа", "group", "чат бот", "публичный канал", "public channel",
        // K102: a contact who is not in WhatsApp: a tap there writes them an SMS invitation.
        "пригласить", "пригласить в whatsapp", "invite", "invite to whatsapp")
    private val MEMBERS = Regex("^[\\d\\s]*[kкмm]?\\s*(?:подписчик|subscriber|участник|member|абонент)\\p{L}*$")

    /**
     * Section titles of Telegram's search under which the results are not the user's own chats: the global search
     * (public chats, channels, bots by name) and the found messages.
     */
    private val FOREIGN_SECTIONS = setOf(
        "глобальный поиск", "global search", "сообщения", "messages", "глобальний пошук", "повідомлення", "глобално търсене", "съобщения",
    )

    /**
     * The top of the first section of other people's results on [screen] (below the search field when there is one), or
     * null when it has none (the older search, the chat list). A tab of the same name (narrow, clickable) is not one.
     */
    fun foreignFrom(screen: CompressedScreen): Int? {
        val below = screen.elements.entries.filter { (i, n) -> n.editable && isSearch(screen, i, n) }.minOfOrNull { it.value.bounds.bottom } ?: 0
        return screen.elements.entries
            .filter { (i, n) ->
                !n.editable && n.bounds.top >= below &&
                    (!n.clickable || n.bounds.right - n.bounds.left >= screen.displayWidth / 2) &&
                    listOfNotNull(labelOf(screen, i), n.text, n.contentDescription).any { norm(it) in FOREIGN_SECTIONS }
            }
            .minOfOrNull { it.value.bounds.top }
    }

    /** The send button in an open chat ([RiskGuard.messengerSend]: always a strong SEND, so it asks on its card). */
    fun sendButton(screen: CompressedScreen): Int? = screen.elements.entries.firstOrNull { (_, n) ->
        !n.editable && RiskGuard.messengerSend(screen.packageName, n.viewId, n.contentDescription, n.text)
    }?.key

    private fun isSearch(screen: CompressedScreen, i: Int, n: UiNode): Boolean =
        listOfNotNull(n.hint, n.contentDescription, n.viewId?.substringAfterLast('/'), screen.fullLabels[i]).any { l ->
            val s = norm(l)
            SEARCH.any { it in s } || "ищите" in s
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
                val (label, editable, index) = target(a, screen)
                when {
                    editable -> Unit
                    // K84: an element is the recipient only as [isRecipient] says (never a bot of the global search).
                    index != null && isRecipient(task, screen, index) -> progress = true
                    // A label to look for (batch): for Saved Messages never while a bot or a global result goes by it too.
                    index == null && task.matches(label) -> if (task.self && lookalike(task, screen)) return violation(label) else progress = true
                    label != null && (norm(label) in NAV || searchLabel(label)) -> Unit
                    // K96: WhatsApp's search bar and its «Чаты» lead to the chats, never into one.
                    index != null && task.app == App.WHATSAPP && (index == chatsTab(screen) || index == searchButton(screen)) -> Unit
                    else -> return violation(label)
                }
            }
            if (progress) violations = 0
            return Verdict.Allow
        }

        /** After a tool ran: whether the chat is now open, whether a notification reply went out. */
        fun seen(tool: String, output: String, screen: CompressedScreen?) {
            if (chatOpen(task, screen)) chatOpened = true
            if (tool == MessengerModule.REPLY && output.startsWith(MessengerModule.HANDED)) replied = true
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

        /**
         * The label [a] touches on [screen] (a batch target, an element by index, or the element under a point), whether
         * it is a text field, and the element's index when there is one.
         */
        private fun target(a: JsonObject, screen: CompressedScreen): Triple<String?, Boolean, Int?> {
            (a["target"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { return Triple(it, false, null) }
            val index = (a["index"] as? JsonPrimitive)?.intOrNull
                ?: run {
                    val x = (a["x"] as? JsonPrimitive)?.intOrNull
                    val y = (a["y"] as? JsonPrimitive)?.intOrNull
                    if (x != null && y != null) at(screen, x, y) else null
                }
                ?: return Triple(null, false, null)
            return Triple(labelOf(screen, index), screen.elements[index]?.editable == true, index.takeIf { it in screen.elements })
        }
    }

    private val TOUCHES = setOf("tap", "long_press")
}

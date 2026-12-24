package com.phoneuse.agent.skills

import com.phoneuse.agent.MessengerGuard
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * GOLOS K59: the skills a run may use: the built-in ones ([Builtin]) and those the user asked to keep ([store]). A plan
 * the model ran to the end is held in [lastPlan] (memory only) until the user says «запомни как навык <название>»;
 * nothing is saved without those words (K64 groundwork).
 */
class SkillBook(private val store: SkillStore? = null) {
    /** The last run_plan that passed every step, for «запомни как навык …»; never written by itself. */
    @Volatile var lastPlan: Skill? = null

    /**
     * K86: [lastPlan] came from a run's journal or the owner's demonstration ([PathBuild]): its typed text is the
     * placeholder `{текст}`, kept only on the owner's explicit «с текстом» ([PathBuild.forSave]).
     */
    @Volatile var lastFromPath: Boolean = false

    /** K86: a question about a path waiting for «да» or «нет» (keep the one shown, forget one); memory only. */
    @Volatile var pending: PathPending? = null

    /** K67: the parts of the document being read that are not said yet («читай дальше»); memory only. */
    @Volatile var reading: List<String> = emptyList()

    fun saved(): List<Skill> = store?.all().orEmpty()

    fun builtins(): List<Skill> = Builtin.all()

    /** A skill by the name the user said: a saved one first (the user's own word), then a built-in one. */
    fun find(title: String): Skill? {
        val key = SkillJson.slug(title)
        if (key.isEmpty()) return null
        return saved().firstOrNull { it.id == key } ?: builtins().firstOrNull { it.id == key || SkillJson.slug(it.title) == key }
    }

    /** Keeps [lastPlan] as [title]; null when there is none (or no store). */
    fun saveLast(title: String): Skill? {
        val last = lastPlan ?: return null
        // K86: a recorded path keeps no typed step without the owner's «с текстом».
        val plan = if (lastFromPath) PathBuild.forSave(last, withText = false) ?: return null else last
        val st = store ?: return null
        val skill = Skill(title.trim(), plan.steps, plan.params)
        st.save(skill)
        lastPlan = null
        lastFromPath = false
        return skill
    }

    /** K86: keeps [skill] as the owner's own (their explicit words or «да»); false without a store. */
    fun keep(skill: Skill): Boolean {
        val st = store ?: return false
        st.save(skill)
        return true
    }

    /** Deletes the saved skill [title]: true when there was one. Built-in skills are never deleted. */
    fun delete(title: String): Boolean = store?.remove(SkillJson.slug(title)) == true

    /** The skills GOLOS knows without being taught (K59: the engine's checks on real paths). */
    object Builtin {
        const val APP_SEARCH = "app_search"
        const val SETTINGS = "settings_section"
        const val WHATSAPP_CHAT = "whatsapp_chat"
        const val TELEGRAM_SELF = "telegram_self"
        const val VIDEO_PLAY = "video_play"

        private val SEARCH_NAMES = listOf("Поиск", "Search", "Искать", "Найти", "Поиск в приложении")
        private val SEARCH_IDS = listOf("search", "search_button", "menu_search", "action_search", "search_bar", "search_box", "menuitem_search")
        private val COMPOSER = listOf("Сообщение", "Message", "Введите сообщение", "Type a message")

        /** The search button (or a bar that is only a button); not there is fine: the field may be on screen already. */
        val searchButton = SkillStep.Tap(Selector(desc = SEARCH_NAMES, any = SEARCH_NAMES, id = SEARCH_IDS, role = Selector.Role.BUTTON), optional = true)

        /** «Найди в <приложении> <запрос>»: the app, its search, the query with Enter. Params: app, query. */
        val appSearch = Skill(
            APP_SEARCH,
            listOf(
                SkillStep.OpenApp("{app}"),
                searchButton,
                searchType,
            ),
            listOf("app", "query"), builtin = true, id = APP_SEARCH,
        )

        /**
         * K67: the query typed into the search field only (never a message field), started by Enter where that is a
         * search's, else by its suggestion or the search button ([SkillStep.Type.search]).
         */
        private val searchType: SkillStep.Type
            get() = SkillStep.Type(Selector(role = Selector.Role.FIELD), "{query}", submit = true, expect = Expect(app = listOf("{app_package}"), results = true), search = true)

        /** A video in YouTube's results: its row's description names the length and the views («… 10 минут … просмотров»). */
        private val VIDEO_ROW = Selector(
            desc = listOf("воспроизвести видео", "play video", "просмотров", "просмотра", "views", "минут", "минуты", "minutes", "секунд", "seconds"),
            role = Selector.Role.ROW,
        )

        /**
         * K67 «Найди в ютубе <что> и включи»: the search, then the first video of the results, checked by the phone's
         * playback (not by the screen alone). Nothing is liked, subscribed to or written. Params: app, query.
         */
        val videoPlay = Skill(
            VIDEO_PLAY,
            listOf(
                SkillStep.OpenApp("{app}"),
                searchButton,
                searchType,
                SkillStep.Tap(VIDEO_ROW, expect = Expect(app = listOf("{app_package}"), playing = true)),
            ),
            listOf("app", "query"), builtin = true, id = VIDEO_PLAY,
        )

        /** «Найди в настройках <раздел>»: the settings' own search, then the result of that name. Param: section. */
        val settings = Skill(
            SETTINGS,
            listOf(
                SkillStep.OpenApp("Настройки"),
                SkillStep.Tap(
                    Selector(any = SEARCH_NAMES + listOf("Поиск настроек", "Search settings", "Поиск в настройках"), desc = SEARCH_NAMES, id = SEARCH_IDS, role = Selector.Role.BUTTON),
                    optional = true,
                ),
                SkillStep.Type(Selector(role = Selector.Role.FIELD), "{section}"),
                SkillStep.Tap(Selector(any = listOf("{section}"), role = Selector.Role.ROW), expect = Expect(app = listOf("settings"), opened = true)),
            ),
            listOf("section"), builtin = true, id = SETTINGS,
        )

        /** «Открой чат с <имя> в WhatsApp»: by WhatsApp's search; nothing is typed in the chat. Params: name, name2, name3. */
        val whatsAppChat = Skill(
            WHATSAPP_CHAT,
            listOf(
                SkillStep.OpenApp("WhatsApp"),
                SkillStep.Tap(
                    Selector(
                        desc = SEARCH_NAMES, any = SEARCH_NAMES + listOf("Спросите Meta AI или ищите", "Ask Meta AI or Search"),
                        id = SEARCH_IDS + "my_search_bar", role = Selector.Role.BUTTON,
                    ),
                    optional = true,
                ),
                // K96: in the search field only, never in the message field of a chat WhatsApp opened on.
                SkillStep.Type(Selector(role = Selector.Role.FIELD), "{name}", search = true),
                SkillStep.Tap(
                    Selector(any = listOf("{name}", "{name2}", "{name3}"), role = Selector.Role.ROW),
                    expect = Expect(app = listOf("com.whatsapp"), has = Selector(any = COMPOSER, id = listOf("entry"), role = Selector.Role.FIELD), opened = true, titled = true),
                ),
            ),
            listOf("name", "name2", "name3"), builtin = true, id = WHATSAPP_CHAT,
        )

        /**
         * A note to «Избранное» in Telegram, the engine's form of QuickPath's K45 route (which stays the one the quick
         * command uses): search by the title, the chat, the text, the send button, which asks on its SEND card. Param: text.
         */
        val telegramSelf = Skill(
            TELEGRAM_SELF,
            listOf(
                SkillStep.OpenApp("Telegram"),
                SkillStep.Tap(Selector(desc = SEARCH_NAMES, any = SEARCH_NAMES + listOf("Поиск чатов", "Search chats"), role = Selector.Role.BUTTON)),
                SkillStep.Type(Selector(role = Selector.Role.FIELD), "{self}", search = true),
                SkillStep.Tap(
                    Selector(any = MessengerGuard.SELF_TITLES, role = Selector.Role.ROW),
                    expect = Expect(has = Selector(any = COMPOSER, role = Selector.Role.FIELD)),
                ),
                SkillStep.Type(Selector(any = COMPOSER, role = Selector.Role.FIELD), "{text}"),
                SkillStep.Tap(
                    Selector(desc = listOf("Отправить", "Send"), any = listOf("Отправить", "Send"), role = Selector.Role.BUTTON),
                    expect = Expect(has = Selector(any = listOf("{text}"), role = Selector.Role.ROW)),
                ),
            ),
            listOf("text"), builtin = true, id = TELEGRAM_SELF,
        )

        fun all(): List<Skill> = listOf(appSearch, settings, whatsAppChat, telegramSelf, videoPlay)

        /** The title of a built-in skill for the user. */
        fun shown(id: String): String = when (id) {
            APP_SEARCH -> tr("search in an app", "앱에서 검색")
            SETTINGS -> tr("settings section", "설정 항목")
            WHATSAPP_CHAT -> tr("WhatsApp chat", "왓츠앱 채팅")
            TELEGRAM_SELF -> tr("note to Saved Messages", "저장된 메시지에 메모")
            VIDEO_PLAY -> tr("find and play a video", "동영상 찾아 재생")
            else -> id
        }

        /** Saved Messages' title as Telegram shows it in the app language (the search types it). */
        fun selfTitle(): String = if (Lang.current == AppLanguage.RUSSIAN) MessengerGuard.SELF_TITLES[0] else MessengerGuard.SELF_TITLES[1]
    }
}

/**
 * The user's saved skills in one JSON file in the app's private storage, written like [com.phoneuse.routine.RoutineStore]
 * (the new content to `skills.json.new`, synced, then moved over the old file). An unreadable file is moved aside, never
 * overwritten.
 */
class SkillStore(private val file: File) {
    private val lock = Any()
    private val fresh = File(file.path + ".new")
    private var skills: List<Skill> = load()

    fun all(): List<Skill> = synchronized(lock) { skills }

    /** Adds [skill], or replaces the saved one of the same name. */
    fun save(skill: Skill) = synchronized(lock) {
        skills = skills.filter { it.id != skill.id } + skill
        write()
    }

    /** Removes the skill [id]: true when there was one. */
    fun remove(id: String): Boolean = synchronized(lock) {
        val left = skills.filter { it.id != id }
        if (left.size == skills.size) return false
        skills = left
        write()
        true
    }

    private fun load(): List<Skill> {
        if (!file.exists()) return emptyList()
        return try {
            val root = Json.parseToJsonElement(file.readText()) as JsonObject
            (root["skills"] as? JsonArray).orEmpty().mapNotNull { e ->
                try {
                    SkillJson.parse(e, maxSteps = SkillJson.MAX_PATH_STEPS, points = true)
                } catch (x: SkillJson.Bad) {
                    null
                }
            }.filter { it.title.isNotBlank() }
        } catch (e: Exception) {
            file.renameTo(File(file.parentFile, "skills.broken-${System.currentTimeMillis()}.json"))
            emptyList()
        }
    }

    private fun write() {
        val text = buildJsonObject { put("skills", buildJsonArray { skills.forEach { add(SkillJson.encode(it)) } }) }.toString()
        file.parentFile?.mkdirs()
        FileOutputStream(fresh).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

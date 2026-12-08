package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.risk.SystemSwitch
import com.phoneuse.screen.CompressedScreen

/**
 * When a run's goal is reached, and when it goes round in circles (GOLOS K35; owner's report from a realme GT 6 with a
 * local Gemma: «Открой настройки» opened Settings on step 1–2, then the model never called finish and tapped about,
 * "Связь с Windows" included, until the owner stopped it).
 *
 * A one-goal request ([Goal.parse]: «открой <приложение>», «открой настройки», «открой ссылку <адрес>», with nothing
 * after it) is done by the code as soon as the opened app is on the screen as read after the launch: the model is not
 * waited for. What is reached is judged by the tool and its target (open_app's package, open_uri's address), never by
 * the model's words. A request with more after the opening («открой телеграм и прочитай…») is never a one-goal request.
 *
 * Circling ([Circling]) adds to K24's limits (two repeats of a failed action, 30 steps), it does not repeat them: an
 * open of the app that is already in front after this run opened it, three touches in a row that changed nothing on
 * the screen, and, for a one-goal request, more than [ONE_GOAL_STEPS] model steps.
 *
 * K45: a send in a messenger has its own goal guard, [MessengerGuard]: only the recipient's chat may be touched on the
 * way (no folder tabs, no other chats), two wrong touches in a row stop the run, and a send whose chat never opened is
 * never reported as done.
 */
object GoalGuard {
    /** Model steps a one-goal request may take. */
    const val ONE_GOAL_STEPS = 6

    /** Touches in a row that left the screen as it was, after which the run stops. */
    const val IDLE_TOUCHES = 3

    /** A one-goal request: open the app named [target] ([settings]: the settings app; [uri]: the link to open). */
    data class Goal(val target: String, val settings: Boolean = false, val uri: String? = null) {
        /**
         * Whether [tool] reached this goal: the screen read after it ([after]) is the app it launched ([launched], the
         * package open_app resolved) and that app is the one the user named ([label]: its launcher name).
         */
        fun reachedBy(tool: String, args: Map<String, String?>, launched: String?, label: String?, after: CompressedScreen?): Boolean {
            val pkg = after?.packageName ?: return false
            if (pkg == SystemSwitch.SYSTEM_UI || after.captureBlocked) return false
            return when (tool) {
                "open_app" -> {
                    if (launched == null || pkg != launched) return false
                    if (settings) SystemSwitch.isSettingsPackage(pkg) else names(target, listOfNotNull(args["name"], args["package"], label, pkg))
                }
                "open_uri" -> {
                    val u = args["uri"]?.trim() ?: return false
                    when {
                        uri != null -> sameLink(u, uri)
                        // Only the settings' own start page is «настройки»; a page inside them is another place.
                        settings -> SystemSwitch.isSettingsPackage(pkg) && GENERIC_SETTINGS.any { u.equals(it, ignoreCase = true) }
                        else -> false
                    }
                }
                else -> false
            }
        }

        /** What the user reads: "Opened «Contacts»." with the name as the user said it. */
        fun summary(): String {
            val shown = uri ?: target.replaceFirstChar { it.uppercase() }
            return tr("Opened «$shown».", "«$shown» 열었어요.")
        }
    }

    private val GENERIC_SETTINGS = listOf("android.settings.SETTINGS", "intent:#Intent;action=android.settings.SETTINGS;end")

    private val OPEN = Regex(
        """^(?:пожалуйста[,\s]+|ну\s+|голос[,\s]+|please\s+)?(?:открой(?:те)?|открыть|запусти(?:те)?|запустить|зайди\s+в|перейди\s+в|open|launch|start)\s+(.+?)[\s.!]*$""",
    )

    /** Words after the verb that make the request about more than opening: a part of an app, a second action. */
    private val MORE = Regex(
        """(?:^|\s)(?:и|а|потом|затем|после|чтобы|где|там|в|во|на|у|с|со|для|про|and|then|to|in|on|with|for)(?:\s|$)|[,;:«»"“”?]|""" +
            """пункт|раздел|вкладк|страниц|чат|переписк|последн|новост|настройк\S*\s+\S""",
    )

    private val APP_WORD = Regex("""^(?:приложение|программу|прогу|app|the app)\s+""")
    private val LINK_WORD = Regex("""^(?:ссылку|сайт|адрес|link|site)\s+""")
    private val SETTINGS_WORDS = setOf("настройки", "параметры", "settings", "налаштування", "настройките", "ajustes", "configuración")
    private val URL = Regex("""^(?:https?://)?[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:/\S*)?$""")

    /** The one-goal request in [message], or null (several actions, a part of an app, or no opening at all). */
    fun parse(message: String): Goal? {
        val t = message.trim().lowercase().replace('ё', 'е').replace(Regex("\\s+"), " ")
        if (t.length > 80) return null
        val m = OPEN.find(t) ?: return null
        val rest = m.groupValues[1].trim()
        LINK_WORD.find(rest)?.let {
            val link = message.trim().split(Regex("\\s+")).last().trimEnd('.', '!')
            return if (URL.matches(link.lowercase())) Goal(link, uri = link) else null
        }
        if (URL.matches(rest) && '.' in rest) return Goal(rest, uri = message.trim().split(Regex("\\s+")).last().trimEnd('.', '!'))
        val name = rest.replace(APP_WORD, "").trim()
        if (name.isEmpty() || name.split(' ').size > 3) return null
        if (name in SETTINGS_WORDS) return Goal(name, settings = true)
        if (MORE.containsMatchIn(" $name ")) return null
        return Goal(name)
    }

    /** Russian and common spoken names of apps, against their Latin labels and packages. */
    private val ALIASES = mapOf(
        "телеграм" to "telegram", "телега" to "telegram", "ватсап" to "whatsapp", "вотсап" to "whatsapp", "вацап" to "whatsapp",
        "вайбер" to "viber", "вк" to "vkontakte", "вконтакте" to "vkontakte", "ютуб" to "youtube", "ютьюб" to "youtube",
        "инстаграм" to "instagram", "инста" to "instagram", "хром" to "chrome", "гугл" to "google", "гмейл" to "gmail",
        "почта" to "mail", "камера" to "camera", "часы" to "clock", "будильник" to "clock", "калькулятор" to "calculator",
        "календарь" to "calendar", "контакты" to "contacts", "телефон" to "dialer", "сообщения" to "messag", "смс" to "mms",
        "галерея" to "gallery", "фото" to "photos", "карты" to "maps", "музыка" to "music", "браузер" to "browser",
        "плей маркет" to "vending", "плеймаркет" to "vending", "магазин" to "store", "файлы" to "files", "макс" to "oneme",
        "тикток" to "tiktok", "спотифай" to "spotify", "яндекс" to "yandex", "сбер" to "sber", "озон" to "ozon",
    )

    /** Whether [target] (the user's words) names one of [names] (open_app's arguments, the launcher label, the package). */
    internal fun names(target: String, names: List<String>): Boolean {
        val want = target.lowercase().replace('ё', 'е').replace(APP_WORD, "").trim()
        if (want.isEmpty()) return false
        val hay = names.map { it.lowercase().replace('ё', 'е') }
        val alias = ALIASES[want] ?: ALIASES.entries.firstOrNull { want.startsWith(it.key) }?.value
        return hay.any { h ->
            h == want || h.contains(want) || (want.length >= 4 && h.contains(want.take(want.length - 1))) ||
                (alias != null && h.contains(alias))
        }
    }

    private fun sameLink(a: String, b: String): Boolean {
        fun norm(s: String) = s.lowercase().removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
        return norm(a) == norm(b)
    }

    /**
     * Watches a run for going round in circles. [record] is called after every tool; it returns the reason to stop,
     * or null. Only actions on the screen count; reads (get_screen) do not.
     */
    class Circling(private val oneGoal: Boolean) {
        /** Packages this run opened (open_app / open_uri) and reached. */
        private val opened = HashSet<String>()
        private var idleTouches = 0
        private var reopens = 0

        fun record(tool: String, output: String, before: CompressedScreen?, after: CompressedScreen?, wentThrough: Boolean): String? {
            when (tool) {
                "open_app", "open_uri" -> {
                    val pkg = after?.packageName
                    val again = pkg != null && pkg in opened && before?.packageName == pkg
                    if (pkg != null && wentThrough) opened += pkg
                    if (again) {
                        reopens++
                        // A one-goal request stops at once; another request gets one more chance (an app may be reopened fresh).
                        if (oneGoal || reopens >= 2) return tr("the app that was already open was opened again", "이미 열린 앱을 다시 열었어요")
                    }
                    idleTouches = 0
                }
                "tap", "long_press" -> {
                    // A touch that failed outright is K24's (RepeatGuard); this counts the ones that "worked" and changed nothing.
                    val ran = !NOT_RUN.containsMatchIn(output.trimStart())
                    val same = ran && before != null && after != null && before.packageName == after.packageName && before.text == after.text
                    idleTouches = if (same) idleTouches + 1 else 0
                    if (idleTouches >= IDLE_TOUCHES) return tr("$IDLE_TOUCHES touches in a row changed nothing on the screen", "${IDLE_TOUCHES}번 연속 눌렀지만 화면이 바뀌지 않았어요")
                }
                in RESETS -> idleTouches = 0
            }
            return null
        }

        private companion object {
            val RESETS = setOf("type_text", "scroll", "swipe", "press_key", "batch")
            val NOT_RUN = Regex("^(ERROR|STOPPED|CANCELLED|NOT RUN|REFUSED)")
        }
    }

    /**
     * GOLOS K75: blind taps in a social app. From Dima's phone (0.6.21, gemma on the phone): «открой инстаграм копию и
     * поставь» (the tail cut) went to the model, which tapped ten times at random in Instagram («5111 репостов» among
     * them) and ended «выполнено частично». Here a tap (or a long press) that went through in Instagram, Facebook,
     * TikTok, YouTube, Telegram or WhatsApp ([RiskGuard.isSocialPackage]) on an element whose label shares no word with
     * the user's request is blind; [BLIND_TAPS] of them in a row stop the run. A tap on what the user named, typed
     * text, a scroll, an app opened or leaving the app starts the count again. Reads and key presses neither count
     * nor reset. [Circling] still stops touches that change nothing.
     */
    class BlindTaps(message: String) {
        private val asked: Set<String> = stems(message)
        private var streak = 0

        /** Records [tool] on [before] ([index]: the element it touched, if by index); true when the run should stop. */
        fun record(tool: String, index: Int?, before: CompressedScreen?, after: CompressedScreen?, wentThrough: Boolean): Boolean {
            when (tool) {
                "tap", "long_press" -> {
                    if (!wentThrough) return false
                    val pkg = before?.packageName
                    if (!com.phoneuse.risk.RiskGuard.isSocialPackage(pkg)) {
                        streak = 0
                        return false
                    }
                    val label = index?.let { before?.fullLabels?.get(it) }
                    val aimed = label != null && stems(label).any { it in asked }
                    streak = if (aimed) 0 else streak + 1
                    if (after != null && after.packageName != pkg && !com.phoneuse.risk.RiskGuard.isSocialPackage(after.packageName)) streak = 0
                    return streak >= BLIND_TAPS
                }
                in BLIND_RESETS -> streak = 0
            }
            return false
        }

        private companion object {
            val BLIND_RESETS = setOf("type_text", "scroll", "swipe", "open_app", "open_uri", "batch", "run_plan")

            /** Words that say what to do, not what to touch. */
            val COMMON = setOf(
                "открой", "откр", "пожа", "поставь", "пост", "пока", "найд", "сдел", "нажм", "зайд", "перей", "мой", "моя", "мои", "мне",
                "open", "plea", "tap", "the", "and", "find",
            )

            fun stems(text: String): Set<String> =
                text.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+"))
                    .filter { it.length >= 3 && it.any(Char::isLetter) }
                    .map { it.take(4) }
                    .filter { it !in COMMON }
                    .toSet()
        }
    }

    /** Blind taps in a row in a social app ([BlindTaps]) after which the run stops. */
    const val BLIND_TAPS = 4

    /** The note of a run stopped for blind taps ([BlindTaps]); [onPhone]: the model runs on the phone. */
    fun blindNote(onPhone: Boolean): String =
        if (onPhone) {
            tr(
                "It looks like the model on the phone cannot handle this app: it was tapping at random, so I stopped. Say it more precisely or connect «My computer».",
                "휴대폰의 모델이 이 앱을 다루지 못하는 것 같아요. 아무 곳이나 눌러서 멈췄어요. 더 정확히 말하거나 «내 컴퓨터»를 연결해 주세요.",
            )
        } else {
            tr(
                "It looks like the model cannot handle this app: it was tapping at random, so I stopped. Say it more precisely.",
                "모델이 이 앱을 다루지 못하는 것 같아요. 아무 곳이나 눌러서 멈췄어요. 더 정확히 말해 주세요.",
            )
        }

    /** The note of a run stopped for going round in circles ([reason]); the status says whether anything was done. */
    fun stopNote(reason: String): String =
        tr("Stopped: the assistant was going round in circles ($reason). The goal was not confirmed.", "멈췄어요: 같은 동작을 반복했어요 ($reason). 목표가 확인되지 않았어요.")

    /** The note of a one-goal request that used up its [ONE_GOAL_STEPS] steps. */
    fun stepsNote(): String =
        tr("Stopped after $ONE_GOAL_STEPS steps: a simple request should not take more. The goal was not confirmed.", "${ONE_GOAL_STEPS}단계 뒤에 멈췄어요. 목표가 확인되지 않았어요.")
}

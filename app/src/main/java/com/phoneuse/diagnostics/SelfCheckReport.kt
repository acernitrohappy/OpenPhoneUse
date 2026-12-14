package com.phoneuse.diagnostics

import com.phoneuse.agent.MessengerGuard
import com.phoneuse.i18n.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * GOLOS K49 «Самопроверка»: the report of the self-check (Settings › Check and log › Self-check). It is plain text
 * that GOLOS writes itself, line by line, from figures: statuses, times, counts, package names, the names of the
 * steps. Never the text of a screen, a message, a chat's name (except «Избранное» / «Saved Messages»), a contact or a
 * number. The only screen words that may appear are the labels of Telegram's top bar, and only when every word of the
 * label is a known toolbar word ([ReportPrivacy.topLabel]). The report stays on the phone (filesDir) and leaves it
 * only when the user presses «Поделиться» and picks an app in Android's share sheet.
 */

/** How a scenario or one of its lines ended. */
enum class CheckMark(val sign: String) {
    OK("✅"), WARN("⚠️"), FAIL("❌"), SKIP("⏭");

    companion object {
        /** The worst of [marks] (FAIL over WARN over OK); SKIP only when every one was skipped. */
        fun worst(marks: Collection<CheckMark>): CheckMark = when {
            marks.isEmpty() -> SKIP
            FAIL in marks -> FAIL
            WARN in marks -> WARN
            OK in marks -> OK
            else -> SKIP
        }
    }
}

/** The scenarios, in the order they run. */
enum class Scenario(val code: String) {
    ACCESS("S1"), SCREEN("S2"), QUICK("S3"), TELEGRAM("S4"), MODEL("S5"), JOURNAL("S6"), MESSAGES("S7"),

    /** GOLOS K77: the local recognition on recordings the local voice made (S8 is «Скорость», its own button). */
    VOICE("S9");

    val title: String
        get() = when (this) {
            ACCESS -> tr("Service and permissions", "서비스와 권한")
            SCREEN -> tr("Reading the screen (Settings)", "화면 읽기 (설정)")
            QUICK -> tr("Quick commands without the model", "모델 없는 빠른 명령")
            TELEGRAM -> tr("Telegram dry run", "텔레그램 시험 실행")
            MODEL -> tr("Local model in a sandbox", "샌드박스의 로컬 모델")
            JOURNAL -> tr("Crash journal and exit reasons", "오류 기록과 종료 원인")
            MESSAGES -> tr("Message journal", "메시지 기록")
            VOICE -> tr("Voice on recordings", "녹음으로 보는 음성")
        }
}

/** One line of a scenario: what was checked and how it went. */
data class CheckLine(val text: String, val mark: CheckMark? = null)

/** How one scenario ended: [mark], its time, a one-line [summary] and its [lines]. */
data class ScenarioResult(
    val scenario: Scenario,
    val mark: CheckMark,
    val ms: Long,
    val summary: String,
    val lines: List<CheckLine> = emptyList(),
)

/** The phone as the report names it: maker, model, Android and the maker's skin (ColorOS, One UI…) when known. */
data class PhoneInfo(
    val manufacturer: String,
    val model: String,
    val android: String,
    val sdk: Int,
    /** «ColorOS 14.0», «One UI 6.1», or null. */
    val skin: String? = null,
    /** Build.DISPLAY: the firmware's build name. */
    val build: String? = null,
)

data class SelfCheckReport(
    val appVersion: String,
    val phone: PhoneInfo,
    val createdAtMs: Long,
    val results: List<ScenarioResult>,
    /** The user pressed Stop: the scenarios after the last result did not run. */
    val stopped: Boolean = false,
    /** A self-check that did not finish last time (the app closed in the middle): the scenario it stopped in. */
    val previousStop: Scenario? = null,
) {
    val mark: CheckMark get() = CheckMark.worst(results.map { it.mark })

    /** The report as the user copies or shares it. */
    fun text(): String = buildString {
        append(tr("Lucirion Voice — self-check", "Lucirion Voice — 자체 점검")).append('\n')
        append(tr("Version: $appVersion", "버전: $appVersion")).append('\n')
        val skin = phone.skin?.let { " · $it" }.orEmpty()
        append(tr("Phone: ${phone.manufacturer} ${phone.model} · Android ${phone.android} (SDK ${phone.sdk})$skin", "휴대폰: ${phone.manufacturer} ${phone.model} · Android ${phone.android} (SDK ${phone.sdk})$skin")).append('\n')
        phone.build?.takeIf { it.isNotBlank() }?.let { append(tr("Firmware: ${it.take(60)}", "펌웨어: ${it.take(60)}")).append('\n') }
        append(tr("Time: ${time(createdAtMs)}", "시각: ${time(createdAtMs)}")).append('\n')
        previousStop?.let { append(tr("The last self-check stopped without finishing at ${it.code} (the app closed).", "지난 자체 점검이 ${it.code}에서 끝나지 못했어요 (앱이 닫혔어요).")).append('\n') }
        append(tr("Result: ${mark.sign}", "결과: ${mark.sign}")).append('\n')
        for (r in results) {
            append('\n').append(r.scenario.code).append(' ').append(r.mark.sign).append(' ').append(r.scenario.title)
                .append(" — ").append(seconds(r.ms)).append('\n')
            if (r.summary.isNotBlank()) append("   ").append(r.summary).append('\n')
            for (l in r.lines) {
                append("   ")
                l.mark?.let { append(it.sign).append(' ') }
                append(l.text).append('\n')
            }
        }
        if (stopped) append('\n').append(tr("Stopped by the user: the remaining scenarios did not run.", "사용자가 멈췄어요: 남은 시나리오는 실행하지 않았어요.")).append('\n')
        append('\n').append(tr("The report holds no message text, chat names, contacts or numbers. It stays on the phone until you share it.", "보고서에는 메시지 내용, 채팅 이름, 연락처, 번호가 없어요. 공유하기 전까지 휴대폰에만 있어요."))
    }

    companion object {
        fun time(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(ms))

        /** «0,4 с» style: one decimal below ten seconds, whole seconds above. */
        fun seconds(ms: Long): String {
            val s = ms / 1000.0
            val n = if (s < 10) String.format(Locale.ROOT, "%.1f", s) else (ms / 1000).toString()
            return tr("$n sec", "${n}초")
        }
    }
}

/** What of a screen or a journal may go into the report. */
object ReportPrivacy {
    /**
     * Words of a toolbar's buttons (normalized as [MessengerGuard.norm]). A top-bar label goes into the report only
     * when every word of it is one of these: «Поиск», «Search chats», «Открыть меню навигации», «More options». A
     * folder tab, a chat's title, a name or a number never is.
     */
    private val TOOLBAR_WORDS = setOf(
        // Russian
        "поиск", "искать", "чатов", "чаты", "чат", "назад", "меню", "открыть", "навигации", "навигационное", "другие",
        "параметры", "опции", "еще", "истории", "история", "написать", "новое", "новый", "новая", "сообщение", "сообщения",
        "редактировать", "изменить", "закрыть", "отмена", "очистить", "голосовой", "голосовое", "звонок", "звонки",
        "видеозвонок", "прокси", "блокировка", "заблокировать", "разблокировать", "перейти", "вверх", "вниз", "архив",
        "папки", "папка", "все", "настройки", "контакты", "избранное", "камера", "статус", "добавить", "ваша", "ваши",
        "выбрать", "ответить", "переслать", "удалить", "закрепить", "копировать", "информация", "профиль", "аватар",
        "приложение", "telegram", "телеграм", "списка", "список", "фильтр", "фильтры", "загрузки", "загрузка",
        "обновление", "обновить", "сохраненные", "в", "к", "из", "для", "и",
        // English
        "search", "chats", "chat", "back", "navigate", "up", "down", "menu", "open", "navigation", "more", "options",
        "stories", "story", "new", "message", "messages", "edit", "close", "cancel", "clear", "voice", "call", "calls",
        "video", "proxy", "lock", "unlock", "archive", "archived", "folders", "folder", "all", "settings", "contacts",
        "saved", "camera", "status", "add", "your", "select", "reply", "forward", "delete", "pin", "copy", "info",
        "profile", "avatar", "app", "list", "filter", "filters", "downloads", "download", "update", "to", "of", "the", "a",
    )

    /** At most this many words in a top-bar label (toolbar labels are short). */
    private const val MAX_WORDS = 4

    /**
     * [label] as it may appear in the report: kept when it is a toolbar button's ([TOOLBAR_WORDS]) or «Избранное» /
     * «Saved Messages»; null when it may be anything else (a name, a folder, a chat).
     */
    fun topLabel(label: String?): String? {
        if (label.isNullOrBlank()) return null
        val t = label.trim().take(40)
        if (MessengerGuard.SELF_TITLES.any { it.equals(t, ignoreCase = true) }) return t
        val words = MessengerGuard.norm(t).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > MAX_WORDS) return null
        return if (words.all { it in TOOLBAR_WORDS }) t else null
    }

    /** Anything that looks like a phone number or a long id, in a line that comes from the system (an error, a journal). */
    private val NUMBER = Regex("""\+?\d(?:[\s()-]?\d){6,}""")

    /** Mail addresses. */
    private val MAIL = Regex("""[\w.+-]+@[\w-]+\.[\w.]+""")

    fun scrub(line: String, max: Int = 160): String =
        line.replace(MAIL, "[e-mail]").replace(NUMBER, "[#]").replace(Regex("\\s+"), " ").trim().take(max)
}

package com.phoneuse.agent

import com.phoneuse.agent.intent.AppNames
import com.phoneuse.agent.intent.ClockWords
import com.phoneuse.agent.intent.Spoken
import com.phoneuse.diagnostics.PhoneInfo
import com.phoneuse.i18n.tr

/**
 * GOLOS K43: simple requests read by rules, before any model call ([QuickPath] runs them). Owner's report from the
 * phone: Gemma 4 E4B answers in about a minute and goes round in circles, «Открой настройки» took 12 steps. A request
 * that is surely one of these is done by the code itself with the same tools and checks, on the phone, without the
 * network:
 *
 * - open an app (by its name or a Russian / spoken name: «телеграм», «ватсап», «настройки», «камеру»);
 * - an alarm at a time («разбуди в 7», «будильник на полвосьмого», «на 7:30 завтра», «без четверти восемь»,
 *   «через 20 минут»); a timer («засеки 10 минут», «минут пять»);
 * - read the new messages (WhatsApp, Telegram, mail, SMS or all) through read_messages (K38);
 * - call a contact or a number (the CALL card always asks, button only);
 * - the flashlight and the volume (tools that ask nothing and are undone by the opposite call);
 * - the time and the date;
 * - K45: a note to the user's own Telegram «Избранное» / «Saved Messages» («отправь в телеграме мне самому слово тест»,
 *   «сохрани в избранное …», «send myself … on telegram»): [SendSelf]. The recipient is fixed by the rule, never a
 *   name from the screen; the text still goes only through the send button's SEND card.
 *
 * Russian first, English too; spoken forms, fillers («слушай», «пожалуйста») and a few recognition slips. Anything
 * else is left to the model ([parse] returns null): a negation («не ставь будильник»), a correction mid-phrase («в семь…
 * нет, в восемь»), a second action («открой телеграм и прочитай…»), a deletion, a send or a payment («удали
 * будильник», «напиши маме», «переведи»), a question about an alarm, a sender or a chat named. Only the user's own
 * words are read here: the runner never passes text from a card button, a routine, a notification or the screen.
 * Pure: no Android, no clock (a relative time is kept relative).
 */
sealed interface QuickIntent {
    /** Open the app the user named ([name], as said); [settings]: the settings app. */
    data class OpenApp(val name: String, val settings: Boolean = false) : QuickIntent

    /**
     * An alarm at [hour]:[minute] ([tomorrow]: the user said «завтра»), or [inSeconds] from now («через 20 минут»).
     */
    data class Alarm(
        val hour: Int = 0,
        val minute: Int = 0,
        val tomorrow: Boolean = false,
        val inSeconds: Int? = null,
        /** K100: the days it repeats on («каждый день», «по будням»); empty: once. */
        val days: List<java.time.DayOfWeek> = emptyList(),
    ) : QuickIntent

    /** K100: the speech rate, an alarm called off, a note, the weather: done in [QuickExtras], outside [QuickPath]. */
    data class Extra(val what: QuickExtra) : QuickIntent

    /** A countdown of [seconds]. */
    data class Timer(val seconds: Int) : QuickIntent

    /** The new messages of [app]: all, whatsapp, telegram, mail or sms (read_messages' filter). */
    data class ReadMessages(val app: String = "all") : QuickIntent

    /** Call [who]: a contact's name as said («маме»), or a number when [number]. */
    data class Call(val who: String, val number: Boolean = false) : QuickIntent

    data class Flashlight(val on: Boolean) : QuickIntent

    /** The media volume to [percent], by [delta] points, or the ringer mode [ringer] (sound, vibrate, silent). */
    data class Volume(val percent: Int? = null, val delta: Int? = null, val ringer: String? = null) : QuickIntent

    data object Time : QuickIntent

    data object Date : QuickIntent

    /** K45: [text] to the user's own Saved Messages («Избранное») in [app] (only "telegram" for now). */
    data class SendSelf(val text: String, val app: String = "telegram") : QuickIntent

    /**
     * GOLOS K56: «какая версия андроида», «сведения о телефоне», «модель телефона»: told at once from the system (Android
     * and its SDK, the maker and the model, the maker's skin), no tool and no model.
     */
    data object AboutPhone : QuickIntent

    /**
     * GOLOS K56: a page of the Settings app, opened by its own action («открой вай-фай», «зайди в настройки батареи»,
     * «открой сведения о телефоне»). Only opened: nothing is switched on or off here (that stays with the model and the
     * confirmation cards, as before). GOLOS K93 [toggle]: the user asked to switch or change it («включи вайфай», «сделай
     * экран ярче»): the page is opened all the same, and the answer says that the change itself is theirs.
     */
    data class SettingsPage(val page: QuickSettings, val toggle: Boolean = false) : QuickIntent

    /**
     * GOLOS K84 (D1, from the phone 09.12): «сколько свободной памяти», «сколько заряда», «сколько оперативки»: told at once
     * from the system ([DeviceLevels]), no screen, no model. Before, «открой настройки и найди сколько свободной памяти»
     * took the computer's model 24 steps (~90 s) of scrolling Settings and found nothing. [viaSettings]: the user asked for
     * it inside Settings («открой настройки и найди …»): the answer says Settings were not needed.
     */
    data class PhoneStatus(val fact: StatusFact, val viaSettings: Boolean = false) : QuickIntent

    /** GOLOS K93: the date [days] from today («какое завтра число»). */
    data class DateIn(val days: Int) : QuickIntent

    /** GOLOS K93: «что ты умеешь», «помощь», «кто ты» ([who]), «ты меня слышишь» ([hear]): a short answer with examples. */
    data class Help(val who: Boolean = false, val hear: Boolean = false) : QuickIntent

    /** GOLOS K93: «стоп», «замолчи», «тихо» outside a conversation: nothing is started, and the speech is already silenced. */
    data object Stop : QuickIntent

    /**
     * GOLOS K93: a media button for the player that is on: play, pause, next or previous. [bare]: a lone «дальше» or
     * «продолжай», which means the music only right after a pause made here ([MediaMemory]).
     */
    data class Media(val action: String, val bare: Boolean = false) : QuickIntent

    /** GOLOS K93: «какой будильник стоит»: the next alarm, told. */
    data object NextAlarm : QuickIntent

    /** GOLOS K93: «кто мне звонил», «пропущенные звонки» ([missed]): the last calls, told. */
    data class RecentCalls(val missed: Boolean = false) : QuickIntent

    /** GOLOS K93: «перезвони» (the last call that came in), «набери последний номер» ([dialled]): the CALL card asks as ever. */
    data class Redial(val dialled: Boolean = false) : QuickIntent

    /** GOLOS K93: «есть интернет» ([network]) or «какая громкость»: told from the phone's state. */
    data class PhoneState(val network: Boolean) : QuickIntent

    /** GOLOS K93: probably [phrase] (the exact rules' words), but not surely: asked «да / нет» first (K71's question). */
    data class Maybe(val phrase: String) : QuickIntent

    /**
     * GOLOS K93: «напомни через десять минут выключить плиту», «напомни завтра в девять принять таблетку»: [text] as said, at
     * [at] (its own reminder tool, a notification of the app; the time is said back in full).
     */
    data class Remind(
        val at: Alarm,
        val text: String,
        val day: java.time.DayOfWeek? = null,
        /** K100: said without «утра» or «дня» («в четыре»): the runner takes the nearest sensible one ([NearHour]) and says it. */
        val bare: Boolean = false,
        /** K100: days from today when the day was named: 0 «сегодня», 1 «завтра», 2 «послезавтра». */
        val inDays: Int? = null,
    ) : QuickIntent

    /**
     * GOLOS K93: «напиши дочке, что я дома», «скинь смс папе забери меня»: [text] to the contact [who], in [app] (whatsapp,
     * telegram, sms) or the messenger the phone has. The send always asks on its card, with the name and the text.
     */
    data class Message(val who: String, val text: String, val app: String? = null) : QuickIntent

    /** GOLOS K93: «ответь ок», «ответь ей, что всё хорошо»: to the newest message in the notifications, on its SEND card. */
    data class ReplyLast(val text: String) : QuickIntent

    /** GOLOS K93: «возьми трубку» ([answer]) or «положи трубку», «сбрось звонок». */
    data class PhoneCall(val answer: Boolean) : QuickIntent

    /** GOLOS K93: «проложи маршрут до вокзала»: directions to [to] in the map app. */
    data class Route(val to: String, /** K103 */ val walk: Boolean = false, /** «на автобусе»: chosen on the map. */ val transit: Boolean = false) : QuickIntent

    /** GOLOS K93: «убери все уведомления»: the DELETE card asks first. */
    data object ClearNotices : QuickIntent

    /** GOLOS K93: a correction inside a note or a search («хлеб, нет, молоко»): asked to say it whole again, nothing done. */
    data object SayAgain : QuickIntent

    companion object {
        /** The request in [message], or null: leave it to the model. */
        fun parse(message: String): QuickIntent? = QuickParser.parse(message)

        /** GOLOS K54: «открой <приложение> и <остаток>» in [message] ([QuickCompound]), or null. */
        fun compound(message: String): QuickCompound? = QuickParser.compound(message)
    }
}

/** GOLOS K93: the music paused here a short while ago: only then a lone «дальше» means the player. Memory only. */
object MediaMemory {
    @Volatile private var pausedAt = 0L

    /** The clock (tests set their own). */
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    fun paused(on: Boolean) {
        pausedAt = if (on) clock() else 0L
    }

    val justPaused: Boolean get() = pausedAt != 0L && clock() - pausedAt <= TTL_MS

    const val TTL_MS = 10 * 60_000L
}

/**
 * GOLOS K54 (D8): a request that starts by opening an app and goes on with more: «Открой настройки и найди сведения о
 * телефоне», «запусти телеграм, потом найди чат с Мамой», «в настройках найди версию Android». [QuickPath] opens [app]
 * itself, as the quick «открой настройки» does, and the model gets [rest] (and the user's whole message) with the app
 * already on the screen. Not a [QuickIntent]: the code does only the first part, the model does the rest. A send, a
 * payment or a deletion anywhere in it, a negation or a correction, an app that is not installed: all of it goes to the
 * model as before.
 */
data class QuickCompound(val app: QuickIntent.OpenApp, val rest: String)

/**
 * GOLOS K56: the Settings pages a quick command opens, each by its actions in order (the first that opens wins: a skin may
 * lack one). Bare android.settings.* actions open a page and carry nothing (UriRisk asks nothing for them); the battery
 * page has no public android.settings action, so its intent: form comes first.
 */
enum class QuickSettings(val actions: List<String>) {
    WIFI(listOf("android.settings.WIFI_SETTINGS")),
    BLUETOOTH(listOf("android.settings.BLUETOOTH_SETTINGS")),
    BATTERY(listOf("intent:#Intent;action=android.intent.action.POWER_USAGE_SUMMARY;end", "android.settings.BATTERY_SAVER_SETTINGS")),
    DISPLAY(listOf("android.settings.DISPLAY_SETTINGS")),
    SOUND(listOf("android.settings.SOUND_SETTINGS")),
    NOTIFICATIONS(listOf("android.settings.NOTIFICATION_SETTINGS", "android.settings.ALL_APPS_NOTIFICATION_SETTINGS", "android.settings.APPLICATION_SETTINGS")),
    APPS(listOf("android.settings.APPLICATION_SETTINGS", "android.settings.MANAGE_APPLICATIONS_SETTINGS")),
    STORAGE(listOf("android.settings.INTERNAL_STORAGE_SETTINGS", "android.settings.MEMORY_CARD_SETTINGS")),
    LOCATION(listOf("android.settings.LOCATION_SOURCE_SETTINGS")),
    DEVICE_INFO(listOf("android.settings.DEVICE_INFO_SETTINGS")),

    /** GOLOS K93. */
    AIRPLANE(listOf("android.settings.AIRPLANE_MODE_SETTINGS", "android.settings.WIRELESS_SETTINGS")),

    /** GOLOS K103. */
    ACCESSIBILITY(listOf("android.settings.ACCESSIBILITY_SETTINGS")),
    MOBILE_DATA(listOf("android.settings.DATA_USAGE_SETTINGS", "android.settings.WIRELESS_SETTINGS")),
    ;

    /** The page's name for the user. */
    val title: String get() = when (this) {
        WIFI -> "Wi-Fi"
        BLUETOOTH -> "Bluetooth"
        BATTERY -> tr("Battery", "배터리")
        DISPLAY -> tr("Display", "디스플레이")
        SOUND -> tr("Sound", "소리")
        NOTIFICATIONS -> tr("Notifications", "알림")
        APPS -> tr("Apps", "앱")
        STORAGE -> tr("Storage", "저장공간")
        LOCATION -> tr("Location", "위치")
        DEVICE_INFO -> tr("About phone", "휴대전화 정보")
        AIRPLANE -> tr("Airplane mode", "비행기 모드")
        ACCESSIBILITY -> tr("Accessibility", "접근성")
        MOBILE_DATA -> tr("Mobile data", "모바일 데이터")
    }
}

/** GOLOS K84: what [QuickIntent.PhoneStatus] tells. */
enum class StatusFact { STORAGE, BATTERY, RAM }

/**
 * GOLOS K84: the phone's levels as the system reports them (the runner reads them: StorageStatsManager / StatFs,
 * BatteryManager, ActivityManager.MemoryInfo; tests pass fixed ones). Null: not read. Nothing leaves the phone.
 */
data class DeviceLevels(
    val storageFreeBytes: Long? = null,
    /** The storage's size as the phone advertises it (StorageStatsManager rounds it to the retail size, e.g. 256 GB). */
    val storageTotalBytes: Long? = null,
    val batteryPercent: Int? = null,
    val charging: Boolean? = null,
    val ramAvailableBytes: Long? = null,
    val ramTotalBytes: Long? = null,
)

/** GOLOS K56: what the quick «какая версия андроида» says ([QuickIntent.AboutPhone]). */
internal object QuickFacts {
    /**
     * K84: [fact] of [levels] in one line for the user, in human units: «Свободно 41 ГБ из 256 ГБ.», «Заряд 78%,
     * заряжается.», «Оперативная память: свободно 3,2 ГБ из 8 ГБ.»; with [viaSettings] a note that Settings were not
     * opened. Null when the system did not give that fact.
     */
    fun statusText(fact: StatusFact, levels: DeviceLevels, viaSettings: Boolean = false): String? {
        val main = when (fact) {
            StatusFact.STORAGE -> {
                val free = levels.storageFreeBytes?.takeIf { it >= 0 } ?: return null
                val f = gb(free, DECIMAL_GB)
                val total = levels.storageTotalBytes?.takeIf { it > 0 && it >= free }
                if (total != null) {
                    val t = gb(total, DECIMAL_GB)
                    tr("Free: $f GB of $t GB.", "남은 공간: $t GB 중 $f GB.")
                } else {
                    tr("Free: $f GB.", "남은 공간: $f GB.")
                }
            }
            StatusFact.BATTERY -> {
                val p = levels.batteryPercent?.takeIf { it in 0..100 } ?: return null
                when (levels.charging) {
                    true -> tr("Battery: $p%, charging.", "배터리: $p%, 충전 중.")
                    false -> tr("Battery: $p%, not charging.", "배터리: $p%, 충전 중 아님.")
                    null -> tr("Battery: $p%.", "배터리: $p%.")
                }
            }
            StatusFact.RAM -> {
                val free = levels.ramAvailableBytes?.takeIf { it >= 0 } ?: return null
                val f = gb(free, BINARY_GB)
                val total = levels.ramTotalBytes?.takeIf { it > 0 && it >= free }
                if (total != null) {
                    // The memory a phone is sold with: the kernel keeps some for itself, so 7.6 is an 8 GB phone.
                    val t = kotlin.math.ceil(total / BINARY_GB).toLong().toString()
                    tr("RAM: $f GB free of $t GB.", "RAM: $t GB 중 $f GB 사용 가능.")
                } else {
                    tr("RAM: $f GB free.", "RAM: $f GB 사용 가능.")
                }
            }
        }
        if (!viaSettings) return main
        return main + " " + tr("I did not open Settings: this is known without them.", "설정은 열지 않았어요: 설정 없이도 알 수 있어요.")
    }

    private const val DECIMAL_GB = 1e9
    private const val BINARY_GB = 1073741824.0

    /**
     * [bytes] in gigabytes as people say them: whole from 10 up («41»), one decimal below («3,2» in Russian, «3.2»
     * otherwise), never «0» for something there («0,1»).
     */
    fun gb(bytes: Long, unit: Double): String {
        val v = bytes / unit
        if (v >= 10) return kotlin.math.round(v).toLong().toString()
        val tenths = kotlin.math.round(v * 10).toLong().let { if (it == 0L && bytes > 0) 1L else it }
        val s = if (tenths % 10 == 0L) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
        return if (com.phoneuse.i18n.Lang.current == com.phoneuse.i18n.AppLanguage.RUSSIAN) s.replace('.', ',') else s
    }

    /**
     * The phone in one line: «Этот телефон: realme RMX3851, Android 16 (SDK 36), ColorOS 16.0.» (the maker is not
     * repeated when the model's name already starts with it; no skin, no comma).
     */
    fun aboutText(p: PhoneInfo): String {
        val maker = p.manufacturer.trim()
        val model = p.model.trim()
        val device = (if (maker.isEmpty() || model.startsWith(maker, ignoreCase = true)) model else "$maker $model").trim().ifEmpty { maker }
        val skin = p.skin?.trim()?.takeIf { it.isNotEmpty() }?.let { ", $it" }.orEmpty()
        return tr("This phone: $device, Android ${p.android} (SDK ${p.sdk})$skin.", "이 휴대폰: $device, Android ${p.android} (SDK ${p.sdk})$skin.")
    }
}

/** The rules of [QuickIntent.parse]; internal for the tests of each part. */
internal object QuickParser {
    /** Letters and digits: the edges of a word (Java's \b is ASCII-only from JDK 19, so lookarounds instead). */
    private const val L = "а-яёa-z0-9"
    private const val B = "(?<![$L])"
    private const val E = "(?![$L])"

    private fun re(p: String) = Regex(p)

    fun parse(message: String): QuickIntent? {
        // K93: the address and the fillers before the request; the end is cleaned only where no text can stand there.
        val raw = Spoken.lead(message)
        if (raw.isEmpty() || raw.length > MAX_SELF_CHARS) return null
        // K97: «Лена, ну ответь на звонок»: said to somebody else in the room.
        if (Spoken.toOther(raw) || Spoken.toOther(message)) return null
        // A correction mid-phrase («в семь… а, нет, в восемь»): the model decides which part counts.
        if ('…' in raw || "..." in raw) return null
        // K45: a note to oneself is a send with a fixed recipient; read before the sends the rules leave to the model.
        self(raw)?.let { return it }
        // K56: «открой настройки и найди версию андроида», «открой телеграм и напиши привет в избранное»: the rest of
        // the compound request is a quick command of its own; read before K54's compound path and the sends below.
        chain(raw)?.let { return it }
        if (raw.length > MAX_CHARS) return null
        if (corrected(raw) || replyBack(raw)) return QuickIntent.SayAgain
        remind(raw)?.let { return it }
        message(raw)?.let { return it }
        val t = verbFirst(glued(strip(norm(Spoken.core(raw)))))
        if (t.isEmpty()) return null
        // «стоп» is a correction's word too: alone it only stops, before any model.
        stop(t)?.let { return it }
        // K97: «дорогая, положи телефон» is as likely said to somebody at home.
        handset(t)?.let { return if (Spoken.dear(message)) null else it }
        replyLast(raw)?.let { return it }
        clearNotices(t)?.let { return it }
        // K100: «прочитай мои заметки»: the notes app; what is in it is read from the screen.
        if (MY_NOTES.matches(t)) return QuickIntent.OpenApp("заметки")
        // K100: «не так быстро говори», «отмени будильник»: with a word the rules below refuse, but a whole known phrase.
        ExtraWords.parse(t, raw)?.let { return if (Spoken.dear(message) && it is QuickExtra.CancelAlarm) null else QuickIntent.Extra(it) }
        // «заряжается или нет»: a question's end, not a refusal.
        status(t.replace(OR_NOT, ""))?.let { return it }
        if (CORRECTION.containsMatchIn(t) || NEGATION.containsMatchIn(t) || FORBIDDEN.containsMatchIn(t)) return null
        if (MULTI.containsMatchIn(t)) return null
        return help(t) ?: route(t) ?: time(t) ?: date(t) ?: about(t) ?: state(t) ?: settingsPage(t) ?: flashlight(t) ?: volume(t) ?: media(t) ?: nextAlarm(t) ?:
            timer(t) ?: alarm(t) ?: repeating(t) ?: onDays(t) ?: read(t) ?: calls(t) ?: call(t) ?: open(t) ?: maybe(t)
    }

    private val MY_NOTES = re("^(?:прочитай|прочти|покажи|почитай|зачитай)\\s+(?:мне\\s+)?(?:мои\\s+|все\\s+|последние\\s+)?заметки$")
    private val OR_NOT = re("\\s+или\\s+нет$")

    /** «включи-ка», «скажи-ка»: the particle is a filler. */
    private val KA = re("(?<=[а-я]{3})-ка$E")

    /** «откройватсап»: the recogniser glued the verb to a name the lists know. */
    private fun glued(t: String): String {
        val m = re("^(открой|запусти)([а-я]{4,})$").matchEntire(t) ?: return t
        return if (AppNames.listed(m.groupValues[2])) "${m.groupValues[1]} ${m.groupValues[2]}" else t
    }

    /** «настройки открой», «фонарик включи»: the verb said last, put first (three words before it at most). */
    private fun verbFirst(t: String): String {
        val m = re("^((?:[а-яa-z0-9-]+\\s+){1,3})(открой|откройте|запусти|включи|выключи)$").matchEntire(t) ?: return t
        val head = m.groupValues[1].trim()
        return if (re("^(?:не|и|а|нет|потом)$E").containsMatchIn(head)) t else "${m.groupValues[2]} $head"
    }

    /**
     * K93: a change of mind inside a search («найди в ютубе кошек, нет, собак»): typed or searched as said it would be
     * wrong, so it is asked again. A note to oneself: [self]. Anything else with a correction is the model's, as before.
     */
    fun corrected(raw: String): Boolean {
        val t = raw.lowercase().replace('ё', 'е')
        return SELF_CHANGE.containsMatchIn(t) && re("^(?:найди|поищи|ищи|загугли|погугли|включи|поставь)$E.*$B(?:в|на)\\s+(?:ютуб|гугл|интернет|youtube|google)|^(?:загугли|погугли)$E").containsMatchIn(t)
    }

    /** «…, нет, …», «… ой нет …», «…, вернее …»: the speaker takes a word back. */
    private val SELF_CHANGE = re("(?:,\\s*|\\s)ой\\s*,?\\s*нет$E|,\\s*(?:нет|ой)\\s*,|[,\\s](?:вернее|точнее|то\\s+есть)\\s+\\S")

    /** Lower case, ё as е, quotes and end marks gone, "7.30" as "7:30", one space between words, commas kept apart. */
    fun norm(s: String): String = s.lowercase().replace('ё', 'е')
        .replace(Regex("[«»\"“”„!?¿¡()]"), " ")
        .replace(Regex("(?<=\\d)[.](?=\\d\\d)"), ":")
        .replace(Regex("[.;]+(?=\\s|$)"), " ")
        .replace(",", " , ")
        .replace(Regex("\\s+"), " ").trim()

    /** Fillers at the start and the end: «слушай», «ну», «пожалуйста», «можешь», «please», a comma. */
    fun strip(s: String): String {
        var t = s.replace(KA, "").replace(POLITE, " ").replace(Regex("(?:\\s*,\\s*)+"), " , ").replace(Regex("\\s+"), " ").trim()
        while (true) {
            val next = t.replace(LEAD, "").replace(TAIL, "").trim().trim(',').trim()
            if (next == t) return t
            t = next
        }
    }

    private val LEAD = re(
        "^(?:слушай|послушай|скажи|подскажи|ну|окей|ок|эй|голос|(?:люцирион|лусирион|lucirion)(?:\\s+(?:войс|voice))?|алло|пожалуйста|будь\\s+добр[аы]?|будь\\s+любез[ен][а]?|" +
            "расскажи|можешь|можно|ты\\s+можешь|давай|please|hey|ok|okay|can\\s+you|could\\s+you|would\\s+you)(?:\\s+|\\s*,\\s*)",
    )
    private val POLITE = re("$B(?:пожалуйста|плиз|please)$E")
    private val TAIL = re("(?:\\s*,)?\\s+(?:пожалуйста|плиз|спасибо|подскажи|скажи|please|thanks|thank\\s+you)$")

    /** A change of mind mid-phrase: the model sorts it out. */
    private val CORRECTION = re("$B(?:нет|ой|лучше|вернее|точнее|то\\s+есть|отмена|подожди|погоди|стоп|no\\s+wait|actually|instead|sorry)$E")

    /** «не ставь», «не надо», «don't»: never done by rule. */
    private val NEGATION = re("$B(?:не|нельзя|никогда|никому|don't|dont|do\\s+not|never|not|no)$E")

    /**
     * Sends, payments, deletions, cancelling: only the model and its cards (the owner's rule for K43). K45's note to oneself
     * ([self]) is read before this, and its send still asks on the send button's card.
     */
    private val FORBIDDEN = re(
        "$B(?:напиш[а-я]*|написать|отправ[а-я]*|пошли|послать|перешли[а-я]*|переслать|ответь[а-я]*|ответить|черкни|" +
            "передай|сообщи|оплат[а-я]*|заплати|переведи|перевести|купи|закажи|удали[а-я]*|удалить|сотри|стереть|очисти|" +
            "убери|отмени[а-я]*|сбрось|send|text|reply|pay|transfer|buy|order|delete|remove|erase|cancel|clear|forward)$E",
    )

    /** A second action after «и», «а», «потом», a comma: «открой телеграм и прочитай…». */
    private val MULTI = re(
        "(?:$B(?:потом|затем|then|после\\s+этого|а\\s+также)$E)|" +
            "(?:(?:$B(?:и|а|and)$E|,)\\s*(?:[а-яa-z]+\\s+){0,2}?(?:открой|запусти|поставь|разбуди|позвони|набери|прочитай|прочти|" +
            "включи|выключи|засеки|скажи|найди|сделай|зайди|перейди|покажи|посчитай|запиши|создай|добавь|сохрани|глянь|" +
            "посмотри|проверь|open|call|set|read|turn|tell|find|show|check)$E)",
    )

    // ---- the time and the date ------------------------------------------------------------------------------------

    private const val WEEKDAY = "(?:понедельник|вторник|среда|четверг|пятница|суббота|воскресенье)"
    private val DATE_IN = re(
        "^(?:а\\s+)?(?:какое|какой|какая)\\s+(?:(?:будет\\s+)?(завтра|послезавтра|вчера)(?:\\s+будет)?\\s+(?:число|день(?:\\s+недели)?|дата)|" +
            "(?:число|день(?:\\s+недели)?|дата)\\s+(?:будет\\s+|было\\s+|был\\s+)?(завтра|послезавтра|вчера))$",
    )

    private val TIME = re(
        "^(?:а\\s+)?(?:который\\s+(?:сейчас\\s+)?час|сколько\\s+(?:сейчас\\s+)?(?:времени|время)|какое\\s+(?:сейчас\\s+)?время|" +
            "ск[оа]ль?к[оа]\\s+(?:сейчас\\s+)?врем(?:ени|я)|время\\s+сколько(?:\\s+сейчас)?|время|what\\s+time\\s+is\\s+it|what(?:'s|\\s+is)\\s+the\\s+time|the\\s+time)(?:\\s+сейчас|\\s+now)?$",
    )
    private val DATE = re(
        "^(?:а\\s+)?(?:какой\\s+(?:сейчас\\s+)?(?:месяц|год)(?:\\s+сейчас)?|" +
            "сегодня\\s+$WEEKDAY(?:\\s+или\\s+$WEEKDAY)?|сегодня\\s+как(?:ой\\s+день(?:\\s+недели)?|ая\\s+дата)|день\\s+недели(?:\\s+сегодня)?|какое\\s+(?:сегодня\\s+|сейчас\\s+)?число|сегодня\\s+какое\\s+число|какая\\s+(?:сегодня\\s+)?дата|" +
            "какой\\s+(?:сегодня\\s+|сейчас\\s+)?день(?:\\s+недели)?|какое\\s+сегодня\\s+число\\s+и\\s+день|" +
            "what(?:'s|\\s+is)\\s+(?:the\\s+|today's\\s+)?date|what\\s+day\\s+is\\s+(?:it|today))(?:\\s+сегодня|\\s+today)?$",
    )

    fun time(t: String): QuickIntent? = if (TIME.matches(t) || timeWords(t)) QuickIntent.Time else null

    /** «сколько сейчас на часах», «время сколько»: only words of this question, in any order. */
    private fun timeWords(t: String): Boolean {
        val w = t.split(' ').filter { it.isNotEmpty() && it != "," }
        return w.size <= 7 && w.any { it in ASK_TIME } && w.any { it == "время" || it == "времени" || it == "часах" || it == "час" } && w.all { it in ASK_TIME || it in TIME_FILL }
    }

    private val ASK_TIME = setOf("сколько", "который", "какое")
    private val TIME_FILL = setOf("уже", "теперь", "это", "же", "время", "времени", "час", "часах", "на", "сейчас", "там", "у", "нас", "меня", "тебя", "точное", "точно", "мне", "скажи", "подскажи")

    fun date(t: String): QuickIntent? {
        DATE_IN.matchEntire(t)?.let { m ->
            return QuickIntent.DateIn(when (m.groupValues[1].ifEmpty { m.groupValues[2] }) { "завтра" -> 1; "послезавтра" -> 2; else -> -1 })
        }
        return if (DATE.matches(t) || dateWords(t)) QuickIntent.Date else null
    }

    /** K97: «число нынче какое», «а день недели сегодня какой»: only the words of this question, in any order. */
    private fun dateWords(t: String): Boolean {
        val w = t.split(' ').filter { it.isNotEmpty() && it != "," }
        return w.size in 2..7 && w.count { it in DATE_ASK } == 1 && w.count { it in DATE_WHAT } == 1 && w.all { it in DATE_ASK || it in DATE_WHAT || it in DATE_FILL }
    }

    private val DATE_ASK = setOf("какое", "какой", "какая")
    private val DATE_WHAT = setOf("число", "день", "дата")
    private val DATE_FILL = setOf("недели", "сегодня", "сейчас", "нынче", "у", "нас", "там", "а", "это", "уже", "же")

    // ---- K93: stop, help, the player, the phone's state ----------------------------------------------------------------

    private val STOP = re(
        "^(?:(?:все|ну)\\s+)?(?:стоп|хватит|замолчи|замолкни|заткнись|помолчи|молчи|тихо|остановись|прекрати|перестань|стой|отстань)" +
            "(?:\\s+(?:говорить|читать|болтать|все|уже|сейчас|стоп|хватит|замолчи|помолчи|тихо|остановись|прекрати|перестань))*$|^(?:stop|be\\s+quiet|shut\\s+up|quiet)$",
    )

    fun stop(t: String): QuickIntent? = if (STOP.matches(t.replace(" , ", " "))) QuickIntent.Stop else null

    private val HELP = re(
        "^(?:что|чего)\\s+(?:еще\\s+)?(?:ты\\s+)?(?:умеешь|можешь)(?:\\s+(?:делать|сделать))?$|^(?:помощь|помоги|помоги\\s+мне|мне\\s+нужна\\s+помощь|что\\s+(?:мне\\s+)?(?:можно\\s+)?(?:тебе\\s+)?(?:говорить|сказать)|справка|help|инструкция|подсказка)$|" +
            "^как\\s+(?:с\\s+)?(?:тобой|тебя|этим|приложением)\\s+(?:пользоваться|управлять|использовать|работать)$|" +
            "^(?:какие\\s+(?:у\\s+тебя\\s+)?(?:есть\\s+)?(?:команды|возможности)(?:\\s+(?:есть|ты\\s+(?:знаешь|понимаешь)))?|список\\s+команд|команды)$|" +
            "^(?:что|чего)\\s+(?:(?:тебе|тебя)\\s+)?можно\\s+(?:(?:тебе|тебя)\\s+)?(?:сказать|спросить|попросить|говорить)$|^что\\s+(?:мне\\s+)?(?:тебе\\s+)?говорить$|" +
            "^(?:about\\s+)?(?:твои\\s+возможности|о\\s+себе|на\\s+что\\s+ты\\s+способ(?:ен|на))$|^what\\s+can\\s+you\\s+do$",
    )
    private val WHO = re("^(?:(?:ты\\s+кто|кто\\s+ты)(?:\\s+(?:такой|такая|такое))?|как\\s+(?:тебя\\s+зовут|твое\\s+имя)|who\\s+are\\s+you)$")
    private val HEAR = re("^(?:ты\\s+)?(?:меня\\s+)?(?:слышишь|слышно)(?:\\s+меня)?$|^(?:ты\\s+)?(?:здесь|тут|на\\s+связи|работаешь)$")

    fun help(t: String): QuickIntent? = when {
        HELP.matches(t) -> QuickIntent.Help()
        WHO.matches(t) -> QuickIntent.Help(who = true)
        HEAR.matches(t) -> QuickIntent.Help(hear = true)
        else -> null
    }

    private const val TRACK = "(?:музык[а-я]*|песн[а-я]*|трек[а-я]*|композици[а-я]*|видео|ролик[а-я]*|плеер|радио|аудиокниг[а-я]*|книг[ау]|подкаст[а-я]*|мелоди[юя]|the\\s+music|music|song)"
    private val PAUSE = re("^(?:(?:поставь\\s+|нажми\\s+)?(?:$TRACK\\s+)?(?:на\\s+)?пауз[ау]|(?:останови|приостанови|выключи|отключи|прекрати|заглуши|stop|pause)\\s+(?:эту\\s+|это\\s+)?$TRACK|pause)$")
    private val PLAY_ON = re(
        "^(?:(?:продолжи|продолжай|возобнови)\\s+(?:(?:играть|слушать|проигрывать|воспроизведение)\\s*)?(?:$TRACK)?|сними\\s+с\\s+паузы|убери\\s+паузу|" +
            "(?:включи|играй)\\s+(?:$TRACK\\s+)?дальше|resume)$",
    )
    private val NEXT_TRACK = re("^(?:переключи|пролистни|смени|листни)\\s+(?:эту\\s+|это\\s+)?$TRACK(?:\\s+(?:дальше|вперед))?$|^(?:(?:включи|давай|поставь)\\s+)?(?:следующ[а-я]*|другую|другое)\\s+$TRACK$|^(?:(?:включи|давай|поставь)\\s+)?$TRACK\\s+следующ[а-я]*$|^next\\s+(?:song|track)$")
    private val PREV_TRACK = re("^(?:(?:включи|давай|поставь|верни)\\s+)?(?:предыдущ[а-я]*|прошл[а-я]*)\\s+$TRACK$|^(?:переключи|пролистни|верни|листни)\\s+$TRACK\\s+назад$|^previous\\s+(?:song|track)$")

    fun media(t: String): QuickIntent? = when {
        PAUSE.matches(t) -> QuickIntent.Media("pause")
        t == "дальше" || t == "продолжай" || t == "продолжи" -> QuickIntent.Media("play", bare = true)
        PLAY_ON.matches(t) -> QuickIntent.Media("play")
        NEXT_TRACK.matches(t) -> QuickIntent.Media("next")
        PREV_TRACK.matches(t) -> QuickIntent.Media("previous")
        else -> null
    }

    private val NET = re("^(?:(?:есть|работает|подключен|включен|пропал)(?:\\s+ли)?\\s+(?:у\\s+(?:меня|нас)\\s+|тут\\s+|сейчас\\s+)*(?:интернет|сеть|связь|вай-?фай)(?:\\s+(?:тут|сейчас|или\\s+нет|у\\s+меня))?|(?:интернет|сеть)\\s+(?:есть|работает|подключен[а]?|пропал[а]?)|у\\s+меня\\s+есть\\s+интернет)$")
    private val LOUD = re("^(?:какая|какой|сколько)\\s+(?:у\\s+меня\\s+)?(?:сейчас\\s+)?(?:громкость|уровень\\s+громкости)(?:\\s+(?:сейчас|стоит))?$")

    fun state(t: String): QuickIntent? = when {
        NET.matches(t) -> QuickIntent.PhoneState(network = true)
        LOUD.matches(t) -> QuickIntent.PhoneState(network = false)
        else -> null
    }

    private val WHICH_ALARM = re(
        "^(?:на\\s+(?:сколько|какое\\s+время|который\\s+час)|во\\s+сколько|какой|какие|когда)\\s+(?:у\\s+меня\\s+)?(?:сейчас\\s+|завтра\\s+|есть\\s+)?" +
            "(?:стоит\\s+|стоят\\s+|заведен\\s+|поставлен\\s+|установлен\\s+|прозвенит\\s+|зазвонит\\s+|включен\\s+)?(?:ближайший\\s+|следующий\\s+)?будильник[а-я]*" +
            "(?:\\s+(?:стоит|стоят|заведен|заведены|поставлен|установлен|прозвенит|зазвонит|включен|включены|завтра|у\\s+меня))*$|" +
            "^(?:ближайший|следующий|мой|мои)\\s+будильник[а-я]*$|^во\\s+сколько\\s+(?:мне\\s+)?(?:завтра\\s+)?(?:вставать|просыпаться)(?:\\s+завтра)?$",
    )

    fun nextAlarm(t: String): QuickIntent? = if (WHICH_ALARM.matches(t)) QuickIntent.NextAlarm else null

    private val WHO_CALLED = re("^(?:кто\\s+(?:мне\\s+)?(?:сегодня\\s+|сейчас\\s+|последний\\s+)?звонил[аи]?(?:\\s+(?:мне|сегодня))*|кто-нибудь\\s+звонил|мне\\s+(?:кто-нибудь\\s+)?звонили|(?:последние|мои)\\s+звонки)$")
    private val MISSED = re("^(?:(?:какие|есть|покажи|прочитай)\\s+(?:ли\\s+)?(?:у\\s+меня\\s+)?)?(?:пропущенные|пропущенный)(?:\\s+(?:звонки|вызовы|звонок|вызов))?(?:\\s+есть)?$")
    private val REDIAL = re("^(?:перезвони|перезвонить|(?:перезвони|позвони|набери)\\s+(?:тому\\s+)?(?:последнему\\s+)?(?:последнему|кто\\s+(?:мне\\s+)?(?:последний\\s+|только\\s+что\\s+|сейчас\\s+)?звонил)|набери\\s+того\\s+кто\\s+звонил)$")
    private val REDIAL_OUT = re("^(?:(?:набери|позвони\\s+(?:по|на)|повтори)\\s+последн(?:ий|ему)\\s+(?:набранн[а-я]*\\s+)?(?:номер[у]?|звонок|вызов))$")

    fun calls(t: String): QuickIntent? = when {
        WHO_CALLED.matches(t) -> QuickIntent.RecentCalls()
        MISSED.matches(t) -> QuickIntent.RecentCalls(missed = true)
        REDIAL.matches(t) -> QuickIntent.Redial()
        REDIAL_OUT.matches(t) -> QuickIntent.Redial(dialled = true)
        else -> null
    }

    /** «напомни», «не забудь мне напомнить», «через час скажи мне»: the verb, wherever it stands near the start. */
    private val REMIND_VERB = re("$B(?:напомни(?:те)?|напомнить|предупреди|скажи|сообщи|дай\\s+знать)$E(?!\\s+(?:ей|ему|им|в\\s+ответ)$E)(?:\\s+мне$E)?") // K98: «скажи ей в ответ» is a reply
    private val BEFORE_REMIND = re("^(?:(?:не\\s+забудь|ты|мне|пожалуйста|надо|нужно|можешь)\\s*)*$")
    private const val WEEKDAYS = "понедельник|вторник|сред[уы]|четверг|пятниц[уы]|суббот[уы]|воскресенье"
    private val DAY = re("^(?:послезавтра|завтра|сегодня|$WEEKDAYS)$")
    private val TIME_WORD = re(
        "^(?:послезавтра|завтра|сегодня|$WEEKDAYS|утром|вечером|днем|ночью|утра|вечера|дня|ночи|через|в|во|на|к|без|с|половин[а-я]*|четверт[а-я]*|пол(?:$ORD|день|ночь|дня|ночи|тор[аы]|часа|часика|минуты)?|час(?:а|ов|ик)?|минут[а-я]*|мин|секунд[а-я]*|" +
            "$ORD|\\d{1,2}(?::\\d{2})?)$",
    )

    /** K100: whether [w] is a word of a time («семь», «на», «утра», «полвосьмого»). */
    internal fun timely(w: String): Boolean = TIME_WORD.matches(numbers(w.lowercase().replace('ё', 'е').trim(',')))
    private val HANGING = setOf("в", "во", "на", "к", "с", "без")

    /** Another day or time inside the text («через неделю», «каждый день»): which one is meant is not sure. */
    private val OTHER_TIME = re("^(?:и|или)$E|$B(?:вчера|кажд[а-я]*|недел[а-я]*|месяц[а-я]*|дн(?:я|ей)|числа|попозже|позже|потом)$E")

    /**
     * K93: the one time in the phrase, wherever it is said («напомни в девять …», «… через полчаса», «в пятницу … в десять
     * утра», «через час напомни …»), and the other words as the text. Null unless there is exactly one time (a day may stand
     * apart from it) and something to remind of.
     */
    fun remind(raw: String): QuickIntent? {
        val r = reminder(raw) ?: return null
        if (r.times.size != 1 || r.days.size > 1 || r.text.isEmpty()) return null
        // K103: «нет» left of a time taken back is no word of the note.
        if (SELF_CHANGE.containsMatchIn(r.text.lowercase()) || re("^(?:нет|ой|вернее|точнее|то\\s+есть|лучше|тьфу)$E|\\s(?:нет|ой|тьфу)$").containsMatchIn(r.text.lowercase())) return QuickIntent.SayAgain
        val said = (r.days + r.times).joinToString(" ")
        val weekday = re("$B(?:$WEEKDAYS)$E").find(said)?.value
        val at = clock(numbers(weekday?.let { said.replace(re("(?:в|во|на)?\\s*$it"), " ").trim() } ?: said)) ?: return null
        // «послезавтра в десять» must not be read as «завтра»: the word is looked up whole.
        val inDays = if (at.inSeconds != null) null else listOf("послезавтра" to 2, "завтра" to 1, "сегодня" to 0).firstOrNull { (w, _) -> re("$B$w$E").containsMatchIn(said) }?.second
        return QuickIntent.Remind(at, r.text, weekday?.let(::dayOfWeek), bare = at.inSeconds == null && at.hour in 0..12 && !dayPart(numbers(said)), inDays = inDays?.takeIf { it != 1 })
    }

    /** What makes «четыре» one hour of the day and not two; «04:00» is one too. */
    private val DAY_PART = re("$B(?:утр[а-я]*|вечер[а-я]*|дня|днем|ноч[а-я]*|полдень|полночь|0\\d?:\\d\\d|0\\s+час[а-я]*)$E")

    /** K100: whether [said] itself tells the half of the day. */
    internal fun dayPart(said: String): Boolean = DAY_PART.containsMatchIn(said)

    /** «напомни сделать уроки»: what to remind of, and no time at all. */
    fun remindWhen(raw: String): Boolean = reminder(raw)?.let { r -> r.times.isEmpty() && r.text.isNotEmpty() && r.order } == true

    private class Reminder(val times: List<String>, val days: List<String>, val text: String, val order: Boolean)

    private fun reminder(raw: String): Reminder? {
        val said = raw.trim().trimEnd('.', '!', '?').replace(Regex("\\s+"), " ")
        val low = said.lowercase().replace('ё', 'е')
        if (low.length != said.length) return null
        val verb = REMIND_VERB.find(low) ?: return null
        val order = verb.value.startsWith("напомни")
        val before = said.substring(0, verb.range.first).split(' ', ',').filter { it.isNotEmpty() }
        val after = said.substring(verb.range.last + 1).split(' ').filter { it.isNotEmpty() }
        // Only a time or «не забудь мне» may stand before the verb: «мама просила напомнить» is a story.
        val told = before.filterNot(::timely).joinToString(" ").lowercase().replace('ё', 'е')
        // K100: «выпить таблетку напомни мне в восемь»: what to do, then the order. Only words that begin with the doing itself.
        val doing = order && re("^[а-я]{3,}(?:ть|ться|ти|чь)$E").containsMatchIn(told) && !NEGATION.containsMatchIn(told) && told.split(' ').none(Spoken::nominative) && !Spoken.told(told.split(' '))
        if (!doing && !BEFORE_REMIND.matches(told)) return null
        // «напомни маме …» is a message to her, not a reminder.
        if (after.firstOrNull()?.let { com.phoneuse.agent.skills.KinNames.known(it) } == true) return null
        val times = ArrayList<String>()
        val days = ArrayList<String>()
        val text = ArrayList<String>()
        for (part in listOf(before, after)) {
            var i = 0
            while (i < part.size) {
                var j = i
                while (j < part.size && timely(part[j])) j++
                while (j > i && part[j - 1].lowercase() in HANGING) j--
                val run = part.subList(i, j).joinToString(" ").lowercase().replace('ё', 'е').replace(",", " ").trim()
                val known = numbers(run)
                when {
                    j == i -> { if (part === after || doing) text += part[i]; i++ }
                    known.split(' ').all { it in HANGING || DAY.matches(it) } -> { days += run; i = j }
                    // K104: «болт десять мм»: a number by itself, without «в», is no time.
                    re("^\\d{1,2}$").matches(known) -> { text += part.subList(i, j); i = j }
                    known.any(Char::isDigit) || re("через|час|минут|полдень|полночь|$ORD|пол").containsMatchIn(known) -> { times += run; i = j }
                    else -> { text += part.subList(i, j); i = j }
                }
            }
        }
        if (!order && times.none { it.startsWith("через") }) return null
        // K100: «напомни завтра … послезавтра»: two days are not one.
        if (days.distinct().size > 1) return null
        // K97: «напомни мне это как его в пять … полить цветы», «… ну чайник»: the search for the word is not the note.
        val left = SEEKING.replace(text.joinToString(" ").trim(',', ' '), "")
            .replace(Regex("^(?:(?:о\\s+том\\s*,?\\s+)?что(?:бы)?|про|насчет|насчёт|об?)\\s+", RegexOption.IGNORE_CASE), "").trim()
        if (OTHER_TIME.containsMatchIn(left.lowercase().replace('ё', 'е'))) return null
        return Reminder(times, days, left, order)
    }

    private val SEEKING = Regex("^(?:(?:(?:это\\s+)?как\\s+(?:его|ее|её|их)|это\\s+(?:самое|ну)|ну|вот|э+|э{2,}м*|эм{2,}|короче|значит)[\\s,]+)+(?=\\S)", RegexOption.IGNORE_CASE)

    private fun dayOfWeek(w: String): java.time.DayOfWeek = java.time.DayOfWeek.of(
        1 + listOf("пон", "вто", "сре", "чет", "пят", "суб", "вос").indexOf(w.take(3)),
    )

    private val GET_UP = re("^(?:мне\\s+)?(?:надо|нужно|пора\\s+будет)\\s+(?:будет\\s+)?(?:завтра\\s+)?(?:встать|проснуться|вставать|просыпаться)\\s+(.+)$")
    private val NEED_APP = re("^(?:мне\\s+)?(?:нужен|нужна|нужно|нужны)\\s+([а-яa-z]+(?:\\s+[а-яa-z]+)?)$")
    private val WEB_THING = re("^(?:найди|поищи|найти)\\s+(?:мне\\s+)?((?:(?:рецепт|информаци|расписани|значени)(?=[а-я]*\\s)|слова\\s+песни|новост|биографи|что\\s+такое|курс\\s+(?:доллара|евро|валют)|погод)[а-я]*(?:\\s+.+)?)$")

    /** «включи Аллу Пугачёву»: a singer by the first name; «ютуб мистер бист»: what to find there. */
    private val PLAY_NAME = re("^(?:включи|поставь|вруби)\\s+(?:мне\\s+)?([а-я]+)\\s+([а-я]+)$")
    private val YOUTUBE_THING = re("^(?:(?:в|на)\\s+)?(?:ютуб[а-я]{0,2}|youtube)\\s+(.+)$")

    /** K97: «хочу послушать Высоцкого»: from YouTube, asked first. */
    private val LISTEN = re("^(?:я\\s+)?(?:хочу|хочется|мне\\s+бы|хотел(?:а)?\\s+бы)\\s+(?:это\\s+)?(?:послушать|посмотреть)\\s+(.+)$")
    private val NOT_LISTENED = setOf("в", "во", "на", "как", "что", "где", "кто", "когда", "куда", "сколько", "тебя", "вас", "его", "ее", "их", "это", "музыку", "радио", "телевизор", "погоду", "врача", "себя", "нас", "меня", "и", "или", "с", "у", "фото", "фотографии", "сообщения")

    /** What the user most likely wants, but did not order: asked first ([QuickIntent.Maybe]). */
    fun maybe(t: String): QuickIntent? {
        GET_UP.matchEntire(t)?.let { m ->
            val a = clock(numbers("${m.groupValues[1]}${if ("завтра" in t) " завтра" else ""}")) ?: return null
            if (a.inSeconds != null) return null
            return QuickIntent.Maybe("поставь будильник на %d:%02d".format(a.hour, a.minute))
        }
        PLAY_NAME.matchEntire(t)?.let { m ->
            if (com.phoneuse.agent.skills.KinNames.known(m.groupValues[1])) return QuickIntent.Maybe("найди в ютубе ${m.groupValues[1]} ${m.groupValues[2]} и включи")
        }
        YOUTUBE_THING.matchEntire(t)?.let { m ->
            val what = m.groupValues[1].split(' ')
            if (!Spoken.told(what) && what.none { it == "не" || re("(?:ит|ет|ют|ят|ут|ится|ется)$").containsMatchIn(it) || IMPERATIVE.matches(it) }) return QuickIntent.Maybe("найди в ютубе ${m.groupValues[1]}")
        }
        LISTEN.matchEntire(t)?.let { m ->
            val what = m.groupValues[1].replace(re("^(?:ну|это|вот|мне)\\s+"), "").split(' ')
            if (what.size <= 4 && what.none { it in NOT_LISTENED || com.phoneuse.agent.skills.KinNames.family(it) || IMPERATIVE.matches(it) } && !Spoken.told(what)) return QuickIntent.Maybe("найди в ютубе ${what.joinToString(" ")} и включи")
        }
        NEED_APP.matchEntire(t)?.let { m -> if (m.groupValues[1] != "телефон" && AppNames.listed(m.groupValues[1])) return QuickIntent.Maybe("открой ${m.groupValues[1]}") }
        WEB_THING.matchEntire(t)?.takeIf { !re("$B(?:телефон|файл|замет|сообщени|чат|переписк|галере|контакт|календар)[а-я]*").containsMatchIn(t) }?.let { m -> return QuickIntent.Maybe("загугли ${m.groupValues[1]}") }
        return null
    }

    // ---- flashlight and volume ------------------------------------------------------------------------------------

    private const val TORCH = "(?:(?:фонарик|фанарик|фонарь)(?:\\s+(?:на\\s+телефоне|обратно))?|(?:свет|подсветку)\\s+(?:на|в)\\s+телефоне|фонарика|вспышку|flashlight|torch|the\\s+flashlight|the\\s+torch)"
    private val TORCH_ON = re("^(?:включи|включить|зажги|вруби|turn\\s+on|switch\\s+on)\\s+(?:мне\\s+)?$TORCH$|^$TORCH\\s+(?:включи|on)$|^фонарик$|^(?:посвети|подсвети)(?:\\s+мне)?(?:\\s+фонариком)?$")
    private val TORCH_OFF = re("^(?:выключи|выключить|погаси|отключи|выруби|убери|turn\\s+off|switch\\s+off)\\s+$TORCH$|^$TORCH\\s+(?:выключи|off)$")

    fun flashlight(t: String): QuickIntent? = when {
        TORCH_ON.matches(t) -> QuickIntent.Flashlight(true)
        TORCH_OFF.matches(t) -> QuickIntent.Flashlight(false)
        else -> null
    }

    private val VOL_PERCENT = re("^(?:сделай\\s+|поставь\\s+|установи\\s+)?(?:громкость|звук)\\s+(?:на\\s+)?(\\d{1,3})\\s*(?:%|процент[а-я]*)?(?:\\s+громкости)?$|^(?:set\\s+)?(?:the\\s+)?volume\\s+(?:to\\s+)?(\\d{1,3})\\s*(?:%|percent)?$")
    private val VOL_MAX = re("^(?:сделай\\s+|поставь\\s+)?(?:громкость|звук)\\s+на\\s+(?:максимум|полную|всю(?:\\s+катушку)?|максимальную|сто\\s+процентов)$|^(?:максимальная\\s+громкость|громче\\s+некуда|max(?:imum)?\\s+volume)$")
    private val VOL_UP = re("^сделай\\s+(?:по)?громко$|^(?:прибавь|увеличь|добавь)\\s+(?:громкость\\s+)?музык[уи]$|^музыку\\s+(?:по)?громче$|^(?:(?:сделай|говори|еще)\\s+)?(?:(?:по)?громче(?:\\s+громче)?|прибавь|добавь\\s+(?:звук|звука|громкость|громкости)|прибавь\\s+(?:звук|громкость)|увеличь\\s+(?:звук|громкость)|(?:сделай\\s+)?(?:звук|громкость)\\s+(?:(?:по)?громче|выше|больше))$|^(?:turn\\s+it\\s+up|volume\\s+up|louder)$")
    private val VOL_DOWN = re("^сделай\\s+тихо$|^(?:убавь|уменьши|приглуши)\\s+(?:громкость\\s+)?музык[уи]$|^(?:сделай\\s+)?музыку\\s+(?:по)?тише$|^(?:(?:сделай|говори|еще)\\s+)?(?:(?:по)?тише(?:\\s+тише)?|убавь|убавь\\s+(?:звук|громкость)|уменьши\\s+(?:звук|громкость)|(?:сделай\\s+)?(?:звук|громкость)\\s+(?:(?:по)?тише|ниже|меньше))$|^(?:turn\\s+it\\s+down|volume\\s+down|quieter)$")
    private val VOL_SILENT = re("^(?:(?:выключи|отключи)\\s+звук|без\\s+звука|(?:включи\\s+|поставь\\s+(?:телефон\\s+)?(?:(?:на|в)\\s+)?)?(?:беззвучный|бесшумный)(?:\\s+режим)?|(?:включи\\s+)?режим\\s+без\\s+звука|mute|silent\\s+mode)$")
    private val VOL_VIBRATE = re("^(?:включи\\s+|поставь\\s+(?:на\\s+)?)?(?:режим\\s+)?(?:вибрацию|вибрация|вибрации|вибро|виброрежим)$|^vibrate(?:\\s+mode)?$")
    private val VOL_SOUND = re("^(?:включи\\s+звук(?:\\s+(?:обратно|снова|назад))?|верни\\s+звук(?:\\s+обратно)?|(?:выключи|отключи|убери)\\s+(?:беззвучный|бесшумный)(?:\\s+режим)?|unmute|sound\\s+on)$")

    fun volume(t: String): QuickIntent? {
        VOL_PERCENT.matchEntire(numbers(t))?.let { m ->
            val p = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toInt()
            return if (p in 0..100) QuickIntent.Volume(percent = p) else null
        }
        return when {
            VOL_MAX.matches(t) -> QuickIntent.Volume(percent = 100)
            VOL_UP.matches(t) -> QuickIntent.Volume(delta = STEP)
            VOL_DOWN.matches(t) -> QuickIntent.Volume(delta = -STEP)
            VOL_SILENT.matches(t) -> QuickIntent.Volume(ringer = "silent")
            VOL_VIBRATE.matches(t) -> QuickIntent.Volume(ringer = "vibrate")
            VOL_SOUND.matches(t) -> QuickIntent.Volume(ringer = "sound")
            else -> null
        }
    }

    /** Points a «громче / тише» moves the media volume. */
    const val STEP = 15

    // ---- timer ------------------------------------------------------------------------------------------------------

    private val TIMER_WORD = re("$B(?:таймер[а-я]*|таймир[а-я]*|тамер[а-я]*|таимер[а-я]*|засеки(?:те)?|засечь|отсчет|отсчитай|timer)$E")
    private val NOT_TIMER = re("$B(?:останов[а-я]*|выключ[а-я]*|отключ[а-я]*|пауз[а-я]*|сколько|осталось|какой|покажи|stop|pause|how)$E")

    fun timer(t: String): QuickIntent? {
        if (!TIMER_WORD.containsMatchIn(t) || NOT_TIMER.containsMatchIn(t) || !ClockWords.asked(t)) return null
        val s = duration(numbers(t)) ?: return null
        return if (s in 1..MAX_TIMER) QuickIntent.Timer(s) else null
    }

    private const val MAX_TIMER = 86_400

    // ---- alarm ------------------------------------------------------------------------------------------------------

    private val ALARM_WORD = re(
        "$B(?:будильник[а-я]*|будилник[а-я]*|будильни[кгч][а-я]*|будильнег|разбуди(?:те)?|разбудить|буди(?:те)?|подними\\s+меня|подъем|" +
            "wake\\s+me(?:\\s+up)?|alarm)$E",
    )
    private val NOT_ALARM = re(
        "$B(?:выключ[а-я]*|отключ[а-я]*|сними|останов[а-я]*|какой|какие|когда|покажи|проверь|есть|во\\s+сколько|следующ[а-я]*|" +
            "все|кажд[а-я]*|будн[а-я]*|выходн[а-я]*|ежедневн[а-я]*|по\\s+(?:понедельник|вторник|сред|четверг|пятниц|суббот|воскресень)[а-я]*|" +
            "(?:в|во|на)\\s+(?:понедельник|вторник|сред[уы]|четверг|пятниц[уы]|суббот[уы]|воскресенье)|послезавтра|числ[оа]|" +
            "январ[яь]|феврал[яь]|марта|апрел[яь]|мая|июн[яь]|июл[яь]|августа|сентябр[яь]|октябр[яь]|ноябр[яь]|декабр[яь]|every|weekdays?|weekends?|turn\\s+off|stop|what|when|which|next|snooze)$E",
    )

    fun alarm(t: String): QuickIntent? {
        if (!ALARM_WORD.containsMatchIn(t) || NOT_ALARM.containsMatchIn(t) || !ClockWords.asked(t)) return null
        // K100: «по рабочим дням» left unsaid would be one alarm instead of five: [repeating] reads it.
        if (RepeatDays.take(t) != null || RepeatDays.excepts(t)) return null
        // K104: «завтра на семь сегодня»: which day; «маме на семь поставь будильник позвони»: another order in it.
        if (re("${B}сегодня$E").containsMatchIn(t) && re("${B}завтра$E").containsMatchIn(t)) return null
        if (t.split(' ').any { it in com.phoneuse.agent.intent.Utterance.ORDER && it !in CLOCK_ORDERS }) return null
        val n = numbers(t)
        // «будильник 7 15», «будильник семь утра»: the time right after the word.
        return clock(n) ?: re("^((?:.*\\s)?(?:$ALARM_NOUN))\\s+(?=\\d)").find(n)?.let { m -> clock(m.groupValues[1] + " на " + n.substring(m.range.last + 1)) }
    }

    /**
     * K100: «будильник на семь утра каждый день», «по будням в шесть тридцать»: the days, and what is left must ask for an alarm
     * by the same rules as ever ([alarm]). «Будильник в пятницу» is one Friday, which the clock app cannot take: not read.
     */
    fun repeating(t: String): QuickIntent? {
        val (rest, days) = RepeatDays.take(t) ?: return null
        // K104: a word left over («пока я в отпуске», «через один») may change the days: not read.
        if (!rest.split(' ').all { it.isEmpty() || it == "," || timely(it) || ALARM_WORD.matches(it) || it in CLOCK_ORDERS || it in setOf("меня", "нас", "мне", "нам", "пожалуйста", "новый", "и") }) return null
        if (re("${B}утр(?:а|ом)$E").containsMatchIn(rest) && re("${B}вечер(?:а|ом)$E").containsMatchIn(rest)) return null
        val a = alarm(strip(rest)) as? QuickIntent.Alarm ?: return null
        return if (a.inSeconds != null || a.tomorrow) null else a.copy(days = days)
    }

    /** K103: «будильник на субботу и воскресенье на десять»: the clock app takes only days that repeat: asked. */
    fun onDays(t: String): QuickIntent? {
        val (rest, days) = RepeatDays.once(t) ?: return null
        val a = alarm(strip(rest)) as? QuickIntent.Alarm ?: return null
        return if (a.inSeconds != null) null else QuickIntent.Maybe("поставь будильник на %d:%02d %s".format(a.hour, a.minute, RepeatDays.words(days)))
    }

    private val CLOCK_ORDERS = setOf("поставь", "поставьте", "ставь", "ставьте", "поставить", "заведи", "заведите", "заводи", "заводите", "завести", "установи", "установите", "установить", "запусти", "назначь", "вруби", "разбудить", "сделайте", "создайте", "добавьте", "включи", "включите", "сделай", "создай", "добавь", "разбуди", "разбудите", "буди", "будите", "подними", "засеки", "напомни", "пусть")
    private const val ALARM_NOUN = "будильник|разбуди|разбуди\\s+меня"

    /**
     * The time of an alarm in [t] (number words already digits, see [numbers]): «7:30», «в 7», «в 7 вечера», «полвосьмого»,
     * «без четверти 8», «четверть восьмого», «полдень», «через 20 минут», «at 7 pm». Null when there is none, or more
     * than one could be meant.
     */
    fun clock(t: String): QuickIntent.Alarm? {
        val tomorrow = re("$B(?:завтра|tomorrow)$E").containsMatchIn(t)
        // «минут через двадцать»: the unit before.
        re("$B(минут|часа|часов)\\s+через\\s+(\\d{1,3})(?!\\s*\\d)$E").find(t)?.let { m ->
            val s = m.groupValues[2].toInt() * if (m.groupValues[1] == "минут") 60 else 3600
            return if (s in 60..MAX_TIMER) QuickIntent.Alarm(inSeconds = s) else null
        }
        re("${B}через\\s+(.+)$|${B}in\\s+(.+)$").find(t)?.let { m ->
            val s = duration(m.groupValues[1].ifEmpty { m.groupValues[2] }) ?: return null
            return if (s in 60..MAX_TIMER) QuickIntent.Alarm(inSeconds = s) else null
        }
        var hour: Int
        var minute: Int
        var rest: String
        // «пять минут восьмого»: 7:05.
        re("$B(\\d{1,2})\\s+минут[аы]?\\s+($ORD)$E").find(t)?.let { m ->
            val x = m.groupValues[1].toInt()
            if (x !in 1..29 || (t.removeRange(m.range)).any(Char::isDigit)) return null
            return part(QuickIntent.Alarm(ordinal(m.groupValues[2]) - 1, x, tomorrow), t.substring(m.range.last + 1), t)
        }
        val found = listOf<() -> Triple<Int, Int, String>?>(
            {
                re("${B}полдень$E|${B}noon$E").find(t)?.let { Triple(12, 0, "") }
                    ?: re("${B}полночь$E|${B}midnight$E").find(t)?.let { Triple(0, 0, "") }
            },
            { re("${B}(?:пол\\s*-?\\s*|половин[аеуы]\\s+)($ORD)$E").find(t)?.let { Triple(ordinal(it.groupValues[1]) - 1, 30, t.substring(it.range.last + 1)) } },
            { re("${B}четверть\\s+($ORD)$E").find(t)?.let { Triple(ordinal(it.groupValues[1]) - 1, 15, t.substring(it.range.last + 1)) } },
            {
                re("${B}без\\s+(\\d{1,2}|четверти)\\s*(?:минут[аы]?\\s+)?(\\d{1,2})$E").find(t)?.let { m ->
                    val x = if (m.groupValues[1] == "четверти") 15 else m.groupValues[1].toInt()
                    val h = m.groupValues[2].toInt()
                    if (x !in 1..30 || h !in 1..24) null else Triple(h - 1, 60 - x, t.substring(m.range.last + 1))
                }
            },
            { re("(?<![\\d:])([01]?\\d|2[0-4]):([0-5]\\d)(?![\\d:])").find(t)?.let { Triple(it.groupValues[1].toInt(), it.groupValues[2].toInt(), t.substring(it.range.last + 1)) } },
            {
                re("${B}(\\d{1,2})\\s+час[а-я]*\\s+(\\d{1,2})\\s+минут[а-я]*").find(t)?.let { Triple(it.groupValues[1].toInt(), it.groupValues[2].toInt(), t.substring(it.range.last + 1)) }
                    ?: re("${B}(?:в|на|к)\\s+(\\d{1,2})\\s+(\\d{2})(?!\\s*(?:минут|мин|сек|час|:))$E").find(t)?.let { Triple(it.groupValues[1].toInt(), it.groupValues[2].toInt(), t.substring(it.range.last + 1)) }
            },
            { re("${B}(?:в|на|к)\\s+час\\s+([0-5]\\d)(?!\\s*\\d)$E").find(t)?.let { Triple(1, it.groupValues[1].toInt(), t.substring(it.range.last + 1)) } },
            { re("${B}(?:в|на|к)\\s+час$E").find(t)?.let { Triple(1, 0, t.substring(it.range.last + 1)) } },
            {
                re("${B}(?:в|на|к|at|for)\\s+(\\d{1,2})(?!\\s*(?:минут|мин|сек|:|\\d))(?:\\s*час(?:а|ов)?)?(?:\\s*o'?clock)?$E").find(t)
                    ?.let { Triple(it.groupValues[1].toInt(), 0, t.substring(it.range.last + 1)) }
            },
        ).firstNotNullOfOrNull { it() } ?: return null
        hour = found.first
        minute = found.second
        rest = found.third
        if (hour == 24) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return null
        // K93: another number left over («на семь вечера и на восемь», «с семи на восемь», «на 7 минут 20»): not sure which.
        if (rest.any(Char::isDigit)) return null
        return part(QuickIntent.Alarm(hour, minute, tomorrow), rest, t)
    }

    /** The part of the day after the time («7 вечера»), or anywhere in the phrase («вечером»). */
    private fun part(a: QuickIntent.Alarm, rest: String, t: String): QuickIntent.Alarm {
        val part = re("^\\s*(утра|вечера|дня|ночи|am|pm|a\\.m\\.|p\\.m\\.)$E").find(rest)?.groupValues?.get(1)
            ?: re("$B(утром|вечером|днем|ночью)$E").find(t)?.groupValues?.get(1)
        val hour = a.hour
        return a.copy(
            hour = when (part) {
                "вечера", "вечером", "pm", "p.m." -> if (hour in 1..11) hour + 12 else hour
                "дня", "днем" -> if (hour in 1..6) hour + 12 else hour
                "ночи", "ночью", "am", "a.m." -> if (hour == 12) 0 else hour
                else -> hour
            },
        )
    }

    private const val ORD = "первого|второго|третьего|четвертого|пятого|шестого|седьмого|восьмого|девятого|десятого|одиннадцатого|двенадцатого"

    private fun ordinal(w: String): Int = ORD.split('|').indexOf(w) + 1

    // ---- numbers and lengths ----------------------------------------------------------------------------------------

    private val UNITS = linkedMapOf(
        "ноль" to 0, "нуль" to 0, "один" to 1, "одна" to 1, "одну" to 1, "два" to 2, "две" to 2, "три" to 3, "четыре" to 4,
        "пять" to 5, "шесть" to 6, "семь" to 7, "восемь" to 8, "девять" to 9,
    )
    private val TEENS = linkedMapOf(
        "десять" to 10, "одиннадцать" to 11, "двенадцать" to 12, "тринадцать" to 13, "четырнадцать" to 14, "пятнадцать" to 15,
        "шестнадцать" to 16, "семнадцать" to 17, "восемнадцать" to 18, "девятнадцать" to 19,
    )
    private val TENS = linkedMapOf("двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50, "шестьдесят" to 60, "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90)

    /** «без пяти», «без десяти», «без двадцати»: the genitive of a number of minutes. */
    private val GENITIVE = linkedMapOf(
        "двадцати пяти" to 25, "пяти" to 5, "десяти" to 10, "пятнадцати" to 15, "двадцати" to 20, "трех" to 3, "двух" to 2, "одной" to 1,
    )
    private val ENGLISH = linkedMapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
        "ten" to 10, "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty-five" to 45,
    )

    /** [t] with number words as digits: «семь тридцать» → «7 30», «двадцать три» → «23», «без пяти» → «без 5». */
    fun numbers(t: String): String {
        var s = t
        for ((w, n) in GENITIVE) s = s.replace(re("$B$w$E"), n.toString())
        val units = UNITS.keys.joinToString("|")
        s = s.replace(re("$B(${TENS.keys.joinToString("|")})\\s+($units)$E")) { m -> (TENS.getValue(m.groupValues[1]) + UNITS.getValue(m.groupValues[2])).toString() }
        for ((w, n) in TEENS) s = s.replace(re("$B$w$E"), n.toString())
        for ((w, n) in TENS) s = s.replace(re("$B$w$E"), n.toString())
        for ((w, n) in UNITS) s = s.replace(re("$B$w$E"), n.toString())
        for ((w, n) in ENGLISH.entries.sortedByDescending { it.key.length }) s = s.replace(re("$B$w$E"), n.toString())
        s = s.replace(re("${B}сто\\s+(\\d{1,2})$E")) { m -> (100 + m.groupValues[1].toInt()).toString() }.replace(re("${B}сто$E"), "100")
        // «семь ноль пять» → «7 05», «ноль ноль» → «00» (K93).
        return s.replace(re("$B(\\d{1,2})[\\s-]+0[\\s-]*(\\d)$E"), "$1 0$2")
    }

    private val LENGTH_TOKEN = re(
        "(?<![а-яa-z0-9])(полтора\\s+час[а-я]*|полторы\\s+минут[а-я]*|пол\\s*час(?:а|ика)|пол\\s*минут(?:ы|ки)|с\\s+половиной|с\\s+четвертью|четверть\\s+часа|half\\s+an\\s+hour|" +
            "\\d{1,5}|час(?:а|ов|ик|ика|иков)?|ч|минут[а-я]*|мин|секунд[а-я]*|сек|hours?|hrs?|h|minutes?|mins?|seconds?|secs?|s)(?![а-яa-z0-9])",
    )

    /**
     * A length in seconds in [t] (digits already, see [numbers]): «10 минут», «1 час 20 минут», «минут пять» (said the
     * other way round), «полчаса», «полтора часа», «час», «минуту». Null when there is none.
     */
    fun duration(t: String): Int? {
        val tokens = LENGTH_TOKEN.findAll(t).map { it.value.replace(Regex("\\s+"), " ") }.toList()
        var total = 0
        var any = false
        var i = 0
        fun unit(w: String): Int? = when {
            w == "ч" || w.startsWith("час") || w == "h" || w.startsWith("hour") || w.startsWith("hr") -> 3600
            w.startsWith("мин") || w.startsWith("min") -> 60
            w.startsWith("сек") || w == "s" || w.startsWith("sec") -> 1
            else -> null
        }
        // The unit the last part was in: «час двадцать», «два часа тридцать» go on in the next one down (K93).
        var last = 0
        while (i < tokens.size) {
            val w = tokens[i]
            val fixed = when {
                w.startsWith("полтора") -> 5400
                w.startsWith("полторы") -> 90
                w.replace(" ", "").let { it == "полчаса" || it == "полчасика" } || w == "half an hour" -> 1800
                w.replace(" ", "").startsWith("полминут") -> 30
                w.startsWith("четверть") -> 900
                else -> null
            }
            if (fixed != null) {
                total += fixed; any = true; last = 0; i++; continue
            }
            val n = w.toIntOrNull()
            val next = tokens.getOrNull(i + 1)
            if (n != null) {
                // «две с половиной минуты».
                if (next != null && next.startsWith("с ")) {
                    val u = tokens.getOrNull(i + 2)?.let(::unit) ?: return null
                    total += n * u + if (next.endsWith("половиной")) u / 2 else u / 4
                    any = true; last = 0; i += 3; continue
                }
                val u = next?.let(::unit)
                if (u != null) {
                    total += n * u; any = true; last = u; i += 2; continue
                }
                // «час двадцать» is 1 h 20 min, «минуту тридцать» 90 s; a number with no place is a phrase not understood.
                if (last < 60 || n >= 60) return null
                total += n * (last / 60); last = 0; i++; continue
            }
            if (w.startsWith("с ")) {
                // «час с половиной».
                if (last < 60) return null
                total += if (w.endsWith("половиной")) last / 2 else last / 4
                last = 0; i++; continue
            }
            val u = unit(w) ?: run { i++; return@run null } ?: continue
            // «минут пять», «часа два»: the unit first, a number after it that has no unit of its own. «Час двадцать»,
            // «минуту тридцать» (one of it) are the other way round.
            val one = w == "час" || w == "минуту" || w == "минута" || w == "минутку" || w == "часик" || w == "hour" || w == "minute"
            val m = next?.toIntOrNull()
            if (!one && m != null && tokens.getOrNull(i + 2)?.let(::unit) == null) {
                total += m * u; any = true; last = 0; i += 2; continue
            }
            // «сто минут», «несколько минут»: a plural with no number read is a length not understood, never one minute.
            if (!one && w.length > 1 && !w.startsWith("секунду")) return null
            // «час», «минуту»: one of it, but never a bare «s» or «ч».
            if (w.length > 1 && (w.startsWith("час") || w.startsWith("минут") || w.startsWith("секунд") || w.startsWith("hour") || w.startsWith("minute"))) {
                total += u; any = true; last = u
            }
            i++
        }
        return if (any && total > 0) total else null
    }

    // ---- read the new messages ------------------------------------------------------------------------------------

    private const val WHATSAPP = "ватсап[а-я]*|вацап[а-я]*|вотсап[а-я]*|вотсапп[а-я]*|ватсапп[а-я]*|whatsapp|what's\\s+app|watsap"
    private const val TELEGRAM = "телеграм[а-я]*|телеграмм[а-я]*|телег[аеиу]|telegram"
    private const val MAIL = "почт[а-я]*|письм[а-я]*|писем|gmail|джимейл[а-я]*|гмейл[а-я]*|mail|e-?mails?"
    private const val SMS = "смс(?:ки|ку|ок)?|эсэмэс(?:ки|ку|ок)?|sms|texts"
    private const val MESSAGES = "сообщени[а-я]*|$SMS|$MAIL|messages|$WHATSAPP|$TELEGRAM"

    private val READ = re(
        "^(?:(?:прочитай|прочти|прочитать|зачитай|озвучь|покажи|почитай|читай|read)\\s+(?:мне\\s+)?(?:мои\\s+|my\\s+)?(?:все\\s+|all\\s+)?(?:новые\\s+|непрочитанные\\s+|свежие\\s+|последние\\s+|new\\s+|unread\\s+)?" +
            "(?:$MESSAGES)|(?:есть\\s+(?:ли\\s+)?)?(?:новые|непрочитанные)\\s+(?:сообщени[а-я]*|$SMS|письма)|" +
            "(?:прочитай\\s+|прочти\\s+)?что\\s+(?:там\\s+)?(?:мне\\s+)?(?:пишут|написали|прислали|нового|пришло)|сколько\\s+(?:у\\s+меня\\s+)?(?:непрочитанных|новых)(?:\\s+сообщений)?|кто\\s+(?:мне\\s+)?(?:написал|писал|пишет)|" +
            "any\\s+new\\s+messages|do\\s+i\\s+have\\s+(?:any\\s+)?new\\s+messages)" +
            "(?:\\s+мои)?(?:\\s+(?:в|во|из|на|по|in|on|from)\\s+(?:$WHATSAPP|$TELEGRAM|$MAIL|$SMS))?(?:\\s+(?:$WHATSAPP|$TELEGRAM|$MAIL|$SMS))?$",
    )

    fun read(t: String): QuickIntent? {
        if (!READ.matches(t)) return null
        val app = when {
            re("$B(?:$WHATSAPP)$E").containsMatchIn(t) -> "whatsapp"
            re("$B(?:$TELEGRAM)$E").containsMatchIn(t) -> "telegram"
            re("$B(?:$MAIL)$E").containsMatchIn(t) -> "mail"
            re("$B(?:$SMS)$E").containsMatchIn(t) -> "sms"
            else -> "all"
        }
        return QuickIntent.ReadMessages(app)
    }

    // ---- call -------------------------------------------------------------------------------------------------------

    private const val DIAL = "(?:позвони(?:те|м|шь)?|позвонить|п[оа]зв[оа]ни|набери(?:те)?|набрать|звякни|звони|созвонись|перезвони|дозвонись|дозвониться|свяжись)"
    private val CALL = re("^(?:$DIAL|call|dial|ring)\\s+(?:(?:на|по)\\s+(?:номер[у]?\\s+)?|номер\\s+|to\\s+)?(.+)$")

    /** K93: «сделай звонок маме», «соедини меня с мамой» (the name after «с» is an instrumental). */
    private val MAKE_CALL = re("^(?:сделай|соверши)\\s+(?:звонок|вызов)\\s+(.+)$")
    private val CONNECT = re("^(?:(?:соедини|свяжи)(?:те)?\\s+(?:меня\\s+)?|свяжись\\s+|созвонись\\s+)со?\\s+(.+)$")
    private val CALL_FILLERS = setOf("уже", "быстро", "быстрее", "скорее", "срочно", "сейчас", "мне", "просто", "же", "побыстрее", "немедленно", "ну", "ка", "это", "этому", "этой", "этого", "эту", "бы", "моему", "моей", "моего", "мою", "нашему", "нашей", "извини", "извините", "прости", "простите")

    /**
     * K93: the rescue services, by one number that works on every GSM phone. The CALL card asks as for any call; an
     * emergency number opens only the dialler on Android ([QuickPath] says to press its button).
     */
    private val RESCUE = re(
        "^(?:(?:$DIAL|(?:соедини|свяжи)\\s+(?:меня\\s+)?с|вызови(?:те)?|вызвать|вызывай|нужна|нужны|нужен|мне\\s+нужна|мне\\s+нужны|срочно)\\s+)*(?:в\\s+|мне\\s+)?" +
            "(?:скор(?:ую|ая)(?:\\s+помощь)?|скорой(?:\\s+помощью)?|полици(?:ю|я|ей)|пожарн(?:ых|ые|ую|ая|ым|ыми)(?:\\s+охрану)?|спасател(?:ей|и|ям)|мчс|службу\\s+спасения)$",
    )
    const val RESCUE_NUMBER = "112"

    private val HUNDREDS = mapOf(
        "сто" to 100, "двести" to 200, "триста" to 300, "четыреста" to 400, "пятьсот" to 500, "шестьсот" to 600, "семьсот" to 700,
        "восемьсот" to 800, "девятьсот" to 900,
    )

    /** K93: a number said in words («восемь девятьсот двенадцать триста сорок пять …»), its digits in order; null: other words too. */
    fun spokenNumber(said: String): String? {
        val out = StringBuilder()
        var i = 0
        val w = said.split(' ').filter { it.isNotEmpty() }
        if (w.firstOrNull() == "плюс") { out.append('+'); i++ }
        while (i < w.size) {
            if (w[i].all(Char::isDigit)) { out.append(w[i]); i++; continue }
            var v = HUNDREDS[w[i]]
            if (v != null) i++
            val teen = w.getOrNull(i)?.let { TEENS[it] }
            val ten = w.getOrNull(i)?.let { TENS[it] }
            if (teen != null) { v = (v ?: 0) + teen; i++ } else {
                if (ten != null) { v = (v ?: 0) + ten; i++ }
                val unit = w.getOrNull(i)?.let { UNITS[it] }
                if (unit != null && (unit > 0 || v == null)) { v = (v ?: 0) + unit; i++ }
            }
            out.append(v ?: return null)
        }
        return out.toString().takeIf { it.count(Char::isDigit) >= 3 }
    }

    private val NOT_CALL = re(
        "$B(?:видео[а-я]*|по\\s+видео|через|в\\s+(?:ватсап[а-я]*|whatsapp|телеграм[а-я]*|telegram|вайбер[а-я]*|viber|скайп[а-я]*|skype|zoom)|" +
            "по\\s+(?:ватсап[а-я]*|whatsapp|телеграм[а-я]*|telegram)|on\\s+(?:whatsapp|telegram|video)|video|такси|taxi|завтра|потом|later)$E",
    )
    private val PRONOUN = re("^(?:ей|ему|им|ней|нему|ним|него|нее|тебе|мне|нам|вам|туда|сюда|ему же|her|him|them|me|us|there|back)$")

    fun call(t: String): QuickIntent? {
        if (RESCUE.matches(t)) return QuickIntent.Call(RESCUE_NUMBER, number = true)
        // K103: «дозвонись до Галины»: a person in the genitive, whose dative is what the rules look up.
        re("^(?:дозвонись|дозвониться)\\s+до\\s+(.+)$").matchEntire(t)?.let { m -> return genitive(m.groupValues[1])?.let { QuickIntent.Call(it) } }
        val with = CONNECT.matchEntire(t)
        val m = with ?: MAKE_CALL.matchEntire(t) ?: CALL.matchEntire(t) ?: return null
        // «по громкой связи», «с телефона»: how, not whom.
        var who = m.groupValues[1].replace(HOW_CALL, " ").trim().trim(',').trim()
        // «позвони уже Ивану», «позвони Оле быстро»: fillers around the name, not a part of it.
        // K103: «дочке набери дочке»: the name said twice.
        who = who.split(' ').filter { it !in CALL_FILLERS }.let { w -> if (w.all(com.phoneuse.agent.skills.KinNames::person)) w.distinct() else w }.joinToString(" ")
        if (with != null) who = com.phoneuse.agent.skills.SkillPhrases.nominative(who).first()
        if (who.isEmpty() || NOT_CALL.containsMatchIn(who) || PRONOUN.matches(who)) return null
        spokenNumber(who)?.let { return QuickIntent.Call(it, number = true) }
        if (re("^[+\\d][\\d\\s()-]*$").matches(who)) {
            return if (who.count(Char::isDigit) >= 3) QuickIntent.Call(who.filter { it.isDigit() || it == '+' }, number = true) else null
        }
        if (!re("^[а-яa-z][а-яa-z'-]*(?:\\s+[а-яa-z][а-яa-z'-]*){0,2}$").matches(who)) return null
        // «набери последнему кто звонил», «позвони по позвони саше»: not a name; «нет такого контакта» would be untrue.
        if (who.split(' ').any { it in NOT_IN_A_NAME || IMPERATIVE.matches(it) || it in com.phoneuse.agent.intent.Utterance.ORDER }) return null
        return QuickIntent.Call(who)
    }

    /** «Галины», «Сергея Петровича», «мамы» → the nominative; null: not a person. */
    private fun genitive(said: String): String? {
        val w = said.split(' ').filter { it.isNotEmpty() }
        val names = com.phoneuse.agent.skills.KinNames
        if (w.isEmpty() || w.size > 2 || !names.person(w[0]) || w.size == 2 && !names.patronymic(w[1])) return null
        return w.joinToString(" ") { x -> names.alternates(x).firstOrNull { a -> a.take(3).equals(x.take(3), ignoreCase = true) }?.lowercase() ?: nameForms(x).last() }
    }

    private val HOW_CALL = re("$B(?:(?:по|на)\\s+громк(?:ой|ую)(?:\\s+связ[ьи])?|с\\s+(?:этого\\s+)?телефона)$E")
    private val NOT_IN_A_NAME = setOf(
        "кто", "что", "как", "где", "когда", "если", "и", "или", "но", "а", "за", "за", "через", "чтобы", "последнему", "последний", "звонил", "звонила", "текст", "сообщение", "никого",
        "надо", "нужно", "хочу", "позвонить", "набрать", "до", "никому", "кому", "кого", "раз", "всем", "по", "с", "э", "ну", "она", "он", "они", "я", "ты", "мы", "вы", "дома",
    )

    // ---- K93: a message to a person, the answer to the newest one, the handset, the way ------------------------------

    private const val WA_WORD = "ватсап[а-я]*|вацап[а-я]*|вотсап[а-я]*|whatsapp"
    private const val TG_WORD = "телеграм[а-я]*|телег[аеиу]|telegram|тг"
    private const val SMS_WORD = "смс(?:ку|кой)?|смской|эсэмэс(?:ку)?|sms"
    private val MSG_VERB = re("^(?:напиши|напишите|написать|отправь|отправьте|отправить|скинь|скиньте|пошли|пошлите|передай|передайте|сообщи|сообщите|черкни|кинь|киньте|скажи|скажите|набери\\s+сообщение|write|text|send)$E\\s*")
    private val MSG_THING = re("^(?:сообщение|сообщеньку|весточку|текст|message|a\\s+message)$E\\s*")
    private val MSG_APP = re("^(?:(?:в|во|по|через|на|in|on|via)\\s+)?(?:($WA_WORD)|($TG_WORD)|($SMS_WORD))$E\\s*")
    private val MSG_APP_LAST = re("\\s(?:в|во|по|через|на)\\s+(?:($WA_WORD)|($TG_WORD))$")
    private val MSG_PLEASE = re("^(?:,\\s*)?(?:пожалуйста|плиз|please)$E(?:\\s*,)?\\s*")

    /** K106: what follows a «что» that asks («что ты молчишь», «что с тобой», «что купить»), not one that joins («что я дома»). */
    private val WHAT_ASKED = re(
        "^(?:ты|вы|тебе|вам|с\\s+(?:тобой|вами|ним|ней|ними)|там|так|за|это|делать|делаешь|делаете|нового|хорошего|случилось|происходит|значит|купить|привезти|принести|взять|приготовить|подарить|передать|сказать|ответить|думаешь|думаете|хочешь|хотите)$E",
    )
    private val MSG_JOINT = re("^\\s*(?:[,:—-]\\s*)*(?:(что$E|:)\\s*)?")

    /**
     * «напиши дочке, что я дома», «напиши в телеграме Ивану я на месте»: who, where and the text, as said. The person must be
     * a name people go by ([com.phoneuse.agent.skills.KinNames.person]), or be set off from the text by «что» or a colon:
     * otherwise where the name ends is a guess. The runner still has to find the contact, and the send card names it.
     */
    fun message(raw: String): QuickIntent? {
        val said = raw.trim().replace(Regex("\\s+"), " ")
        val low = said.lowercase().replace('ё', 'е')
        if (low.length != said.length) return null
        var at = MSG_VERB.find(low)?.range?.last?.plus(1) ?: return null
        // K106: «напиши, пожалуйста, Марине …».
        MSG_PLEASE.find(low.substring(at))?.let { at += it.range.last + 1 }
        var app: String? = null
        var about = false
        fun skipApp(): Boolean {
            val m = MSG_APP.find(low.substring(at)) ?: return false
            app = when { m.groupValues[1].isNotEmpty() -> "whatsapp"; m.groupValues[2].isNotEmpty() -> "telegram"; else -> "sms" }
            at += m.range.last + 1
            return true
        }
        fun skipThing() {
            repeat(2) {
                MSG_THING.find(low.substring(at))?.let { at += it.range.last + 1 }
                skipApp()
            }
        }
        skipThing()
        val words = Regex("[а-яa-z][а-яa-z-]*").findAll(low.substring(at)).take(3).toList()
        val first = words.firstOrNull()?.takeIf { it.range.first == 0 }?.value ?: return null
        if (first in NOT_TO || SELF_WORDS.containsMatchIn(first)) return null
        val names = com.phoneuse.agent.skills.KinNames
        val verb = low.substringBefore(' ')
        val near = NEAR_WORDS.findAll(low.substring(at)).map { it.value }.toList()
        // «Ивану Петрову», «Нине Петровне», «дяде Пете», «маме Оли»: how many words the name takes; null: not sure.
        val length = person(near)
        var sure = names.person(first)
        var end = at + first.length
        fun endOf(n: Int): Int = at + (Regex("[а-яa-z-]+").findAll(low.substring(at)).elementAt(n - 1).range.last + 1)
        fun setOff(from: Int) = re("^\\s*(?:,\\s*что$E|,\\s*чтобы$E|:|что$E|чтобы$E)").containsMatchIn(low.substring(from))
        if (length.words > 1) end = endOf(length.words)
        // «Ольге Котовой, что …»: a surname, when the text is set off after it.
        val second = near.getOrNull(1)
        if (sure && second != null && length.words == 1 && !length.guess && re("(?:ой|ей|у|ю|ому)$").containsMatchIn(second) && setOff(endOf(2)) && !dative(second)) end = endOf(2)
        if (length.guess && setOff(endOf(2))) end = endOf(2)
        val doubt = length.guess && end == at + first.length
        val who = said.substring(at, if (doubt) endOf(2) else end)
        at = if (doubt) endOf(2) else end
        while (at < low.length && low[at] == ' ') at++
        // K97: the service words after the person are taken off only before «что» or a colon, «в телеграме» right after the name
        // too; «телеграм не работает», «текст готов» are the text itself.
        val service = SERVICE.find(low.substring(at))
        if (service != null) {
            skipThing()
        } else {
            // «отправь папе смс …», «кинь Максу сообщение …»: what is sent, the verb needs it.
            val thing = MSG_THING.find(low.substring(at))?.takeIf { m -> OBJECT_VERB.matches(verb) || APP_AFTER.containsMatchIn(low.substring(at + m.range.last + 1)) }
            if (thing != null) at += thing.range.last + 1
            if (APP_AFTER.containsMatchIn(low.substring(at))) {
                // K103: the messenger named right after the person is where to write, whatever the text begins with («в телеграм не звони
                // мне»). Only «в телеграме никого нет» may be news from there: asked.
                about = APP_NEWS.containsMatchIn(low.substring(at))
                skipApp()
            } else if (thing == null && OBJECT_VERB.matches(verb) && SMS_AFTER.containsMatchIn(low.substring(at))) {
                skipApp()
            }
        }
        val joint = MSG_JOINT.find(low.substring(minOf(at, low.length)))
        val set = joint != null && (joint.groupValues[1].isNotEmpty() || ':' in joint.value || ',' in joint.value)
        at += joint?.value?.length ?: 0
        // K106: «напиши Грише, что ты молчишь»: the «что» is the question itself; when in doubt it stays as said.
        if (joint?.groupValues?.get(1) == "что" && WHAT_ASKED.containsMatchIn(low.substring(minOf(at, low.length)))) at -= joint.value.length - joint.value.lastIndexOf("что")
        // «скажи Андрею, что …»: only with «что»: «скажи маме спасибо» is said to people too.
        if (verb.startsWith("скажи") && joint?.groupValues?.get(1).isNullOrEmpty()) return null
        if (!sure) {
            // Another name only in the dative and set off from the text.
            sure = set && re("[уюеи]$").containsMatchIn(first) && first.length >= 4
            if (!sure) return null
        }
        var text = said.substring(minOf(at, said.length)).trim().trimEnd('.').trim()
        // «отправь Маше привет в телеграм»: where, said last, and only after a set word: «не пиши мне в телеграм» is the text.
        if (app == null) MSG_APP_LAST.find(text.lowercase().replace('ё', 'е'))?.takeIf { GREETING.matches(text.lowercase().replace('ё', 'е').substring(0, it.range.first).trim()) }?.let { m ->
            app = if (m.groupValues[1].isNotEmpty()) "whatsapp" else "telegram"
            text = text.substring(0, m.range.first).trim()
        }
        // K103: «напиши маме я дома в телеграме»: where to write or the end of the text: asked, never sent elsewhere in silence.
        if (app == null && !set && ':' !in said) MSG_APP_LAST.find(text.lowercase().replace('ё', 'е'))?.takeIf { !OtherMessenger.toldAbout(text.lowercase().replace('ё', 'е').substring(0, it.range.first)) }?.let { m ->
            app = if (m.groupValues[1].isNotEmpty()) "whatsapp" else "telegram"
            text = text.substring(0, m.range.first).trim()
            about = true
        }
        if (text.isEmpty()) return null
        // «маме, нет, папе …»: which of them is asked again; «маме самому главному», «маме и папе»: not one clear person.
        val lowText = text.lowercase().replace('ё', 'е')
        if (re("^(?:ой$E\\W*)?(?:нет|вернее|точнее|то\\s+есть|лучше)$E\\W+[а-я]+").containsMatchIn(lowText) && re("^\\W*(?:[а-я]+\\W+){1,3}?").findAll(lowText).any { m -> m.value.split(Regex("[^а-я]+")).any(names::person) }) return QuickIntent.SayAgain
        // K97: «маме, ой, папе привет», «маме папе привет»: another person at once.
        if ((joint?.groupValues?.get(1).isNullOrEmpty()) && takenBack(lowText)) return QuickIntent.SayAgain
        if (re("^(?:сам[а-я]*|и|или)$E").containsMatchIn(lowText)) return null
        // «отправь маме фото», «скинь жене сто рублей», «передай соль»: a thing or money, not words.
        if (!set && !low.startsWith("напиши") && THING.containsMatchIn(numbers(lowText))) return null
        if (corrected(text) || SELF_CHANGE.containsMatchIn(text.lowercase())) return QuickIntent.SayAgain
        if (doubt || about) {
            val where = when (app) { "whatsapp" -> "в ватсап "; "telegram" -> "в телеграм "; "sms" -> "смс "; else -> "" }
            return QuickIntent.Maybe("напиши $where$who: $text")
        }
        return QuickIntent.Message(who, text.replaceFirstChar { it.uppercase() }, app)
    }

    // ---- K97: who is named --------------------------------------------------------------------------------------------------

    private val NEAR_WORDS = Regex("[а-яa-z-]+|\\d+|[,:.;!?]")
    private val SERVICE = re("^(?:(?:(?:(?:в|во|по|через|на)\\s+)?(?:$WA_WORD|$TG_WORD|$SMS_WORD)|сообщение|сообщеньку|весточку|текст)\\s*)+(?:,\\s*)?(?:что$E|чтобы$E|:)")
    private val APP_AFTER = re("^(?:в|во|по|через|на)\\s+(?:$WA_WORD|$TG_WORD)$E(?!\\s*$)")
    private val APP_NEWS = re("^(?:в|во)\\s+(?:ватсапе|вацапе|вотсапе|телеграме|телеграмме|телеге)\\s+(?:не|нет|ничего|никого|никто|нельзя|(?:меня|тебя|нас|вас)\\s+(?:нет|не)|новост[а-я]*|нов[а-я]*|пусто|тихо)$E|^(?:в|во)\\s+[а-я]+\\s+(?:зайди|зайдите|заходи|загляни|зайти)$E")
    private val SMS_AFTER = re("^(?:(?:в|по)\\s+)?(?:$SMS_WORD)$E")
    private val OBJECT_VERB = re("^(?:отправ[а-я]*|скинь(?:те)?|кинь(?:те)?|пошли(?:те)?|передай(?:те)?)$")
    private val GREETING = re("^(?:всем\\s+)?(?:привет(?:ик)?|здравствуй(?:те)?|спасибо(?:\\s+большое)?|пока|да|нет|ок|окей|хорошо|ладно|поздравляю|целую|обнимаю|люблю|с\\s+(?:днем\\s+рождения|новым\\s+годом|праздником)|добр[а-я]+\\s+(?:утро|день|вечер|ночи)|спокойной\\s+ночи)(?:\\s+(?:тебе|вам|мам|пап|всем))?$")

    /** How many words of a phrase name one person ([words]), or [guess]: the second word may be a surname or not. */
    class Named(val words: Int, val guess: Boolean = false)

    private val SURNAME = re("^(?:[а-я]{3,}(?:ов|ев)(?:у|ой)|[а-я]{2,}(?:ск|цк)(?:ому|ой)|[а-я]{2,}енко|[а-я]{2,}(?:чуку?|юку?|швили|дзе))$")
    private val MAYBE_SURNAME = re("^[а-я]{3,}(?:ин|ын)(?:у|ой)$")

    /** Everyday words that end like a surname in the dative («голову», «готовой», «машину»). */
    private val NOT_SURNAME = re(
        "^(?:голову|корову|основу|обнову|подкову|королеву|здорову|готову|острову|улову|снов[а-я]*|нов(?:ой|ому)|готовой|здоровой|столов(?:ой|ую)|головой|основой|торговой|бытовой|любой|деловой|дешевой|домовой|годовой|мировой|" +
            "[а-я]*(?:русск|английск|немецк|французск|городск|детск|женск|мужск|морск|сельск|московск|домашн|школьн|близк|тонк|узк|низк|легк|мягк|громк|жарк|маленьк)[а-я]*|почему|" +
            "машин[а-я]*|картин[а-я]*|половин[а-я]*|причин[а-я]*|корзин[а-я]*|малин[а-я]*|родин[а-я]*|длин[а-я]*|глин[а-я]*|спин[а-я]*|магазину|бензину|господину|мужчин[а-я]*|женщин[а-я]*|один[а-я]*|резин[а-я]*|витрин[а-я]*|" +
            "скотин[а-я]*|середин[а-я]*|пружин[а-я]*|дубин[а-я]*|глубин[а-я]*|паутин[а-я]*|вершин[а-я]*|тишин[а-я]*|старин[а-я]*|новин[а-я]*|вакцин[а-я]*|медицин[а-я]*|дисциплин[а-я]*|осин[а-я]*|апельсину|сыну)$",
    )

    /** The name at the start of [w] (lower case, ё as е), as somebody is written to or answered. */
    fun person(w: List<String>): Named {
        val names = com.phoneuse.agent.skills.KinNames
        val first = w.firstOrNull()?.takeIf(names::person) ?: return Named(0)
        val second = w.getOrNull(1) ?: return Named(1)
        if (names.patronymic(second)) return Named(if (w.getOrNull(2)?.let { SURNAME.matches(it) && !NOT_SURNAME.matches(it) } == true) 3 else 2)
        if ((first.startsWith("тет") || first.startsWith("дяд")) && names.person(second)) return Named(2)
        // «маме Оли», «брату жены»: whose; or the text begins with it.
        if (names.family(first) && names.person(second) && re("[ыи]$").containsMatchIn(second) && !dative(second) && !Spoken.nominative(second)) return Named(1, guess = true)
        if (names.family(first) || NOT_SURNAME.matches(second)) return Named(1)
        if (SURNAME.matches(second)) return Named(2)
        return Named(1, guess = MAYBE_SURNAME.matches(second))
    }

    /** [person] for a contrast («Ивану Петрову, а не …»): the words the name takes, a likely surname among them. */
    fun personLength(w: List<String>): Int = person(w).let { if (it.guess) 2 else it.words }

    /** A person named in the dative («папе», «Ивану», «Марии»). */
    internal fun dative(w: String): Boolean = com.phoneuse.agent.skills.KinNames.person(w) && !Spoken.nominative(w) && re("(?:[еую]|ии|ови|ери)$").containsMatchIn(w)

    private val BACK_WORDS = re("^(?:(?:ой|ай|а|ну|э+|нет|не|стоп|тьфу|извини(?:те)?|прости(?:те)?|вернее|точнее|то\\s+есть|лучше|подожди|погоди|блин|или|ох)$E[\\s,.…]*)+")
    private val BACK_APP = re("^(?:(?:ой|нет|вернее|точнее|то\\s+есть|лучше|стоп)$E[\\s,.]*)+(?:в|во|по|через|на)\\s+(?:$WA_WORD|$TG_WORD)$E")

    /** Whether the words right after the person ([after], lower case) name another one: «ой, папе …», «папе …», «нет, в телеграм …». */
    private fun takenBack(after: String): Boolean {
        if (BACK_APP.containsMatchIn(after)) return true
        return dative(after.replace(BACK_WORDS, "").trim(' ', ',').takeWhile { it.isLetter() || it == '-' })
    }

    /** «ответь маме, ой, папе, что …»: whom to answer is asked again, as for a message. */
    private fun replyBack(raw: String): Boolean {
        val t = raw.lowercase().replace('ё', 'е')
        val m = re("^ответь(?:те)?\\s+").find(t) ?: return false
        val w = NEAR_WORDS.findAll(t.substring(m.range.last + 1)).toList()
        val n = personLength(w.map { it.value })
        if (n == 0) return false
        return takenBack(t.substring(m.range.last + 1 + w[n - 1].range.last + 1).trim(' ', ','))
    }

    /** «это что ну что я согласен»: what was said while looking for the word, before the «что» that opens the text. */
    private val SEEKING_WHAT = Regex("^(?:(?:это|ну|вот|э+м*)\\s+)*что\\s+(?:(?:это|ну|вот|э+м*)\\s+)*что\\s+(?=(?:я|мы|он|она|они|все|всё|уже|скоро|буду|приеду|приду|не)(?![а-яё]))", RegexOption.IGNORE_CASE)

    private val THING = re(
        "^(?:эт[уо][тй]?\\s+|мо[юий]\\s+|последн[а-я]*\\s+|нов[а-я]*\\s+|все\\s+|две?\\s+|пару\\s+)?(?:фот[а-я]*|видео[а-я]*|картинк[а-я]*|ссылк[а-я]*|файл[а-я]*|документ[а-я]*|скрин[а-я]*|открытк[а-я]*|голосов[а-я]*|стикер[а-я]*|смайл[а-я]*|" +
            "контакт[а-я]*|номер[а-я]*|адрес|геолокаци[а-я]*|местоположение|деньг[а-я]*|денег|перевод|посылк[а-я]*|подар[а-я]*|соль|хлеб|сертификат[а-я]*)$E|$B\\d+\\s+(?:руб|доллар|евро|грив|лев|тысяч|миллион)|$B(?:рубл|тысяч)[а-я]*",
    )

    /** «напиши маме» and no more: a person, and nothing to say yet. */
    fun messageTo(raw: String): Boolean {
        val w = norm(Spoken.core(raw)).split(' ')
        return w.size in 2..3 && !w.first().startsWith("скажи") && MSG_VERB.matches(w.first()) && w.drop(1).all { com.phoneuse.agent.skills.KinNames.person(it) || com.phoneuse.agent.skills.KinNames.patronymic(it) }
    }

    private val SELF_WORDS = re("^(?:сам[а-я]*|себе|мне|избранн[а-я]*)$")
    private val NOT_TO = setOf(
        "что", "привет", "ему", "ей", "им", "нам", "всем", "туда", "сюда", "фото", "фотку", "видео", "ссылку", "файл", "документ", "голосовое", "отзыв", "комментарий", "в", "на", "по", "через", "и",
        "him", "her", "them", "me", "us", "the", "a", "to",
    )

    private val REPLY_TO_LAST = re("^ответь(?:те)?\\s+(?:(?:ему|ей|им|последнему|туда|на\\s+(?:последнее\\s+)?сообщение)\\s*(?:[,:]\\s*)?(?:что\\s+)?|что\\s+)(\\S.*)$")
    private val SHORT_ANSWER = re("^ответь(?:те)?\\s*[,:]?\\s+((?:ок|окей|да|нет|хорошо|ладно|спасибо|привет|договорились|понял[а]?|принято|конечно|согласен|согласна|скоро|буду|еду|иду|я|уже|перезвоню)$E(?!.*$B(?:или|ли)$E).*)$")

    /** «ответь ок», «ответь ей, что всё хорошо»: the text for the newest message. */
    fun replyLast(raw: String): QuickIntent? {
        val said = raw.trim().trimEnd('.')
        val low = said.lowercase().replace('ё', 'е')
        if (low.length != said.length) return null
        val m = REPLY_TO_LAST.matchEntire(low) ?: SHORT_ANSWER.matchEntire(low) ?: return null
        val from = m.groups[1]!!.range.first
        // K106: «ответь ей, что ты делаешь»: the «что» is the question itself.
        val asked = low.substring(0, from).trimEnd().endsWith(" что") && WHAT_ASKED.containsMatchIn(low.substring(from))
        val text = SEEKING_WHAT.replace(said.substring(if (asked) low.lastIndexOf("что", from - 1) else from).trim(), "")
        return if (text.isEmpty()) null else QuickIntent.ReplyLast(text.replaceFirstChar { it.uppercase() })
    }

    private const val HANDSET = "(?:трубку|звонок|вызов|телефон)"
    private val PICK_UP = re("^(?:возьми|бери|сними|подними)\\s+(?:трубку|телефон)$|^(?:ответь|ответить)\\s+на\\s+(?:этот\\s+)?(?:звонок|вызов)$|^прими\\s+(?:звонок|вызов)$|^answer\\s+(?:the\\s+)?(?:call|phone)$")
    private val HANG_UP = re("^(?:положи|повесь|брось)\\s+(?:трубку|телефон)$|^(?:сбрось|заверши|закончи|прерви|отклони|отбей|скинь)\\s+(?:этот\\s+)?(?:звонок|вызов|разговор)$|^hang\\s+up$")

    private val PICK_UP_CLAUSE = re("^(?:(?:и|а|ну|потом|пожалуйста|please)\\s+)*(?:(?:возьми|бери|сними|подними)(?:те)?\\s+(?:трубку|телефон)|(?:ответь|ответьте|ответить)\\s+на\\s+(?:этот\\s+)?(?:звонок|вызов)|прими(?:те)?\\s+(?:звонок|вызов)|answer\\s+(?:the\\s+)?(?:call|phone))(?:\\s+(?:пожалуйста|please|сейчас|быстро|скорее))*$")

    /** GOLOS K94: whether [said], the user's own words, ask to take the call; «не бери трубку» and «кто звонит» do not. */
    fun asksToAnswer(said: String): Boolean =
        parse(com.phoneuse.agent.intent.Utterance.resolve(said).phrase) == QuickIntent.PhoneCall(answer = true) ||
            // K97: not «Лена, ответь на звонок», not «мама сказала, возьми трубку».
            !com.phoneuse.agent.intent.Spoken.toOther(said) && said.lowercase().replace('ё', 'е').split(Regex("[,.;!\\n]+|\\s+и\\s+")).let { parts ->
                val at = parts.indexOfFirst { PICK_UP_CLAUSE.matches(it.trim()) }
                at >= 0 && parts.take(at).none { p -> p.trim().split(' ').let { w -> Spoken.told(w) || w.any { it in TELLERS || Spoken.nominative(it) } } }
            }

    private val TELLERS = setOf("говорит", "говорят", "просит", "кричит", "пишет", "велит", "он", "она", "они", "написано", "не")

    fun handset(t: String): QuickIntent? = when {
        PICK_UP.matches(t) -> QuickIntent.PhoneCall(answer = true)
        HANG_UP.matches(t) -> QuickIntent.PhoneCall(answer = false)
        else -> null
    }

    private val ROUTE = re("^(?:(?:проложи|построй|покажи|сделай|найди|дай)\\s+(?:мне\\s+)?)?(?:маршрут|(?<=(?:проложи|построй|покажи|найди)\\s(?:мне\\s)?)дорогу|(?<=(?:проложи|построй|покажи|найди)\\s(?:мне\\s)?)путь)\\s+(?:до\\s+|в\\s+|на\\s+|к\\s+|ко\\s+|(?=домой$))(.+)$|^(?:проведи|довези|отвези|веди|доведи)\\s+(?:меня\\s+)?(?:до\\s+|в\\s+|на\\s+|к\\s+|(?=домой$))(.+)$")
    private val GO_TO = re("^(?:поехали|едем|поедем|как\\s+(?:мне\\s+)?(?:доехать|дойти|добраться|проехать|пройти))\\s+(?:до|в|на|к)\\s+((?:.*\\s)?(?:улиц|проспект|площад|переул|шоссе|бульвар|набережн|вокзал|аэропорт)[а-я]*(?:\\s+.+)?)$")

    fun route(t: String): QuickIntent? {
        // K103: «… на автобусе», «пешком»: how to go, not where.
        val how = re("\\s+(?:(на\\s+(?:автобусе|метро|трамвае|троллейбусе|электричке|маршрутке|транспорте))|(пешком)|на\\s+машине)$").find(t)
        val said = if (how == null) t else t.substring(0, how.range.first)
        val m = ROUTE.matchEntire(said) ?: GO_TO.matchEntire(said) ?:
            // «как дойти до аптеки»: the nearest one is the skills' to find; the way of going makes it a route.
            GO_UP_TO.matchEntire(said)?.takeIf { how != null } ?: return null
        val to = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim() ?: return null
        if (to.split(' ').any { PRONOUN.matches(it) || it in NOT_A_PLACE }) return null
        return QuickIntent.Route(to, walk = how?.groupValues?.get(2)?.isNotEmpty() == true, transit = how?.groupValues?.get(1)?.isNotEmpty() == true)
    }

    private val GO_UP_TO = re("^как\\s+(?:мне\\s+)?(?:доехать|дойти|добраться|проехать|пройти)\\s+до\\s+([а-я]{4,}(?:\\s+[а-я]{3,})?)$")
    private val NOT_A_PLACE = setOf("него", "нее", "них", "конца", "жизни", "уровня", "такого", "этого", "того", "сказали", "сказал", "завтра", "утра", "вечера")
    private val CLEAR_NOTICES = re("^(?:убери|очисти|удали|смахни|сотри|закрой)\\s+(?:все\\s+)?(?:мои\\s+)?уведомления$")

    fun clearNotices(t: String): QuickIntent? = if (CLEAR_NOTICES.matches(t)) QuickIntent.ClearNotices else null

    /**
     * What the clock app's own page is opened for, when no model is there to do it («выключи будильник», «останови таймер»,
     * «сколько осталось на таймере»): Android gives an app no way to change or read them by itself.
     */
    fun clockPage(raw: String): Boolean = norm(Spoken.core(raw)).let { t -> CLOCK_PAGE.matches(t) || ExtraWords.cancel(strip(t)) != null }

    private val CLOCK_PAGE = re(
        "^(?:таймер\\s+)?сколько\\s+(?:там\\s+)?(?:еще\\s+)?(?:времени\\s+)?осталось$|^(?:отмени|выключи|отключи|убери|удали|сними|останови|сбрось|прекрати|поставь\\s+на\\s+паузу)\\s+(?:мой\\s+|все\\s+|этот\\s+|мне\\s+)*(?:будильник[а-я]*|таймер[а-я]*|секундомер)(?:\\s+.*)?$|" +
            "^(?:сколько|скоро)\\s+(?:еще\\s+)?(?:(?:на|у|до)\\s+)?(?:таймер[а-я]*\\s+)?(?:еще\\s+)?(?:осталось|остается|прозвенит|конец)(?:\\s+(?:на|у|до|по))?(?:\\s+(?:конца\\s+)?таймер[а-я]*)?$|^(?:включи|запусти|открой)\\s+секундомер$",
    )

    /**
     * Names to look up for [said] («маме», «Ивану», «дяде Пете»): as said, then the nominative a Russian dative or
     * accusative most likely comes from («мама», «Иван», «Пётр» is not guessed). At most [MAX_NAMES], in that order.
     */
    fun nameForms(said: String): List<String> {
        val words = said.trim().split(Regex("\\s+"))
        // K97: «Николая Сергеевича»: the accusative of a man's name, known by the patronymic after it.
        val whole = words.size > 1 && words.any { re("(?:вич|ьич)а$").containsMatchIn(it.lowercase()) }
        val per = words.map { w -> listOf(w) + if (whole && w.length > 3 && w.last() in "ая") man(w) else endings(w) }
        // Every combination, the ones with more words changed first («дяде пете» → «дядя петя» before «дяде петя»).
        var combos = listOf(emptyList<Pair<String, Boolean>>())
        for ((i, forms) in per.withIndex()) {
            combos = combos.flatMap { acc -> forms.map { f -> acc + (f to (f != words[i])) } }
        }
        val ranked = combos.sortedByDescending { c -> c.count { it.second } }.map { c -> c.joinToString(" ") { it.first } }
        return (listOf(said.trim()) + ranked).distinct().take(MAX_NAMES)
    }

    private fun man(w: String): List<String> = w.dropLast(1).let { if (w.last() == 'а') listOf(it) else listOf(it + "й", it + "ь") }

    private fun endings(w: String): List<String> {
        if (w.length < 3 || !w.last().isLetter() || w.first() in 'a'..'z') return emptyList()
        // K97: «Петровой» → «Петрова», «Достоевскому» → «Достоевский».
        if (re("(?:ов|ев|ин|ын)ой$").containsMatchIn(w.lowercase())) return listOf(w.dropLast(2) + "а")
        if (re("(?:ск|цк)ой$").containsMatchIn(w.lowercase())) return listOf(w.dropLast(2) + "ая")
        if (re("(?:ск|цк)ому$").containsMatchIn(w.lowercase())) return listOf(w.dropLast(3) + "ий", w.dropLast(3) + "ой")
        val stem = w.dropLast(1)
        return when (w.last()) {
            'е' -> listOf(stem + "а", stem + "я")
            'у' -> listOf(stem, stem + "а")
            'ю' -> listOf(stem + "й", stem + "ь", stem + "я")
            'и' -> listOf(stem + "я", stem + "ь")
            else -> emptyList()
        }
    }

    private const val MAX_NAMES = 8

    // ---- K45: a note to oneself in Telegram ---------------------------------------------------------------------

    private const val SELF_VERB =
        "(?:отправь(?:те)?|отправить|напиши(?:те)?|написать|пошли(?:те)?|скинь(?:те)?|сохрани(?:те)?|запиши(?:те)?|send|write|save|text)"

    /** The user as the recipient: «мне самому», «себе», «самому», «в избранное», «saved messages», «myself». */
    private const val SELF_WHO =
        "(?:мне\\s+самому|мне\\s+самой|самому\\s+себе|самой\\s+себе|себе\\s+самому|себе\\s+самой|себе|самому|самой|" +
            "в\\s+избранное|в\\s+избранном|в\\s+сохраненные(?:\\s+сообщения)?|избранное|" +
            "(?:to\\s+)?(?:my\\s+)?saved\\s+messages|(?:to\\s+)?myself|to\\s+me|me)"

    /**
     * K50: «мне» alone is not the recipient (it could be «скинь мне в телеграм от Маши…»), but it may stand between the
     * other words: «отправь мне в телеграм самому слово тест» (D6 from the phone). The recipient is then «самому».
     */
    private const val SELF_WEAK = "(?:мне)"

    /** Saved Messages only exists in Telegram: «в избранное» and «saved messages» name it alone. */
    private val SELF_TELEGRAM_ONLY = re("$B(?:избранное|избранном|сохраненные|saved\\s+messages)$E")

    private const val SELF_APP =
        "(?:(?:в|во|по|через|на|in|on|via|to)\\s+)?(?:телеграм[а-я]*|телеграмм[а-я]*|телег[аеиу]|тг|telegram|tg)"

    private const val SELF_OBJECT =
        "(?:слово|текст|сообщение|заметку|запись|фразу|напоминание|the\\s+word|the\\s+text|a\\s+note|note|a\\s+message|message|word)"

    private val SELF_LEAD = re("^(?:(?:слушай|послушай|ну|окей|ок|голос|(?:люцирион|лусирион|lucirion)(?:\\s+(?:войс|voice))?|пожалуйста|давай|please|hey|ok|okay)[\\s,]+)*")

    /**
     * K50: one word of the head, in any order: the verb (1), the recipient (2), Telegram (3), «слово» / «текст» (4), a
     * bare «мне» (5). The alternatives are tried in this order, so «мне самому» is the recipient before «мне» alone.
     */
    private val SELF_HEAD = re("^\\s*[,:]?\\s*(?:($SELF_VERB)|($SELF_WHO)|($SELF_APP)|($SELF_OBJECT)|($SELF_WEAK))$E")
    private val SELF_POLITE_END = re("(?:\\s*,)?\\s+(?:пожалуйста|плиз|please)\\s*$")
    private val SELF_TAIL = re("\\s*[,]?\\s+(?:($SELF_WHO)|($SELF_APP))\\s*$")
    private val OTHER_MESSENGER = re("$B(?:ватсап[а-я]*|вацап[а-я]*|вотсап[а-я]*|whatsapp|вайбер[а-я]*|viber|смс|sms|почт[а-я]*|mail)$E")

    /**
     * K45: «отправь в телеграме мне самому слово тест», «сохрани себе в телеграм: купить хлеб», «запиши заметку себе в
     * телеграм …», «send myself test on telegram», «save to saved messages …» → [QuickIntent.SendSelf] with the text as
     * the user said it (case kept). The words before the text must hold the verb, the user as the recipient and
     * Telegram (or «избранное» / «saved messages», Telegram's own), in any order; another messenger, a negation or a
     * correction there leaves it to the model.
     *
     * K50 (D6): the verb may stand anywhere in the head («в избранное в телеграме отправь …», «telegram saved messages
     * send …»), and «мне» may stand apart from «самому» («отправь мне в телеграм самому слово тест»). With no text at all
     * («отправь себе в телеграм») the text is empty: [QuickPath] asks what to send, and nothing is opened or sent.
     */
    fun self(raw: String): QuickIntent? {
        val text = Spoken.lead(raw)
        if (text.isEmpty() || text.length > MAX_SELF_CHARS) return null
        // The same length as [text], so a position in it is a position in what the user typed.
        val low = text.lowercase().replace('ё', 'е')
        if (low.length != text.length) return null
        var at = SELF_LEAD.find(low)?.range?.last?.plus(1) ?: 0
        var verb = false
        var who = false
        var app = false
        // K93: «напиши в телеграм самой Маше привет»: a bare «самой» before a name is that person, not the user.
        var alone = false
        var sure = false
        while (at < low.length) {
            val m = SELF_HEAD.find(low.substring(at)) ?: break
            if (m.value.isBlank()) break
            val g = m.groupValues
            when {
                g[1].isNotEmpty() -> verb = true
                g[2].isNotEmpty() -> {
                    who = true
                    if (g[2] == "самому" || g[2] == "самой") alone = true else sure = true
                    if (SELF_TELEGRAM_ONLY.containsMatchIn(g[2])) app = true
                }
                g[3].isNotEmpty() -> app = true
                g[4].isNotEmpty() || g[5].isNotEmpty() -> sure = true
            }
            at += m.range.last + 1
        }
        if (!verb) return null
        var body = text.substring(minOf(at, text.length))
        // «отправь себе тест в телеграм»: Telegram or the recipient said after the text.
        while (true) {
            // K50: «…, пожалуйста» at the end is a filler, not the text.
            val polite = SELF_POLITE_END.find(body.lowercase())
            if (polite != null) {
                body = body.substring(0, polite.range.first)
                continue
            }
            val m = SELF_TAIL.find(body.lowercase().replace('ё', 'е')) ?: break
            if (m.groupValues[1].isNotEmpty()) {
                who = true
                sure = true
                if (SELF_TELEGRAM_ONLY.containsMatchIn(m.groupValues[1])) app = true
            } else {
                app = true
            }
            body = body.substring(0, m.range.first)
        }
        body = body.trim().trimStart(':', ',', '-', '—').trim()
            .removeSurrounding("«", "»").removeSurrounding("\"").removeSurrounding("“", "”").removeSurrounding("„", "“")
            .trim().trimEnd('.', '!').trim()
        if (!who || !app) return null
        if (alone && !sure && body.isNotBlank()) return null
        val head = low.substring(0, minOf(at, low.length))
        if (NEGATION.containsMatchIn(head) || CORRECTION.containsMatchIn(head) || OTHER_MESSENGER.containsMatchIn(head)) return null
        // K93: «хлеб, нет, молоко»: which of them is the note is the user's to say.
        if (SELF_CHANGE.containsMatchIn(body.lowercase().replace('ё', 'е'))) return QuickIntent.SayAgain
        return QuickIntent.SendSelf(body)
    }

    private const val MAX_SELF_CHARS = 500

    // ---- K56: the phone's facts and the Settings pages -----------------------------------------------------------

    private const val ANDROID = "(?:андроид[а-я]*|android)"
    private const val DEVICE = "(?:телефон[а-я]*|смартфон[а-я]*|устройств[а-я]*|девайс[а-я]*|phone|device)"

    /** «найди», «покажи», «скажи мне» in front of a question about the phone. */
    private const val ASK = "(?:(?:найди|найти|покажи|скажи|узнай|посмотри|проверь|подскажи|назови|show|tell|find|check)\\s+(?:мне\\s+|me\\s+)?)?"

    private val ABOUT = re(
        "^$ASK(?:" +
            "(?:какая|какой|какую)\\s+(?:(?:у\\s+меня|сейчас|тут|здесь|стоит|теперь)\\s+)*(?:версия\\s+|версию\\s+)?$ANDROID(?:\\s+(?:версия|стоит|установлен))?|" +
            "(?:версия|версию)\\s+$ANDROID|" +
            "(?:сведения|сведенья|информаци[яю]|инфо|данные)\\s+(?:о|об|про)\\s+(?:моем\\s+|этом\\s+)?$DEVICE|" +
            "(?:о|об)\\s+(?:телефоне|устройстве|смартфоне)|" +
            "(?:какая\\s+|какую\\s+)?(?:у\\s+меня\\s+)?модель\\s+(?:моего\\s+|этого\\s+)?(?:телефона|смартфона|устройства)|" +
            "(?:что|какой)\\s+(?:у\\s+меня\\s+)?(?:это\\s+)?за\\s+(?:телефон|смартфон|устройство)|" +
            "какой\\s+у\\s+меня\\s+(?:телефон|смартфон)|" +
            "what\\s+(?:android\\s+version|version\\s+of\\s+android)(?:\\s+(?:do\\s+i\\s+have|is\\s+this|is\\s+it))?|" +
            "(?:the\\s+)?android\\s+version|(?:info\\s+)?about\\s+(?:the\\s+|this\\s+|my\\s+)?phone|phone\\s+info|" +
            "what\\s+phone\\s+is\\s+this|which\\s+phone\\s+do\\s+i\\s+have|(?:my\\s+)?phone\\s+model" +
            ")(?:\\s+(?:у\\s+меня|на\\s+(?:моем\\s+|этом\\s+)?(?:телефоне|смартфоне)|сейчас|тут|здесь|on\\s+(?:my|this)\\s+phone))*$",
    )

    /** K56: «какая версия андроида», «сведения о телефоне», «модель телефона», «что за телефон» → [QuickIntent.AboutPhone]. */
    fun about(t: String): QuickIntent? = if (ABOUT.matches(t)) QuickIntent.AboutPhone else null

    // ---- K84: the phone's levels: storage, battery, RAM -----------------------------------------------------------

    /** RAM: «оперативка», «оперативная память», «ОЗУ», «RAM». */
    private val RAM_WORD = re("^(?:оперативк[а-я]*|оперативн[а-я]*|озу|ram|memory)$")

    /** Storage: «память», «места», «хранилище», «накопитель», «storage», «space». */
    private val STORAGE_WORD = re("^(?:памят[ьи]|памятью|места|место|гигабайт[а-я]*|хранилищ[а-я]*|накопител[а-я]*|storage|space)$")

    /** The battery: «заряд», «зарядки», «батарея», «аккумулятор», «процентов», «battery». */
    private val BATTERY_WORD = re(
        "^(?:заряд[а-я]*|заряжа[а-я]*|зарядк[а-я]*|батаре[а-я]*|батарейк[а-я]*|аккумулятор[а-я]*|акб|battery|charge|charged|charging)$",
    )

    /** «процентов», «%»: the battery's percent, unless the storage or RAM is named («сколько процентов памяти»). */
    private val PERCENT_WORD = re("^(?:процент[а-я]*|%|percent|percentage)$")

    /**
     * Words that make it a question about an amount or a level: «сколько», «какой», «уровень», «свободно», «осталось»,
     * «how much», «level». «Найди память» alone is the Storage page ([PAGE_IN_SETTINGS]), not a question.
     */
    private val AMOUNT = re(
        "^(?:сколько|скока|скоко|скольк[а-я]*|какой|какая|какое|каков[а-я]*|уровень|свободн[а-я]*|свободно|остал[а-я]*|остаток|" +
            "занято|доступн[а-я]*|много|хватит|надолго|ли|заряжается|заряжен[а-я]*|how|much|level|free|left|remaining|available)$",
    )

    /**
     * Every other word such a question may hold: «найди», «покажи», «скажи мне», «у меня», «на телефоне», «сейчас»,
     * «ли», «есть», «еще», «всего», «внутренней». A word outside them all («сколько памяти занимает телеграм», «очисти
     * память», «купи батарею») leaves the phrase to the other rules and the model.
     */
    private val STATUS_FILLER = re(
        "^(?:найди|найти|покажи|скажи|подскажи|узнай|посмотри|проверь|глянь|назови|расскажи|мне|у|меня|на|в|во|моем|моего|" +
            "моей|мой|моя|этом|этого|телефоне|телефона|телефон|смартфоне|смартфона|устройстве|устройства|сейчас|теперь|" +
            "есть|еще|всего|он|или|внутренней|внутренняя|внутреннего|встроенной|а|там|тут|" +
            "the|my|is|of|on|phone|whats|what's|what|show|tell|me|check|find|do|i|have|there|this|in|battery's|it|now|still)$",
    )

    /**
     * K84 (D1): «сколько свободной памяти», «сколько места осталось», «какой заряд», «сколько процентов батареи»,
     * «телефон заряжается?», «сколько оперативки», «how much storage is left» → [QuickIntent.PhoneStatus]. Only short
     * questions whose every word is known: an amount word ([AMOUNT], or «заряд» itself), one topic (RAM before storage:
     * «оперативной памяти» is RAM), and nothing else.
     */
    fun status(t: String): QuickIntent? {
        val words = t.replace(",", " ").split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > MAX_STATUS_WORDS) return null
        if (LOW_BATTERY.matches(t)) return QuickIntent.PhoneStatus(StatusFact.BATTERY)
        if (LOW_STORAGE.matches(t)) return QuickIntent.PhoneStatus(StatusFact.STORAGE)
        var ram = false
        var storage = false
        var battery = false
        var percent = false
        var amount = false
        for (w in words) {
            when {
                RAM_WORD.matches(w) -> ram = true
                STORAGE_WORD.matches(w) -> storage = true
                PERCENT_WORD.matches(w) -> percent = true
                BATTERY_WORD.matches(w) -> {
                    battery = true
                    // «заряд», «заряжается»: the level itself is asked.
                    if (w.startsWith("заряд") || w.startsWith("заряж") || w == "charging" || w == "charged") amount = true
                }
                AMOUNT.matches(w) -> Unit
                STATUS_FILLER.matches(w) -> Unit
                else -> return null
            }
            if (AMOUNT.matches(w)) amount = true
        }
        if (!amount && !(percent && battery)) return null
        // Two topics in one («сколько памяти и заряда»): the model sorts it out. «Оперативной памяти» is one: RAM.
        val fact = when {
            ram && !battery -> StatusFact.RAM
            storage && !battery -> StatusFact.STORAGE
            // «сколько процентов»: the battery; «сколько процентов памяти»: the storage (above).
            (battery || percent) && !ram && !storage -> StatusFact.BATTERY
            else -> return null
        }
        return QuickIntent.PhoneStatus(fact)
    }

    private const val MAX_STATUS_WORDS = 10
    private const val MY_PHONE = "(?:у\\s+меня\\s+|мой\\s+|моего\\s+|там\\s+)*"

    /** K93: «что там с батареей», «телефон не сядет скоро», «надо ли заряжать телефон», «пора на зарядку». */
    private val LOW_BATTERY = re(
        "^(?:(?:что|как)\\s+$MY_PHONE(?:с\\s+)?(?:батаре[а-я]*|заряд[а-я]*|зарядк[а-я]*|аккумулятор[а-я]*)|(?:телефон\\s+)?$MY_PHONE(?:скоро\\s+)?(?:не\\s+)?(?:сядет|разрядится|садится|разряжен)(?:\\s+(?:скоро|ли|телефон|там|уже|сейчас))*|" +
            "(?:не\\s+)?(?:надо|пора|нужно|стоит)(?:\\s+ли)?\\s+(?:$MY_PHONE(?:телефон\\s+)?)(?:заряжать|зарядить|подзарядить|поставить\\s+на\\s+зарядку|на\\s+зарядку|заряжаться)(?:\\s+(?:телефон|его))?)$",
    )

    /** «память не кончилась», «место в телефоне ещё есть», «память забита»: a question, whatever its words. */
    private val LOW_STORAGE = re(
        "^(?:(?:что|как)\\s+$MY_PHONE(?:с\\s+)?(?:памятью|местом)|(?:память|место)\\s+$MY_PHONE(?:(?:в|на)\\s+телефоне\\s+)?(?:еще\\s+)?(?:не\\s+)?(?:кончил[а-я]+|закончил[а-я]+|забит[а-я]*|заполнен[а-я]*|полн[а-я]*|есть|осталось)(?:\\s+(?:там|еще|ли|в\\s+телефоне|на\\s+телефоне))*)$",
    )

    /** The words of each Settings page, as said (normalized: lower case, ё as е). */
    private val PAGES: List<Pair<QuickSettings, String>> = listOf(
        QuickSettings.WIFI to "wi-?fi|wi\\s+fi|вай-?фай|вай\\s+фай|вайфай[а-я]*|wlan",
        QuickSettings.BLUETOOTH to "bluetooth|блютуз[а-я]*|блютус[а-я]*",
        QuickSettings.BATTERY to "батаре[а-я]*|аккумулятор[а-я]*|энергопотреблени[а-я]*|battery",
        QuickSettings.DISPLAY to "экран[а-я]*|яркост[ьи]|дисплей[а-я]*|display|screen|brightness",
        QuickSettings.SOUND to "звук[а-я]*|sounds?",
        QuickSettings.NOTIFICATIONS to "уведомлени[а-я]*|notifications",
        QuickSettings.APPS to "приложени[яй]|apps|applications",
        QuickSettings.STORAGE to "памят[ьи]|хранилищ[а-я]*|storage",
        QuickSettings.LOCATION to "местоположени[а-я]*|геолокаци[а-я]*|геопозици[а-я]*|gps|location",
        QuickSettings.AIRPLANE to "режим[а-я]*\\s+полета|авиарежим[а-я]*|самолетн[а-я]*\\s+режим[а-я]*|airplane\\s+mode",
        QuickSettings.ACCESSIBILITY to "специальн[а-я]*\\s+возможност[а-я]*|спецвозможност[а-я]*|accessibility",
        QuickSettings.MOBILE_DATA to "мобильн[а-я]*\\s+(?:интернет[а-я]*|данн[а-я]*|сет[а-я]*)|mobile\\s+data",
        QuickSettings.DEVICE_INFO to "(?:сведения|сведенья|информаци[юя])\\s+(?:о|об)\\s+(?:телефоне|устройстве)|о\\s+телефоне|об\\s+устройстве|" +
            "about\\s+(?:the\\s+)?phone|phone\\s+info",
    )

    private val PAGE_WORDS = PAGES.joinToString("|") { "(${it.second})" }

    /** «открой вай-фай», «зайди в настройки батареи», «открой настройки wi-fi», «open bluetooth settings». */
    private val PAGE = re(
        "^(?:открой(?:те)?|открыть|зайди\\s+в|перейди\\s+в|open|go\\s+to)\\s+(?:мне\\s+)?" +
            "(?:(?:настройки|параметры|раздел|пункт|страницу|the|settings(?:\\s+for)?)\\s+)?(?:(?:в|во)\\s+)?" +
            "(?:$PAGE_WORDS)(?:\\s+(?:в\\s+настройках|settings))?$",
    )

    /** Within Settings (the rest of «открой настройки и …»): «найди bluetooth», «зайди в о телефоне», «найди раздел батарея». */
    private val PAGE_IN_SETTINGS = re(
        "^(?:найди|найти|открой|зайди\\s+в|перейди\\s+в|покажи|посмотри|find|open|show|go\\s+to)\\s+(?:мне\\s+)?" +
            "(?:(?:раздел|пункт|страницу|настройки|section|page|the)\\s+)?(?:(?:в|во)\\s+)?(?:$PAGE_WORDS)(?:\\s+(?:в\\s+настройках|settings))?$",
    )

    /** The page whose words [t] holds (the first group of [PAGE_WORDS] that took part). */
    private fun pageOf(m: MatchResult): QuickSettings? {
        // Group 0 is the whole match; the pages' groups follow in [PAGES]' order.
        for ((k, pair) in PAGES.withIndex()) if (m.groups[k + 1] != null) return pair.first
        return null
    }

    /** K56: a Settings page to open ([QuickIntent.SettingsPage]), or null. */
    fun settingsPage(t: String): QuickIntent? =
        PAGE.matchEntire(t)?.let(::pageOf)?.let { QuickIntent.SettingsPage(it) } ?: toggle(t)?.let { QuickIntent.SettingsPage(it, toggle = true) }

    private const val SWITCH = "(?:включи|включить|выключи|выключить|отключи|отключить|подключи|вруби|выруби|активируй|turn\\s+on|turn\\s+off|switch\\s+on|switch\\s+off)"
    private val SWITCHES = listOf(
        QuickSettings.WIFI to re("^$SWITCH\\s+(?:wi-?fi|wi\\s+fi|вай-?\\s?фай|вайфай|интернет)$"),
        QuickSettings.BLUETOOTH to re("^$SWITCH\\s+(?:bluetooth|блютуз|блютус|блю\\s?туз|(?:беспроводные\\s+)?наушники|(?:блютуз\\s+)?колонку)$"),
        QuickSettings.MOBILE_DATA to re("^$SWITCH\\s+(?:мобильн(?:ый|ые)\\s+(?:интернет|данные)|передачу\\s+данных|mobile\\s+data)$"),
        QuickSettings.AIRPLANE to re("^$SWITCH\\s+(?:режим\\s+(?:полета|самолета)|авиарежим|самолетный\\s+режим|airplane\\s+mode)$"),
        QuickSettings.LOCATION to re("^$SWITCH\\s+(?:геолокацию|местоположение|геопозицию|gps|джипиэс)$"),
        QuickSettings.DISPLAY to re(
            "^(?:сделай\\s+)?(?:экран\\s+)?(?:по)?(?:ярче|темнее|светлее)(?:\\s+экран)?$|" +
                "^(?:(?:убавь|прибавь|увеличь|уменьши|поставь|сделай|настрой|измени|добавь|подними|убери)\\s+)?яркость(?:\\s+экрана)?" +
                "(?:\\s+(?:на\\s+(?:максимум|минимум|полную|всю)|(?:по)?(?:больше|меньше|выше|ниже)|(?:на\\s+)?\\d{1,3}\\s*(?:%|процент[а-я]*)?))?$",
        ),
    )

    /** K93: «включи вайфай», «выключи блютуз», «сделай экран ярче»: only its Settings page, never the switch itself (K56). */
    private fun toggle(t: String): QuickSettings? = numbers(t).let { n -> SWITCHES.firstOrNull { it.second.matches(n) }?.first }

    private val TELEGRAM_APP = re("^(?:$TELEGRAM|тг|tg)$")

    /**
     * K56 (D9, D8): a compound request whose rest is a quick command of its own, before K54's compound path gives the
     * rest to the model:
     * - in Settings: «открой настройки и найди сведения о телефоне / версию андроида» → [QuickIntent.AboutPhone];
     *   «открой настройки и найди bluetooth», «в настройках найди раздел батарея» → [QuickIntent.SettingsPage];
     * - in Telegram: «открой телеграм и напиши привет в избранное», «… и отправь себе привет» → [QuickIntent.SendSelf]
     *   («привет», as the user wrote it), which opens Telegram itself and asks on the send button's card as before.
     * A negation or a correction in the rest, another recipient, anything else: null (K54 and the model, as before).
     */
    fun chain(raw: String): QuickIntent? {
        if (raw.length > MAX_COMPOUND_CHARS || '…' in raw || "..." in raw) return null
        val (app, rest) = split(raw) ?: return null
        if (app.settings) {
            val r = strip(norm(rest))
            if (r.isEmpty() || CORRECTION.containsMatchIn(r) || NEGATION.containsMatchIn(r) || FORBIDDEN.containsMatchIn(r) || MULTI.containsMatchIn(r)) return null
            // K84: «открой настройки и найди сколько свободной памяти»: the fact itself, Settings are not needed for it.
            return about(r) ?: (status(r) as? QuickIntent.PhoneStatus)?.copy(viaSettings = true)
                ?: PAGE_IN_SETTINGS.matchEntire(r)?.let(::pageOf)?.let { QuickIntent.SettingsPage(it) }
        }
        if (TELEGRAM_APP.matches(app.name)) {
            val body = rest.trim().trimEnd('.', '!').trim()
            val note = self(body) ?: self("$body в телеграме")
            return note?.takeIf { it !is QuickIntent.SendSelf || it.text.isNotBlank() }
        }
        return null
    }

    /**
     * The opening part of [raw] as [open] reads it and the rest as the user typed it (case kept: a note's text), split at
     * the first joint («и», «,», «потом», «затем») or as «в <приложении> найди …»; null when it does not start so.
     */
    private fun split(raw: String): Pair<QuickIntent.OpenApp, String>? {
        val low = raw.trim().lowercase().replace('ё', 'е')
        val text = raw.trim()
        if (low.length != text.length) return null
        IN_APP.matchEntire(low)?.let { m ->
            val app = open("открой " + strip(norm(m.groupValues[1]))) as? QuickIntent.OpenApp ?: return null
            val r = m.groups[2]?.range ?: return null
            return app to text.substring(r.first, r.last + 1)
        }
        val m = THEN.matchEntire(low) ?: return null
        val head = strip(norm(m.groupValues[1])).trim(',').trim()
        if (NEGATION.containsMatchIn(head) || CORRECTION.containsMatchIn(head)) return null
        val app = open(head) as? QuickIntent.OpenApp ?: return null
        val r = m.groups[2]?.range ?: return null
        return app to text.substring(r.first, r.last + 1)
    }

    // ---- K54: open an app, then more ----------------------------------------------------------------------------------

    /** «затем», «потом», «then» after the joint of a compound request. */
    private const val NEXT = "(?:затем|потом|после\\s+этого|then)"

    /** «<open the app> и / , / потом / затем <the rest>»: the opening part and the rest, split at the first joint. */
    private val THEN = re(
        "^(.+?)(?:\\s*,\\s*(?:(?:и|а|and)\\s+)?(?:$NEXT\\s+)?|\\s+(?:и|а|and)\\s+(?:$NEXT\\s+)?|\\s+$NEXT\\s+)(.+)$",
    )

    /** «в <app> найди …»: the app in the prepositional case, then a verb of looking or going. */
    private val IN_APP = re(
        "^(?:в|во|in)\\s+([а-яa-z0-9][а-яa-z0-9'+&-]*(?:\\s+[а-яa-z0-9][а-яa-z0-9'+&-]*){0,2}?)\\s+" +
            "((?:найди|найти|посмотри|покажи|открой|зайди|перейди|проверь|узнай|включи|выключи|find|show|check|open|look)$E.*)$",
    )

    /**
     * K54: the opening of an app at the start of [message] and the rest of it ([QuickCompound]), or null. Only when the
     * whole message is not a quick command of its own ([parse]), the opening part is one [open] would do, and nothing in
     * the message is a send, a payment, a deletion ([FORBIDDEN]) or a correction; a negation in the opening part too.
     */
    fun compound(message: String): QuickCompound? {
        val raw = Spoken.lead(message)
        if (raw.isEmpty() || raw.length > MAX_COMPOUND_CHARS) return null
        if ('…' in raw || "..." in raw) return null
        if (parse(raw) != null) return null
        val t = strip(norm(raw))
        if (t.isEmpty() || CORRECTION.containsMatchIn(t) || FORBIDDEN.containsMatchIn(t)) return null
        IN_APP.matchEntire(t)?.let { m ->
            val app = open("открой " + m.groupValues[1].trim()) as? QuickIntent.OpenApp ?: return null
            return rest(m.groupValues[2])?.let { QuickCompound(app, it) }
        }
        val m = THEN.matchEntire(t) ?: return null
        val head = m.groupValues[1].trim().trim(',').trim()
        if (NEGATION.containsMatchIn(head)) return null
        val app = open(head) as? QuickIntent.OpenApp ?: return null
        return rest(m.groupValues[2])?.let { QuickCompound(app, it) }
    }

    /** The rest of a compound request, or null when it has no word of its own. */
    private fun rest(s: String): String? = s.trim().trim(',').trim().takeIf { re("[а-яa-z]{2,}").containsMatchIn(it) }

    private const val MAX_COMPOUND_CHARS = 200

    // ---- open an app --------------------------------------------------------------------------------------------------

    private val OPEN = re(
        "^(?:открой(?:те)?|открыть|открывай|запусти(?:те)?|запустить|запускай|вруби|(?:зайди|зайти|заходи|перейди|вернись|войди)\\s+(?:в|на)|го\\s+в|давай\\s+в|хочу\\s+(?:в|на|открыть|зайти\\s+(?:в|на))|найди(?:\\s+мне)?(?=\\s+приложение\\s)|мне\\s+бы|дай(?:\\s+мне)?|open|launch|start|go\\s+to)\\s+" +
            "(?:мне\\s+)?(?:(?:уже|этот|эту|это|быстро|скорее|мой|мою|мои)\\s+)*(?:приложение\\s+|программу\\s+|мессенджер\\s+|прогу\\s+|app\\s+|the\\s+app\\s+|the\\s+)?(.+)$",
    )
    private val SETTINGS = setOf("настройки", "настройках", "параметры", "settings", "налаштування", "настройки телефона", "настройки андроида")

    private val OPENS = re("^(?:откр|найди|хочу\\s+(?:открыть|зайти)|запус|заход|зай|перей|верн|вой|open|launch|start|go)")
    private val IMPERATIVE = re("^(?:закрой|открой|включи|выключи|поставь|найди|сделай|позвони|напиши|иди|ложись|смотри|скажи|дай|возьми|положи|прочитай|нажми|покажи|посмотри|зайди|перейди|проверь)$")

    /** K93: app names a part word of [MORE] would refuse. */
    private val WHOLE = setOf("сообщения", "смс", "контакты", "телефонную книгу")

    /** Words after the verb that make it more than opening an app (a part of it, a chat, a link). */
    private val MORE = re(
        "$B(?:в|во|на|у|с|со|для|про|к|из|от|in|on|with|for|to|from)$E|[,:/@]|\\.[a-z]|$B(?:пункт|раздел|вкладк|страниц|чат|переписк|" +
            "последн|новост|диалог|контакт\\s|сообщени|звонки|историю|настройки\\s|wi-?fi|bluetooth|блютуз|экран)[а-я]*",
    )

    fun open(t: String): QuickIntent? {
        val m = OPEN.matchEntire(t) ?: return null
        var name = m.groupValues[1].trim().removeSuffix(" быстро").removeSuffix(" скорее").removeSuffix(" и открой").removeSuffix(" и запусти")
        // «вруби», «го в», «мне бы», «дай» are said of other things too: only a name the lists know.
        if (!OPENS.containsMatchIn(t)) name = AppNames.find(name)?.takeIf { it.score >= 1.0 }?.app?.say ?: return null
        // Another order inside is no name of an app («открой рот закрой глаза»).
        if (name.split(' ').any { IMPERATIVE.matches(it) || it in setOf("хочу", "хочется", "надо", "нужно", "чтобы", "я") }) return null
        // «открой контакты мамы»: somebody's part of it, not the app.
        if (name.split(' ').drop(1).any { com.phoneuse.agent.skills.KinNames.known(it) }) return null
        if (name in WHOLE) return QuickIntent.OpenApp(name)
        if (name.isEmpty() || name.split(' ').size > 3) return null
        if (name in SETTINGS) return QuickIntent.OpenApp(name, settings = true)
        if (MORE.containsMatchIn(name)) return null
        if (!re("^[а-яa-z0-9][а-яa-z0-9'+&-]*(?:\\s+[а-яa-z0-9][а-яa-z0-9'+&-]*){0,2}$").matches(name)) return null
        return QuickIntent.OpenApp(name)
    }

    private const val MAX_CHARS = 100
}

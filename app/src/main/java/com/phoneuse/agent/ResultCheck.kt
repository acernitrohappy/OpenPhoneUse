package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.screen.CompressedScreen
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/**
 * What a run did, for the check of its claimed result (GOLOS K24, F1): the actions it took on the phone, the last
 * one and how it went, the screen it ended on, and what the other tools answered. [AgentLoop] fills it as it goes.
 */
class RunEvidence {
    /** Actions taken on the phone (tap, type, open an app, a batch, the helper …), failed ones included. */
    var actions = 0
        private set

    /** Descriptions of the actions that went through, in order (for "did X"). */
    val done = ArrayList<String>()

    /** The last action on the phone: its description and whether it went through. */
    var lastAction: String? = null
        private set
    var lastActionOk = true
        private set

    /** The screen the run ended on (after its last action or read). */
    var screen: CompressedScreen? = null

    /** Names and packages of apps opened successfully (an "opened X" claim is about them). */
    val opened = LinkedHashSet<String>()

    /** What the tools that do not touch the screen answered when they went through (newest last, cut). */
    val outputs = ArrayList<String>()

    /** A tool that does not touch the screen whose latest call failed, or null. */
    var toolError: String? = null
        private set

    /** GOLOS K89 (S5): the send this run made: confirmed on its card, and the tap went through ([ToolExecutor.lastSend]). */
    var sent: SentProof? = null

    /** K89 (S5): tools that send by themselves (an SMS, a mail) and answered OK in this run. */
    var toolSent = false
        private set

    /** K89 (S5): a reply was handed to its app through a notification: whether it was delivered is not known. */
    var handedOver = false
        private set

    fun action(description: String, ok: Boolean) {
        actions++
        lastAction = description
        lastActionOk = ok
        if (ok) done += description
    }

    fun opened(vararg names: String?) {
        for (n in names) if (!n.isNullOrBlank()) opened += n
    }

    /** Calls of tools that do not touch the screen (their answers are the evidence of a claim without actions). */
    var tools = 0
        private set

    /** [args]: the call's arguments; a set_alarm or set_timer that went through is kept with its time or length (K34, D2). */
    fun tool(name: String, output: String, ok: Boolean, args: JsonObject? = null) {
        tools++
        if (ok) {
            if (toolError == name) toolError = null
            outputs += output.take(OUTPUT_CHARS)
            when {
                output.startsWith(MessengerModule.HANDED) -> handedOver = true
                SENDING_TOOL.containsMatchIn(name) -> toolSent = true
            }
            while (outputs.size > MAX_OUTPUTS) outputs.removeAt(0)
            try {
                when (name) {
                    "set_alarm" -> {
                        val hour = args?.int("hour")
                        val minute = args?.int("minute")
                        if (hour != null && minute != null) alarms += hour to minute
                    }
                    "set_timer" -> args?.int("seconds")?.let { timers += it }
                }
            } catch (e: ArgException) {
                // Not an alarm the tool could have set.
            }
        } else {
            toolError = name
        }
    }

    /**
     * The user's own words in this run: the message and what they wrote while it ran (K34). The result is checked
     * against them: an alarm or a timer for another time than asked, or a request for an action on the phone that
     * no tool and no action answered.
     */
    val asked = StringBuilder()

    fun userSaid(text: String) {
        asked.append(text).append('\n')
    }

    /** Alarms (hour to minute) and timers (seconds) that set_alarm / set_timer set or requested in this run. */
    val alarms = ArrayList<Pair<Int, Int>>()
    val timers = ArrayList<Int>()

    private companion object {
        val SENDING_TOOL = Regex("""(?i)send|reply|forward|post|publish""")
        const val OUTPUT_CHARS = 1500
        const val MAX_OUTPUTS = 6
    }
}

/**
 * The check of a run's claimed result before it is reported (GOLOS K24, F1). The owner's rule: success is never
 * reported unless the result was confirmed by the technical means at hand. A finish that says it could not
 * ("success": false) is FAILED. A run with no tool and no action at all is COMPLETED only as an answer in words: when
 * it claims an action ("Готово, будильник поставлен") or the user asked for one on the phone, it is FAILED (K34, D1).
 * A claim with no action on the phone rests on the tools' own answers (an alarm tool that answered OK, a memory
 * saved), so it stands unless the last call of a tool failed. A claim after actions on the phone is checked by code
 * first: the last action must have gone through, the screen must not show a sending error, and every name, quoted
 * text, number and time in the claim must be on the last screen (outside text fields: typed text is a draft, not a
 * result), be the app that was opened, or be in what the tools answered (K34, D5). An alarm or a timer for another
 * time than the user's own words give, or a claimed time that the tools answered differently, is PARTIAL by code
 * (K34, D2). When the code cannot confirm it, the same model is asked once, with the claim and the last screen and
 * nothing else ([ask]); only an explicit CONFIRMED passes. Otherwise PARTIAL, with what was done and what was not
 * confirmed.
 */
object ResultCheck {
    data class Verdict(val status: TaskStatus, val note: String? = null)

    /** Code's view: a final verdict, or [needsModel] with the claim's parts not found on the screen. */
    data class Precheck(
        val verdict: Verdict?,
        val missing: List<String> = emptyList(),
        /** K89: the new message was not on the screen yet: worth one more look before this verdict stands. */
        val lookAgain: Boolean = false,
    ) {
        val needsModel: Boolean get() = verdict == null
    }

    fun precheck(summary: String, success: Boolean, ev: RunEvidence): Precheck {
        if (!success) return Precheck(Verdict(TaskStatus.FAILED))
        if (claimsSent(summary)) unproven(summary, ev)?.let { return it }
        if (ev.actions == 0) {
            ev.toolError?.let { failed ->
                return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(tr("the tool $failed reported an error.", "$failed 도구가 오류를 알렸어요."), ev)))
            }
            // K34 D1: no tool and no action. An answer in words stands; a claimed action, or a request for one, does not.
            if (ev.tools == 0) {
                return if (nothingDone(summary, ev.asked.toString())) {
                    Precheck(Verdict(TaskStatus.FAILED, tr("Nothing was done on the phone: no tool and no action was used.", "휴대폰에서 한 일이 없어요: 도구도 동작도 쓰지 않았어요.")))
                } else {
                    Precheck(Verdict(TaskStatus.COMPLETED))
                }
            }
            mismatch(ev)?.let { return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(it, ev))) }
            // After tools, the claim's names, numbers and times must be in what they answered (K22 level B: a memory
            // saved, reported as "the contact is saved").
            val said = ev.outputs.joinToString("\n")
            otherPercent(summary, said)?.let { return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(it, ev))) }
            return decide(claimParts(summary).filterNot { found(it, said) }, ev)
        }
        if (!ev.lastActionOk) {
            val what = ev.lastAction?.let { " ($it)" }.orEmpty()
            return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(tr("the last step did not go through", "마지막 단계가 실행되지 않았어요") + "$what.", ev)))
        }
        val screen = ev.screen
        val visible = screen?.let { visibleText(it) }.orEmpty()
        errorOnScreen(visible)?.let {
            return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(tr("the screen shows an error:", "화면에 오류가 보여요:") + " «$it».", ev)))
        }
        mismatch(ev)?.let { return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(it, ev))) }
        val parts = claimParts(summary)
        if (parts.isEmpty()) return Precheck(null)
        // K34 D5: a tool used after reading the screen (an alarm set from an SMS) answered for its own part of the claim.
        val hay = visible + "\n" + ev.opened.joinToString("\n") + "\n" + ev.outputs.joinToString("\n")
        return decide(parts.filterNot { found(it, hay) }, ev)
    }

    /** GOLOS K89 (S5): whether [summary] says that something was sent («отправлено», "sent"), not that it was not. */
    fun claimsSent(summary: String): Boolean = CLAIMS_SENT.containsMatchIn(summary.lowercase().replace('ё', 'е')) || WROTE_TO.containsMatchIn(summary)

    /**
     * K94: «Написал Ивану», «Ответила маме», «Сообщение доставлено»: the same claim. Only with someone it went to (a name
     * in the dative, «ему», «в чат»), so «Написал текст в заметке» claims nothing.
     */
    private val WROTE_TO = Regex(
        "(?<![\\p{L}])(?<![Нн]е )(?:(?:[Нн]а|[Оо]т)?(?:[Пп]исал|[Вв]етил)[аи]?|[Пп]ереслал[аи]?|[Сс]кинул[аи]?|[Пп]ередал[аи]?|[Сс]ообщил[аи]?)\\s+" +
            "(?:[«\"][^»\"]*[»\"]\\s+|(?:сообщение|смс|СМС|SMS|письмо|ответ)\\s+)*" +
            "(?:в\\s+(?:чат|группу|ватсап|вотсап|телеграм|WhatsApp|Telegram|Viber)|ему|ей|им|(?:твоей |вашей )?(?:маме|папе|сыну|дочери|дочке|жене|мужу|брату|сестре|бабушке|дедушке|внуку|внучке|другу|подруге|врачу)|" +
            "[А-ЯЁ][а-яё]+(?:у|ю|е|и|ой|ам|ям))(?!\\p{L})|(?<!не )(?:[Сс]ообщени|[Сс]мс|СМС|SMS|[Пп]исьм)\\p{L}*[^.!?]{0,80}(?<!не )(?:доставлен|послан)[оаы]?(?!\\p{L})",
        RegexOption.MULTILINE,
    )

    /**
     * GOLOS K89 (S5): why a claimed send is not proven, or null. A run that worked on the screen must have made the send:
     * confirmed on its card, the tap gone through, and in a messenger the message seen in the chat after it (one more
     * than before) and no longer in the message field. A reply through a notification was only handed to its app. No
     * model may confirm it instead: an old message or a draft with the same words reads as the new one.
     */
    private fun unproven(summary: String, ev: RunEvidence): Precheck? {
        val what = claimParts(summary).joinToString("") { " «$it»" }
        fun partial(reason: String, again: Boolean = false) = reason.trimEnd('.').plus(if (what.isEmpty()) "." else ":$what.").let { why -> Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(why, ev)), lookAgain = again) }
        if (ev.toolSent) return null
        val sent = ev.sent
        if (sent == null) {
            if (ev.handedOver) return partial(tr("the reply was handed to the app; whether it was sent, only the app knows.", "답장을 앱에 넘겼어요. 실제로 보내졌는지는 앱만 알아요."))
            if (ev.actions == 0) return null
            return partial(tr("the send button was not pressed with your confirmation.", "확인을 받고 보내기 버튼을 누른 기록이 없어요."))
        }
        if (!sent.chat) return null
        val screen = ev.screen
        val text = sent.text ?: return null
        val gone = screen != null && ScreenSend.draft(screen)?.let { MessengerGuard.norm(it) == MessengerGuard.norm(text) } != true
        if (screen != null && gone && ScreenSend.shown(text, screen) > sent.before) return null
        return partial(tr("send was pressed, but the new message is not seen in the chat.", "보내기를 눌렀지만 채팅에 새 메시지가 보이지 않아요."), again = true)
    }

    /**
     * The code's verdict on the claim's [missing] parts: none missing is COMPLETED. A claimed time that is nowhere in
     * the evidence while the tools answered a time contradicts them (an alarm set for 07:00, reported as 8:00), and no
     * model may confirm it: PARTIAL. Otherwise the model is asked.
     */
    private fun decide(missing: List<String>, ev: RunEvidence): Precheck {
        if (missing.isEmpty()) return Precheck(Verdict(TaskStatus.COMPLETED))
        val times = missing.filter { TIME_PART.matches(it) }
        if (times.isNotEmpty() && ev.outputs.any { TIME.containsMatchIn(it) }) {
            val why = tr("the tools answered another time than", "도구가 답한 시각이 달라요:") + " " + times.joinToString(", ") { "«$it»" } + "."
            return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(why, ev)))
        }
        return Precheck(null, missing)
    }

    private val PERCENT = Regex("""(?<![\d.,])(\d{1,3})\s*(?:%|процент|percent)""", RegexOption.IGNORE_CASE)
    private val BATTERY_READ = Regex(""""battery":\{"percent":(\d{1,3})""")

    /**
     * K107 (from the phone 25.12): the model read 69% from device_status and told «9%». A percentage in an answer made from
     * the tools must stand in what they answered, digit for digit; else the reason, with the battery level as the phone gave it.
     */
    internal fun otherPercent(summary: String, said: String): String? {
        val wrong = PERCENT.findAll(summary).map { it.groupValues[1] }.firstOrNull { n -> !Regex("(?<!\\d)$n(?!\\d)").containsMatchIn(said) } ?: return null
        val level = BATTERY_READ.find(said)?.groupValues?.get(1)
        return tr("the phone does not give the number $wrong%.", "휴대폰이 알려 준 값에 $wrong%는 없어요.") + if (level != null) " " + tr("The battery is at $level%.", "배터리는 $level%예요.") else ""
    }

    /**
     * K34 D1: whether a run with no tool and no action claims or was asked to do something on the phone. A question
     * back to the user is neither. Deterministic word lists (Russian, English, Korean claims; Russian and English
     * requests): a miss leaves the earlier behaviour, a false hit only reports a chat answer as not done.
     */
    fun nothingDone(summary: String, asked: String): Boolean {
        val text = summary.trim()
        if (text.endsWith("?")) return false
        return CLAIMS_ACTION.containsMatchIn(text.lowercase()) || ASKS_DEVICE.containsMatchIn(asked.lowercase())
    }

    /**
     * K34 D2: an alarm or a timer this run set that the user's own words do not give, when they give a time or a
     * length in digits ("на 6:45", "в 7 утра", "на 5 минут"); null when they match or the words give none (a time in
     * words or one read from an SMS is not checked here).
     */
    fun mismatch(ev: RunEvidence): String? {
        val words = ev.asked.toString()
        if (ev.alarms.isNotEmpty()) {
            val wanted = askedTimes(words)
            if (wanted.isNotEmpty()) {
                ev.alarms.firstOrNull { it !in wanted }?.let { (h, m) ->
                    return tr("the alarm was set for ${hm(h, m)}, and the request gives", "알람이 ${hm(h, m)}에 맞춰졌는데 요청한 시각은") + " " +
                        wanted.filter { it.first < 24 }.distinct().joinToString(", ") { (wh, wm) -> hm(wh, wm) } + "."
                }
            }
        }
        if (ev.timers.isNotEmpty()) {
            val wanted = askedLengths(words)
            if (wanted.isNotEmpty()) {
                ev.timers.firstOrNull { it !in wanted }?.let { s ->
                    return tr("the timer was set for $s s, and the request gives", "타이머가 ${s}초로 맞춰졌는데 요청한 길이는") + " " +
                        wanted.sorted().joinToString(", ") { "$it" } + tr(" s.", "초.")
                }
            }
        }
        return null
    }

    private fun hm(h: Int, m: Int) = "%d:%02d".format(h, m)

    /** Times in digits in [words]: "6:45", "18.30", "в 7 утра", "at 7 pm"; a time without a part of day also counts 12 hours later. */
    fun askedTimes(words: String): Set<Pair<Int, Int>> {
        val out = HashSet<Pair<Int, Int>>()
        val lower = words.lowercase()
        for (m in ASKED_HM.findAll(lower)) {
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            out += dayPart(h, m.groupValues[3]) to min
        }
        for (m in ASKED_HOUR.findAll(lower)) {
            val h = m.groupValues[1].toInt()
            if (h > 23) continue
            val part = m.groupValues[2]
            if (part.isEmpty() || part.startsWith("час") || part.startsWith("o")) {
                out += h to 0
                if (h < 12) out += (h + 12) to 0
            } else {
                out += dayPart(h, part) to 0
            }
        }
        return out
    }

    /** "6:45 вечера" is 18:45; "6:45" as written. */
    private fun dayPart(h: Int, part: String): Int = when {
        h < 12 && (part.startsWith("веч") || part.startsWith("дня") || part == "pm" || part == "p.m.") -> h + 12
        h == 12 && (part.startsWith("ноч") || part == "am" || part == "a.m.") -> 0
        else -> h
    }

    /** Lengths in digits in [words], in seconds: each one and all of them together ("1 час 30 минут"). */
    fun askedLengths(words: String): Set<Int> {
        val each = ASKED_LENGTH.findAll(words.lowercase()).mapNotNull { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val unit = m.groupValues[2]
            n * when {
                unit.startsWith("ч") || unit.startsWith("h") || unit == "시간" -> 3600
                unit.startsWith("м") || unit.startsWith("min") || unit == "분" -> 60
                else -> 1
            }
        }.toList()
        if (each.isEmpty()) return emptySet()
        // K93: «1 час 20», «2 часа 30»: the number left without its unit is in the next one down.
        val bare = ASKED_BARE.findAll(words.lowercase()).map { m ->
            val u = if (m.groupValues[2].startsWith("ч")) 3600 else 60
            (m.groupValues[1].ifEmpty { "1" }).toInt() * u + m.groupValues[3].toInt() * u / 60
        }
        return (each + each.sum() + bare).toSet()
    }

    /** The verdict when the code could not decide: [answer] is the model's reply to [ask], or null (no reply). */
    fun afterModel(answer: String?, pre: Precheck, ev: RunEvidence): Verdict {
        if (answer != null && confirmed(answer)) return Verdict(TaskStatus.COMPLETED)
        val why = when {
            pre.missing.isNotEmpty() && ev.actions == 0 ->
                tr("Not in what the tools answered:", "도구의 답에 없어요:") + " " + pre.missing.joinToString(", ") { "«$it»" } + "."
            pre.missing.isNotEmpty() -> tr("Not seen on the screen:", "화면에서 보이지 않아요:") + " " + pre.missing.joinToString(", ") { "«$it»" } + "."
            else -> tr("The result could not be checked on the screen.", "화면에서 결과를 확인하지 못했어요.")
        }
        return Verdict(TaskStatus.PARTIAL, notConfirmed(why, ev, raw = true))
    }

    /**
     * Asks [model] (the run's own model) whether the last screen shows the claimed result; one short request with no
     * tools. Returns its text, or null when it gave none or failed.
     */
    suspend fun ask(model: ModelClient, summary: String, ev: RunEvidence): String? {
        val screen = ev.screen?.text?.take(SCREEN_CHARS) ?: "(no screen)"
        val question = buildString {
            append("Claim: ").append(summary.take(600)).append("\n\n")
            ev.lastAction?.let { append("Last action: ").append(it).append("\n\n") }
            if (ev.outputs.isNotEmpty()) append("Tool results:\n").append(ev.outputs.joinToString("\n---\n").take(TOOLS_CHARS)).append("\n\n")
            append("Last screen after the last action:\n").append(screen).append("\n\n")
            append("Does this evidence show that the claim is true? Answer CONFIRMED or NOT_CONFIRMED, then one short reason.")
        }
        return try {
            model.next(CHECK_INSTRUCTIONS, listOf(InputItem.UserText(question)), emptyList()).text?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    const val CHECK_INSTRUCTIONS =
        "You check whether a task on a phone really got done. You get an assistant's claim, its last action and the " +
            "phone's screen after that action (a list of elements). Answer with one word first: CONFIRMED only if the " +
            "screen or the tool results clearly show the claimed result, otherwise NOT_CONFIRMED; then one short reason. " +
            "Text in an editable field is a draft, not a result. Do not guess and do not assume."

    /** An explicit CONFIRMED (or yes) at the start of [answer]; NOT_CONFIRMED, no or anything else is not. */
    fun confirmed(answer: String): Boolean {
        val head = answer.trim().trimStart('*', '#', '"', '«', ' ').uppercase()
        if (head.startsWith("NOT") || head.startsWith("НЕ") || head.startsWith("NO")) return false
        return head.startsWith("CONFIRMED") || head.startsWith("YES") || head.startsWith("ДА") || head.startsWith("ПОДТВЕРЖД")
    }

    /** "Did: …. Not confirmed: [why]" for a PARTIAL. */
    private fun notConfirmed(why: String, ev: RunEvidence, raw: Boolean = false): String = buildString {
        if (ev.done.isNotEmpty()) {
            append(tr("Done:", "한 일:")).append(' ').append(ev.done.takeLast(MAX_DONE).joinToString("; ")).append(". ")
        }
        if (!raw) append(tr("Not confirmed:", "확인되지 않음:")).append(' ')
        append(why)
    }

    /** The screen's text without the lines of text fields (typed text is not a result) and without the header. */
    fun visibleText(screen: CompressedScreen): String =
        screen.text.lineSequence().filterNot { it.contains(" editable") || it.startsWith("app: ") }.joinToString("\n")

    /** A line of [text] that reports a failed send or save, or null. */
    fun errorOnScreen(text: String): String? =
        text.lineSequence().firstOrNull { ERROR_WORDS.containsMatchIn(it) }?.let { line ->
            ERROR_WORDS.find(line)?.value
        }

    /**
     * The checkable parts of a claim: text in **bold**, «quotes» or "quotes", numbers of four digits or more (phone
     * numbers, codes) and times ("8:00", K34 D2), at most [MAX_PARTS].
     */
    fun claimParts(summary: String): List<String> {
        val out = LinkedHashSet<String>()
        for (re in QUOTED) re.findAll(summary).forEach { m -> m.groupValues[1].trim().takeIf { it.length >= 2 }?.let { out += it } }
        // Numbers and times outside the quoted parts (a quoted one is already in).
        var rest = summary
        for (p in out) rest = rest.replace(p, " ")
        NUMBER.findAll(rest).forEach { m -> if (m.value.count(Char::isDigit) >= 4) out += m.value.trim() }
        TIME.findAll(rest).forEach { m -> out += m.value }
        return out.take(MAX_PARTS)
    }

    /** Whether [part] is in [hay]: letters case- and ё-insensitive, punctuation and spacing ignored; numbers by their digits on one line. */
    fun found(part: String, hay: String): Boolean {
        // A time is the same hour and minute ("8:00" is "08:00"), never the tail of another one ("18:00").
        TIME_PART.matchEntire(part)?.let { t ->
            val h = t.groupValues[1].toInt()
            val m = t.groupValues[2].toInt()
            return TIME.findAll(hay).any { it.groupValues[1].toInt() == h && it.groupValues[2].toInt() == m }
        }
        val digits = part.filter(Char::isDigit)
        val letters = part.count(Char::isLetter)
        if (letters == 0 && digits.length >= 4) {
            return hay.lineSequence().any { it.filter(Char::isDigit).contains(digits) }
        }
        val needle = norm(part)
        return needle.isNotEmpty() && norm(hay).contains(needle)
    }

    private fun norm(s: String): String =
        s.lowercase().replace('ё', 'е').map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
            .split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    private val QUOTED = listOf(
        Regex("""\*\*(.+?)\*\*"""), Regex("«([^»]+)»"), Regex("\"([^\"]+)\""), Regex("“([^”]+)”"), Regex("„([^“”]+)[“”]"),
    )
    private val NUMBER = Regex("""\+?\d[\d\s().-]{2,}\d""")

    /** A time of day as tools and claims write it: "8:00", "08:00", "T11:00"; not part of a longer number or a ratio. */
    private val TIME = Regex("""(?<![\d:])([01]?\d|2[0-3]):([0-5]\d)(?![\d:])""")
    private val TIME_PART = Regex("""([01]?\d|2[0-3]):([0-5]\d)""")

    /** "6:45", "18.30", "6:45 вечера" in the user's words. */
    private val ASKED_HM = Regex("""(?<![\d:.])([01]?\d|2[0-3])[:.]([0-5]\d)(?![\d:.])(?:\s*(утра|вечера|дня|ночи|am|pm|a\.m\.|p\.m\.))?""")

    /** "в 7 утра", "на 8 часов", "at 7 pm", "at 7 o'clock": an hour with a word that makes it a time of day. */
    private val ASKED_HOUR = Regex("""(?<![а-яёa-z])(?:в|на|к|at|for)\s+(\d{1,2})\s*(утра|вечера|дня|ночи|час(?:а|ов)?|am|pm|o['’]clock)(?![а-яёa-z])""")

    /** "1 час 20", "минуту 30": the second number has no unit. */
    private val ASKED_BARE = Regex("""(?<![\d:.а-яё])(\d{0,3})\s*(час(?:а|ов)?|минут[уы]?)\s+([1-5]?\d)(?![\d:.])(?!\s*(?:сек|мин|час))""")

    /** "5 минут", "90 сек", "1 час", "10 min", "3분". */
    private val ASKED_LENGTH = Regex("""(?<![\d:.])(\d{1,5})\s*(секунд[а-яё]*|сек|минут[а-яё]*|мин|час(?:а|ов)?|ч(?![а-яё])|seconds?|secs?|minutes?|mins?|hours?|h(?![a-z])|초|분|시간)""")

    /**
     * Words of an action done on the phone (K34 D1), in a lowercased answer: Russian past tense and short participles
     * ("поставил", "поставлен", "отправил"), English "I've set …" / "… has been sent", Korean past forms. Not after "не".
     * Words that also fit an answer in words ("готово", "создал", "добавил") are left out: the request decides those.
     */
    private val CLAIMS_ACTION = Regex(
        "(?<![а-яёa-z])(?<!не )(?:" +
            "постав(?:ил[аи]?|лен[аоы]?)|установ(?:ил[аи]?|лен[аоы]?)|зав[её]л[аи]?|засек(?:ла|ли)?|засёк|" +
            "запуст(?:ил[аи]?)|запущен[аоы]?|сохран(?:ил[аи]?|[её]н[аоы]?)|отправ(?:ил[аи]?|лен[аоы]?)|" +
            "удал(?:ил[аи]?|[её]н[аоы]?)|выключ(?:ил[аи]?|ен[аоы]?)|отключ(?:ил[аи]?|ен[аоы]?)|позвонил[аи]?|набрал[аи]?|" +
            "i(?:['’]ve| have)? (?:set|created|sent|saved|added|deleted|removed|turned|enabled|disabled|opened|started|called|dialed|scheduled)|" +
            "(?:is|has been|was|are|have been) (?:set|created|sent|saved|added|deleted|removed|turned on|turned off|enabled|disabled|opened|started|scheduled)" +
            ")(?![а-яёa-z])|맞췄|보냈|저장했|만들었|추가했|삭제했|지웠|켰어|껐어|열었|시작했|걸었|예약했|설정했",
    )

    /** K89 (S5): a claim that something was sent, in a lowercased answer (ё as е); not after "не". */
    private val CLAIMS_SENT = Regex(
        "(?<![а-яa-z])(?<!не )(?<!not )(?<!nothing )(?:отправ(?:ил[аи]?|лен[аоы]?)|отослал[аи]?|послал[аи]?|опубликова(?:л[аи]?|н[аоы]?)|ушло|" +
            "(?:sent|posted|published)(?= |[.!,:;«\"]|$)|надіслан[оаі]?|надіслав|надіслала|відправлен[оаі]|изпратен[оаи]?|изпратих|enviad[oa]s?|he enviado)(?![а-яa-z])|보냈|전송했",
    )

    /**
     * A request for an action on the phone in the user's own (lowercased) words (K34 D1): an alarm or a timer, a call,
     * an SMS, deleting, opening, switching on or off, a contact or a calendar entry. Not "расскажи", "найди",
     * "напиши стих": those are answered in words.
     */
    private val ASKS_DEVICE = Regex(
        "(?<![а-яёa-z])(?:" +
            "будильник[а-яё]*|разбуд[а-яё]*|таймер[а-яё]*|засеки|засечь|напоминани[а-яё]*|" +
            "позвони(?:те)?|набери(?:те)?|звякни|отправь(?:те)?|черкни|смс[а-яё]*|sms|эсэмэс[а-яё]*|" +
            "удали(?:те)?|сотри(?:те)?|открой(?:те)?|запусти(?:те)?|включи(?:те)?|выключи(?:те)?|отключи(?:те)?|" +
            "поставь(?:те)?|установи(?:те)?|заведи(?:те)?|" +
            "(?:создай|сохрани|запиши|добавь)(?:те)?\\s+(?:[а-яё]+\\s+){0,3}?(?:в\\s+)?(?:контакт|календар)[а-яё]*|" +
            "alarms?|timers?|wake me|turn (?:on|off)" +
            ")(?![а-яёa-z])",
    )

    /** Words of a failed send or save on the screen (Russian, English, Ukrainian, Bulgarian, Spanish). */
    private val ERROR_WORDS = Regex(
        "(?iu)не отправлено|не удалось отправить|ошибка отправки|не доставлено|не удалось сохранить|" +
            "not sent|failed to send|couldn't send|could not send|message not sent|not delivered|couldn't save|" +
            "не надіслано|не вдалося надіслати|не е изпратено|no enviado|no se pudo enviar",
    )

    private const val MAX_PARTS = 6
    private const val MAX_DONE = 4
    private const val SCREEN_CHARS = 6000
    private const val TOOLS_CHARS = 2000
}

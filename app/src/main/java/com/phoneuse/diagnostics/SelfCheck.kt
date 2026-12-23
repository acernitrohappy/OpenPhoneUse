package com.phoneuse.diagnostics

import com.phoneuse.agent.DeviceController
import com.phoneuse.agent.GlobalAction
import com.phoneuse.agent.MessengerGuard
import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.ServiceUnavailableException
import com.phoneuse.agent.intent.FuzzyIntent
import com.phoneuse.agent.SettleKind
import com.phoneuse.i18n.tr
import com.phoneuse.screen.TreeCompressor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** S1: what the system says of GOLOS's service and permissions. */
data class AccessState(
    /** The accessibility service is switched on in the system settings. */
    val accessibilityOn: Boolean,
    /** …and connected to GOLOS now (it can read the screen). */
    val accessibilityConnected: Boolean,
    val notificationAccess: Boolean,
    val postNotifications: Boolean,
    val microphone: Boolean,
    val batteryUnrestricted: Boolean,
)

/**
 * S6: one record of the crash journal (K28) or of a process exit (K47), already free of content (see CrashJournal).
 * [stack]: its details (K51: a native crash's library and signal are read from there).
 */
data class JournalEntry(val at: Long, val kind: String, val where: String, val error: String, val stack: String = "")

/**
 * GOLOS K49 «Самопроверка»: the scenarios S1–S7 (and S9, K77) run one after another on the phone, each with its own time and
 * failure; a scenario that fails is written down and the next one runs. The parts come in as functions (the real
 * ones in app/AndroidSelfCheck), so the order, the checks and the report are tested without Android.
 *
 * Nothing here sends, types into a message field, changes a setting or removes anything: S2 opens the system
 * Settings and reads them, S3 only parses phrases, S4 is [TelegramDryRun], S5 runs the local model against a sandbox
 * phone ([ModelSandbox]), S6 reads the app's own journal, S9 hears recordings made in memory ([VoiceLoopback]).
 */
class SelfCheck(
    private val appVersion: String,
    private val phone: () -> PhoneInfo,
    private val access: () -> AccessState,
    private val device: DeviceController,
    /** The package of the system Settings app (the one Settings.ACTION_SETTINGS opens), or null. */
    private val settingsPackage: () -> String?,
    /** S5, or null when no local model is installed. */
    private val model: (suspend () -> ScenarioResult)? = null,
    private val journal: () -> List<JournalEntry> = { emptyList() },
    private val windows: (suspend () -> List<WindowLine>?)? = null,
    /** S7 (K57): the message journal's counts of the last day, or null where there is none (skipped). */
    private val messages: (suspend () -> com.phoneuse.digest.JournalHealth)? = null,
    /** S9 (K77): the local recognition on the local voice's recordings ([VoiceLoopback]), or null where there is none (skipped). */
    private val voice: (suspend () -> ScenarioResult)? = null,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Runs [scenarios] in order. [onStart] is told each one as it begins (the progress line and the step journal),
     * [onResult] each result as it comes (a Stop keeps those that are done).
     */
    suspend fun run(
        scenarios: List<Scenario> = Scenario.entries,
        previousStop: Scenario? = null,
        onStart: (Scenario) -> Unit = {},
        onResult: (ScenarioResult) -> Unit = {},
    ): SelfCheckReport {
        val results = ArrayList<ScenarioResult>()
        for (s in scenarios) {
            onStart(s)
            val started = clock()
            val r = try {
                scenario(s, started)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceUnavailableException) {
                ScenarioResult(s, CheckMark.FAIL, clock() - started, tr("The accessibility service is off", "접근성 서비스가 꺼져 있어요"))
            } catch (e: Exception) {
                ScenarioResult(s, CheckMark.FAIL, clock() - started, tr("Error: ${e.javaClass.simpleName}", "오류: ${e.javaClass.simpleName}"))
            }
            results += r
            onResult(r)
        }
        return report(results, stopped = false, previousStop = previousStop)
    }

    /** The report of [results] (also of a stopped run's). */
    fun report(results: List<ScenarioResult>, stopped: Boolean, previousStop: Scenario? = null): SelfCheckReport =
        SelfCheckReport(appVersion, runCatching { phone() }.getOrElse { PhoneInfo("?", "?", "?", 0) }, wallClock(), results, stopped, previousStop)

    private suspend fun scenario(s: Scenario, started: Long): ScenarioResult = when (s) {
        Scenario.ACCESS -> timed(s, started, access())
        Scenario.SCREEN -> screen(started)
        Scenario.QUICK -> timed(s, started, quickLines().let { (summary, lines) -> liveLines().let { (live, more) -> "$summary · $live" to lines + more + voiceLines() } })
        Scenario.TELEGRAM -> {
            if (!access().accessibilityConnected) {
                ScenarioResult(s, CheckMark.FAIL, clock() - started, tr("The accessibility service is not connected", "접근성 서비스가 연결되어 있지 않아요"))
            } else {
                val (mark, summary, lines) = TelegramDryRun(device, pause, windows).run()
                ScenarioResult(s, mark, clock() - started, summary, lines)
            }
        }
        Scenario.MODEL -> model?.invoke()?.copy(ms = clock() - started)
            ?: ScenarioResult(s, CheckMark.SKIP, clock() - started, tr("No local model is downloaded: skipped", "로컬 모델이 없어 건너뛰었어요"))
        Scenario.JOURNAL -> timed(s, started, journalLines(journal()))
        Scenario.MESSAGES -> messages?.invoke()?.let { timed(s, started, messageLines(it)) }
            ?: ScenarioResult(s, CheckMark.SKIP, clock() - started, tr("No message journal here: skipped", "메시지 기록이 없어 건너뛰었어요"))
        Scenario.VOICE -> voice?.invoke()?.copy(ms = clock() - started)
            ?: ScenarioResult(s, CheckMark.SKIP, clock() - started, tr("No local voice models: skipped", "로컬 음성 모델이 없어 건너뛰었어요"))
    }

    private fun timed(s: Scenario, started: Long, body: Pair<String, List<CheckLine>>): ScenarioResult {
        val lines = body.second
        return ScenarioResult(s, CheckMark.worst(lines.mapNotNull { it.mark }.ifEmpty { listOf(CheckMark.OK) }), clock() - started, body.first, lines)
    }

    private fun timed(s: Scenario, started: Long, a: AccessState): ScenarioResult {
        val (summary, lines) = accessLines(a)
        return timed(s, started, summary to lines)
    }

    // ---- S2: the system Settings' screen ---------------------------------------------------------------------------

    private suspend fun screen(started: Long): ScenarioResult {
        val s = Scenario.SCREEN
        if (!access().accessibilityConnected) {
            return ScenarioResult(s, CheckMark.FAIL, clock() - started, tr("The accessibility service is not connected", "접근성 서비스가 연결되어 있지 않아요"))
        }
        val pkg = settingsPackage() ?: return ScenarioResult(s, CheckMark.FAIL, clock() - started, tr("The Settings app was not found", "설정 앱을 찾지 못했어요"))
        val lines = ArrayList<CheckLine>()
        if (!device.launchApp(pkg, fresh = true)) return ScenarioResult(s, CheckMark.FAIL, clock() - started, tr("Settings did not open", "설정이 열리지 않았어요"))
        device.settleAfterAction(null, SettleKind.APP)
        var snap = device.snapshot()
        var looks = 0
        while (looks < LOOKS && (snap.packageName != pkg || TreeCompressor.compress(snap).elements.isEmpty())) {
            looks++
            pause(LOOK_MS)
            snap = device.snapshot()
        }
        val screen = TreeCompressor.compress(snap)
        val nodes = snap.roots.sumOf { TelegramDryRun.count(it) }
        lines += CheckLine(tr("Expected package: $pkg · in front: ${snap.packageName ?: "none"}", "기대한 패키지: $pkg · 앞의 패키지: ${snap.packageName ?: "없음"}"), if (snap.packageName == pkg) CheckMark.OK else CheckMark.FAIL)
        lines += CheckLine(tr("Windows: ${snap.roots.size} · nodes: $nodes · elements after compression: ${screen.elements.size}", "창: ${snap.roots.size} · 노드: $nodes · 압축 뒤 요소: ${screen.elements.size}"), if (screen.elements.isNotEmpty()) CheckMark.OK else CheckMark.FAIL)
        if (snap.truncated) lines += CheckLine(tr("The read stopped early (time or size limit)", "읽기가 일찍 멈췄어요 (시간 또는 크기 한도)"), CheckMark.WARN)
        // Back out of Settings (GOLOS comes back to the front at the end of the run anyway).
        if (snap.packageName == pkg) device.globalAction(GlobalAction.BACK)
        val mark = CheckMark.worst(lines.mapNotNull { it.mark })
        val summary = when {
            screen.elements.isEmpty() -> tr("Lucirion Voice cannot see the Settings screen (elements: 0)", "Lucirion Voice가 설정 화면을 보지 못해요 (요소: 0)")
            snap.packageName != pkg -> tr("Another app was in front", "다른 앱이 앞에 있었어요")
            else -> tr("Settings read: ${screen.elements.size} elements", "설정을 읽었어요: 요소 ${screen.elements.size}개")
        }
        return ScenarioResult(s, mark, clock() - started, summary, lines)
    }

    companion object {
        const val LOOK_MS = 600L
        const val LOOKS = 4

        // ---- S1 --------------------------------------------------------------------------------------------------

        fun accessLines(a: AccessState): Pair<String, List<CheckLine>> {
            val service = when {
                a.accessibilityConnected -> CheckLine(tr("Accessibility service: connected", "접근성 서비스: 연결됨"), CheckMark.OK)
                a.accessibilityOn -> CheckLine(tr("Accessibility service: on, but not connected (turn it off and on again)", "접근성 서비스: 켜져 있지만 연결되지 않았어요 (껐다 다시 켜 주세요)"), CheckMark.FAIL)
                else -> CheckLine(tr("Accessibility service: off", "접근성 서비스: 꺼짐"), CheckMark.FAIL)
            }
            fun line(ok: Boolean, yes: String, no: String) = CheckLine(if (ok) yes else no, if (ok) CheckMark.OK else CheckMark.WARN)
            val lines = listOf(
                service,
                line(a.notificationAccess, tr("Notification access: allowed", "알림 읽기: 허용됨"), tr("Notification access: not allowed", "알림 읽기: 허용 안 됨")),
                line(a.postNotifications, tr("Showing notifications: allowed", "알림 표시: 허용됨"), tr("Showing notifications: not allowed", "알림 표시: 허용 안 됨")),
                line(a.microphone, tr("Microphone: allowed", "마이크: 허용됨"), tr("Microphone: not allowed", "마이크: 허용 안 됨")),
                line(a.batteryUnrestricted, tr("Battery: unrestricted", "배터리: 제한 없음"), tr("Battery: optimized (long tasks may be cut off)", "배터리: 최적화됨 (긴 작업이 끊길 수 있어요)")),
            )
            val missing = lines.count { it.mark != CheckMark.OK }
            val summary = if (missing == 0) tr("Everything is allowed", "모두 허용됨") else tr("Not ready: $missing", "준비 안 됨: $missing")
            return summary to lines
        }

        // ---- S3 --------------------------------------------------------------------------------------------------

        /** A phrase of S3 and the kind of quick command it must be read as. */
        data class Phrase(val text: String, val expected: String)

        /** The phrases S3 recognizes (only recognizes: nothing is run). */
        val PHRASES = listOf(
            Phrase("поставь таймер на 5 минут", "timer"),
            Phrase("поставь будильник на 7 утра", "alarm"),
            Phrase("открой настройки", "settings"),
            Phrase("отправь в телеграме мне самому слово тест", "self"),
            Phrase("отправь мне в телеграм самому слово тест", "self"),
            // K84 (D1): the fact itself, without scrolling Settings.
            Phrase("открой настройки и найди сколько свободной памяти", "status"),
        )

        /** The kind of [intent] as S3 compares it. */
        fun kind(intent: QuickIntent?): String? = when (intent) {
            null -> null
            is QuickIntent.Timer -> "timer"
            is QuickIntent.Alarm -> "alarm"
            is QuickIntent.OpenApp -> if (intent.settings) "settings" else "open"
            is QuickIntent.SendSelf -> "self"
            is QuickIntent.ReadMessages -> "read"
            is QuickIntent.Call -> "call"
            is QuickIntent.Flashlight -> "flashlight"
            is QuickIntent.Volume -> "volume"
            QuickIntent.Time -> "time"
            QuickIntent.Date -> "date"
            QuickIntent.AboutPhone -> "about"
            is QuickIntent.SettingsPage -> "page"
            is QuickIntent.PhoneStatus -> "status"
            else -> "other" // K93: the kinds no phrase of S3 expects
        }

        /** What [intent] would do, in words for the report (the phrases are fixed test phrases, never the user's). */
        fun describe(intent: QuickIntent?): String = when (intent) {
            null -> tr("not recognised: goes to the model", "인식 안 됨: 모델로 가요")
            is QuickIntent.Timer -> tr("timer, ${intent.seconds} s", "타이머, ${intent.seconds}초")
            is QuickIntent.Alarm -> intent.inSeconds?.let { tr("alarm in $it s", "${it}초 뒤 알람") } ?: run {
                val at = "%d:%02d".format(intent.hour, intent.minute)
                tr("alarm at $at", "$at 알람")
            }
            is QuickIntent.OpenApp -> if (intent.settings) tr("open the Settings app", "설정 앱 열기") else tr("open an app", "앱 열기")
            is QuickIntent.SendSelf -> tr("note to Saved Messages (${intent.app}): «${intent.text}»", "저장된 메시지에 메모 (${intent.app}): «${intent.text}»")
            else -> kind(intent).orEmpty()
        }

        fun quickLines(phrases: List<Phrase> = PHRASES): Pair<String, List<CheckLine>> {
            val lines = phrases.map { p ->
                val intent = runCatching { QuickIntent.parse(p.text) }.getOrNull()
                val got = kind(intent)
                val guard = if (p.expected == "self") {
                    val task = runCatching { MessengerGuard.parse(p.text) }.getOrNull()
                    if (task?.self == true) tr(" · guard: Saved Messages", " · 보호: 저장된 메시지") else tr(" · guard: no task", " · 보호: 작업 없음")
                } else {
                    ""
                }
                val mark = when (got) {
                    p.expected -> CheckMark.OK
                    null -> CheckMark.WARN
                    else -> CheckMark.FAIL
                }
                CheckLine("«${p.text}» → ${describe(intent)}$guard", mark)
            }
            val ok = lines.count { it.mark == CheckMark.OK }
            return tr("Recognised: $ok of ${lines.size}", "인식: ${lines.size}개 중 $ok") to lines
        }

        /**
         * GOLOS K71: live speech as recognition writes it (slips in app names, polite words, another word order): how many
         * the code does without the model, by the exact rules (K43–K70) or by the fuzzy layer ([FuzzyIntent]). Only read.
         */
        val LIVE = listOf(
            "эй голос, найди пожалуйста в ю тубе кофе", "найди кофе в ютубе", "поищи на ютубе мультики", "открой инстограм",
            "открой воцап", "запусти ю туб", "открой тик ток", "открой тг", "зайди в настройки вай фая", "открой блю туз",
            "маме позвони", "сколько щас времени", "включи котиков на ютубе", "гугли рецепт блинов", "позвони мамочке пожалуйста",
        )

        /**
         * K76: the last phrases the local voice heard ([com.phoneuse.voice.VoiceTrace]), counts only: how long, how many
         * words each pass found, which was taken, why listening ended. Empty when nothing was said by the local voice.
         */
        fun voiceLines(phrases: List<com.phoneuse.voice.VoiceTrace.Phrase> = com.phoneuse.voice.VoiceTrace.last()): List<CheckLine> {
            if (phrases.isEmpty()) return emptyList()
            val out = ArrayList<CheckLine>()
            out += CheckLine(tr("Local voice, last phrases (counts only):", "로컬 음성, 최근 문장 (개수만):"))
            for (p in phrases) {
                val sec = "%.1f".format(p.speechMs / 1000.0)
                val end = when (p.end) {
                    com.phoneuse.voice.VoiceTrace.End.PAUSE -> tr("pause", "멈춤")
                    com.phoneuse.voice.VoiceTrace.End.RELEASED -> tr("button released", "버튼 놓음")
                    com.phoneuse.voice.VoiceTrace.End.STOPPED -> tr("stopped", "중지")
                    com.phoneuse.voice.VoiceTrace.End.TOO_LONG -> tr("too long", "너무 김")
                }
                val second = p.secondWords?.let { tr("2nd pass $it words", "2차 $it 단어") } ?: tr("no 2nd pass", "2차 없음")
                val taken = when (p.taken) {
                    null -> tr("1st", "1차")
                    com.phoneuse.voice.SecondPass.Source.SECOND_PASS -> tr("2nd", "2차")
                    else -> tr("1st", "1차")
                }
                val mark = if (p.secondWords != null && p.secondWords < p.firstWords) CheckMark.WARN else null
                out += CheckLine(tr("$sec s · end: $end · 1st pass ${p.firstWords} words · $second · taken: $taken", "$sec 초 · 끝: $end · 1차 ${p.firstWords} 단어 · $second · 사용: $taken"), mark)
            }
            return out
        }

        /** K71: S3's lines for [LIVE]: caught by the exact rules, by the fuzzy layer (done or asked first), or the model's. */
        fun liveLines(phrases: List<String> = LIVE): Pair<String, List<CheckLine>> {
            var exact = 0
            var fuzzy = 0
            val lines = phrases.map { p ->
                val rules = runCatching { FuzzyIntent.byRules(p) }.getOrDefault(false)
                val guess = if (rules) null else runCatching { FuzzyIntent.understand(p) }.getOrNull()
                val (text, mark) = when {
                    rules -> {
                        exact++
                        tr("exact rule", "정확한 규칙") to CheckMark.OK
                    }
                    guess != null && guess.question != null -> {
                        fuzzy++
                        tr("fuzzy, asks first: ${guess.question}", "유사 인식, 먼저 물어봄: ${guess.question}") to CheckMark.OK
                    }
                    guess != null -> {
                        fuzzy++
                        val score = "%.2f".format(guess.score)
                        tr("fuzzy ($score): «${guess.phrase}»", "유사 인식 ($score): «${guess.phrase}»") to CheckMark.OK
                    }
                    else -> tr("not recognised: goes to the model", "인식 안 됨: 모델로 가요") to CheckMark.WARN
                }
                CheckLine("«$p» → $text", mark)
            }
            val caught = exact + fuzzy
            return tr("live phrases without the model: $caught of ${phrases.size} (exact rules: $exact)", "모델 없이 처리한 실제 말: ${phrases.size}개 중 $caught (정확한 규칙: $exact)") to lines
        }

        // ---- S6 --------------------------------------------------------------------------------------------------

        /** The last [MAX_JOURNAL] records: time, kind, place and the error's class (the journal holds no content). */
        fun journalLines(entries: List<JournalEntry>): Pair<String, List<CheckLine>> {
            if (entries.isEmpty()) return tr("The journal is empty", "기록이 비어 있어요") to emptyList()
            val sorted = entries.sortedByDescending { it.at }
            val crashes = entries.count { it.kind == "crash" }
            val exits = entries.count { it.kind == "exit" }
            val caught = entries.size - crashes - exits
            val shown = sorted.take(MAX_JOURNAL)
            // K72: the newest native crash and the newest ANR shown also bring their digest (thread, top frames).
            val digested = DIGESTED.mapNotNull { where -> shown.firstOrNull { it.where == where } }.toSet()
            val lines = shown.flatMap { e ->
                val mark = when (e.kind) {
                    "crash" -> CheckMark.FAIL
                    "exit" -> CheckMark.WARN
                    else -> null
                }
                // K51: a native crash shows its library and signal (or «трасса недоступна») and the task it cut.
                val words = com.phoneuse.crash.ExitReasons.journalLine(e.where, e.error, e.stack)
                val line = CheckLine(SelfCheckReport.time(e.at) + " " + ReportPrivacy.scrub("${e.kind} ${e.where}: $words", MAX_LINE), mark)
                val digest = if (e in digested) digestLines(e.stack) else emptyList()
                listOf(line) + digest
            }
            val summary = tr("Records: ${entries.size} (crashes: $crashes, process exits: $exits, caught errors: $caught)", "기록: ${entries.size} (충돌: $crashes, 프로세스 종료: $exits, 잡은 오류: $caught)")
            // The journal is a report of the past, not a failure of this check: the worst it says is a warning.
            return summary to lines.map { if (it.mark == CheckMark.FAIL) it.copy(mark = CheckMark.WARN) else it }
        }

        const val MAX_JOURNAL = 6

        /** K72: the records whose digest S6 shows (the newest of each). */
        private val DIGESTED = listOf("exit.CRASH_NATIVE", "exit.ANR")

        /** K72: at most this many lines of a digest in S6 and the report. */
        const val MAX_DIGEST_LINES = 20

        /** K72: a record's digest ([com.phoneuse.crash.CrashDigest]) as S6's lines under it, «↳ …», cleaned like the rest. */
        fun digestLines(stack: String): List<CheckLine> =
            com.phoneuse.crash.CrashDigest.linesOf(stack).take(MAX_DIGEST_LINES).map { CheckLine("↳ " + ReportPrivacy.scrub(it, MAX_LINE)) }

        // ---- S7 --------------------------------------------------------------------------------------------------

        /** K57: records of the last day by app, what was dropped (codes, bank) and how many repeats were skipped. Counts only. */
        fun messageLines(h: com.phoneuse.digest.JournalHealth): Pair<String, List<CheckLine>> {
            val total = h.perApp.sumOf { it.second }
            val apps = h.perApp.joinToString(", ") { "${it.first} ${it.second}" }.ifEmpty { "—" }
            val lines = listOf(
                CheckLine(
                    tr("Records in the last 24 h: $total ($apps)", "최근 24시간 기록: $total ($apps)"),
                    if (total > 0 || h.accessOn) CheckMark.OK else CheckMark.WARN,
                ),
                CheckLine(tr("Not kept: codes and passwords ${h.otp}, bank ${h.bank} · repeats skipped: ${h.dup}", "보관 안 함: 인증번호·비밀번호 ${h.otp}, 은행 ${h.bank} · 건너뛴 반복: ${h.dup}")),
                if (h.accessOn) {
                    CheckLine(tr("Notification access: allowed", "알림 읽기: 허용됨"), CheckMark.OK)
                } else {
                    CheckLine(tr("Notification access: not allowed, the journal gets nothing", "알림 읽기: 허용 안 됨, 기록이 쌓이지 않아요"), CheckMark.WARN)
                },
            )
            return tr("Journal: $total records in 24 h", "기록: 24시간 동안 ${total}건") to lines
        }

        /**
         * K51: room for the reason, the task with its brain and engine, the library and the signal. K53: and the kept
         * abort message («· причина: …», up to ExitReasons.MAX_ABORT).
         */
        const val MAX_LINE = 480
    }
}

package com.phoneuse.crash

import com.phoneuse.i18n.tr

/**
 * One past end of the app's process as the system remembers it (android.app.ApplicationExitInfo), copied into plain
 * fields so that the choice and the wording below run without Android (GOLOS K47).
 */
data class ExitRecord(
    /** When the process died (ms). */
    val at: Long,
    val reason: Int,
    /** The exit code, or the signal for [ExitReasons.SIGNALED] and [ExitReasons.CRASH_NATIVE]. */
    val status: Int,
    /** How important the process was then: [ExitReasons.FOREGROUND] is on screen. */
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    /** The system's own words; cut and cleaned by [ExitReasons.description]. */
    val description: String?,
    val process: String,
    /** The head of the native or ANR trace ([ExitReasons.traceHead]); null when there is none. */
    val trace: String? = null,
)

/** A task that was running when the previous process ended: when it started and where its model ran (RunPlace name). */
data class TaskMark(val startedAt: Long, val brain: String?)

/**
 * GOLOS K47: the ends of the process that no Java error explains (a native crash in LiteRT or onnx, low memory, a kill
 * by ColorOS), read from the system at every start and written to the crash journal. Pure: AppExits reads the system
 * and calls this.
 *
 * Privacy as in [CrashJournal]: the system's description is cut and loses everything after the first ':' for a Java
 * crash (that part is the error's message); of a trace only library names, signal names and code frames are kept,
 * never an abort message or a window title.
 */
object ExitReasons {
    // The values of ApplicationExitInfo.REASON_* (API 30+; FREEZER and the package ones are newer, same numbers).
    const val UNKNOWN = 0
    const val EXIT_SELF = 1
    const val SIGNALED = 2
    const val LOW_MEMORY = 3
    const val CRASH = 4
    const val CRASH_NATIVE = 5
    const val ANR = 6
    const val INITIALIZATION_FAILURE = 7
    const val PERMISSION_CHANGE = 8
    const val EXCESSIVE_RESOURCE_USAGE = 9
    const val USER_REQUESTED = 10
    const val USER_STOPPED = 11
    const val DEPENDENCY_DIED = 12
    const val OTHER = 13
    const val FREEZER = 14
    const val PACKAGE_STATE_CHANGE = 15
    const val PACKAGE_UPDATED = 16

    // ActivityManager.RunningAppProcessInfo.IMPORTANCE_*.
    const val FOREGROUND = 100
    const val FOREGROUND_SERVICE = 125
    const val TOP_SLEEPING = 150
    const val VISIBLE = 200
    const val PERCEPTIBLE = 230
    const val CANT_SAVE_STATE = 270
    const val SERVICE = 300
    const val CACHED = 400
    const val GONE = 1000

    const val MAX_TRACE = 2048
    const val MAX_DESCRIPTION = 160
    private const val MAX_TRACE_LINES = 40
    private const val MAX_SYMBOL = 100

    /** The system's name of [reason], for the record's "where". */
    fun code(reason: Int): String = when (reason) {
        UNKNOWN -> "UNKNOWN"
        EXIT_SELF -> "EXIT_SELF"
        SIGNALED -> "SIGNALED"
        LOW_MEMORY -> "LOW_MEMORY"
        CRASH -> "CRASH"
        CRASH_NATIVE -> "CRASH_NATIVE"
        ANR -> "ANR"
        INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        USER_REQUESTED -> "USER_REQUESTED"
        USER_STOPPED -> "USER_STOPPED"
        DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        OTHER -> "OTHER"
        FREEZER -> "FREEZER"
        PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        else -> "REASON_$reason"
    }

    /**
     * An end the owner caused or that is part of normal work, left out of the journal: the user closed or stopped the
     * app, the app ended itself without an error (status 0), or an update or a change of the app replaced it.
     */
    fun isNormal(r: ExitRecord): Boolean = when (r.reason) {
        USER_REQUESTED, USER_STOPPED, PACKAGE_UPDATED, PACKAGE_STATE_CHANGE -> true
        EXIT_SELF -> r.status == 0
        else -> false
    }

    /** Whether the system keeps a trace worth a look for [reason] (a tombstone or the ANR's thread dump). */
    fun keepsTrace(reason: Int): Boolean = reason == CRASH_NATIVE || reason == ANR

    /**
     * What goes to the journal from [records] (any order): the ends after [lastSeen] that are not [isNormal], oldest
     * first, each with its task note. The task note goes on the first end at or after [mark]'s start (the one that cut
     * that task); with no mark, when the app found an interrupted request ([interrupted]), on the newest end of all
     * if it is kept (its brain is then unknown).
     */
    fun plan(records: List<ExitRecord>, lastSeen: Long, mark: TaskMark?, interrupted: Boolean): List<Pair<ExitRecord, TaskMark?>> {
        val fresh = records.filter { it.at > lastSeen }.sortedBy { it.at }
        val cut: ExitRecord? = when {
            mark != null -> fresh.firstOrNull { it.at >= mark.startedAt }
            interrupted -> fresh.lastOrNull()
            else -> null
        }
        val note = mark ?: TaskMark(0, null)
        return fresh.filter { !isNormal(it) }.map { it to (if (it === cut) note else null) }
    }

    /** The newest end the system listed, to start from next time. */
    fun seenUntil(records: List<ExitRecord>, lastSeen: Long): Long = maxOf(lastSeen, records.maxOfOrNull { it.at } ?: lastSeen)

    /** [reason] in words, one line with no '.' or ':' (the journal's short line keeps it whole). */
    fun reasonText(reason: Int): String = when (reason) {
        CRASH_NATIVE -> tr("Native crash (C/C++ library)", "네이티브 오류(C/C++ 라이브러리)")
        CRASH -> tr("Java crash", "자바 오류")
        ANR -> tr("The app did not respond (ANR)", "앱이 응답하지 않음(ANR)")
        LOW_MEMORY -> tr("The system ended the app for lack of memory", "메모리가 부족해 시스템이 앱을 종료함")
        SIGNALED -> tr("The system ended the app with a signal", "시스템이 신호로 앱을 종료함")
        EXCESSIVE_RESOURCE_USAGE -> tr("Ended for using too much CPU or battery", "CPU나 배터리를 너무 많이 써서 종료됨")
        FREEZER -> tr("Ended while frozen by the system", "시스템이 멈춰 둔 상태에서 종료됨")
        INITIALIZATION_FAILURE -> tr("The app failed to start", "앱 시작 실패")
        PERMISSION_CHANGE -> tr("Ended after a permission change", "권한 변경 후 종료됨")
        DEPENDENCY_DIED -> tr("Ended because a process it depends on died", "의존하는 프로세스가 끝나서 종료됨")
        EXIT_SELF -> tr("The app ended itself with an error code", "앱이 오류 코드로 스스로 종료함")
        OTHER -> tr("The system ended the app (other reason)", "시스템이 앱을 종료함(기타 이유)")
        USER_REQUESTED -> tr("Closed by the user", "사용자가 닫음")
        USER_STOPPED -> tr("Stopped by the user", "사용자가 중지함")
        PACKAGE_UPDATED, PACKAGE_STATE_CHANGE -> tr("Replaced by an update", "업데이트로 교체됨")
        else -> tr("Unknown reason", "알 수 없는 이유")
    }

    fun importanceText(importance: Int): String = when {
        importance <= FOREGROUND -> tr("on screen", "화면에 표시 중")
        importance <= FOREGROUND_SERVICE -> tr("foreground service", "포그라운드 서비스")
        importance <= VISIBLE -> tr("visible", "보이는 상태")
        importance <= PERCEPTIBLE -> tr("noticeable to the user", "사용자가 알아챌 수 있는 상태")
        importance < CACHED -> tr("in the background", "백그라운드")
        importance < GONE -> tr("cached in the background", "백그라운드 캐시")
        else -> tr("not running", "실행 중 아님")
    }

    fun brainText(brain: String?): String? = when (brain) {
        "PHONE" -> tr("local model", "로컬 모델")
        "COMPUTER" -> tr("computer", "컴퓨터")
        "CLOUD" -> tr("cloud", "클라우드")
        else -> null
    }

    /** "during a task" with the brain when known: "во время задачи (локальная модель)". */
    fun taskText(mark: TaskMark): String {
        val during = tr("during a task", "작업 중")
        return brainText(mark.brain)?.let { "$during ($it)" } ?: during
    }

    fun signalName(signal: Int): String? = when (signal) {
        4 -> "SIGILL"
        6 -> "SIGABRT"
        7 -> "SIGBUS"
        8 -> "SIGFPE"
        9 -> "SIGKILL"
        11 -> "SIGSEGV"
        15 -> "SIGTERM"
        else -> null
    }

    /** The system's description in one line, at most [MAX_DESCRIPTION]; a Java crash's message part is dropped. */
    fun description(reason: Int, text: String?): String? {
        val line = text?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        val kept = if (reason == CRASH) line.substringBefore(':').trim() else line
        return kept.take(MAX_DESCRIPTION).ifEmpty { null }
    }

    private val NATIVE_FRAME = Regex("""#(\d+)\s+pc\s+[0-9a-fA-F]+\s+(\S+)(.*)""")
    private val JAVA_FRAME = Regex("""\bat\s+([A-Za-z_$][\w$]*(?:\.[\w$<>]+)+)\(""")
    private val LIBRARY = Regex("""[A-Za-z0-9_.+\-]+\.so\b""")
    private val SIGNAL = Regex("""\bSIG[A-Z]{2,6}\b""")

    /**
     * The head of a trace ([text]: a text tombstone or ANR dump, or the printable strings of a binary tombstone):
     * native frames as "#00 libX.so (symbol)", Java frames as "at class.method", library names and signal names,
     * in their order, without repeats; at most [max] characters. Anything else (abort messages, window titles,
     * command lines, registers) is dropped.
     */
    fun traceHead(text: String, max: Int = MAX_TRACE): String {
        val out = ArrayList<String>()
        val libs = HashSet<String>()
        val signals = HashSet<String>()
        var size = 0
        fun add(line: String): Boolean {
            if (out.lastOrNull() == line) return true
            if (out.size >= MAX_TRACE_LINES || size + line.length + 1 > max) return false
            out += line
            size += line.length + 1
            return true
        }
        // Printable runs: a text trace splits into its lines, a binary one into its strings.
        for (part in text.split(Regex("[^\\x20-\\x7e]+"))) {
            val line = part.trim()
            if (line.isEmpty() || line.startsWith("Abort message", ignoreCase = true)) continue
            if (line.startsWith("Subject:") || line.startsWith("Cmd line") || line.startsWith("Cmdline")) continue
            val nat = NATIVE_FRAME.find(line)
            val ok = when {
                nat != null -> {
                    val lib = baseName(nat.groupValues[2])
                    val sym = symbol(nat.groupValues[3]).take(MAX_SYMBOL)
                    libs += lib
                    add("#" + nat.groupValues[1].padStart(2, '0') + " " + lib + if (sym.isEmpty()) "" else " ($sym)")
                }
                JAVA_FRAME.containsMatchIn(line) -> add("at " + JAVA_FRAME.find(line)!!.groupValues[1])
                else -> {
                    var fine = true
                    for (s in SIGNAL.findAll(line).map { it.value }) if (signals.add(s)) fine = fine && add("signal $s")
                    for (l in LIBRARY.findAll(line).map { baseName(it.value) }) if (libs.add(l)) fine = fine && add(l)
                    fine
                }
            }
            if (!ok) break
        }
        return out.joinToString("\n")
    }

    /** "(syscall+24) (BuildId: 1a2b)" → "syscall+24"; "(offset 0x1000)" and the build id are dropped. */
    private fun symbol(rest: String): String {
        var r = rest.trim().replace(Regex("""\s*\(BuildId:[^)]*\)\s*$"""), "")
        r = r.replace(Regex("""^\(offset 0x[0-9a-fA-F]+\)\s*"""), "")
        return if (r.startsWith("(") && r.endsWith(")")) r.substring(1, r.length - 1).trim() else ""
    }

    private fun baseName(path: String): String = path.substringAfterLast('/').substringAfterLast('!')

    /** The journal record of [r]; [task]: the task it cut, if any. */
    fun entry(r: ExitRecord, app: String, device: String, task: TaskMark?): CrashEntry {
        val reason = reasonText(r.reason)
        val head = if (task == null) reason else reason + " · " + taskText(task)
        val signal = if (r.reason == SIGNALED || r.reason == CRASH_NATIVE) signalName(r.status) else null
        val details = buildString {
            appendLine(tr("Reason", "이유") + " — " + code(r.reason) + " (" + r.reason + "), " + tr("status", "상태") + " " + r.status +
                (signal?.let { " ($it)" } ?: ""))
            appendLine(tr("The app was", "앱 상태") + " — " + importanceText(r.importance) + " (" + r.importance + ")")
            appendLine(tr("Memory", "메모리") + " — PSS " + r.pssKb / 1024 + " MB, RSS " + r.rssKb / 1024 + " MB")
            description(r.reason, r.description)?.let { appendLine(tr("System description", "시스템 설명") + " — " + it) }
            if (task != null) appendLine(tr("Task", "작업") + " — " + taskText(task))
            r.trace?.takeIf { it.isNotBlank() }?.let {
                appendLine(tr("Trace (head)", "추적(앞부분)"))
                appendLine(it)
            }
        }.trimEnd()
        return CrashEntry(
            r.at, CrashJournal.KIND_EXIT, "exit." + code(r.reason), r.process.replace(Regex("\\s+"), " ").take(80),
            head, details, app, device,
        )
    }
}

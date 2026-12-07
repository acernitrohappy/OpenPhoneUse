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

/**
 * A task that was running when the previous process ended: when it started, where its model ran (RunPlace name) and,
 * for the phone's own model, the engine it ran on (GOLOS K51: «GPU + vision», «CPU»), or null when unknown.
 */
data class TaskMark(val startedAt: Long, val brain: String?, val accel: String? = null)

/**
 * GOLOS K51: what the last death of the process means for the next load of the phone's model: [GPU_CRASH] after a native
 * crash in a local task whose engine used the GPU (its main part or the vision part), [CPU_CRASH] after one on the CPU.
 * K52: a crash on the GPU moves «Авто» to the GPU without vision, never to the CPU (see LocalAccel).
 */
enum class EngineVerdict { NONE, GPU_CRASH, CPU_CRASH }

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
     * first, each with its task note. The task note goes on the first kept end at or after [mark]'s start (the one that
     * cut that task); with no mark, when the app found an interrupted request ([interrupted]), on the newest end of all
     * if it is kept (its brain is then unknown).
     */
    fun plan(records: List<ExitRecord>, lastSeen: Long, mark: TaskMark?, interrupted: Boolean): List<Pair<ExitRecord, TaskMark?>> =
        plan(records, lastSeen, listOfNotNull(mark), interrupted)

    /**
     * K51: as above with several marks (the one the previous process left, and one kept from an earlier start whose
     * end the system had not listed yet). Each mark goes on the first kept end at or after its start and before the
     * next mark's start. An end the user caused (closing the app) never takes a mark: it cannot be what cut the task.
     */
    fun plan(records: List<ExitRecord>, lastSeen: Long, marks: List<TaskMark>, interrupted: Boolean): List<Pair<ExitRecord, TaskMark?>> {
        val fresh = records.filter { it.at > lastSeen }.sortedBy { it.at }
        val kept = fresh.filter { !isNormal(it) }
        val notes = java.util.IdentityHashMap<ExitRecord, TaskMark>()
        val sorted = marks.sortedBy { it.startedAt }
        for ((i, m) in sorted.withIndex()) {
            // A later task ran in a later process: an end after its start cannot be this task's.
            val until = sorted.getOrNull(i + 1)?.startedAt ?: Long.MAX_VALUE
            kept.firstOrNull { it.at >= m.startedAt && it.at < until && !notes.containsKey(it) }?.let { notes[it] = m }
        }
        if (marks.isEmpty() && interrupted) fresh.lastOrNull()?.takeIf { !isNormal(it) }?.let { notes[it] = TaskMark(0, null) }
        return kept.map { r -> r to notes[r] }
    }

    /** K51: the marks of [marks] that no end of [plan] took (the system has not listed that end yet). */
    fun unused(plan: List<Pair<ExitRecord, TaskMark?>>, marks: List<TaskMark>): List<TaskMark> =
        marks.filter { m -> plan.none { it.second === m } }

    /**
     * K51: what the newest end that cut a task means for the phone's model: [EngineVerdict.GPU_CRASH] when it was a native
     * crash of a local task whose engine used the GPU (or the vision part, which runs on the GPU), [EngineVerdict.CPU_CRASH]
     * when that engine was the CPU alone; otherwise (another reason, a task on the computer or in the cloud, an
     * unknown engine, no task at all) [EngineVerdict.NONE].
     */
    fun engineVerdict(plan: List<Pair<ExitRecord, TaskMark?>>): EngineVerdict {
        val (r, task) = plan.lastOrNull { it.second != null } ?: return EngineVerdict.NONE
        if (r.reason != CRASH_NATIVE || task == null || task.brain != "PHONE") return EngineVerdict.NONE
        val accel = task.accel?.takeIf { it.isNotBlank() } ?: return EngineVerdict.NONE
        return if (usesGpu(accel)) EngineVerdict.GPU_CRASH else EngineVerdict.CPU_CRASH
    }

    /** «GPU», «GPU + vision», «CPU + vision» (the vision part runs on the GPU) use the GPU; «CPU» does not. */
    fun usesGpu(accel: String): Boolean = accel.contains("GPU", ignoreCase = true) || accel.contains("vision", ignoreCase = true)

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
        "PHONE" -> tr("on the phone", "휴대폰에서")
        "COMPUTER" -> tr("computer", "컴퓨터")
        "CLOUD" -> tr("cloud", "클라우드")
        else -> null
    }

    /**
     * "during a task" with the brain and the engine when known: «во время задачи · мозг: на телефоне (GPU)» (K51).
     */
    fun taskText(mark: TaskMark): String {
        val during = tr("during a task", "작업 중")
        val brain = brainText(mark.brain) ?: return during
        val accel = mark.accel?.takeIf { it.isNotBlank() && mark.brain == "PHONE" }?.let { " ($it)" }.orEmpty()
        return during + " · " + tr("brain", "두뇌") + ": " + brain + accel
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

    /** K51: libraries of the model and of the GPU drivers, the likely place of a native crash in a local task. */
    private val SUSPECTS = listOf(
        "litert", "tflite", "xnnpack", "accelerator", "opencl", "vulkan", "gles", "egl", "adreno", "mali", "glnext",
        "gpu", "onnx", "llama", "ggml", "sherpa", "vosk", "whisper",
    )

    /** K51: the system's own libraries, rarely the cause (they show up in every thread). */
    private val SYSTEM_LIBS = setOf(
        "libc.so", "libart.so", "libbase.so", "libutils.so", "libbinder.so", "libandroid_runtime.so", "libc++.so", "libm.so",
        "libdl.so", "libunwindstack.so", "libjavacore.so", "libopenjdk.so", "libopenjdkjvm.so", "libhwui.so", "libgui.so",
        "libandroid.so", "liblog.so", "libcutils.so", "libsigchain.so", "libnativebridge.so", "libnativeloader.so",
    )

    /**
     * K51: the library a native crash most likely came from, read from [trace] (or a record's details): the first of
     * the model's or the GPU drivers' libraries ([SUSPECTS]), else the first that is not the system's, else the first;
     * null when the trace names no library at all.
     */
    fun library(trace: String?): String? {
        if (trace.isNullOrBlank()) return null
        val libs = LIBRARY.findAll(trace).map { baseName(it.value) }.distinct().toList()
        return libs.firstOrNull { l -> SUSPECTS.any { l.contains(it, ignoreCase = true) } }
            ?: libs.firstOrNull { it !in SYSTEM_LIBS } ?: libs.firstOrNull()
    }

    /** K51: the trace's words when the system kept none. */
    val noTrace: String get() = tr("trace not available", "추적 없음")

    /**
     * K51: a journal record in one line for S6 and the crash journal's "Last" line: its words (the reason and the task,
     * [error]) and, for a native crash, the library and the signal from its details ([stack]), or «трасса недоступна».
     */
    fun journalLine(where: String, error: String, stack: String): String {
        if (where != "exit." + code(CRASH_NATIVE)) return error
        val signal = SIGNAL.find(stack)?.value
        val lib = library(stack)
        val tail = listOfNotNull(lib?.let { tr("library", "라이브러리") + ": " + it } ?: noTrace, signal).joinToString(" · ")
        return "$error · $tail"
    }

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
            val trace = r.trace?.takeIf { it.isNotBlank() }
            if (r.reason == CRASH_NATIVE) {
                // K51: the library first, so S6 and the journal's short line can show it; an honest line with no trace.
                library(trace)?.let { appendLine(tr("Library", "라이브러리") + " — " + it) }
                if (trace == null) appendLine(tr("Trace", "추적") + " — " + noTrace)
            }
            trace?.let {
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

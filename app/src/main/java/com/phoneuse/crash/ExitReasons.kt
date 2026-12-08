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
    /** K72: the digest of that trace ([CrashDigest]): signal, thread, top frames; null when it could not be read. */
    val digest: CrashDigest.Digest? = null,
)

/**
 * A task that was running when the previous process ended: when it started, where its model ran (RunPlace name) and,
 * for the phone's own model, the engine it ran on (GOLOS K51: «GPU + vision», «CPU»), or null when unknown.
 * K53: [frame] is set while a step that sends the model a picture of the screen runs ([ExitReasons.FRAME_FIRST] for the
 * first such step since this version was installed, [ExitReasons.FRAME_NEXT] after one went well), null otherwise.
 */
data class TaskMark(val startedAt: Long, val brain: String?, val accel: String? = null, val frame: String? = null)

/**
 * GOLOS K51: what the last death of the process means for the next load of the phone's model: [GPU_CRASH] after a native
 * crash in a local task whose engine used the GPU (its main part or the vision part), [CPU_CRASH] after one on the CPU.
 * K52: a crash on the GPU moves «Авто» to the GPU without vision, never to the CPU (see LocalAccel).
 * K53: [IMAGE_CRASH] — the crash came during a step that sent the model a picture of the screen (the task mark's frame).
 */
enum class EngineVerdict { NONE, GPU_CRASH, CPU_CRASH, IMAGE_CRASH }

/**
 * GOLOS K47: the ends of the process that no Java error explains (a native crash in LiteRT or onnx, low memory, a kill
 * by ColorOS), read from the system at every start and written to the crash journal. Pure: AppExits reads the system
 * and calls this.
 *
 * Privacy as in [CrashJournal]: the system's description is cut and loses everything after the first ':' for a Java
 * crash (that part is the error's message); of a trace only library names, signal names and code frames are kept,
 * never a window title. K53: an abort message is kept only when it reads as the native code's own words ([abortText]).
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

    /** K53: an abort message is kept at most this long. */
    const val MAX_ABORT = 240

    /** K53: the task mark's frame: the first step with a picture since this version was installed, or a later one. */
    const val FRAME_FIRST = "first"
    const val FRAME_NEXT = "next"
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
        // K74: the local voice (sherpa-onnx) died, not the model: the model's engine is not to blame for it.
        if (voiceCrash(r)) return EngineVerdict.NONE
        val accel = task.accel?.takeIf { it.isNotBlank() } ?: return EngineVerdict.NONE
        return when {
            !usesGpu(accel) -> EngineVerdict.CPU_CRASH
            // K53: the process died while a picture of the screen was with the model (the vision part, on the GPU).
            task.frame != null -> EngineVerdict.IMAGE_CRASH
            else -> EngineVerdict.GPU_CRASH
        }
    }

    /**
     * K72: the newest end that cut a task was a native crash of the phone's model on the GPU without the vision part and
     * not on a step with a picture (realme RMX3851, 2026-12-08 00:56: «GPU · libc.so · SIGABRT»): the next task on the
     * phone's model then runs once in the safe mode (LocalModel.beginTask). Never the CPU.
     */
    fun safeModeDue(plan: List<Pair<ExitRecord, TaskMark?>>): Boolean {
        val (r, task) = plan.lastOrNull { it.second != null } ?: return false
        if (r.reason != CRASH_NATIVE || task == null || task.brain != "PHONE" || task.frame != null) return false
        if (voiceCrash(r)) return false
        val accel = task.accel?.takeIf { it.isNotBlank() } ?: return false
        return accel.contains("GPU", ignoreCase = true) && !accel.contains("vision", ignoreCase = true)
    }

    /**
     * K74: a native crash whose trace digest points at the local voice (sherpa-onnx: thread «sherpa-tts», frames in
     * libsherpa-onnx-jni.so), as on the owner's phone 08.12 12:40 and 15:08 — not the phone's model, even mid-task.
     */
    fun voiceCrash(r: ExitRecord): Boolean {
        val d = r.digest ?: return false
        return (listOf(d.summary) + d.lines).any { it.contains("sherpa", ignoreCase = true) }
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
     * "during a task" with the brain and the engine when known: «во время задачи · мозг: на телефоне (GPU)» (K51);
     * K53: «· на шаге с картинкой» when a picture of the screen was with the phone's model then.
     */
    fun taskText(mark: TaskMark): String {
        val during = tr("during a task", "작업 중")
        val brain = brainText(mark.brain) ?: return during
        val accel = mark.accel?.takeIf { it.isNotBlank() && mark.brain == "PHONE" }?.let { " ($it)" }.orEmpty()
        val frame = if (mark.frame != null && mark.brain == "PHONE") " · " + onPictureStep else ""
        return during + " · " + tr("brain", "두뇌") + ": " + brain + accel + frame
    }

    /** K53: the frame of a step with a picture: the first one until a step with a picture went well with this version. */
    fun frame(proven: Boolean): String = if (proven) FRAME_NEXT else FRAME_FIRST

    /** K53: the words of a task mark's frame. */
    val onPictureStep: String get() = tr("on a step with a picture", "그림이 있는 단계에서")

    /** K53: the mark's frame as the task mark names it: «vision: первый кадр» or «vision: кадр». */
    fun frameText(frame: String): String =
        "vision: " + if (frame == FRAME_FIRST) tr("first frame", "첫 프레임") else tr("frame", "프레임")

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
     * in their order, without repeats; at most [max] characters. Anything else (window titles, command lines,
     * registers) is dropped. K53: an abort message that reads as the native code's own words ([abortIn]) comes first,
     * as «Abort message: …»; any other abort message is dropped.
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
        // K53: the abort message first, when it may be kept ([abortIn]); it is read apart from the rest below.
        abortIn(text)?.let { add("$ABORT_LABEL $it") }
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

    /** K53: how a kept abort message starts its line in a trace head (and in a record's details). */
    const val ABORT_LABEL = "Abort message:"

    /** K53: the marks of the native code's own words, enough to keep a bare string of a binary tombstone. */
    private val STRONG_ABORT = Regex(
        """[A-Za-z0-9_][\w/.\-]*\.(?:cc|cpp|cxx|c|h|hpp):\d+|Check failed|\bCHECK\b|LOG\(FATAL\)|RET_CHECK|[FE]\d{4} \d\d:\d\d""",
    )

    /** K53: the weaker marks, enough for a line the tombstone itself calls «Abort message». */
    private val WEAK_ABORT = Regex(
        """litert|tflite|\bgpu|opencl|gles|vulkan|\bStatus\b|INTERNAL|RESOURCE_EXHAUSTED|out of memory""",
        RegexOption.IGNORE_CASE,
    )

    /** Cyrillic as text, or as UTF-8 bytes read one byte a character (ISO-8859-1, as a tombstone is read). */
    private val CYRILLIC = Regex("""[\u0400-\u04FF]|[\u00D0\u00D1][\u0080-\u00BF]""")
    private val MAIL = Regex("""[\w.+-]+@[\w-]+\.[\w.]+""")
    private val URL_WITH_QUERY = Regex("""(?:https?|content|file|intent)://\S*[?#]\S*""", RegexOption.IGNORE_CASE)
    private val PHONE = Regex("""\+\d[\d\s()\-]{6,}\d|\b\d{3}[\s\-]\d{3}[\s\-]?\d{2}[\s\-]?\d{2}\b""")
    private val LONG_NUMBER = Regex("""\d{7,}""")
    private const val HIDDEN = "…"

    /**
     * K53: an abort message ([raw], without its «Abort message:» label) as it may be kept: only when it reads as the
     * native code's own words — a source file with its line (.cc/.cpp/.h:N), «Check failed», CHECK, LOG(FATAL), a GPU or
     * LiteRT library, a Status code (INTERNAL, RESOURCE_EXHAUSTED), «out of memory»; with [strongOnly] (a bare string of
     * a binary tombstone) only the first four. A message with any Cyrillic letter is never kept (the native code writes
     * none: it is the owner's text). Mail addresses, links with parameters, phone numbers and numbers of 7 digits or more
     * are cut out; the rest is one line of at most [MAX_ABORT] characters. Null when nothing may be kept.
     */
    fun abortText(raw: String, strongOnly: Boolean = false): String? {
        if (CYRILLIC.containsMatchIn(raw)) return null
        // A native message is ASCII: it ends at the first other character (in a binary record, the next field).
        var t = raw.takeWhile { it.code < 0x80 }.replace(Regex("\\s+"), " ").trim().removeSurrounding("'").trim()
        if (t.isEmpty()) return null
        if (!STRONG_ABORT.containsMatchIn(t) && (strongOnly || !WEAK_ABORT.containsMatchIn(t))) return null
        t = t.replace(MAIL, HIDDEN).replace(URL_WITH_QUERY, HIDDEN).replace(PHONE, HIDDEN).replace(LONG_NUMBER, HIDDEN)
        t = t.replace(Regex("\\s+"), " ").trim()
        // Only printable ASCII is left of a native message; anything else (a stray byte of a binary record) goes.
        t = t.filter { it in ' '..'~' || it == '…' }.trim()
        if (t.length > MAX_ABORT) t = t.take(MAX_ABORT - 1).trimEnd() + "…"
        return t.takeIf { it.any(Char::isLetter) }
    }

    /**
     * K53: the abort message of a trace ([text]) as it may be kept, or null: the line a text tombstone calls «Abort
     * message», or in a binary one (Android 12+, where it is a bare string) the first string with the native code's
     * strong marks ([STRONG_ABORT]), from its first mark on (a glog line starts with one: «F0000 00:00…»). Strings are split at control characters only, so a Cyrillic
     * letter stays inside its string and rejects it ([abortText]).
     */
    fun abortIn(text: String): String? {
        val runs = text.split(Regex("[\\x00-\\x1f\\x7f]+"))
        runs.firstOrNull { it.trimStart().startsWith("Abort message", ignoreCase = true) }?.let { line ->
            return abortText(line.trimStart().substringAfter(':'))
        }
        for (run in runs) {
            val m = STRONG_ABORT.find(run) ?: continue
            if (NATIVE_FRAME.containsMatchIn(run)) continue
            // From the mark on: what is before it in a binary record may be the field's tag and length bytes.
            abortText(run.substring(m.range.first), strongOnly = true)?.let { return it }
        }
        return null
    }

    /** K53: the abort message kept in a record's details ([stack]), or null. */
    fun abortOf(stack: String?): String? =
        stack?.lineSequence()?.map { it.trim() }?.firstOrNull { it.startsWith(ABORT_LABEL) }?.removePrefix(ABORT_LABEL)?.trim()?.ifEmpty { null }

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
     * K53: then the kept abort message, «· причина: …».
     */
    fun journalLine(where: String, error: String, stack: String): String {
        // K72: the digest's few words (the thread and its first frame outside the system's libraries), when kept.
        val digest = CrashDigest.short(stack)?.let { " · $it" }.orEmpty()
        if (where == "exit." + code(ANR)) return error + digest
        if (where != "exit." + code(CRASH_NATIVE)) return error
        // The digest is read apart: its lines repeat the trace's libraries and signal.
        val own = stack.lineSequence().filterNot { it.startsWith(CrashDigest.MARK) }.joinToString("\n")
        val abort = abortOf(own)
        // The abort message is read apart: its words do not name the library or the signal.
        val rest = if (abort == null) own else own.lineSequence().filterNot { it.trim().startsWith(ABORT_LABEL) }.joinToString("\n")
        val signal = SIGNAL.find(rest)?.value
        // K72: a binary tombstone's head may name no library (its strings run into the next field); the digest's frames do.
        val lib = library(rest) ?: library(CrashDigest.linesOf(stack).filter { it.startsWith("#") }.joinToString("\n"))
        val tail = listOfNotNull(lib?.let { tr("library", "라이브러리") + ": " + it } ?: noTrace, signal).joinToString(" · ")
        val cause = abort?.let { " · " + tr("cause", "원인") + ": " + it }.orEmpty()
        return "$error · $tail$cause$digest"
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
            task?.frame?.takeIf { task.brain == "PHONE" }?.let { appendLine(tr("Picture", "그림") + " — " + frameText(it)) }
            val trace = r.trace?.takeIf { it.isNotBlank() }
            if (r.reason == CRASH_NATIVE) {
                // K51: the library first, so S6 and the journal's short line can show it; an honest line with no trace.
                val noAbort = trace?.lineSequence()?.filterNot { it.trim().startsWith(ABORT_LABEL) }?.joinToString("\n")
                // K72: or from the digest's frames, when the head of a binary tombstone names no library.
                val lib = library(noAbort) ?: r.digest?.let { d -> library(d.lines.filter { it.startsWith("#") }.joinToString("\n")) }
                lib?.let { appendLine(tr("Library", "라이브러리") + " — " + it) }
                if (trace == null) appendLine(tr("Trace", "추적") + " — " + noTrace)
            }
            // K72: the digest (signal, thread, top frames) before the raw head of the trace.
            r.digest?.let { d ->
                appendLine(tr("Digest", "요약"))
                d.details().forEach { appendLine(it) }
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

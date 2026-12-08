package com.phoneuse.crash

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import java.io.File
import java.io.InputStream

/**
 * GOLOS K47: the system's memory of how the app's process ended (ActivityManager.getHistoricalProcessExitReasons,
 * API 30 = the app's minSdk), read at every start and written to the crash journal, so a death no Java error explains
 * (a native crash of the model, low memory, a kill by ColorOS) is no longer silent. [ExitReasons] chooses and words.
 *
 * Two small files next to the journal's records (not ".txt", so never shown as records): [SEEN_FILE], the newest end
 * already looked at, and [MARK_FILE], the task running now (its start and brain), removed at its end, so a mark
 * found at the next start means that task was cut by the process's death. Nothing leaves the phone.
 */
object AppExits {
    const val SEEN_FILE = "exit-seen"
    const val MARK_FILE = "run.mark"

    /**
     * K51: a mark the system had no end for yet at the last start (the process was restarted at once, before the
     * native crash's record was listed), kept for [PENDING_MS] so the end it cut gets its note when it shows up.
     */
    const val PENDING_FILE = "run.mark.pending"
    const val PENDING_MS = 60 * 60_000L
    private const val MAX_READ = 16
    private const val MAX_TRACE_BYTES = 256 * 1024

    /**
     * K72: how much of a trace is read for its digest ([CrashDigest]): a protobuf tombstone keeps its threads before its
     * memory maps and logs, an ANR dump its main thread first; the head ([ExitReasons.traceHead]) stays [MAX_TRACE_BYTES].
     */
    private const val MAX_DIGEST_BYTES = 2 * 1024 * 1024

    private fun dir(context: Context): File = File(context.filesDir, CrashJournal.DIR_NAME)

    /**
     * A task starts ([brain] null) or learns where its model runs (a RunPlace name) and, for the phone's model, on
     * which engine ([accel], K51: «GPU + vision», «CPU»; null while it is not loaded). Never throws.
     */
    @Synchronized
    fun markRun(context: Context, startedAt: Long, brain: String?, accel: String? = null) {
        try {
            val d = dir(context)
            d.mkdirs()
            File(d, MARK_FILE).writeText(format(TaskMark(startedAt, brain, accel)))
        } catch (_: Exception) {
        }
    }

    /**
     * K51: the phone's model is about to load on [accel] (written before each try, as the GPU's driver can end the
     * process while it loads) or has loaded on it. Only the running task's mark changes; with no task, nothing.
     */
    @Synchronized
    fun markAccel(context: Context, accel: String) {
        try {
            val f = File(dir(context), MARK_FILE)
            val mark = readMark(f) ?: return
            f.writeText(format(mark.copy(accel = accel)))
        } catch (_: Exception) {
        }
    }

    /**
     * K53: a step that sends the phone's model a picture of the screen starts ([frame]: [ExitReasons.FRAME_FIRST] or
     * [ExitReasons.FRAME_NEXT], written before the picture goes to the model) or has ended (null). Only the running
     * task's mark changes; with no task (the self-check's sandbox, «Загрузить и проверить»), nothing. Never throws.
     */
    @Synchronized
    fun markFrame(context: Context, frame: String?) {
        try {
            val f = File(dir(context), MARK_FILE)
            val mark = readMark(f) ?: return
            if (mark.frame == frame) return
            f.writeText(format(mark.copy(frame = frame)))
        } catch (_: Exception) {
        }
    }

    fun format(m: TaskMark): String = "${m.startedAt}\n${m.brain.orEmpty()}\n${m.accel.orEmpty()}\n${m.frame.orEmpty()}"

    fun parseMark(text: String): TaskMark? {
        val lines = text.lines()
        val at = lines.firstOrNull()?.trim()?.toLongOrNull() ?: return null
        return TaskMark(
            at, lines.getOrNull(1)?.trim()?.ifEmpty { null }, lines.getOrNull(2)?.trim()?.ifEmpty { null },
            lines.getOrNull(3)?.trim()?.ifEmpty { null },
        )
    }

    /** The task ended (any way but the process's death). Never throws. */
    @Synchronized
    fun clearRun(context: Context) {
        try {
            File(dir(context), MARK_FILE).delete()
        } catch (_: Exception) {
        }
    }

    private fun readMark(file: File): TaskMark? = try {
        file.takeIf { it.isFile }?.readText()?.let(::parseMark)
    } catch (_: Exception) {
        null
    }

    /**
     * Writes to [journal] the ends of the process since the last look. [processStartedAt]: this process's start, so a
     * mark written by a task of this process is not taken for the previous one's. [interrupted]: the app found a
     * request the previous process never answered (ConversationStart.markInterrupted). Returns what the newest end
     * that cut a task means for the phone's model (K51, [ExitReasons.engineVerdict]).
     */
    fun collect(
        context: Context,
        journal: CrashJournal,
        processStartedAt: Long,
        interrupted: Boolean,
        /** K72: told when the newest end that cut a task was a native crash of the phone's model on the GPU without vision. */
        onSafeMode: () -> Unit = {},
    ): EngineVerdict {
        val am = context.getSystemService(ActivityManager::class.java) ?: return EngineVerdict.NONE
        val d = dir(context)
        val seenFile = File(d, SEEN_FILE)
        val markFile = File(d, MARK_FILE)
        val pendingFile = File(d, PENDING_FILE)
        val lastSeen = runCatching { seenFile.readText().trim().toLong() }.getOrDefault(0L)
        val infos: List<ApplicationExitInfo> = am.getHistoricalProcessExitReasons(context.packageName, 0, MAX_READ)
        val mark = synchronized(this) { readMark(markFile) }?.takeIf { it.startedAt < processStartedAt }
        val pending = readMark(pendingFile)?.takeIf { processStartedAt - it.startedAt in 0 until PENDING_MS }
        val marks = listOfNotNull(pending, mark)
        val records = infos.map { record(it, trace = null) }
        val byRecord = java.util.IdentityHashMap<ExitRecord, ApplicationExitInfo>().apply { records.zip(infos).forEach { (r, i) -> put(r, i) } }
        val plan = ExitReasons.plan(records, lastSeen, marks, interrupted)
        for ((r, task) in plan) {
            val withTrace = if (ExitReasons.keepsTrace(r.reason)) byRecord[r]?.let { withTrace(r, it) } ?: r else r
            journal.add(ExitReasons.entry(withTrace, journal.app, journal.device, task))
        }
        d.mkdirs()
        seenFile.writeText(ExitReasons.seenUntil(records, lastSeen).toString())
        // K51: a mark no end took waits for its end (the newest such one); a mark that found its end is done.
        val left = ExitReasons.unused(plan, marks).maxByOrNull { it.startedAt }
        if (left != null) pendingFile.writeText(format(left)) else pendingFile.delete()
        if (mark != null) synchronized(this) { readMark(markFile)?.takeIf { it.startedAt == mark.startedAt }?.let { markFile.delete() } }
        if (ExitReasons.safeModeDue(plan)) runCatching(onSafeMode)
        return ExitReasons.engineVerdict(plan)
    }

    private fun record(i: ApplicationExitInfo, trace: String?) = ExitRecord(
        at = i.timestamp, reason = i.reason, status = i.status, importance = i.importance,
        pssKb = i.pss, rssKb = i.rss, description = i.description, process = i.processName.orEmpty(), trace = trace,
    )

    /**
     * [r] with the head of its trace (a tombstone, binary on Android 12+, or the ANR dump), never the whole of it, and
     * K72: its digest ([CrashDigest]: signal, thread, top frames; for an ANR the main thread). Read once, at most
     * [MAX_DIGEST_BYTES]; nothing of it is kept but these two.
     */
    private fun withTrace(r: ExitRecord, i: ApplicationExitInfo): ExitRecord {
        val bytes = try {
            i.traceInputStream?.use { s -> readAtMost(s, MAX_DIGEST_BYTES) }
        } catch (_: Exception) {
            null
        } ?: return r
        val head = runCatching { ExitReasons.traceHead(String(bytes, 0, minOf(bytes.size, MAX_TRACE_BYTES), Charsets.ISO_8859_1)) }
            .getOrNull()?.ifEmpty { null }
        return r.copy(trace = head, digest = CrashDigest.read(r.reason, bytes))
    }

    private fun readAtMost(s: InputStream, max: Int): ByteArray {
        val buf = ByteArray(max)
        var n = 0
        while (n < max) {
            val r = s.read(buf, n, max - n)
            if (r < 0) break
            n += r
        }
        return buf.copyOf(n)
    }
}

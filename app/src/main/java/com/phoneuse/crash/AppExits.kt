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
    private const val MAX_READ = 16
    private const val MAX_TRACE_BYTES = 256 * 1024

    private fun dir(context: Context): File = File(context.filesDir, CrashJournal.DIR_NAME)

    /** A task starts ([brain] null) or learns where its model runs (a RunPlace name). Never throws. */
    fun markRun(context: Context, startedAt: Long, brain: String?) {
        try {
            val d = dir(context)
            d.mkdirs()
            File(d, MARK_FILE).writeText("$startedAt\n${brain.orEmpty()}")
        } catch (_: Exception) {
        }
    }

    /** The task ended (any way but the process's death). Never throws. */
    fun clearRun(context: Context) {
        try {
            File(dir(context), MARK_FILE).delete()
        } catch (_: Exception) {
        }
    }

    private fun readMark(file: File): TaskMark? = try {
        val lines = file.takeIf { it.isFile }?.readText()?.lines().orEmpty()
        lines.firstOrNull()?.trim()?.toLongOrNull()?.let { TaskMark(it, lines.getOrNull(1)?.trim()?.ifEmpty { null }) }
    } catch (_: Exception) {
        null
    }

    /**
     * Writes to [journal] the ends of the process since the last look. [processStartedAt]: this process's start, so a
     * mark written by a task of this process is not taken for the previous one's. [interrupted]: the app found a
     * request the previous process never answered (ConversationStart.markInterrupted).
     */
    fun collect(context: Context, journal: CrashJournal, processStartedAt: Long, interrupted: Boolean) {
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val d = dir(context)
        val seenFile = File(d, SEEN_FILE)
        val markFile = File(d, MARK_FILE)
        val lastSeen = runCatching { seenFile.readText().trim().toLong() }.getOrDefault(0L)
        val infos: List<ApplicationExitInfo> = am.getHistoricalProcessExitReasons(context.packageName, 0, MAX_READ)
        val mark = readMark(markFile)?.takeIf { it.startedAt < processStartedAt }
        val records = infos.map { record(it, trace = null) }
        val byRecord = records.zip(infos).toMap()
        for ((r, task) in ExitReasons.plan(records, lastSeen, mark, interrupted)) {
            val withTrace = if (ExitReasons.keepsTrace(r.reason)) r.copy(trace = byRecord[r]?.let(::traceOf)) else r
            journal.add(ExitReasons.entry(withTrace, journal.app, journal.device, task))
        }
        d.mkdirs()
        seenFile.writeText(ExitReasons.seenUntil(records, lastSeen).toString())
        if (mark != null) markFile.delete()
    }

    private fun record(i: ApplicationExitInfo, trace: String?) = ExitRecord(
        at = i.timestamp, reason = i.reason, status = i.status, importance = i.importance,
        pssKb = i.pss, rssKb = i.rss, description = i.description, process = i.processName.orEmpty(), trace = trace,
    )

    /** The head of the trace (a tombstone, binary on Android 12+, or the ANR dump), never the whole of it. */
    private fun traceOf(i: ApplicationExitInfo): String? = try {
        i.traceInputStream?.use { s -> ExitReasons.traceHead(String(readAtMost(s, MAX_TRACE_BYTES), Charsets.ISO_8859_1)) }
            ?.ifEmpty { null }
    } catch (_: Exception) {
        null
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

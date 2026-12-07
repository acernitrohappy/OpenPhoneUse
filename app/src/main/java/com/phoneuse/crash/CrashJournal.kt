package com.phoneuse.crash

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One record of the journal: a crash of the process or an error the app caught and survived. */
data class CrashEntry(
    val at: Long,
    val kind: String,
    val where: String,
    val thread: String,
    /** The first line of the error: its class, and its message only when the system wrote it (see [CrashJournal.describe]). */
    val error: String,
    val stack: String,
    val app: String,
    val device: String,
)

/**
 * The app's own crash journal (GOLOS K28), for phones where adb and logcat cannot be read: every crash of the process
 * and every error the accessibility service caught is written to the app's private storage (filesDir/[DIR_NAME]),
 * at most [max] records, the oldest removed first. Nothing is sent anywhere; the journal leaves the phone only when
 * the user shares it from Settings → "Check model and voice".
 *
 * What is written: the time, the thread, the error's classes and stack frames, the app version and the phone's model
 * and firmware. Error messages are left out (they can carry the text of the screen or of the user's messages), except
 * for the kinds of error whose message the system writes ([SYSTEM_MESSAGE]: permission denials, refused windows,
 * missing classes).
 */
class CrashJournal(
    val dir: File,
    /** The app version and the phone, as every record carries them (K47 writes them on the system's records too). */
    val app: String,
    val device: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val max: Int = MAX_ENTRIES,
) {
    private var seq = 0
    private var lastCaught: String? = null
    private var lastCaughtAt = Long.MIN_VALUE

    /**
     * Writes one record. A caught error repeating the one just written (same place and error, within [REPEAT_MS])
     * is skipped: an error on every accessibility event must not fill the journal or the disk. A crash is always written.
     */
    @Synchronized
    fun record(where: String, error: Throwable, thread: String = Thread.currentThread().name, kind: String = KIND_CAUGHT) {
        val now = clock()
        val head = describe(error)
        if (kind == KIND_CAUGHT) {
            val key = "$where|$head"
            if (key == lastCaught && now - lastCaughtAt in 0 until REPEAT_MS) return
            lastCaught = key
            lastCaughtAt = now
        }
        val entry = CrashEntry(now, kind, oneLine(where, 80), oneLine(thread, 80), head, stackOf(error), app, device)
        dir.mkdirs()
        File(dir, "%013d-%03d.txt".format(Locale.ROOT, now, seq++ % 1000)).writeText(format(entry))
        rotate()
    }

    /**
     * Writes a record made elsewhere (GOLOS K47: an end of the process the system reported, [ExitReasons.entry]),
     * named by its own time so the journal stays in time order.
     */
    @Synchronized
    fun add(entry: CrashEntry) {
        dir.mkdirs()
        File(dir, "%013d-%03d.txt".format(Locale.ROOT, entry.at, seq++ % 1000)).writeText(format(entry))
        rotate()
    }

    /** Every record, oldest first. A damaged file is skipped. */
    @Synchronized
    fun entries(): List<CrashEntry> = files().mapNotNull { f -> runCatching { parse(f.readText()) }.getOrNull() }

    @Synchronized
    fun count(): Int = files().size

    @Synchronized
    fun clear() {
        files().forEach { it.delete() }
        lastCaught = null
    }

    private fun files(): List<File> =
        (dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") } ?: emptyArray()).sortedBy { it.name }

    private fun rotate() {
        val all = files()
        if (all.size > max) all.take(all.size - max).forEach { it.delete() }
    }

    companion object {
        const val DIR_NAME = "crash"
        const val MAX_ENTRIES = 20
        const val KIND_CRASH = "crash"
        const val KIND_CAUGHT = "caught"

        /** GOLOS K47: the system ended the process (a native crash, low memory, a kill), read at the next start. */
        const val KIND_EXIT = "exit"
        const val REPEAT_MS = 60_000L
        private const val TAG = "PhoneUse"
        private const val MAX_MESSAGE = 300
        private const val MAX_FRAMES = 60
        private const val MAX_CAUSES = 8

        /**
         * Errors whose message the system writes, with no text of the screen or of the user in it: a permission
         * denial, a window the system refused, a dead system connection, a missing class or method. Matched by the
         * name of the class or of any superclass (some are hidden from the SDK).
         */
        val SYSTEM_MESSAGE = setOf(
            "java.lang.SecurityException",
            "java.lang.LinkageError",
            "java.lang.ClassNotFoundException",
            "java.lang.VirtualMachineError",
            "android.view.WindowManager\$BadTokenException",
            "android.view.WindowManager\$InvalidDisplayException",
            "android.view.ViewRootImpl\$CalledFromWrongThreadException",
            "android.os.DeadObjectException",
            "android.os.DeadSystemException",
            "android.os.DeadSystemRuntimeException",
            "android.app.RemoteServiceException",
            "android.app.ServiceStartNotAllowedException",
            "android.util.AndroidRuntimeException",
        )

        @Volatile
        var current: CrashJournal? = null
            private set

        /**
         * Opens the journal in [context]'s private storage and puts [CrashHandler] in front of the process's
         * uncaught-error handler. First thing in Application.onCreate; never throws.
         */
        fun install(context: Context) {
            try {
                val journal = CrashJournal(File(context.filesDir, DIR_NAME), appLine(), deviceLine())
                current = journal
                CrashHandler.install { journal }
            } catch (t: Throwable) {
                Log.w(TAG, "crash journal not installed", t)
            }
        }

        /** Records an error the app caught and survives; never throws. */
        fun record(where: String, error: Throwable) {
            try {
                // The class and the system's message only, as in the journal: logs never carry content (K08).
                Log.w(TAG, "caught in $where: " + describe(error))
            } catch (_: RuntimeException) {
                // android.util.Log is absent where the journal is tested on the JVM.
            }
            try {
                current?.record(where, error)
            } catch (_: Throwable) {
            }
        }

        /** "Class: message" when the system wrote the message, else the class alone. One line, at most 300 chars. */
        fun describe(t: Throwable): String {
            val name = t.javaClass.name
            val msg = t.message?.takeIf { systemMessage(t) }?.let { oneLine(it, MAX_MESSAGE) }
            return if (msg.isNullOrBlank()) name else "$name: $msg"
        }

        private fun systemMessage(t: Throwable): Boolean {
            var c: Class<*>? = t.javaClass
            while (c != null) {
                if (c.name in SYSTEM_MESSAGE) return true
                c = c.superclass
            }
            return false
        }

        /** The stack of [t] and its causes: classes, frames and the messages [describe] keeps. */
        fun stackOf(t: Throwable): String = buildString {
            var e: Throwable? = t
            var depth = 0
            val seen = HashSet<Throwable>()
            while (e != null && depth < MAX_CAUSES && seen.add(e)) {
                if (depth > 0) append("Caused by: ")
                appendLine(describe(e))
                val frames = e.stackTrace
                frames.take(MAX_FRAMES).forEach { appendLine("\tat $it") }
                if (frames.size > MAX_FRAMES) appendLine("\t... ${frames.size - MAX_FRAMES} more")
                e.suppressed.forEach { appendLine("\tSuppressed: ${it.javaClass.name}") }
                e = e.cause
                depth++
            }
        }.trimEnd()

        private fun oneLine(s: String, max: Int): String = s.replace(Regex("\\s+"), " ").trim().take(max)

        fun time(at: Long): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getDefault() }.format(Date(at))

        fun format(e: CrashEntry): String = buildString {
            appendLine("kind: ${e.kind}")
            appendLine("at: ${e.at}")
            appendLine("time: ${time(e.at)}")
            appendLine("where: ${e.where}")
            appendLine("thread: ${e.thread}")
            appendLine("app: ${e.app}")
            appendLine("device: ${e.device}")
            appendLine("error: ${e.error}")
            appendLine(SEPARATOR)
            append(e.stack)
        }

        fun parse(text: String): CrashEntry {
            val head = text.substringBefore("\n$SEPARATOR\n").lines()
            val stack = text.substringAfter("\n$SEPARATOR\n", "")
            val f = head.associate { it.substringBefore(": ") to it.substringAfter(": ", "") }
            return CrashEntry(
                f.getValue("at").toLong(), f.getValue("kind"), f["where"].orEmpty(), f["thread"].orEmpty(),
                f["error"].orEmpty(), stack, f["app"].orEmpty(), f["device"].orEmpty(),
            )
        }

        private const val SEPARATOR = "---"

        private fun appLine(): String {
            val b = com.phoneuse.BuildConfig.BUILD_TYPE
            return "${com.phoneuse.BuildConfig.VERSION_NAME} (${com.phoneuse.BuildConfig.VERSION_CODE}) $b"
        }

        /** Model and firmware: ColorOS builds differ by their display id (Build.DISPLAY). */
        private fun deviceLine(): String {
            val b = android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + " (" + android.os.Build.DEVICE + ")"
            return "$b; firmware ${android.os.Build.DISPLAY}; Android ${android.os.Build.VERSION.RELEASE} " +
                "(API ${android.os.Build.VERSION.SDK_INT}), patch ${android.os.Build.VERSION.SECURITY_PATCH}, " +
                "build ${android.os.Build.VERSION.INCREMENTAL}"
        }
    }
}

/**
 * The process's uncaught-error handler: writes the crash to the journal, then hands it to the handler that was
 * there before (Android's own, which ends the process and shows the system's message).
 */
class CrashHandler(
    private val journal: () -> CrashJournal?,
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(t: Thread, e: Throwable) {
        try {
            journal()?.record("uncaught", e, t.name, CrashJournal.KIND_CRASH)
        } catch (_: Throwable) {
            // The journal must never hide the crash from the system.
        }
        previous?.uncaughtException(t, e)
    }

    companion object {
        /** Puts a handler in front of the current one; installing twice does not chain the journal twice. */
        fun install(journal: () -> CrashJournal?): CrashHandler {
            val before = Thread.getDefaultUncaughtExceptionHandler()
            val prev = if (before is CrashHandler) before.previous else before
            return CrashHandler(journal, prev).also { Thread.setDefaultUncaughtExceptionHandler(it) }
        }
    }
}

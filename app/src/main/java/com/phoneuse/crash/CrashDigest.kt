package com.phoneuse.crash

import com.phoneuse.i18n.tr

/**
 * GOLOS K72 «Падение GPU без зрения и ANR»: a short digest of the system's trace of a native crash or an ANR, kept in the
 * journal record (its details, lines that start with [MARK]) and shown in S6 and in the shared self-check report.
 *
 * Fact (0.6.16, realme RMX3851, Android 16): S6 showed «libc.so · SIGABRT» and nothing else. On Android 12+ the trace of
 * a CRASH_NATIVE is a protobuf tombstone (debuggerd/proto/tombstone.proto), and [ExitReasons.traceHead] read only its
 * printable strings: library names without their frames, no function names, no thread. Here the tombstone is decoded:
 * the signal (with its code), the abort message ([ExitReasons.abortText], the native code's own words only), the
 * crashing thread's name and its top [MAX_FRAMES] frames («#00 libc.so (abort+164)»), the cause debuggerd wrote, and
 * the other threads that were inside the model's or the GPU's libraries then (a second decode at the same time). A text
 * tombstone (older or other phones) gives the same. For an ANR the text dump gives the main thread's state, its top
 * frames and the lock it waits for, with the thread that holds it.
 *
 * Privacy as in [ExitReasons]: of a frame only the library's file name and the function's name (code, never data); a
 * thread's name only when it is short ASCII; the command line, registers, memory, the log buffers (field 18: logcat,
 * which may hold text), open files and the ANR's «Subject» (a window title) are never read. Pure: no Android.
 */
object CrashDigest {
    /** How a digest line starts in a record's details. */
    const val MARK = "» "

    const val MAX_FRAMES = 15

    /** Frames of a thread that holds the lock the ANR's main thread waits for. */
    const val MAX_HOLDER_FRAMES = 5

    /** Other threads in the model's libraries named at most. */
    private const val MAX_OTHERS = 5
    private const val MAX_NAME = 32
    private const val MAX_SYMBOL = 100
    private const val MAX_CAUSE = 120

    /** The digest of a trace: a [summary] line, then [lines] (the abort message, frames, notes). */
    data class Digest(val summary: String, val lines: List<String>) {
        /** As kept in a record's details: every line starts with [MARK]. */
        fun details(): List<String> = (listOf(summary) + lines).map { MARK + it }
    }

    /** The digest of [bytes], the system's trace of an end of [reason] (CRASH_NATIVE or ANR), or null. Never throws. */
    fun read(reason: Int, bytes: ByteArray?): Digest? {
        if (bytes == null || bytes.isEmpty()) return null
        return runCatching {
            when (reason) {
                ExitReasons.CRASH_NATIVE -> if (looksText(bytes)) textTombstone(latin(bytes)) else tombstone(bytes) ?: textTombstone(latin(bytes))
                ExitReasons.ANR -> anr(String(bytes, Charsets.UTF_8))
                else -> null
            }
        }.getOrNull()
    }

    /** The digest lines kept in a record's details ([stack]), without their [MARK]; empty when there are none. */
    fun linesOf(stack: String?): List<String> =
        stack?.lineSequence()?.filter { it.startsWith(MARK) }?.map { it.removePrefix(MARK) }?.toList().orEmpty()

    /**
     * The digest in a few words for the journal's one line: «поток «X» · #02 liblitertlm_jni.so (Run)» (the first frame
     * that is not the system's, else the first), or for an ANR its summary and the first frame. Null without a digest.
     */
    fun short(stack: String?): String? {
        val all = linesOf(stack)
        if (all.isEmpty()) return null
        val frames = all.drop(1).filter { it.startsWith("#") || it.startsWith("at ") }
        val frame = frames.firstOrNull { f -> SYSTEM.none { f.contains(" $it") } && !f.startsWith("at java.") && !f.startsWith("at android.") }
            ?: frames.firstOrNull()
        return listOfNotNull(all.first(), frame).joinToString(" · ")
    }

    // ---- the protobuf tombstone (Android 12+) ----------------------------------------------------------------------

    private class Frame(val lib: String, val function: String, val offset: Long)
    private class Thread(val id: Long, val name: String, val frames: List<Frame>)

    /** Decodes a protobuf tombstone; null when [bytes] is not one (nothing of a tombstone in it). */
    fun tombstone(bytes: ByteArray): Digest? {
        var tid = -1L
        var signal: String? = null
        var code: String? = null
        var abort: String? = null
        val causes = ArrayList<String>()
        val threads = ArrayList<Thread>()
        val top = Proto(bytes, 0, bytes.size)
        // A stream cut at the read limit ends the fields there; what came before is kept.
        while (top.more()) {
            val (field, wire) = top.tag() ?: break
            when {
                field == 6 && wire == 0 -> tid = top.varint() ?: break
                field == 10 && wire == 2 -> {
                    val s = top.message() ?: break
                    while (s.more()) {
                        val (f, w) = s.tag() ?: break
                        when {
                            f == 2 && w == 2 -> signal = s.string()
                            f == 4 && w == 2 -> code = s.string()
                            else -> if (!s.skip(w)) break
                        }
                    }
                }
                field == 14 && wire == 2 -> abort = top.string()?.let { ExitReasons.abortText(it) }
                field == 15 && wire == 2 -> {
                    val c = top.message() ?: break
                    while (c.more()) {
                        val (f, w) = c.tag() ?: break
                        if (f == 1 && w == 2) c.string()?.let(::cause)?.let { causes += it } else if (!c.skip(w)) break
                    }
                }
                field == 16 && wire == 2 -> {
                    val entry = top.message() ?: break
                    while (entry.more()) {
                        val (f, w) = entry.tag() ?: break
                        if (f == 2 && w == 2) entry.message()?.let(::thread)?.let { threads += it } else if (!entry.skip(w)) break
                    }
                }
                // 17 and on (written after the threads, by field number): memory maps, the log buffers (text), open
                // files — never read.
                field >= 17 -> break
                else -> if (!top.skip(wire)) break
            }
        }
        if (signal == null && threads.isEmpty()) return null
        val crashing = threads.firstOrNull { it.id == tid } ?: threads.firstOrNull()
        val lines = ArrayList<String>()
        abort?.let { lines += ExitReasons.ABORT_LABEL + " " + it }
        causes.firstOrNull()?.let { lines += tr("cause", "원인") + ": " + it }
        crashing?.frames?.take(MAX_FRAMES)?.forEachIndexed { i, f -> lines += frameLine(i, f) }
        others(threads, crashing)?.let { lines += it }
        return Digest(summary(signal, code, crashing?.name), lines)
    }

    private fun thread(m: Proto): Thread? {
        var id = -1L
        var name = ""
        val frames = ArrayList<Frame>()
        while (m.more()) {
            val (f, w) = m.tag() ?: break
            when {
                f == 1 && w == 0 -> id = m.varint() ?: break
                f == 2 && w == 2 -> name = m.string().orEmpty()
                f == 4 && w == 2 -> m.message()?.let(::frame)?.let { frames += it }
                else -> if (!m.skip(w)) break
            }
        }
        return Thread(id, threadName(name), frames)
    }

    private fun frame(m: Proto): Frame {
        var function = ""
        var offset = 0L
        var file = ""
        while (m.more()) {
            val (f, w) = m.tag() ?: break
            when {
                f == 4 && w == 2 -> function = m.string().orEmpty()
                f == 5 && w == 0 -> offset = m.varint() ?: 0
                f == 6 && w == 2 -> file = m.string().orEmpty()
                else -> if (!m.skip(w)) break
            }
        }
        return Frame(baseName(file), symbol(function), offset)
    }

    private fun frameLine(i: Int, f: Frame): String {
        val fn = if (f.function.isEmpty()) "" else " (" + f.function + (if (f.offset > 0) "+${f.offset}" else "") + ")"
        return "#" + i.toString().padStart(2, '0') + " " + f.lib.ifEmpty { "?" } + fn
    }

    /** K72: the other threads inside the model's or the GPU's libraries (a decode or a load at the same time?). */
    private fun others(threads: List<Thread>, crashing: Thread?): String? {
        val inModel = threads.filter { it !== crashing }.mapNotNull { t ->
            val f = t.frames.take(8).firstOrNull { fr -> MODEL_LIBS.any { fr.lib.contains(it, ignoreCase = true) } } ?: return@mapNotNull null
            "«" + t.name.ifEmpty { "?" } + "» " + f.lib + if (f.function.isEmpty()) "" else " (" + f.function.take(40) + ")"
        }
        if (inModel.isEmpty()) return null
        return tr("other threads in the model's libraries", "모델 라이브러리 안의 다른 스레드") + " (" + inModel.size + "): " +
            inModel.take(MAX_OTHERS).joinToString(", ")
    }

    private fun summary(signal: String?, code: String?, thread: String?): String {
        val sig = signal?.takeIf { it.matches(Regex("SIG[A-Z0-9]{2,8}")) }
        val c = code?.takeIf { it.matches(Regex("[A-Z_0-9]{2,24}")) }
        val parts = listOfNotNull(
            sig?.let { tr("signal", "신호") + " " + it + (c?.let { x -> " ($x)" } ?: "") },
            thread?.takeIf { it.isNotEmpty() }?.let { tr("thread", "스레드") + " «" + it + "»" },
        )
        return parts.joinToString(" · ").ifEmpty { tr("native crash", "네이티브 오류") }
    }

    // ---- a text tombstone ------------------------------------------------------------------------------------------

    private val TEXT_THREAD = Regex("""pid:\s*\d+,\s*tid:\s*(\d+),\s*name:\s*(\S+)""")
    private val TEXT_SIGNAL = Regex("""signal\s+\d+\s+\((SIG[A-Z0-9]+)\),\s*code\s+-?\d+\s+\(([A-Z_0-9]+)\)""")
    private val TEXT_FRAME = Regex("""#(\d+)\s+pc\s+[0-9a-fA-F]+\s+(\S+)(.*)""")

    /** A text tombstone: the crashing thread is the first block; its backtrace ends at the first empty line. */
    fun textTombstone(text: String): Digest? {
        val lines = text.lines()
        val thread = lines.firstNotNullOfOrNull { TEXT_THREAD.find(it) }?.groupValues?.get(2)?.let(::threadName)
        val sig = lines.firstNotNullOfOrNull { TEXT_SIGNAL.find(it) }
        val start = lines.indexOfFirst { it.trim().startsWith("backtrace:") }
        val frames = ArrayList<String>()
        if (start >= 0) {
            for (l in lines.drop(start + 1)) {
                val m = TEXT_FRAME.find(l) ?: if (frames.isEmpty()) continue else break
                val sym = symbolOfText(m.groupValues[3])
                frames += "#" + m.groupValues[1].padStart(2, '0') + " " + baseName(m.groupValues[2]) + if (sym.isEmpty()) "" else " ($sym)"
                if (frames.size >= MAX_FRAMES) break
            }
        }
        if (sig == null && frames.isEmpty()) return null
        val out = ArrayList<String>()
        ExitReasons.abortIn(text)?.let { out += ExitReasons.ABORT_LABEL + " " + it }
        out += frames
        return Digest(summary(sig?.groupValues?.get(1), sig?.groupValues?.get(2), thread), out)
    }

    // ---- an ANR dump ------------------------------------------------------------------------------------------------

    private val ANR_HEADER = Regex("""^"(.*)"\s+(?:daemon\s+)?prio=\d+\s+tid=(\d+)\s+(\w+)""")
    private val ANR_NATIVE = Regex("""native:\s+#(\d+)\s+pc\s+[0-9a-fA-F]+\s+(\S+)(.*)""")
    private val ANR_JAVA = Regex("""^\s*at\s+([A-Za-z_$][\w$]*(?:\.[\w$<>-]+)+)\(""")
    private val ANR_LOCK = Regex("""^\s*-\s+(waiting to lock|waiting on|locked|sleeping on)\s+<[^>]*>\s*(?:\(a\s+([\w.$]+)\))?(?:\s+held by thread\s+(\d+))?""")

    private class Block(val name: String, val tid: String, val state: String, val body: List<String>)

    /** An ANR's text dump: the main thread's state, top frames and lock, and the thread that holds that lock. */
    fun anr(text: String): Digest? {
        val blocks = blocks(text.lines())
        val main = blocks.firstOrNull { it.name == "main" } ?: return null
        val lines = ArrayList<String>()
        var holder: String? = null
        var frames = 0
        for (l in main.body) {
            val item = anrItem(l) ?: continue
            if (item.startsWith("-")) {
                lines += item
                ANR_LOCK.find(l)?.groupValues?.get(3)?.takeIf { it.isNotEmpty() }?.let { holder = holder ?: it }
            } else if (frames < MAX_FRAMES) {
                lines += item
                frames++
            }
            if (frames >= MAX_FRAMES) break
        }
        holder?.let { tid ->
            blocks.firstOrNull { it.tid == tid }?.let { h ->
                lines += tr("holds the lock", "잠금을 가진 스레드") + ": «" + threadName(h.name) + "» " + h.state
                h.body.mapNotNull(::anrItem).filterNot { it.startsWith("-") }.take(MAX_HOLDER_FRAMES).forEach { lines += "  $it" }
            }
        }
        return Digest(tr("main thread", "메인 스레드") + ": " + main.state, lines)
    }

    private fun blocks(lines: List<String>): List<Block> {
        val out = ArrayList<Block>()
        var i = 0
        while (i < lines.size) {
            val h = ANR_HEADER.find(lines[i])
            if (h == null) {
                i++
                continue
            }
            val body = ArrayList<String>()
            i++
            while (i < lines.size && lines[i].isNotBlank() && ANR_HEADER.find(lines[i]) == null) body += lines[i++]
            out += Block(h.groupValues[1], h.groupValues[2], h.groupValues[3].take(20), body)
        }
        return out
    }

    /** A line of a thread's block as kept: a native or Java frame, or a lock line; null for anything else. */
    private fun anrItem(l: String): String? {
        ANR_NATIVE.find(l)?.let { m ->
            val sym = symbolOfText(m.groupValues[3])
            return "#" + m.groupValues[1].padStart(2, '0') + " " + baseName(m.groupValues[2]) + if (sym.isEmpty()) "" else " ($sym)"
        }
        ANR_JAVA.find(l)?.let { return "at " + it.groupValues[1].take(MAX_SYMBOL) }
        ANR_LOCK.find(l)?.let { m ->
            val what = m.groupValues[2].takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
            val by = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { " " + tr("held by thread", "잡고 있는 스레드") + " " + it }.orEmpty()
            return "- " + m.groupValues[1] + what + by
        }
        return null
    }

    // ---- shared ----------------------------------------------------------------------------------------------------

    /** The libraries of the model and of the GPU drivers (ExitReasons' suspects without the voice engines). */
    private val MODEL_LIBS = listOf("litert", "tflite", "xnnpack", "accelerator", "opencl", "vulkan", "gles", "adreno", "mali", "glnext", "gpu")

    /** The system's own libraries: a frame there is rarely the cause. */
    private val SYSTEM = listOf("libc.so", "libart.so", "libbase.so", "libutils.so", "libc++.so", "libm.so", "libdl.so", "liblog.so")

    /** A thread's name as kept: short printable ASCII, no Cyrillic (a name the code gave), else empty. */
    private fun threadName(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty() || t.any { it.code !in 0x20..0x7e }) return ""
        return t.filter { it.isLetterOrDigit() || it in "_-.:#/ " }.take(MAX_NAME)
    }

    /** A function's name as kept: printable ASCII only, at most [MAX_SYMBOL]. */
    private fun symbol(raw: String): String = if (raw.any { it.code !in 0x20..0x7e }) "" else raw.trim().take(MAX_SYMBOL)

    /** "(abort+164) (BuildId: 1a2b)" → "abort+164". */
    private fun symbolOfText(rest: String): String {
        var r = rest.trim().replace(Regex("""\s*\(BuildId:[^)]*\)\s*$"""), "")
        r = r.replace(Regex("""^\(offset 0x[0-9a-fA-F]+\)\s*"""), "")
        return if (r.startsWith("(") && r.endsWith(")")) symbol(r.substring(1, r.length - 1)) else ""
    }

    private fun cause(raw: String): String? {
        if (raw.any { it.code !in 0x20..0x7e }) return null
        return raw.trim().replace(Regex("""0x[0-9a-fA-F]{6,}"""), "0x…").take(MAX_CAUSE).ifEmpty { null }
    }

    private fun baseName(path: String): String = path.substringAfterLast('/').substringAfterLast('!').take(60)

    private fun latin(bytes: ByteArray) = String(bytes, Charsets.ISO_8859_1)

    /** A text tombstone starts with its «*** *** ***» line or the build fingerprint. */
    private fun looksText(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
        return head.trimStart().startsWith("***") || head.contains("Build fingerprint:")
    }

    /** A minimal protobuf reader over [b] from [start] to [end]; every read is bounds-checked (null when cut). */
    private class Proto(private val b: ByteArray, private var pos: Int, private val end: Int) {
        fun more(): Boolean = pos < end

        fun varint(): Long? {
            var shift = 0
            var out = 0L
            while (pos < end && shift < 64) {
                val x = b[pos++].toInt() and 0xff
                out = out or ((x and 0x7f).toLong() shl shift)
                if (x and 0x80 == 0) return out
                shift += 7
            }
            return null
        }

        fun tag(): Pair<Int, Int>? {
            val t = varint() ?: return null
            val field = (t ushr 3).toInt()
            if (field <= 0) return null
            return field to (t and 7).toInt()
        }

        private fun length(): Int? {
            val n = varint() ?: return null
            if (n < 0 || n > end - pos) return null
            return n.toInt()
        }

        fun message(): Proto? {
            val n = length() ?: return null
            return Proto(b, pos, pos + n).also { pos += n }
        }

        fun string(): String? {
            val n = length() ?: return null
            return String(b, pos, n, Charsets.UTF_8).also { pos += n }
        }

        /** Skips a field of wire type [wire]; false when it cannot (a group, or the stream is cut). */
        fun skip(wire: Int): Boolean = when (wire) {
            0 -> varint() != null
            1 -> if (end - pos >= 8) { pos += 8; true } else false
            2 -> length()?.let { pos += it; true } ?: false
            5 -> if (end - pos >= 4) { pos += 4; true } else false
            else -> false
        }
    }
}

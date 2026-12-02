package com.phoneuse.service

import com.phoneuse.crash.CrashJournal
import com.phoneuse.crash.Guard

/**
 * One refresh of what the service knows about the windows, on every window change (GOLOS K28): read the windows,
 * mark the ones whose events are noise, move the hand-off bar. Each part is guarded on its own, so an error in the
 * overlay (K24 hypothesis 1) is written to the crash journal and neither stops the other part nor the service.
 */
internal object WindowsRefresh {
    /** False when the windows could not be read (the service is between connections): nothing else is done. */
    fun <W> run(
        read: () -> List<W>,
        ignore: (List<W>) -> Unit,
        handoff: (List<W>) -> Unit,
        record: (String, Throwable) -> Unit = CrashJournal::record,
    ): Boolean {
        val ws = try {
            read()
        } catch (_: RuntimeException) {
            // Between connections the system refuses the windows; the next window change reads them again.
            return false
        }
        Guard.run("windows.ignored", record) { ignore(ws) }
        Guard.run("windows.handoff", record) { handoff(ws) }
        return true
    }
}

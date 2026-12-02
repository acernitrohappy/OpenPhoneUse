package com.phoneuse.crash

/**
 * Runs a part of the accessibility service so that its failure is written to the journal and the service goes on
 * (GOLOS K28): an error in the overlay or in reading the windows must not end the process, which Android reports as
 * "the service is not working properly". Only the virtual machine's own failures (out of memory, stack overflow)
 * still end it: nothing after them can be trusted.
 */
object Guard {
    /** Runs [block]; on an error records it under [where] and returns [fallback]. */
    inline fun <T> call(
        where: String,
        fallback: T,
        record: (String, Throwable) -> Unit = CrashJournal::record,
        block: () -> T,
    ): T = try {
        block()
    } catch (e: VirtualMachineError) {
        throw e
    } catch (t: Throwable) {
        record(where, t)
        fallback
    }

    /** Runs [block]; on an error records it under [where]. True when it ran to the end. */
    inline fun run(where: String, record: (String, Throwable) -> Unit = CrashJournal::record, block: () -> Unit): Boolean =
        call(where, false, record) {
            block()
            true
        }

    /** Runs every step in order, each guarded on its own: one failing step does not stop the ones after it. */
    fun steps(vararg steps: Pair<String, () -> Unit>, record: (String, Throwable) -> Unit = CrashJournal::record): Int {
        var failed = 0
        for ((where, step) in steps) if (!run(where, record, step)) failed++
        return failed
    }
}

package com.phoneuse.voice

import java.util.concurrent.atomic.AtomicInteger

/**
 * GOLOS K66: the spoken confirmation ([AndroidConfirmVoice]) is reading a question or listening for its answer. The
 * voice conversation then does not open its own microphone on a press: the confirmation owns the microphone, and its
 * «да / нет / стоп» must not be taken for a new instruction. Pure.
 */
object ConfirmVoiceBusy {
    private val count = AtomicInteger(0)

    val busy: Boolean get() = count.get() > 0

    /** Runs [block] marked busy. */
    suspend fun <T> during(block: suspend () -> T): T {
        count.incrementAndGet()
        try {
            return block()
        } finally {
            count.decrementAndGet()
        }
    }
}

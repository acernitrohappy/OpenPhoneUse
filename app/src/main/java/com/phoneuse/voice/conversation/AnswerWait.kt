package com.phoneuse.voice.conversation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** GOLOS K91 (V12): waiting for an answer to be read aloud. Pure. */
object AnswerWait {
    /** How long an answer may take to start being read once the task ended (the voice may still be loading). */
    const val START_MS = 5_000L

    /**
     * Returns once the answer has been read to its end, however long it is: two minutes used to be the limit, and the
     * microphone then opened over it and silenced it. [expect]: a reading is about to start; at most [startMs] is waited
     * for it. That [speaking] does end is the voices' part ([com.phoneuse.voice.SpeechLimits]).
     */
    suspend fun untilRead(speaking: Flow<Boolean>, expect: Boolean, startMs: Long = START_MS) {
        if (expect) withTimeoutOrNull(startMs) { speaking.first { it } }
        speaking.first { !it }
    }
}

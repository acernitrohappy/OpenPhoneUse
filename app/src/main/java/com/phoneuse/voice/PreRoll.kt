package com.phoneuse.voice

/**
 * GOLOS K73: the microphone's audio from the moment it opened until the recognizer is ready for it (the model still
 * loading). [SherpaSpeechToText] opens the microphone first and keeps what it hears here, so the first word, spoken
 * right after the «слушаю» tick, is not lost; then [drain] hands it all to the recognizer, oldest first. Past
 * [capacity] samples the oldest are dropped (a ring). In memory only: never written or sent. Not thread-safe: one
 * worker thread writes and drains it. Pure, tested on the JVM.
 */
class PreRoll(val capacity: Int = DEFAULT_SECONDS * SherpaAudio.SAMPLE_RATE) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val ring = FloatArray(capacity)
    private var start = 0
    private var size = 0

    /** Samples kept now. */
    val sampleCount: Int get() = size

    /** Samples dropped because the ring was full. */
    var dropped = 0L
        private set

    fun write(chunk: FloatArray, n: Int = chunk.size) {
        for (i in 0 until n) {
            if (size < capacity) {
                ring[(start + size) % capacity] = chunk[i]
                size++
            } else {
                ring[start] = chunk[i]
                start = (start + 1) % capacity
                dropped++
            }
        }
    }

    /** Everything kept, oldest first, and empties the ring. */
    fun drain(): FloatArray {
        val out = FloatArray(size) { ring[(start + it) % capacity] }
        start = 0
        size = 0
        return out
    }

    companion object {
        /** The first load of a model takes a second or two; a later one is instant (SherpaModels keeps it). */
        const val DEFAULT_SECONDS = 10
    }
}

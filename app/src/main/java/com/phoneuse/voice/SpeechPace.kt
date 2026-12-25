package com.phoneuse.voice

/**
 * GOLOS K100: how fast the answers are spoken («говори медленнее»), for the phone's own voice and the downloaded one alike:
 * 1 is the voice's usual speed. Kept between starts by [save], which the app sets ([com.phoneuse.phone.AndroidExtras]). Pure.
 */
object SpeechPace {
    private val STEPS = listOf(0.5f, 0.65f, 0.8f, 1f, 1.2f, 1.45f, 1.75f, 2f)

    @Volatile
    var rate: Float = 1f
        private set

    @Volatile
    var save: (Float) -> Unit = {}

    /** One step slower (below 0) or faster; false when it is at the end already. */
    @Synchronized
    fun move(step: Int): Boolean {
        val next = STEPS.getOrNull(STEPS.indexOf(rate) + step.coerceIn(-1, 1)) ?: return false
        set(next)
        return true
    }

    fun reset() = set(1f)

    /** The rate kept from before; anything that is not one of the steps is the usual speed. */
    fun restore(kept: Float) {
        rate = STEPS.firstOrNull { it == kept } ?: 1f
    }

    private fun set(v: Float) {
        rate = v
        save(v)
    }
}

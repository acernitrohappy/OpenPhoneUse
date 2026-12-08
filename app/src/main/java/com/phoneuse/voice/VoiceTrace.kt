package com.phoneuse.voice

/**
 * GOLOS K76: what happened to the last phrases the local voice heard, without a single word of them: how long the
 * speech was, how many words each pass found, which text was taken and why listening ended. Kept in memory only, shown
 * in the self-check (S3), so «обрезается» can be told apart: the microphone cut the phrase, or a pass lost its words.
 */
object VoiceTrace {
    enum class End { PAUSE, RELEASED, STOPPED, TOO_LONG }

    data class Phrase(
        val speechMs: Long,
        val firstWords: Int,
        val secondWords: Int?,
        val taken: SecondPass.Source?,
        val end: End,
        val holding: Boolean,
    )

    private const val KEEP = 10
    private val phrases = ArrayDeque<Phrase>()

    @Synchronized
    fun add(p: Phrase) {
        phrases.addLast(p)
        while (phrases.size > KEEP) phrases.removeFirst()
    }

    @Synchronized
    fun last(): List<Phrase> = phrases.toList()

    @Synchronized
    fun clear() = phrases.clear()

    fun words(text: String?): Int = text?.trim()?.split(Regex("\\s+"))?.count { it.isNotBlank() } ?: 0
}

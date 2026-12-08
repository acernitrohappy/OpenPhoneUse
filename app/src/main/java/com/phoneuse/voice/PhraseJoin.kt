package com.phoneuse.voice

/**
 * GOLOS K73: the whole phrase out of what a recognizer sends in pieces. Pure, tested on the JVM.
 *
 * - Google's recognizers split a partial result into a stable part (RESULTS_RECOGNITION) and an unstable tail
 *   ([UNSTABLE_TEXT]); only the first was shown and kept, so «ответь на сообщение» could end as «ответь» when the
 *   final never came (a manual stop, the 4 s wait). [partial] joins both.
 * - Some engines end with a final result that is only a piece of what they had shown: its beginning («ответь») or
 *   its last segment («бизнес» after «WhatsApp бизнес»). [best] then keeps the longer phrase that was heard.
 */
object PhraseJoin {
    /** The Google recognizers' partial-result key for the words still being decided (not a platform constant). */
    const val UNSTABLE_TEXT = "android.speech.extra.UNSTABLE_TEXT"

    /** A piece is dropped for the heard phrase only when the phrase has at least this many more letters. */
    private const val MIN_EXTRA_LETTERS = 3

    /** The partial text from its stable part and unstable tail; null when both are empty. */
    fun partial(stable: String?, unstable: String?): String? {
        val s = stable?.trim().orEmpty()
        val u = unstable?.trim().orEmpty()
        val joined = when {
            s.isEmpty() -> u
            u.isEmpty() -> s
            else -> "$s $u"
        }
        return joined.takeIf { it.isNotEmpty() }
    }

    /**
     * The text a session ends with, from the engine's [final] and the last [heard] partial: [heard] when [final] is
     * only its beginning or its end (whole words, case and punctuation ignored) and [heard] has words more; else
     * [final].
     */
    fun best(final: String, heard: String): String {
        val f = final.trim()
        val h = heard.trim()
        if (f.isEmpty()) return h
        if (h.isEmpty()) return f
        val fw = words(f)
        val hw = words(h)
        if (fw.isEmpty() || hw.size <= fw.size) return f
        val prefix = hw.subList(0, fw.size) == fw
        val suffix = hw.subList(hw.size - fw.size, hw.size) == fw
        if (!prefix && !suffix) return f
        val extra = (if (prefix) hw.drop(fw.size) else hw.dropLast(fw.size)).sumOf { it.length }
        return if (extra >= MIN_EXTRA_LETTERS) h else f
    }

    private fun words(s: String): List<String> =
        s.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
}

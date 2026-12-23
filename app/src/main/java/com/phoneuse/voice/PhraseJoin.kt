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
        // GOLOS K91 (V4): «не отправляй» heard and «отправляй» final: two letters, and the opposite command.
        if (PhraseLoss.negationDropped(heard = h, final = f)) return h
        val prefix = hw.subList(0, fw.size) == fw
        val suffix = hw.subList(hw.size - fw.size, hw.size) == fw
        if (!prefix && !suffix) return f
        val extra = (if (prefix) hw.drop(fw.size) else hw.dropLast(fw.size)).sumOf { it.length }
        return if (extra >= MIN_EXTRA_LETTERS) h else f
    }

    /** The words of [s] as they are compared: lower case, «ё» as «е», no punctuation. */
    internal fun words(s: String): List<String> =
        s.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
}

/**
 * GOLOS K91 (V4): what one text of a phrase lost against another, word by word. The two are lined up on the words they
 * share; what stands between two shared words is a gap. A gap filled with other letters is a fix («ю туп» → «ютуб»,
 * «сергей» → «сергею»); an emptied or much shorter one is a loss («кофе» → «ко», «вечером» → nothing). Pure.
 */
object PhraseLoss {
    /** Words that turn a command into its opposite: their loss is never a fix. */
    private val NEGATIONS = setOf("не", "нет", "ни", "без", "никогда", "нельзя")

    /** A word this long (or one with a digit) carries meaning; shorter ones («в», «и», «на») and «эээ» may go. */
    private const val CONTENT_LETTERS = 3

    /** A gap shorter by at least this many letters, and by more than a quarter, lost a piece of a word. */
    private const val CUT_LETTERS = 2

    private class Gap(val from: List<String>, val to: List<String>)

    /** [second] has fewer negations than [first], or lost or cut one of its content words: [first] must stay. */
    fun lost(first: String, second: String): Boolean {
        val a = PhraseJoin.words(first)
        val b = PhraseJoin.words(second)
        if (NEGATIONS.any { n -> a.count { it == n } > b.count { it == n } }) return true
        return gaps(a, b).any { g ->
            if (g.to.isEmpty()) return@any g.from.any(::content)
            val was = g.from.sumOf { it.length }
            val now = g.to.sumOf { it.length }
            g.from.any(::content) && was - now >= CUT_LETTERS && now * 4 < was * 3
        }
    }

    /** Both texts begin with the same word. */
    fun sameStart(a: String, b: String): Boolean =
        PhraseJoin.words(a).firstOrNull().let { it != null && it == PhraseJoin.words(b).firstOrNull() }

    /** [final] has nothing where [heard] has a negation (a negation corrected into another word is not dropped). */
    fun negationDropped(heard: String, final: String): Boolean =
        gaps(PhraseJoin.words(heard), PhraseJoin.words(final)).any { g -> g.to.isEmpty() && g.from.any { it in NEGATIONS } }

    private fun content(word: String): Boolean =
        (word.length >= CONTENT_LETTERS && word.toSet().size > 1) || word.any(Char::isDigit)

    /** Where [a] and [b] differ, between the words of their longest common subsequence. */
    private fun gaps(a: List<String>, b: List<String>): List<Gap> {
        val common = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            common[i][j] = if (a[i] == b[j]) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
        }
        val out = ArrayList<Gap>()
        var i = 0
        var j = 0
        var fromA = 0
        var fromB = 0
        fun close() {
            if (i > fromA || j > fromB) out += Gap(a.subList(fromA, i), b.subList(fromB, j))
        }
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] -> {
                    close()
                    i++
                    j++
                    fromA = i
                    fromB = j
                }
                common[i + 1][j] >= common[i][j + 1] -> i++
                else -> j++
            }
        }
        i = a.size
        j = b.size
        close()
        return out
    }
}

package com.phoneuse.eyesfree

import com.phoneuse.i18n.tr

/**
 * GOLOS K65: a reply as it should sound for someone who does not look at the screen («Без экрана»): no Markdown marks
 * (*, #, `, list bullets, quotes), no emoji or pictographs, a link said as the word «ссылка» (its text, when it has one),
 * line breaks as pauses. Pure, for the tests and for ReadAloud.
 */
object SpeechText {
    private val FENCE = Regex("""```[\s\S]*?```""")
    private val MD_LINK = Regex("""!?\[([^\]]*)]\((?:[^()]|\([^()]*\))*\)""")
    private val URL = Regex("""(?i)\b(?:https?://|www\.)[^\s)>\]]+""")
    private val LINE_MARK = Regex("""(?m)^\s{0,3}(?:#{1,6}\s*|>\s?|[-*+•]\s+)""")
    private val INLINE_MARK = Regex("""[*_`~|#]""")

    /**
     * Emoji and pictographs: the symbol and pictograph planes, dingbats and misc symbols (⚡ ✅ ☀), arrows used as
     * icons, regional flags, the variation selector and the joiner that glue emoji together, keycap marks.
     */
    private val EMOJI = Regex(
        "[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{2190}-\\x{21FF}\\x{2300}-\\x{23FF}" +
            "\\x{25A0}-\\x{25FF}\\x{FE0E}\\x{FE0F}\\x{200D}\\x{20E3}\\x{E0020}-\\x{E007F}\\x{1F1E6}-\\x{1F1FF}]",
    )
    private val SPACES = Regex("""[ \t]+""")
    private val END = Regex("""[.!?…:;,]$""")

    /** [text] cleaned for text-to-speech. */
    fun clean(text: String): String {
        val word = tr("link", "링크")
        var t = FENCE.replace(text, " ")
        t = MD_LINK.replace(t) { m -> m.groupValues[1].trim().ifEmpty { word } }
        t = URL.replace(t, word)
        t = LINE_MARK.replace(t, "")
        t = INLINE_MARK.replace(t, "")
        t = EMOJI.replace(t, "")
        // Each line is a pause: a line without its own end gets a full stop.
        val lines = t.lines().map { SPACES.replace(it, " ").trim() }.filter { it.isNotEmpty() }
        return lines.joinToString(" ") { if (END.containsMatchIn(it)) it else "$it." }.trim()
    }
}

package com.phoneuse.ui.home

import com.phoneuse.app.Announcement
import com.phoneuse.i18n.tr

/** GOLOS K92: what a screen reader hears of the app's own lines. Pure. */
object NoticeText {
    /** An older line is not read by a window that has only now come up. */
    const val FRESH_MS = 15_000L

    /** Longer answers are read by hand from the chat. */
    private const val MAX_ANSWER = 400

    fun fresh(a: Announcement?, now: Long): Boolean = a != null && now - a.at in 0..FRESH_MS

    /** The live region's words: a changed text is what gets read, so the same line said again differs by a space. */
    fun spoken(a: Announcement): String = if (a.seq % 2 == 0L) a.text else a.text + "\u00A0"

    /** The end of a task: [answer] already starts with its status when it was not done. */
    fun taskEnded(answer: String): String {
        val t = answer.replace(Regex("\\s+"), " ").trim()
        return tr("The task ended. ", "작업이 끝났어요. ") + if (t.length <= MAX_ANSWER) t else t.take(MAX_ANSWER).trimEnd() + "…"
    }
}

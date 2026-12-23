package com.phoneuse.voice.conversation

import com.phoneuse.voice.PhraseJoin
import com.phoneuse.voice.PhraseLoss

/**
 * GOLOS K91 (V5, V11): what the user had said when the app's own speech closed the microphone on them. The next phrase
 * goes on from it, or repeats it from the start (people do both). Pure.
 */
class KeptWords {
    private var words = ""

    fun add(heard: String) {
        words = join(heard)
    }

    /** The whole phrase: the kept words and [text] after them, or [text] alone when it says them again. Forgets them. */
    fun join(text: String): String {
        val before = take() ?: return text.trim()
        val now = text.trim()
        if (now.isEmpty()) return before
        return if (PhraseLoss.sameStart(before, now)) PhraseJoin.best(now, before) else "$before $now"
    }

    /** The kept words, forgotten; null when there are none. */
    fun take(): String? = words.takeIf { it.isNotBlank() }.also { words = "" }
}

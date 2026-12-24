package com.phoneuse.app

import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.QuickPath

/**
 * GOLOS K43: which runs may do a simple request without the model ([com.phoneuse.agent.QuickPath]), and the line on its
 * reply. Only the user's own words count: a message typed or said in the app or the side-button sheet. Never a card
 * button (its text was not written by the user), a routine (it fires by itself, maybe quoting a notification), a
 * side-button suggestion (written from the screen), a message with attachments, or the cloud run of the hybrid brain.
 */
object QuickRun {
    fun allowed(setting: Boolean, source: Source, suggested: Boolean, attachments: Int, routine: Boolean, forced: Boolean): Boolean =
        setting && source.trustsUserAuthorized() && !suggested && attachments == 0 && !routine && !forced

    /**
     * Whether [text] will most likely be done without the model: then the paired computer is not waited for (K37 asks
     * it for up to a few seconds), since no model is needed. The quick path may still hand the task to the model.
     */
    fun likely(allowed: Boolean, said: String): Boolean {
        if (!allowed) return false
        // K93: as the loop reads it (hesitations and talk around the request aside).
        val text = com.phoneuse.agent.intent.Utterance.resolve(said).phrase
        // K65: a «Глаза закрыты» screen command needs no model; «что на фото» may want the computer's eyes.
        com.phoneuse.eyesfree.EyesFreeCommand.parse(text)?.let {
            return it != com.phoneuse.eyesfree.EyesFreeCommand.Photo && !(it is com.phoneuse.eyesfree.EyesFreeCommand.ReadMore && it.bare)
        }
        // A call goes the model's way on a build without the call tools (the dialer's screen): the computer stays in play.
        val intent = QuickIntent.parse(text) ?: return false
        // K93: a lone «дальше» is the player's only after a pause; otherwise it is a word to the model.
        if (intent is QuickIntent.Media && intent.bare) return com.phoneuse.agent.MediaMemory.justPaused
        return intent !is QuickIntent.Call
    }

    /** The reply's notice once the code gave the result: [placeLine] (K42's "📱 Ran on the phone"…) becomes "⚡ …". */
    fun notice(notice: String?, placeLine: String?): String {
        val badge = QuickPath.BADGE
        if (notice.isNullOrBlank()) return badge
        if (placeLine != null && placeLine in notice) return notice.replace(placeLine, badge)
        return "$badge\n$notice"
    }
}

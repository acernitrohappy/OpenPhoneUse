package com.phoneuse.eyesfree

import com.phoneuse.i18n.APP_NAME
import com.phoneuse.i18n.tr

/**
 * GOLOS K65 item 3: the end of a task for someone who does not see the screen: what was done (the reply) and where they
 * are now, in one short line after it, unless the reply already says where. With «Без экрана» ([mode]) the line is a
 * brief look at the new screen. Pure: AgentRunner gives the reading of the screen the run left.
 */
object EyesFreeReply {
    /**
     * [reply] with «Сейчас на экране: …» from [now] (the screen the run ended on). [returning]: the run goes back to the
     * GOLOS chat, where a sighted user sees the reply; then only [mode] adds «Сейчас: чат ГОЛОС». Unchanged when there is
     * nothing to add or the reply already names the place.
     */
    fun withWhere(reply: String, now: ScreenDescriber.Reading?, returning: Boolean, mode: Boolean): String {
        val line = when {
            returning -> if (mode) tr("Now: the $APP_NAME chat.", "지금: $APP_NAME 대화.") else return reply
            now == null -> return reply
            mode -> ScreenDescriber.brief(now)
            else -> ScreenDescriber.nowLine(now)
        }
        if (saysWhere(reply, now, line, mode)) return reply
        val body = reply.trimEnd()
        return if (body.isEmpty()) line else "$body\n$line"
    }

    /** The reply already holds the line, or (outside «Без экрана») names the app it ended in. */
    private fun saysWhere(reply: String, now: ScreenDescriber.Reading?, line: String, mode: Boolean): Boolean {
        if (reply.contains(line)) return true
        val prefix = line.substringBefore(':')
        if (prefix.length in 3 until line.length && reply.contains("$prefix:")) return true
        val app = now?.app?.takeIf { it.length >= 3 } ?: return false
        return !mode && reply.contains(app, ignoreCase = true)
    }

    /**
     * The note for the model with «Без экрана» on, next to the memories' note: short spoken answers, no emoji and no
     * Markdown, the result first. Null when the mode is off and there is no other note.
     */
    fun note(other: String?, mode: Boolean): String? {
        if (!mode) return other
        val eyes = "The user does not look at the screen (eyes-free mode): every answer is read aloud. Answer in one or " +
            "two short sentences, result first, no emoji, no Markdown, no links or lists."
        return listOfNotNull(other?.takeIf { it.isNotBlank() }, eyes).joinToString("\n\n")
    }
}

package com.phoneuse.voice.conversation

import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.PathPhrases
import com.phoneuse.voice.OpenQuestion
import com.phoneuse.voice.PhraseJoin
import com.phoneuse.voice.PhraseLoss

/** Where a voice conversation is. */
enum class ConversationPhase {
    /** No conversation. */
    OFF,

    /** The microphone is open (after the «слушаю» beep) for the next request. */
    LISTENING,

    /** A task runs. The microphone opens only on a press (headset button, the screen button): a new instruction. */
    THINKING,

    /** The answer is being read aloud; a press stops it and listens at once. */
    SPEAKING,

    /** A new request came while a task runs: «finish it first, cancel it, or add this?» is asked and answered. */
    ASKING,
}

/** Why a conversation ended. */
enum class ConversationEnd {
    /** «Хватит», «спасибо, всё». */
    STOP_WORD,

    /** Nothing was said for the silence time (Settings, 8 s by default). */
    SILENCE,

    /** The user closed it (the screen's «Закончить разговор», the window's ×). */
    CLOSED,

    /** The request did not start a task (another one runs, no brain): nothing to follow. */
    NO_RUN,

    /** The microphone may not open now (no permission, no recognizer, the window went away). */
    CANNOT_LISTEN,
}

/** The short sentences the conversation says itself ([ConversationText] words them). */
enum class ConversationLine {
    ASK_FINISH_OR_CANCEL, ASK_AGAIN, CANCEL_AND_START, AFTER_THIS, ADDED, STOPPED, CARRY_ON, BYE,

    /** GOLOS K91 (V9): a call or another app took the microphone; the button opens it again. */
    INTERRUPTED,

    /** GOLOS K91 (V10): an instruction during a task was not understood. */
    NOT_HEARD,

    /** GOLOS K95: the answer to the task's question fits none or several of its options ([OpenQuestion.again]). */
    WHICH_OPTION,

    /** K105: what a microphone nobody pressed heard is no answer to the task's question ([OpenQuestion.NOT_AN_ANSWER]). */
    QUESTION_WAITS,
}

/** What the driver ([com.phoneuse.assist.ConversationLoop]) must do after an event, in order. */
sealed interface ConversationAction {
    /** Open the microphone; [beep]: the short «слушаю» signal first (not when listening on after a silence). */
    data class Listen(val beep: Boolean) : ConversationAction

    /** Close the microphone and drop what it heard. */
    data object CancelListening : ConversationAction

    /** Start a task with [text]; then wait for it like [AwaitRun]. */
    data class Send(val text: String) : ConversationAction

    /** A task the host just started is running: wait for its end ([ConversationMachine.runEnded]). */
    data object AwaitRun : ConversationAction

    /** Give [text] to the running task (the K46 instruction queue); if it is refused, [ConversationMachine.steerRefused]. */
    data class Steer(val text: String) : ConversationAction

    /** Stop the running task (the same stop as the screen's Stop button). */
    data object StopRun : ConversationAction

    /** Silence whatever GOLOS is saying. */
    data object StopSpeech : ConversationAction

    /** Wait until the task's answer has been read aloud, then [ConversationMachine.speechEnded]. */
    data object AwaitAnswer : ConversationAction

    /** Say [line]; when said, [ConversationMachine.lineDone] (not when an [End] follows in the same list). */
    data class Say(val line: ConversationLine) : ConversationAction

    /** The conversation is over; the running task, if any, goes on. */
    data class End(val reason: ConversationEnd) : ConversationAction
}

/**
 * GOLOS K66 «Непрерывный разговор»: the conversation state machine. A voice request starts a task ([follow]); its
 * answer is read aloud; then GOLOS listens again (a beep, the microphone opens), and so on, until the user says an
 * ending phrase ([ConversationWords.endsConversation]) or says nothing for [silenceMs].
 *
 * - Interrupting: a press (the headset button, the screen button) while the answer is read stops it and listens at
 *   once; while a task runs it opens the microphone for a new instruction.
 * - A stop phrase while a task runs stops the task ([ConversationWords.stopsTask]).
 * - Anything else said while a task runs is a new request: GOLOS asks «finish it first, cancel it, or add this?»
 *   ([NewTaskChoice]): cancel stops the task and starts the new one; finish waits for the task's answer, then starts
 *   it; add hands it to the running task. Not understood twice, or not heard: finish (nothing is lost or cut short).
 *
 * GOLOS K95: while the task's own question («Какой Иван?») is on its card, what is said is the answer to it.
 *
 * The microphone is never open while GOLOS speaks: listening starts only after the answer or a line has been said
 * (no echo of its own voice is taken for the user's words). GOLOS K91: when it must speak while the user does, the
 * microphone is closed first and opened again after ([micTaken], [micBack]); the words said before are kept ([kept]).
 * Pure: times come in as [now] (ms), the driver carries the actions out.
 */
class ConversationMachine(
    val silenceMs: Long = DEFAULT_SILENCE_MS,
    /** K90: a path is being recorded: «готово», «стоп», «хватит», «всё» end the recording first, not the conversation. */
    private val recordingPath: () -> Boolean = { PathDemo.open },
) {
    private enum class Next { NONE, SEND_NOW, SEND_AFTER_ANSWER }

    var phase: ConversationPhase = ConversationPhase.OFF
        private set

    /** A task of this conversation is running. */
    var runActive: Boolean = false
        private set

    /** The microphone is open (or opening) for this conversation. */
    var micOpen: Boolean = false
        private set

    /** The new request waiting for the running task (asked about, or queued to start after it). */
    var pending: String? = null
        private set

    /** The task was stopped by the user's voice: its (cut) answer is not read out. */
    var stoppedByUser: Boolean = false
        private set

    private var next = Next.NONE
    private var silenceSince = 0L
    private var lineSpeaking = false
    private var listenAfterLine = false

    /** K105: the microphone was last opened by the user's press, not by the conversation itself. */
    private var pressed = false
    private var unclear = 0

    /** GOLOS K91 (V11): words have come through the microphone that is open now. */
    private var talking = false

    /** GOLOS K91 (V5): the microphone closed only for GOLOS's own speech and opens again after it. */
    private var resume = false
    private var loudAt: Long? = null

    /** GOLOS K91 (V5, V11): what the user had said when GOLOS's own speech closed the microphone. */
    private val kept = KeptWords()

    /** The host has just started a task from the user's voice: the conversation begins by waiting for it. */
    fun follow(now: Long): List<ConversationAction> {
        if (phase != ConversationPhase.OFF) return emptyList()
        clear()
        phase = ConversationPhase.THINKING
        runActive = true
        silenceSince = now
        return listOf(ConversationAction.AwaitRun)
    }

    /** The task did not start after all. */
    fun runFailed(): List<ConversationAction> {
        if (phase == ConversationPhase.OFF) return emptyList()
        return end(ConversationEnd.NO_RUN, micOpen)
    }

    /** The running task ended (done, failed or stopped). */
    fun runEnded(now: Long): List<ConversationAction> {
        if (phase == ConversationPhase.OFF || !runActive) return emptyList()
        runActive = false
        resume = false
        val out = mutableListOf<ConversationAction>()
        // A press-to-talk still open when the task ends: closed, so the answer is not heard by the microphone. K91 (V11):
        // not when the user is in the middle of a phrase: it is the next request ([heard]); the answer, when it starts
        // to be read, closes the microphone itself ([micTaken]).
        if (micOpen && !(talking && phase == ConversationPhase.THINKING)) {
            micOpen = false
            out += ConversationAction.CancelListening
        }
        if (phase == ConversationPhase.ASKING) {
            // The question is moot: the old task is over. Its answer first, then the new request.
            if (lineSpeaking) out += ConversationAction.StopSpeech
            lineSpeaking = false
            listenAfterLine = false
            next = Next.SEND_AFTER_ANSWER
        }
        if (next == Next.SEND_NOW) return out + sendPending(now)
        phase = ConversationPhase.SPEAKING
        out += ConversationAction.AwaitAnswer
        return out
    }

    /** The answer has been read (or there was nothing to read). */
    fun speechEnded(now: Long): List<ConversationAction> {
        if (phase != ConversationPhase.SPEAKING) return emptyList()
        if (next == Next.SEND_AFTER_ANSWER) return sendPending(now)
        if (micOpen) {
            // K91 (V11): nothing was read and the user is still talking: go on hearing them.
            phase = ConversationPhase.LISTENING
            silenceSince = now
            return emptyList()
        }
        return listen(now, beep = true)
    }

    /** One of the conversation's own lines has been said. */
    fun lineDone(now: Long): List<ConversationAction> {
        if (!lineSpeaking) return emptyList()
        lineSpeaking = false
        if (listenAfterLine && (phase == ConversationPhase.ASKING || phase == ConversationPhase.LISTENING || OpenQuestion.open)) {
            listenAfterLine = false
            return openMic(now, beep = true)
        }
        listenAfterLine = false
        return emptyList()
    }

    /** The user said [text] (the recognizer's final text). */
    fun heard(text: String, now: Long): List<ConversationAction> {
        if (phase == ConversationPhase.OFF) return emptyList()
        if (text.isBlank()) return heardNothing(now)
        micOpen = false
        if (phase == ConversationPhase.THINKING || phase == ConversationPhase.LISTENING) answerTask(text, now)?.let { return it }
        // A stop word is never glued to what was said before it.
        val words = if (ConversationWords.stopsTask(text)) text.trim().also { kept.take() } else kept.join(text)
        return when (phase) {
            ConversationPhase.LISTENING -> if (ConversationWords.endsConversation(words) && !endsRecording(words)) {
                end(ConversationEnd.STOP_WORD, mic = false, bye = true)
            } else {
                phase = ConversationPhase.THINKING
                runActive = true
                stoppedByUser = false
                listOf(ConversationAction.Send(words))
            }
            ConversationPhase.THINKING -> when {
                ConversationWords.stopsTask(words) -> stopTask()
                else -> {
                    phase = ConversationPhase.ASKING
                    pending = listOfNotNull(pending, words).joinToString("\n")
                    next = Next.NONE
                    unclear = 0
                    say(ConversationLine.ASK_FINISH_OR_CANCEL, listenAfter = true)
                }
            }
            ConversationPhase.ASKING -> answer(ConversationWords.choice(words), now)
            // K91 (V11): said during the task, finished after it ended: the next request, once the answer has been read.
            ConversationPhase.SPEAKING -> if (ConversationWords.stopsTask(words)) {
                pending = null
                next = Next.NONE
                listOf(ConversationAction.StopSpeech) + listen(now, beep = true)
            } else {
                pending = listOfNotNull(pending, words).joinToString("\n")
                next = Next.SEND_AFTER_ANSWER
                emptyList()
            }
            ConversationPhase.OFF -> emptyList()
        }
    }

    /** K95: [text] to the task's open question; null when none waits. Words kept from before the question are not its answer. */
    private fun answerTask(text: String, now: Long): List<ConversationAction>? {
        // K105: a microphone that opened by itself takes only an exact answer.
        val said = if (pressed) OpenQuestion.say(text) else OpenQuestion.sayUnasked(text)
        if (said == OpenQuestion.Said.NONE) return null
        kept.take()
        // LISTENING: another task (a routine) asks while the conversation waits for the next request; it listens on.
        val waiting = phase == ConversationPhase.LISTENING
        return when (said) {
            OpenQuestion.Said.CANCEL -> if (waiting) {
                listOf(ConversationAction.StopRun) + say(ConversationLine.STOPPED, listenAfter = true)
            } else {
                stopTask()
            }
            OpenQuestion.Said.UNCLEAR -> if (!pressed) say(ConversationLine.QUESTION_WAITS) else say(ConversationLine.WHICH_OPTION, listenAfter = true)
            else -> if (waiting) openMic(now, beep = true) else emptyList()
        }
    }

    private fun endsRecording(words: String): Boolean =
        recordingPath() && PathPhrases.parse(words, recording = true) == PathPhrases.Ask.Finish

    /** Listening ended with nothing heard (silence, not understood). */
    fun heardNothing(now: Long): List<ConversationAction> {
        if (!micOpen) return emptyList()
        micOpen = false
        return when (phase) {
            ConversationPhase.LISTENING -> if (now - silenceSince >= silenceMs) {
                silence(now, mic = false)
            } else {
                // Still within the silence time: listen on, without another beep.
                micOpen = true
                listOf(ConversationAction.Listen(beep = false))
            }
            ConversationPhase.ASKING -> answer(NewTaskChoice.UNKNOWN, now)
            ConversationPhase.THINKING -> {
                val words = kept.take()
                // K95: what was said before the task's question is no answer to it.
                if (words != null && !OpenQuestion.open) heard(words, now) else say(ConversationLine.NOT_HEARD)
            }
            else -> emptyList()
        }
    }

    /** The microphone hears speech (words are coming): the silence time starts again. */
    fun activity(now: Long) {
        if (phase == ConversationPhase.LISTENING) silenceSince = now
    }

    /** GOLOS K91 (V11): [activity] with words in it: the user is in the middle of a phrase. */
    fun words(now: Long) {
        if (micOpen) talking = true
        activity(now)
    }

    /** GOLOS K91 (V7): the microphone is loud, no words yet: somebody may have just begun to speak ([tick]). */
    fun loud(now: Long) {
        loudAt = now
    }

    /** A clock tick while listening: the silence time is over with nothing said. */
    fun tick(now: Long): List<ConversationAction> {
        if (phase != ConversationPhase.LISTENING || lineSpeaking || resume) return emptyList()
        val quiet = now - silenceSince
        // K91 (V9): the microphone was taken away: the button works for a while, then the conversation is over.
        if (!micOpen) return if (quiet >= PAUSED_MS) end(ConversationEnd.SILENCE, mic = false) else emptyList()
        if (quiet < silenceMs) return emptyList()
        // K91 (V7): begun to speak in the last second of the silence time: a moment more for the words to come.
        if (quiet < silenceMs + LATE_START_MS && loudAt?.let { now - it < LOUD_NOW_MS } == true) return emptyList()
        return silence(now, mic = true)
    }

    /** The silence time is over: what was kept is the request, else the conversation ends. */
    private fun silence(now: Long, mic: Boolean): List<ConversationAction> {
        val words = kept.take() ?: return end(ConversationEnd.SILENCE, mic)
        return (if (mic) listOf(ConversationAction.CancelListening) else emptyList()) + heard(words, now)
    }

    /**
     * GOLOS K91 (V5, V9): the open microphone was closed from outside with [heard] said so far. [ownSpeech]: GOLOS
     * itself has something to say (a confirmation, a late answer): the words are kept and [micBack] opens it again.
     * Otherwise a call or another app took the sound: that is said, and the button opens the microphone.
     */
    fun micTaken(heard: String, ownSpeech: Boolean, now: Long): List<ConversationAction> {
        if (phase == ConversationPhase.OFF || !micOpen) return emptyList()
        micOpen = false
        silenceSince = now
        if (ownSpeech) {
            if (phase != ConversationPhase.ASKING) kept.add(heard)
            // After an answer the conversation listens anyway.
            resume = phase != ConversationPhase.SPEAKING
            return emptyList()
        }
        kept.take()
        return if (phase == ConversationPhase.SPEAKING) emptyList() else say(ConversationLine.INTERRUPTED)
    }

    /** GOLOS K91 (V5): GOLOS's own speech that closed the microphone is over. */
    fun micBack(now: Long): List<ConversationAction> {
        if (!resume || micOpen || lineSpeaking) return emptyList()
        pressed = false
        return openMic(now, beep = true)
    }

    /**
     * A press of the headset button or the screen button. While GOLOS speaks: it stops and listens at once (barge-in
     * by button). While a task runs: the microphone opens for a new instruction. While listening it does nothing here
     * (the press ends the phrase where the microphone is handled).
     */
    fun press(now: Long): List<ConversationAction> = open(now).also { pressed = true }

    private fun open(now: Long): List<ConversationAction> = when (phase) {
        ConversationPhase.SPEAKING -> if (micOpen) {
            emptyList()
        } else if (next == Next.SEND_AFTER_ANSWER) {
            listOf(ConversationAction.StopSpeech) + sendPending(now)
        } else {
            listOf(ConversationAction.StopSpeech) + listen(now, beep = true)
        }
        ConversationPhase.ASKING -> if (lineSpeaking) {
            lineSpeaking = false
            listenAfterLine = false
            listOf(ConversationAction.StopSpeech) + openMic(now, beep = false)
        } else if (!micOpen) {
            openMic(now, beep = true)
        } else {
            emptyList()
        }
        ConversationPhase.THINKING -> if (micOpen) {
            emptyList()
        } else {
            val out = mutableListOf<ConversationAction>()
            if (lineSpeaking) out += ConversationAction.StopSpeech
            lineSpeaking = false
            listenAfterLine = false
            out + openMic(now, beep = true)
        }
        // K91 (V9): the microphone was taken away: the button opens it again.
        ConversationPhase.LISTENING -> if (micOpen) {
            emptyList()
        } else {
            val out = if (lineSpeaking) listOf(ConversationAction.StopSpeech) else emptyList()
            lineSpeaking = false
            out + openMic(now, beep = true)
        }
        ConversationPhase.OFF -> emptyList()
    }

    /** The microphone could not be opened (no permission, no recognizer, a confirmation holds it, the window went). */
    fun cannotListen(now: Long): List<ConversationAction> {
        micOpen = false
        return when (phase) {
            // A press during a task: nothing happens; the task goes on.
            ConversationPhase.THINKING -> emptyList()
            // The answer to the question cannot be heard: the safe choice.
            ConversationPhase.ASKING -> answer(NewTaskChoice.FINISH, now)
            ConversationPhase.LISTENING, ConversationPhase.SPEAKING -> end(ConversationEnd.CANNOT_LISTEN, mic = false)
            ConversationPhase.OFF -> emptyList()
        }
    }

    /** The running task refused [text] (it ended meanwhile): it starts after the task instead. */
    fun steerRefused(text: String, now: Long): List<ConversationAction> {
        if (phase == ConversationPhase.OFF) return emptyList()
        pending = listOfNotNull(pending, text).joinToString("\n")
        if (runActive) {
            next = Next.SEND_AFTER_ANSWER
            return emptyList()
        }
        return sendPending(now)
    }

    /** The user closed the conversation. The running task, if any, goes on. */
    fun close(): List<ConversationAction> {
        if (phase == ConversationPhase.OFF) return emptyList()
        val out = mutableListOf<ConversationAction>()
        if (lineSpeaking || phase == ConversationPhase.SPEAKING) out += ConversationAction.StopSpeech
        return out + end(ConversationEnd.CLOSED, micOpen)
    }

    private fun answer(choice: NewTaskChoice, now: Long): List<ConversationAction> {
        val words = pending
        if (words == null) {
            if (!runActive) return listen(now, beep = true)
            phase = ConversationPhase.THINKING
            return emptyList()
        }
        return when (choice) {
            NewTaskChoice.CANCEL -> {
                phase = ConversationPhase.THINKING
                next = Next.SEND_NOW
                stoppedByUser = true
                listOf(ConversationAction.StopRun) + say(ConversationLine.CANCEL_AND_START)
            }
            NewTaskChoice.FINISH -> {
                phase = ConversationPhase.THINKING
                next = Next.SEND_AFTER_ANSWER
                say(ConversationLine.AFTER_THIS)
            }
            NewTaskChoice.ADD -> {
                phase = ConversationPhase.THINKING
                pending = null
                next = Next.NONE
                listOf(ConversationAction.Steer(words)) + say(ConversationLine.ADDED)
            }
            NewTaskChoice.NEVERMIND -> {
                phase = ConversationPhase.THINKING
                pending = null
                next = Next.NONE
                say(ConversationLine.CARRY_ON)
            }
            NewTaskChoice.STOP -> stopTask()
            NewTaskChoice.UNKNOWN -> if (++unclear < 2) {
                say(ConversationLine.ASK_AGAIN, listenAfter = true)
            } else {
                answer(NewTaskChoice.FINISH, now)
            }
        }
    }

    private fun stopTask(): List<ConversationAction> {
        phase = ConversationPhase.THINKING
        pending = null
        next = Next.NONE
        stoppedByUser = true
        return listOf(ConversationAction.StopRun) + say(ConversationLine.STOPPED)
    }

    private fun sendPending(now: Long): List<ConversationAction> {
        val words = pending ?: return listen(now, beep = true)
        pending = null
        next = Next.NONE
        phase = ConversationPhase.THINKING
        runActive = true
        stoppedByUser = false
        return listOf(ConversationAction.Send(words))
    }

    private fun listen(now: Long, beep: Boolean): List<ConversationAction> {
        phase = ConversationPhase.LISTENING
        pressed = false
        return openMic(now, beep)
    }

    private fun openMic(now: Long, beep: Boolean): List<ConversationAction> {
        micOpen = true
        talking = false
        resume = false
        loudAt = null
        silenceSince = now
        return listOf(ConversationAction.Listen(beep))
    }

    private fun say(line: ConversationLine, listenAfter: Boolean = false): List<ConversationAction> {
        lineSpeaking = true
        listenAfterLine = listenAfter
        return listOf(ConversationAction.Say(line))
    }

    private fun end(reason: ConversationEnd, mic: Boolean, bye: Boolean = false): List<ConversationAction> {
        val out = mutableListOf<ConversationAction>()
        if (mic) out += ConversationAction.CancelListening
        if (bye) out += ConversationAction.Say(ConversationLine.BYE)
        out += ConversationAction.End(reason)
        clear()
        return out
    }

    private fun clear() {
        phase = ConversationPhase.OFF
        runActive = false
        micOpen = false
        pending = null
        stoppedByUser = false
        next = Next.NONE
        lineSpeaking = false
        listenAfterLine = false
        pressed = false
        unclear = 0
        talking = false
        resume = false
        loudAt = null
        kept.take()
    }

    companion object {
        /** K91 (V9): how long a conversation whose microphone was taken away waits for the button. */
        const val PAUSED_MS = 60_000L

        /** K91 (V7): how much longer than the silence time a voice that has just begun is waited for. */
        const val LATE_START_MS = 4_000L
        private const val LOUD_NOW_MS = 1_000L

        /** «Тишина N секунд», the default of the setting. */
        const val DEFAULT_SILENCE_MS = 8_000L
    }
}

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

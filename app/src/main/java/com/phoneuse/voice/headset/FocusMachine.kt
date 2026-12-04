package com.phoneuse.voice.headset

/** The audio focus GOLOS holds: while it answers, other sound is lowered; while it listens, music pauses. */
enum class FocusKind {
    /** AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK: music keeps playing, quieter. */
    ANSWER,

    /** AUDIOFOCUS_GAIN_TRANSIENT: music pauses, so the microphone does not hear it. */
    LISTEN,
}

/** Another app took the focus (AudioManager.OnAudioFocusChangeListener). */
enum class FocusLoss { CAN_DUCK, TRANSIENT, PERMANENT }

/** What [HandsFree] must do after an event. */
sealed interface FocusAction {
    /** Give up the held focus first (if any), then ask for [kind]. */
    data class Request(val kind: FocusKind) : FocusAction

    /** Give the focus back: the paused or lowered music comes back. */
    data object Abandon : FocusAction

    /** Silence the answer being read (barge-in, or a call took the sound). */
    data object StopAnswer : FocusAction

    /** Drop the listening session (a call took the sound). */
    data object StopListening : FocusAction
}

/**
 * GOLOS K40: the focus state machine. Two inputs, "an answer is being heard" and "the microphone is open"; the focus
 * held follows them: listening wins (music paused), else answering (music lowered), else none. Opening the
 * microphone while an answer is heard stops the answer (barge-in by the mic button or the headset button). Losing the
 * focus to another app for longer than a duck (a call, a navigation prompt that pauses) stops both. Pure; [HandsFree]
 * carries the actions out on the main thread.
 */
class FocusMachine {
    var answering: Boolean = false
        private set
    var listening: Boolean = false
        private set

    /** The focus held now, or null. */
    var held: FocusKind? = null
        private set

    /** The answer started (true) or ended (false) being heard. */
    fun answer(on: Boolean): List<FocusAction> {
        // Speech that starts while the microphone is open (an error read out) keeps the listening focus until it closes.
        answering = on
        return settle()
    }

    /** The microphone opened (true) or closed (false). Opening it while an answer is heard stops the answer. */
    fun listen(on: Boolean): List<FocusAction> {
        val out = mutableListOf<FocusAction>()
        if (on && answering) {
            answering = false
            out += FocusAction.StopAnswer
        }
        listening = on
        return out + settle()
    }

    /** Another app took the focus. A duck is accepted; anything longer stops what GOLOS was doing. */
    fun lost(loss: FocusLoss): List<FocusAction> {
        if (loss == FocusLoss.CAN_DUCK || held == null) return emptyList()
        val out = mutableListOf<FocusAction>()
        if (answering) out += FocusAction.StopAnswer
        if (listening) out += FocusAction.StopListening
        answering = false
        listening = false
        held = null
        out += FocusAction.Abandon
        return out
    }

    /** Everything ends (the app is wiped or the voice released). */
    fun reset(): List<FocusAction> {
        answering = false
        listening = false
        return settle()
    }

    private fun settle(): List<FocusAction> {
        val want = when {
            listening -> FocusKind.LISTEN
            answering -> FocusKind.ANSWER
            else -> null
        }
        if (want == held) return emptyList()
        held = want
        return listOf(if (want == null) FocusAction.Abandon else FocusAction.Request(want))
    }
}

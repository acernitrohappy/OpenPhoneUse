package com.phoneuse.voice.headset

/** What one press of the headset button does while GOLOS holds the media buttons. */
enum class ButtonAction {
    /** Barge-in: the answer being read stops at once. */
    STOP_ANSWER,

    /** The phrase is done: stop listening and keep what was heard. */
    STOP_LISTENING,

    /** Ask again: the hands-free window ([HeadsetVoiceHost]) listens once more. */
    LISTEN,

    /** Not GOLOS's to handle. */
    NONE,
}

/**
 * GOLOS K40: the headset button while GOLOS is active. Its media session takes the buttons only while it answers,
 * listens or shows the hands-free window ([sessionActive]); otherwise the music player keeps them. Pure.
 */
object HeadsetButton {
    /** KeyEvent codes a headset sends for its one button (KEYCODE_HEADSETHOOK, MEDIA_PLAY_PAUSE, MEDIA_PLAY, MEDIA_PAUSE, MEDIA_STOP). */
    val KEYS: Set<Int> = setOf(79, 85, 126, 127, 86)

    /** Whether GOLOS's media session should be active and take the buttons. */
    fun sessionActive(answering: Boolean, listening: Boolean, hostOpen: Boolean): Boolean = answering || listening || hostOpen

    /**
     * The press of [keyCode] (only the first key-down counts: [repeat] 0). Stopping comes first: an answer, then a
     * microphone; only with nothing going on does a press start listening, and only in the hands-free window.
     */
    fun decide(keyCode: Int, down: Boolean, repeat: Int, answering: Boolean, listening: Boolean, hostOpen: Boolean): ButtonAction {
        if (keyCode !in KEYS || !down || repeat != 0) return ButtonAction.NONE
        return when {
            answering -> ButtonAction.STOP_ANSWER
            listening -> ButtonAction.STOP_LISTENING
            hostOpen -> ButtonAction.LISTEN
            else -> ButtonAction.NONE
        }
    }
}

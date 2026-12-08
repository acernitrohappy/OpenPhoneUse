package com.phoneuse.voice.conversation

/**
 * GOLOS K66: when the conversation goes on after an answer. Settings → Voice → Headphones → «Разговор»:
 * - in headphones: on by default. The user wears them on purpose, nobody else hears the answers, the microphone is
 *   the headset's (or the phone's, close to the mouth), and the phone's speaker does not play into it;
 * - on the phone's speaker: off by default. The microphone would open again in the room after every answer and take
 *   other people's words, a TV or the tail of GOLOS's own answer for a request; one tap on the mic stays the rule.
 * Pure.
 */
object ConversationPolicy {
    const val HEADSET_DEFAULT = true
    const val SPEAKER_DEFAULT = false
    const val SILENCE_DEFAULT_S = 8

    /** The silence times offered, seconds. */
    val SILENCE_OPTIONS_S: List<Int> = listOf(5, 8, 12, 20)

    /** Whether to listen again after an answer, given where the sound goes now. */
    fun enabled(headphones: Boolean, inHeadphones: Boolean, onSpeaker: Boolean): Boolean = if (headphones) inHeadphones else onSpeaker

    /** A stored silence time back to one of [SILENCE_OPTIONS_S]; anything else is the default. */
    fun silenceSeconds(stored: Int?): Int = stored?.takeIf { it in SILENCE_OPTIONS_S } ?: SILENCE_DEFAULT_S

    /**
     * Whether an output device (AudioDeviceInfo type, kept literal so this stays plain JVM code) is something worn or
     * a car: wired headset or headphones, USB headset, Bluetooth (call or media), hearing aid, LE Audio headset or
     * speaker. The phone's own speaker and earpiece are not.
     */
    fun isHeadphones(type: Int): Boolean = type in HEADPHONE_TYPES

    /** TYPE_WIRED_HEADSET 3, WIRED_HEADPHONES 4, BLUETOOTH_SCO 7, BLUETOOTH_A2DP 8, USB_HEADSET 22, HEARING_AID 23, BLE_HEADSET 26, BLE_SPEAKER 27. */
    private val HEADPHONE_TYPES: Set<Int> = setOf(3, 4, 7, 8, 22, 23, 26, 27)
}

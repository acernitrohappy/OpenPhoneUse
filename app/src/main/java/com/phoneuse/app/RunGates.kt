package com.phoneuse.app

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import com.phoneuse.agent.UserGate
import com.phoneuse.voice.ConfirmVoice
import com.phoneuse.voice.VoiceConfirmGate

/**
 * The confirmation gate of one run: [base] (the card, on the overlay or in the chat) inside [VoiceConfirmGate],
 * so the card is also read out and answered by voice while Settings "Voice confirmation" ([voiceSetting]) is on.
 *
 * A routine may fire with nobody near the phone: there the voice joins in only while [someoneCanHear] (the screen
 * is on or headphones are connected, see [Listening]), asked again at each confirmation; otherwise only the card
 * waits, and gives up after [TimedUserGate.ROUTINE_TIMEOUT_MS]. "Stop" said aloud calls [onStop] (ends the task).
 */
internal object RunGates {
    fun build(
        base: UserGate,
        source: Source,
        voice: ConfirmVoice,
        voiceSetting: suspend () -> Boolean,
        someoneCanHear: () -> Boolean,
        onStop: () -> Unit,
    ): UserGate {
        val enabled: suspend () -> Boolean = if (source == Source.ROUTINE) {
            { voiceSetting() && someoneCanHear() }
        } else {
            voiceSetting
        }
        val spoken = VoiceConfirmGate(base, voice, enabled, onStop)
        // The waiting card is announced by announceCards (with Approve / Deny where allowed).
        return if (source != Source.ROUTINE) spoken else TimedUserGate(spoken, TimedUserGate.ROUTINE_TIMEOUT_MS)
    }
}

/**
 * Whether someone can hear a spoken question now: the screen is on (PowerManager.isInteractive, also on the lock
 * screen) or audio goes to headphones (wired, USB, Bluetooth headset or A2DP such as a car, BLE). A phone speaker
 * with the screen off is not enough: the phone may be in a pocket or another room.
 */
internal class Listening(context: Context) {
    private val app = context.applicationContext

    fun someoneCanHear(): Boolean = screenOn() || headphones()

    private fun screenOn(): Boolean = runCatching {
        app.getSystemService(PowerManager::class.java)?.isInteractive == true
    }.getOrDefault(false)

    private fun headphones(): Boolean = runCatching {
        val audio = app.getSystemService(AudioManager::class.java) ?: return@runCatching false
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }
    }.getOrDefault(false)

    private companion object {
        val HEADPHONES: Set<Int> = buildSet {
            add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            add(AudioDeviceInfo.TYPE_USB_HEADSET)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            add(AudioDeviceInfo.TYPE_HEARING_AID)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(AudioDeviceInfo.TYPE_BLE_HEADSET)
                add(AudioDeviceInfo.TYPE_BLE_SPEAKER)
            }
        }
    }
}

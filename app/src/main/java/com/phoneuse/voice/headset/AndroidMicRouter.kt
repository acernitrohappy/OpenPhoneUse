package com.phoneuse.voice.headset

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.annotation.TargetApi
import androidx.core.content.ContextCompat
import java.util.concurrent.Executor

/**
 * The input [com.phoneuse.voice.SherpaSpeechToText] records from (AudioRecord.setPreferredDevice), set by
 * [AndroidMicRouter.prefer]; null leaves it to Android. Read once per session, before recording starts.
 */
object MicRouting {
    @Volatile
    var preferredInput: AudioDeviceInfo? = null
        internal set

    /** GOLOS K91 (V2): the headset's call-audio link is up, so only the call stream is heard in it ([com.phoneuse.voice.VoiceCues]). */
    @Volatile
    var linkUp: Boolean = false
        internal set
}

/**
 * [MicRouter] on the phone. A Bluetooth headset's microphone works only over its call-audio link: on Android 12+
 * AudioManager.setCommunicationDevice (confirmed by OnCommunicationDeviceChangedListener) and clearCommunicationDevice;
 * before that startBluetoothSco (confirmed by ACTION_SCO_AUDIO_STATE_UPDATED) and stopBluetoothSco. While the link is
 * up the headset is in its "call" mode: music in it is paused (GOLOS holds the transient focus then anyway). Wired and
 * USB headsets need no link. The audio mode is never changed. Main thread.
 */
class AndroidMicRouter(context: Context) : MicRouter {
    private val app = context.applicationContext
    private val audio: AudioManager? = app.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    /** An AudioManager.OnCommunicationDeviceChangedListener (Android 12+), kept untyped for Android 11. */
    private var commListener: Any? = null
    private var scoReceiver: BroadcastReceiver? = null
    private var scoStarted = false

    override fun inputs(): List<MicDevice> {
        val am = audio ?: return emptyList()
        val list = am.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull { d -> kind(d.type)?.let { MicDevice(d.id, it) } }
        // Android 12+: a Bluetooth headset may be listed only among the communication devices until its link is up.
        val comm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { am.availableCommunicationDevices }.getOrDefault(emptyList())
                .mapNotNull { d -> kind(d.type)?.takeIf { it in MicChoice.BLUETOOTH }?.let { MicDevice(d.id, it) } }
                .filter { c -> list.none { it.kind == c.kind } }
        } else {
            emptyList()
        }
        return list + comm
    }

    override fun route(device: MicDevice, onUp: () -> Unit): Boolean {
        val am = audio ?: return false
        clear()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) routeS(am, device, onUp) else routeSco(am, onUp)
    }

    @TargetApi(Build.VERSION_CODES.S)
    private fun routeS(am: AudioManager, device: MicDevice, onUp: () -> Unit): Boolean {
        val type = commType(device.kind) ?: return false
        val target = am.availableCommunicationDevices.firstOrNull { it.type == type } ?: return false
        val listener = AudioManager.OnCommunicationDeviceChangedListener { d ->
            if (d?.type == type) main.post { up(onUp) }
        }
        am.addOnCommunicationDeviceChangedListener(Executor { main.post(it) }, listener)
        commListener = listener
        if (!am.setCommunicationDevice(target)) {
            clear()
            return false
        }
        if (am.communicationDevice?.type == type) main.post { up(onUp) }
        return true
    }

    private fun up(onUp: () -> Unit) {
        // A report that comes after [clear] is about a link that is gone.
        if (commListener != null || scoStarted) MicRouting.linkUp = true
        onUp()
    }

    @Suppress("DEPRECATION") // The only way below Android 12.
    private fun routeSco(am: AudioManager, onUp: () -> Unit): Boolean {
        if (!am.isBluetoothScoAvailableOffCall) return false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)
                if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                    am.isBluetoothScoOn = true
                    up(onUp)
                }
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED), ContextCompat.RECEIVER_NOT_EXPORTED)
        scoReceiver = receiver
        scoStarted = true
        am.startBluetoothSco()
        return true
    }

    override fun prefer(device: MicDevice?) {
        MicRouting.preferredInput = device?.let { d ->
            runCatching {
                val inputs = audio?.getDevices(AudioManager.GET_DEVICES_INPUTS).orEmpty()
                inputs.firstOrNull { it.id == d.id } ?: inputs.firstOrNull { kind(it.type) == d.kind }
            }.getOrNull()
        }
    }

    @Suppress("DEPRECATION")
    override fun clear() {
        val am = audio ?: return
        val listener = commListener
        if (listener != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                am.removeOnCommunicationDeviceChangedListener(listener as AudioManager.OnCommunicationDeviceChangedListener)
                am.clearCommunicationDevice()
            }.onFailure { warn("clearing the communication device failed", it) }
        }
        commListener = null
        runCatching {
            scoReceiver?.let { app.unregisterReceiver(it) }
            if (scoStarted) {
                am.isBluetoothScoOn = false
                am.stopBluetoothSco()
            }
        }.onFailure { warn("stopping SCO failed", it) }
        scoReceiver = null
        scoStarted = false
        MicRouting.linkUp = false
        MicRouting.preferredInput = null
    }

    private fun warn(message: String, t: Throwable) {
        runCatching { Log.w(TAG, message, t) }
    }

    companion object {
        private const val TAG = "AndroidMicRouter"

        /** AudioDeviceInfo.TYPE_BLE_HEADSET (Android 12); never reported below it. */
        private const val BLE_HEADSET = 26

        /** AudioDeviceInfo type → [InputKind]; null for types that are not a microphone the user talks into. */
        fun kind(type: Int): InputKind? = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> InputKind.BUILTIN
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> InputKind.WIRED
            AudioDeviceInfo.TYPE_USB_HEADSET -> InputKind.USB
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> InputKind.BLUETOOTH_SCO
            BLE_HEADSET -> InputKind.BLE
            else -> null
        }

        private fun commType(kind: InputKind): Int? = when (kind) {
            InputKind.BLUETOOTH_SCO -> AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            InputKind.BLE -> BLE_HEADSET
            else -> null
        }
    }
}

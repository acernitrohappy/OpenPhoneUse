package com.phoneuse.voice.headset

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * GOLOS K40: Settings → Voice → Headphones, in their own small preferences file so the voice code reads them on the
 * spot without suspending. [micMode] "Microphone: auto / phone / headset" (default auto); [buttonCall] "Call with the
 * headphone button" (default off). The button call is also the enabled state of
 * [HeadsetVoiceActivity][com.phoneuse.assist.HeadsetVoiceActivity] (disabled in the manifest): while off, Android
 * does not even offer GOLOS for the headset's voice command.
 */
object HeadsetSettings {
    private const val FILE = "golos_headset"
    private const val MIC_MODE = "mic_mode"
    private const val BUTTON_CALL = "button_call"
    const val BUTTON_CALL_DEFAULT = false
    val MIC_MODE_DEFAULT = MicMode.AUTO
    private const val ACTIVITY = "com.phoneuse.assist.HeadsetVoiceActivity"

    private val _micMode = MutableStateFlow(MIC_MODE_DEFAULT)
    val micMode: StateFlow<MicMode> = _micMode.asStateFlow()

    private val _buttonCall = MutableStateFlow(BUTTON_CALL_DEFAULT)
    val buttonCall: StateFlow<Boolean> = _buttonCall.asStateFlow()

    @Volatile
    private var prefs: SharedPreferences? = null

    /** Loads the stored values once (cheap; safe to call often). */
    fun load(context: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            _micMode.value = MicMode.of(p.getString(MIC_MODE, null))
            _buttonCall.value = p.getBoolean(BUTTON_CALL, BUTTON_CALL_DEFAULT)
            prefs = p
        }
    }

    /** The microphone mode now (after [load]; the default before it). */
    fun micModeNow(): MicMode = _micMode.value

    fun setMicMode(context: Context, mode: MicMode) {
        load(context)
        prefs?.edit()?.putString(MIC_MODE, mode.name)?.apply()
        _micMode.value = mode
    }

    fun setButtonCall(context: Context, on: Boolean) {
        load(context)
        prefs?.edit()?.putBoolean(BUTTON_CALL, on)?.apply()
        _buttonCall.value = on
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        runCatching {
            context.packageManager.setComponentEnabledSetting(ComponentName(context.packageName, ACTIVITY), state, PackageManager.DONT_KILL_APP)
        }
    }
}

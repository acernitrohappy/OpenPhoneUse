package com.phoneuse.voice.headset

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import com.phoneuse.voice.conversation.ConversationPolicy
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
    private const val CONV_HEADPHONES = "conversation_headphones"
    private const val CONV_SPEAKER = "conversation_speaker"
    private const val CONV_SILENCE = "conversation_silence_s"

    private val _micMode = MutableStateFlow(MIC_MODE_DEFAULT)
    val micMode: StateFlow<MicMode> = _micMode.asStateFlow()

    private val _buttonCall = MutableStateFlow(BUTTON_CALL_DEFAULT)
    val buttonCall: StateFlow<Boolean> = _buttonCall.asStateFlow()

    private val _conversationHeadphones = MutableStateFlow(ConversationPolicy.HEADSET_DEFAULT)

    /** GOLOS K66: «Разговор в наушниках»: listen again after an answer while sound goes to headphones (default on). */
    val conversationHeadphones: StateFlow<Boolean> = _conversationHeadphones.asStateFlow()

    private val _conversationSpeaker = MutableStateFlow(ConversationPolicy.SPEAKER_DEFAULT)

    /** GOLOS K66: «Разговор через динамик»: the same on the phone's speaker (default off, see [ConversationPolicy]). */
    val conversationSpeaker: StateFlow<Boolean> = _conversationSpeaker.asStateFlow()

    private val _silenceSeconds = MutableStateFlow(ConversationPolicy.SILENCE_DEFAULT_S)

    /** GOLOS K66: the conversation ends after this many seconds of silence (default 8). */
    val silenceSeconds: StateFlow<Int> = _silenceSeconds.asStateFlow()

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
            _conversationHeadphones.value = p.getBoolean(CONV_HEADPHONES, ConversationPolicy.HEADSET_DEFAULT)
            _conversationSpeaker.value = p.getBoolean(CONV_SPEAKER, ConversationPolicy.SPEAKER_DEFAULT)
            _silenceSeconds.value = ConversationPolicy.silenceSeconds(p.getInt(CONV_SILENCE, ConversationPolicy.SILENCE_DEFAULT_S))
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

    fun setConversationHeadphones(context: Context, on: Boolean) {
        load(context)
        prefs?.edit()?.putBoolean(CONV_HEADPHONES, on)?.apply()
        _conversationHeadphones.value = on
    }

    fun setConversationSpeaker(context: Context, on: Boolean) {
        load(context)
        prefs?.edit()?.putBoolean(CONV_SPEAKER, on)?.apply()
        _conversationSpeaker.value = on
    }

    fun setSilenceSeconds(context: Context, seconds: Int) {
        val s = ConversationPolicy.silenceSeconds(seconds)
        load(context)
        prefs?.edit()?.putInt(CONV_SILENCE, s)?.apply()
        _silenceSeconds.value = s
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

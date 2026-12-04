package com.phoneuse.voice.headset

/**
 * GOLOS K40, a security decision: a request asked with the headset button while the phone is locked may only be
 * answered. Nothing on the phone is operated, opened, read or changed: every tool is refused with [REFUSAL] except
 * [ALLOWED] (finish the answer; battery, network and storage, which a lock screen shows anyway). The model then tells
 * the user to unlock the phone. [HeadsetVoiceActivity][com.phoneuse.assist.HeadsetVoiceActivity] turns it on for
 * the run it starts and off when that run ends; ToolExecutor asks [refusal] before every tool. Pure, no Android.
 */
object LockedHandsFree {
    /** The tools a locked hands-free run may use. */
    val ALLOWED: Set<String> = setOf("finish", "device_status")

    /** What the model gets for any other tool (the tool protocol is English, like every other tool result). */
    const val REFUSAL =
        "LOCKED: the phone is locked and this request came from the headset button, so only questions are answered. " +
            "Nothing on the phone may be opened, read or changed. Do not try other tools: finish now and tell the user, " +
            "in their language, to unlock the phone for this."

    @Volatile
    private var active = false

    /** Whether a locked hands-free run is going on. */
    val isActive: Boolean get() = active

    /** The run that is about to start came from the headset button on a locked phone. */
    fun begin() {
        active = true
    }

    /** That run ended. */
    fun end() {
        active = false
    }

    /** Why [tool] may not run now, or null when it may. */
    fun refusal(tool: String): String? = refusal(tool, active)

    /** [refusal] for an explicit state (tests). */
    fun refusal(tool: String, active: Boolean): String? = if (active && tool !in ALLOWED) REFUSAL else null
}

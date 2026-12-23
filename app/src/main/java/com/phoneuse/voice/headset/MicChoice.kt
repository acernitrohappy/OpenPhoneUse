package com.phoneuse.voice.headset

/**
 * GOLOS K40: which microphone listens. Settings "Voice → Microphone": [AUTO] (the default) and [HEADSET] take a
 * connected headset's microphone, [PHONE] always the phone's own. Pure, tested on the JVM; [AndroidMicRouter] reads
 * the devices and switches the route.
 */
enum class MicMode {
    AUTO, PHONE, HEADSET;

    companion object {
        /** A stored name back to the mode; anything unknown is [AUTO]. */
        fun of(name: String?): MicMode = entries.firstOrNull { it.name == name } ?: AUTO
    }
}

/** What an input device is, as far as the choice cares (AudioDeviceInfo types mapped by [AndroidMicRouter]). */
enum class InputKind { BUILTIN, WIRED, USB, BLUETOOTH_SCO, BLE, OTHER }

/** One input the phone reports: AudioDeviceInfo.id and its kind. */
data class MicDevice(val id: Int, val kind: InputKind)

/** How a session's microphone is set up. */
sealed interface MicPlan {
    /** Leave it to Android (no headset, or no built-in microphone reported). */
    data object System : MicPlan

    /**
     * Record from [device]. [needsRoute]: a Bluetooth headset, whose microphone works only once the call-audio link
     * is up (setCommunicationDevice on Android 12+, SCO before); the session waits for it ([MicFallback]).
     */
    data class Device(val device: MicDevice, val needsRoute: Boolean) : MicPlan {
        val headset: Boolean get() = device.kind != InputKind.BUILTIN
    }
}

object MicChoice {
    /** Headsets in the order they are preferred: a cable is plugged in on purpose, then LE Audio, then classic Bluetooth. */
    private val HEADSETS = listOf(InputKind.WIRED, InputKind.USB, InputKind.BLE, InputKind.BLUETOOTH_SCO)

    /** Bluetooth kinds: their microphone needs the call-audio link. */
    val BLUETOOTH: Set<InputKind> = setOf(InputKind.BLUETOOTH_SCO, InputKind.BLE)

    /** The connected headset microphone to use, or null when there is none. */
    fun headset(inputs: List<MicDevice>): MicDevice? =
        HEADSETS.firstNotNullOfOrNull { kind -> inputs.firstOrNull { it.kind == kind } }

    /** The phone's own microphone, or null when the phone does not report one. */
    fun phone(inputs: List<MicDevice>): MicDevice? = inputs.firstOrNull { it.kind == InputKind.BUILTIN }

    /**
     * The plan for one session: [MicMode.PHONE] pins the phone's microphone (so a wired headset does not take it);
     * [MicMode.AUTO] and [MicMode.HEADSET] take the headset when one is connected, else leave the choice to Android.
     */
    fun plan(mode: MicMode, inputs: List<MicDevice>): MicPlan = when (mode) {
        MicMode.PHONE -> phoneOnly(inputs)
        MicMode.AUTO, MicMode.HEADSET -> headset(inputs)?.let { MicPlan.Device(it, it.kind in BLUETOOTH) } ?: MicPlan.System
    }

    /** The plan after a headset gave no sound: the phone's microphone. */
    fun phoneOnly(inputs: List<MicDevice>): MicPlan = phone(inputs)?.let { MicPlan.Device(it, needsRoute = false) } ?: MicPlan.System
}

/**
 * The fall-back rule: a headset microphone that has not come up (route not confirmed) or has sent no sound within
 * [windowMs] is dropped and the phone's microphone listens instead, so the user is never left talking to a dead mic.
 */
object MicFallback {
    /** "~1.5 s" of the card; [MicMode.HEADSET] waits longer for slow headsets, since the user asked for it. */
    fun windowMs(mode: MicMode): Long = if (mode == MicMode.HEADSET) HEADSET_WINDOW_MS else AUTO_WINDOW_MS

    const val AUTO_WINDOW_MS = 1_500L

    /** GOLOS K91 (V8): onRmsChanged's lowest level (dB) and below: the microphone sends nothing. */
    const val NO_SOUND_LEVEL = -2f
    const val HEADSET_WINDOW_MS = 3_000L

    enum class Verdict { WAIT, KEEP, FALL_BACK }

    /**
     * [plan] the session's plan, [elapsedMs] since the step being checked began, [routeUp] the call-audio link
     * reported up (always true for a plan that needs none), [heard] the recognizer reported sound (a level, speech or
     * text).
     */
    fun verdict(plan: MicPlan, mode: MicMode, elapsedMs: Long, routeUp: Boolean, heard: Boolean): Verdict {
        if (plan !is MicPlan.Device || !plan.headset) return Verdict.KEEP
        val up = routeUp || !plan.needsRoute
        if (up && heard) return Verdict.KEEP
        return if (elapsedMs >= windowMs(mode)) Verdict.FALL_BACK else Verdict.WAIT
    }
}

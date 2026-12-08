package com.phoneuse.voice.headset

import com.phoneuse.voice.ListenOptions
import com.phoneuse.voice.SpeechToText
import com.phoneuse.voice.VoiceError

/** Switches the microphone route; [AndroidMicRouter] on the phone, a fake in JVM tests. Main thread. */
interface MicRouter {
    /** The inputs connected now (built-in, wired, USB, Bluetooth headset, LE Audio headset). */
    fun inputs(): List<MicDevice>

    /**
     * Asks for [device]'s call-audio link (Bluetooth); [onUp] runs on the main thread once it is up, possibly at once.
     * False when it could not even be asked.
     */
    fun route(device: MicDevice, onUp: () -> Unit): Boolean

    /** The input our own recorder prefers (AudioRecord.setPreferredDevice), or null for Android's choice. */
    fun prefer(device: MicDevice?)

    /** Drops the call-audio link and the preference: music and calls sound as before. */
    fun clear()
}

/** Runs [block] after [ms] on the main thread; the result cancels it. */
fun interface Scheduler {
    fun after(ms: Long, block: () -> Unit): () -> Unit
}

/** What happened to a session's microphone, for the log and the diagnostics. */
enum class MicEvent { PHONE, HEADSET, HEADSET_FAILED_FELL_BACK }

/**
 * GOLOS K40: [inner] (any recognizer: the local model or the system one) listening through the microphone that
 * [mode] picks ([MicChoice]). A Bluetooth headset's microphone needs the call-audio link: the session starts once
 * [router] reports it up. When it is not up within [MicFallback.windowMs], or the headset then sends no sound for as
 * long, the link is dropped and the session starts again on the phone's microphone ([MicEvent.HEADSET_FAILED_FELL_BACK]).
 * The link is dropped whenever the session ends: results, an error, a cancel or release. Main thread only.
 */
class RoutedSpeechToText(
    val inner: SpeechToText,
    private val router: MicRouter,
    private val mode: () -> MicMode,
    private val schedule: Scheduler,
    /**
     * GOLOS K73: how long after the call-audio link reports up the session still waits before the recognizer opens
     * the microphone: the headset's sound starts flowing a moment after the link is up, and the first word would be
     * spoken into silence. 0 starts at once.
     */
    private val settleMs: Long = 0,
    private val onEvent: (MicEvent) -> Unit = {},
) : SpeechToText {
    /** Bumped by every start, cancel and release: older timers and callbacks stay quiet. */
    private var session = 0
    private var timer: (() -> Unit)? = null
    private var routed = false

    /** The options of the current session, passed on to [inner] (K73). */
    private var options = ListenOptions()

    override fun start(languageTag: String, listener: SpeechToText.Listener): Boolean = start(languageTag, listener, ListenOptions())

    override fun start(languageTag: String, listener: SpeechToText.Listener, options: ListenOptions): Boolean {
        this.options = options
        val id = ++session
        cancelTimer()
        val m = mode()
        val inputs = runCatching { router.inputs() }.getOrDefault(emptyList())
        val plan = MicChoice.plan(m, inputs)
        if (plan !is MicPlan.Device || !plan.needsRoute) {
            dropRoute()
            router.prefer((plan as? MicPlan.Device)?.device)
            onEvent(if ((plan as? MicPlan.Device)?.headset == true) MicEvent.HEADSET else MicEvent.PHONE)
            return startInner(id, languageTag, listener, plan, m, inputs)
        }
        // Bluetooth: wait for the link, at most the fall-back window.
        routed = true
        // Settled once: by the link coming up, or by the fall-back. A link that comes up after the fall-back is ignored.
        var up = false
        var settled = false
        val asked = runCatching {
            router.route(plan.device) {
                if (id != session || settled) return@route
                settled = true
                up = true
                cancelTimer()
                router.prefer(plan.device)
                onEvent(MicEvent.HEADSET)
                val open = {
                    if (id == session && !startInner(id, languageTag, listener, plan, m, inputs)) listener.onError(VoiceError.UNAVAILABLE)
                }
                if (settleMs > 0) timer = schedule.after(settleMs) { timer = null; open() } else open()
            }
        }.getOrDefault(false)
        if (!asked) {
            if (settled) return true
            settled = true
            return fallBack(id, languageTag, listener, m, inputs)
        }
        if (!up) {
            timer = schedule.after(MicFallback.windowMs(m)) {
                if (id == session && !settled && MicFallback.verdict(plan, m, MicFallback.windowMs(m), routeUp = false, heard = false) == MicFallback.Verdict.FALL_BACK) {
                    settled = true
                    fallBack(id, languageTag, listener, m, inputs)
                }
            }
        }
        return true
    }

    override fun stop() = inner.stop()

    override fun cancel() {
        session++
        cancelTimer()
        inner.cancel()
        dropRoute()
    }

    override fun release() {
        session++
        cancelTimer()
        dropRoute()
        inner.release()
    }

    /** The session is over without touching [inner] (its owner releases it). */
    fun end() {
        session++
        cancelTimer()
        dropRoute()
    }

    private fun startInner(
        id: Int,
        languageTag: String,
        listener: SpeechToText.Listener,
        plan: MicPlan,
        m: MicMode,
        inputs: List<MicDevice>,
    ): Boolean {
        val watch = Watch(id, listener)
        if (!inner.start(languageTag, watch, options)) {
            dropRoute()
            return false
        }
        // A headset that is up but sends nothing: the phone's microphone takes over after the window.
        if (plan is MicPlan.Device && plan.headset) {
            timer = schedule.after(MicFallback.windowMs(m)) {
                if (id == session && MicFallback.verdict(plan, m, MicFallback.windowMs(m), routeUp = true, heard = watch.heard) == MicFallback.Verdict.FALL_BACK) {
                    inner.cancel()
                    fallBack(++session, languageTag, listener, m, inputs)
                }
            }
        }
        return true
    }

    private fun fallBack(id: Int, languageTag: String, listener: SpeechToText.Listener, m: MicMode, inputs: List<MicDevice>): Boolean {
        cancelTimer()
        dropRoute()
        val plan = MicChoice.phoneOnly(inputs)
        router.prefer((plan as? MicPlan.Device)?.device)
        onEvent(MicEvent.HEADSET_FAILED_FELL_BACK)
        val started = startInner(id, languageTag, listener, plan, m, inputs)
        if (!started) listener.onError(VoiceError.UNAVAILABLE)
        return true
    }

    private fun cancelTimer() {
        timer?.invoke()
        timer = null
    }

    private fun dropRoute() {
        if (routed) runCatching { router.clear() }
        routed = false
        runCatching { router.prefer(null) }
    }

    /** Passes [listener]'s events on, notes whether sound came, and drops the link when the session ends. */
    private inner class Watch(private val id: Int, private val listener: SpeechToText.Listener) : SpeechToText.Listener {
        var heard = false
            private set

        private fun current(block: () -> Unit) {
            if (id == session) block()
        }

        private fun finished() {
            cancelTimer()
            dropRoute()
        }

        override fun onReady() = current { listener.onReady() }
        override fun onBeginningOfSpeech() = current {
            heard = true
            listener.onBeginningOfSpeech()
        }
        override fun onLevel(rmsDb: Float) = current {
            heard = true
            listener.onLevel(rmsDb)
        }
        override fun onPartial(text: String?) = current {
            heard = true
            listener.onPartial(text)
        }
        override fun onEndOfSpeech() = current { listener.onEndOfSpeech() }
        override fun onResults(results: List<String>) = current {
            finished()
            listener.onResults(results)
        }
        override fun onError(error: VoiceError) = current {
            finished()
            listener.onError(error)
        }
    }
}

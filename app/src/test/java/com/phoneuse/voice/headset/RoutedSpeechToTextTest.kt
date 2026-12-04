package com.phoneuse.voice.headset

import com.phoneuse.voice.SpeechToText
import com.phoneuse.voice.VoiceError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** K40-1: the recognizer listens through the chosen microphone, falls back to the phone's, and always drops the link. */
class RoutedSpeechToTextTest {
    private val builtin = MicDevice(1, InputKind.BUILTIN)
    private val sco = MicDevice(4, InputKind.BLUETOOTH_SCO)
    private val wired = MicDevice(2, InputKind.WIRED)

    private class FakeRouter(var inputs: List<MicDevice>, var canRoute: Boolean = true) : MicRouter {
        val log = mutableListOf<String>()
        var onUp: (() -> Unit)? = null
        var preferred: MicDevice? = null
        override fun inputs() = inputs
        override fun route(device: MicDevice, onUp: () -> Unit): Boolean {
            log += "route(${device.kind})"
            this.onUp = onUp
            return canRoute
        }
        override fun prefer(device: MicDevice?) {
            preferred = device
        }
        override fun clear() {
            log += "clear"
        }
    }

    private class FakeClock : Scheduler {
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        override fun after(ms: Long, block: () -> Unit): () -> Unit {
            val t = ms to block
            timers += t
            return { timers.remove(t) }
        }
        fun fire() {
            val now = timers.toList()
            timers.clear()
            now.forEach { it.second() }
        }
    }

    private class FakeStt : SpeechToText {
        val log = mutableListOf<String>()
        var listener: SpeechToText.Listener? = null
        var preferredAtStart: MicDevice? = null
        lateinit var router: FakeRouter
        override fun start(languageTag: String, listener: SpeechToText.Listener): Boolean {
            log += "start"
            preferredAtStart = router.preferred
            this.listener = listener
            return true
        }
        override fun stop() { log += "stop" }
        override fun cancel() { log += "cancel" }
        override fun release() { log += "release" }
    }

    private class Heard : SpeechToText.Listener {
        val events = mutableListOf<String>()
        override fun onReady() { events += "ready" }
        override fun onBeginningOfSpeech() { events += "speech" }
        override fun onLevel(rmsDb: Float) { events += "level" }
        override fun onPartial(text: String?) { events += "partial:$text" }
        override fun onEndOfSpeech() { events += "end" }
        override fun onResults(results: List<String>) { events += "results:$results" }
        override fun onError(error: VoiceError) { events += "error:$error" }
    }

    private fun setup(inputs: List<MicDevice>, mode: MicMode = MicMode.AUTO, canRoute: Boolean = true): Quad {
        val router = FakeRouter(inputs, canRoute)
        val stt = FakeStt().also { it.router = router }
        val clock = FakeClock()
        val events = mutableListOf<MicEvent>()
        return Quad(RoutedSpeechToText(stt, router, { mode }, clock) { events += it }, router, stt, clock, events)
    }

    private data class Quad(
        val r: RoutedSpeechToText,
        val router: FakeRouter,
        val stt: FakeStt,
        val clock: FakeClock,
        val events: MutableList<MicEvent>,
    )

    @Test fun `a Bluetooth headset starts listening only once its link is up, on its microphone`() {
        val (r, router, stt, clock, events) = setup(listOf(builtin, sco))
        val heard = Heard()
        assertTrue(r.start("ru-RU", heard))
        assertEquals(listOf("route(BLUETOOTH_SCO)"), router.log)
        assertTrue("not before the link is up", stt.log.isEmpty())
        assertEquals(listOf(1_500L), clock.timers.map { it.first })
        router.onUp!!()
        assertEquals(listOf("start"), stt.log)
        assertEquals(sco, stt.preferredAtStart)
        assertEquals(listOf(MicEvent.HEADSET), events)
        // Sound comes: the no-sound timer does nothing.
        stt.listener!!.onLevel(3f)
        clock.fire()
        assertEquals(listOf("start"), stt.log)
        // The session ends: the link is dropped and the result goes on.
        stt.listener!!.onResults(listOf("который час"))
        assertEquals(listOf("route(BLUETOOTH_SCO)", "clear"), router.log)
        assertNull(router.preferred)
        assertEquals(listOf("level", "results:[который час]"), heard.events)
    }

    @Test fun `no link within the window - the phone's microphone listens instead`() {
        val (r, router, stt, clock, events) = setup(listOf(builtin, sco))
        val heard = Heard()
        r.start("ru-RU", heard)
        clock.fire()
        assertEquals(listOf("route(BLUETOOTH_SCO)", "clear"), router.log)
        assertEquals(listOf("start"), stt.log)
        assertEquals(builtin, stt.preferredAtStart)
        assertEquals(listOf(MicEvent.HEADSET_FAILED_FELL_BACK), events)
        // A link that comes up late changes nothing.
        router.onUp!!()
        assertEquals(listOf("start"), stt.log)
    }

    @Test fun `the link is up but the headset sends nothing - restart on the phone's microphone`() {
        val (r, router, stt, clock, events) = setup(listOf(builtin, sco))
        val heard = Heard()
        r.start("ru-RU", heard)
        router.onUp!!()
        val old = stt.listener!!
        clock.fire()
        assertEquals(listOf("start", "cancel", "start"), stt.log)
        assertEquals(builtin, stt.preferredAtStart)
        assertEquals(listOf("route(BLUETOOTH_SCO)", "clear"), router.log)
        assertEquals(listOf(MicEvent.HEADSET, MicEvent.HEADSET_FAILED_FELL_BACK), events)
        // The cancelled session stays quiet; the new one is heard.
        old.onResults(listOf("старое"))
        stt.listener!!.onPartial("новое")
        assertEquals(listOf("partial:новое"), heard.events)
    }

    @Test fun `a link that cannot even be asked for falls back at once`() {
        val (r, router, stt, _, events) = setup(listOf(builtin, sco), canRoute = false)
        r.start("ru-RU", Heard())
        assertEquals(listOf("start"), stt.log)
        assertEquals(builtin, stt.preferredAtStart)
        assertEquals(listOf(MicEvent.HEADSET_FAILED_FELL_BACK), events)
        assertTrue("clear" in router.log)
    }

    @Test fun `the link is dropped on every way out - error, cancel, release`() {
        for (end in listOf("error", "cancel", "release", "end")) {
            val (r, router, stt, _, _) = setup(listOf(builtin, sco))
            r.start("ru-RU", Heard())
            router.onUp!!()
            when (end) {
                "error" -> stt.listener!!.onError(VoiceError.NO_MATCH)
                "cancel" -> r.cancel()
                "release" -> r.release()
                "end" -> r.end()
            }
            assertEquals(end, listOf("route(BLUETOOTH_SCO)", "clear"), router.log)
            assertNull(end, router.preferred)
        }
    }

    @Test fun `a cancel while waiting for the link starts nothing later`() {
        val (r, router, stt, clock, _) = setup(listOf(builtin, sco))
        r.start("ru-RU", Heard())
        r.cancel()
        router.onUp!!()
        clock.fire()
        assertFalse(stt.log.contains("start"))
    }

    @Test fun `a wired headset needs no link, phone mode pins the phone, no headset leaves it to Android`() {
        val (r, router, stt, _, events) = setup(listOf(builtin, wired))
        r.start("ru-RU", Heard())
        assertEquals(listOf("start"), stt.log)
        assertEquals(wired, stt.preferredAtStart)
        assertFalse(router.log.any { it.startsWith("route") })
        assertEquals(listOf(MicEvent.HEADSET), events)

        val phone = setup(listOf(builtin, wired, sco), MicMode.PHONE)
        phone.r.start("ru-RU", Heard())
        assertEquals(builtin, phone.stt.preferredAtStart)
        assertTrue(phone.router.log.isEmpty())
        assertTrue(phone.clock.timers.isEmpty())

        val none = setup(listOf(builtin))
        none.r.start("ru-RU", Heard())
        assertNull(none.stt.preferredAtStart)
        assertEquals(listOf(MicEvent.PHONE), none.events)
    }

    @Test fun `stop passes through and keeps the words`() {
        val (r, router, stt, _, _) = setup(listOf(builtin, sco))
        val heard = Heard()
        r.start("ru-RU", heard)
        router.onUp!!()
        stt.listener!!.onPartial("который")
        r.stop()
        assertEquals(listOf("start", "stop"), stt.log)
        stt.listener!!.onResults(listOf("который час"))
        assertEquals(listOf("partial:который", "results:[который час]"), heard.events)
        assertEquals("clear", router.log.last())
    }
}

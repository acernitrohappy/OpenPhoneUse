package com.phoneuse.voice.headset

import com.phoneuse.voice.EndPause
import com.phoneuse.voice.ListenOptions
import com.phoneuse.voice.SpeechToText
import com.phoneuse.voice.VoiceError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K73: on a Bluetooth headset the recognizer opens the microphone a moment after the call-audio link is up
 * (its sound starts flowing then), so the first word is not spoken into silence; the session's options reach the
 * recognizer through the route.
 */
class K73HeadsetSettleTest {
    private val builtin = MicDevice(1, InputKind.BUILTIN)
    private val sco = MicDevice(4, InputKind.BLUETOOTH_SCO)

    private class Router(private val inputs: List<MicDevice>) : MicRouter {
        var onUp: (() -> Unit)? = null
        val log = mutableListOf<String>()
        override fun inputs() = inputs
        override fun route(device: MicDevice, onUp: () -> Unit): Boolean {
            this.onUp = onUp
            return true
        }
        override fun prefer(device: MicDevice?) = Unit
        override fun clear() {
            log += "clear"
        }
    }

    private class Clock : Scheduler {
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        override fun after(ms: Long, block: () -> Unit): () -> Unit {
            val t = ms to block
            timers += t
            return { timers.remove(t) }
        }
        fun fire(ms: Long) {
            val due = timers.filter { it.first == ms }
            timers.removeAll(due)
            due.forEach { it.second() }
        }
    }

    private class Stt : SpeechToText {
        val starts = mutableListOf<ListenOptions?>()
        override fun start(languageTag: String, listener: SpeechToText.Listener): Boolean {
            starts += null
            return true
        }
        override fun start(languageTag: String, listener: SpeechToText.Listener, options: ListenOptions): Boolean {
            starts += options
            return true
        }
        override fun stop() = Unit
        override fun cancel() = Unit
        override fun release() = Unit
    }

    private object Quiet : SpeechToText.Listener {
        override fun onReady() = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onLevel(rmsDb: Float) = Unit
        override fun onPartial(text: String?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onResults(results: List<String>) = Unit
        override fun onError(error: VoiceError) = Unit
    }

    @Test fun `the recognizer starts only after the settle time once the link is up, with the session's options`() {
        val router = Router(listOf(builtin, sco))
        val stt = Stt()
        val clock = Clock()
        val r = RoutedSpeechToText(stt, router, mode = { MicMode.AUTO }, schedule = clock, settleMs = 300)
        val options = ListenOptions(EndPause.LONG, hold = true)
        r.start("ru-RU", Quiet, options)
        router.onUp!!()
        assertTrue("not at the moment the link is up", stt.starts.isEmpty())
        clock.fire(300)
        assertEquals(listOf<ListenOptions?>(options), stt.starts)
    }

    @Test fun `a cancel during the settle time starts nothing and drops the link`() {
        val router = Router(listOf(builtin, sco))
        val stt = Stt()
        val clock = Clock()
        val r = RoutedSpeechToText(stt, router, mode = { MicMode.AUTO }, schedule = clock, settleMs = 300)
        r.start("ru-RU", Quiet, ListenOptions())
        router.onUp!!()
        r.cancel()
        clock.fire(300)
        assertTrue(stt.starts.isEmpty())
        assertTrue("clear" in router.log)
        assertTrue("the settle timer is gone", clock.timers.none { it.first == 300L })
    }

    @Test fun `the phone's microphone needs no settle`() {
        val stt = Stt()
        val r = RoutedSpeechToText(stt, Router(listOf(builtin)), mode = { MicMode.AUTO }, schedule = Clock(), settleMs = 300)
        r.start("ru-RU", Quiet, ListenOptions(EndPause.SHORT))
        assertEquals(listOf<ListenOptions?>(ListenOptions(EndPause.SHORT)), stt.starts)
    }
}

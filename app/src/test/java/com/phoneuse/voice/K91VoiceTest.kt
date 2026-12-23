package com.phoneuse.voice

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.voice.conversation.AnswerWait
import com.phoneuse.voice.conversation.ConversationAction
import com.phoneuse.voice.conversation.ConversationEnd
import com.phoneuse.voice.conversation.ConversationLine
import com.phoneuse.voice.conversation.ConversationMachine
import com.phoneuse.voice.conversation.ConversationPhase
import com.phoneuse.voice.conversation.ConversationText
import com.phoneuse.voice.conversation.KeptWords
import com.phoneuse.voice.headset.FocusAction
import com.phoneuse.voice.headset.FocusKind
import com.phoneuse.voice.headset.FocusLoss
import com.phoneuse.voice.headset.InputKind
import com.phoneuse.voice.headset.MicDevice
import com.phoneuse.voice.headset.MicEvent
import com.phoneuse.voice.headset.ListenHandle
import com.phoneuse.voice.headset.MicLoss
import com.phoneuse.voice.headset.MicMode
import com.phoneuse.voice.headset.MicRouter
import com.phoneuse.voice.headset.OpenMicrophones
import com.phoneuse.voice.headset.RoutedSpeechToText
import com.phoneuse.voice.headset.Scheduler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** GOLOS K91 «Голос слышит всё и никогда не молчит»: one test (or more) for each finding of the voice audit, V1–V16. */
class K91VoiceTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    // ---- V3, V8, V2: the Bluetooth headset ------------------------------------------------------------------------

    private class Router : MicRouter {
        val log = mutableListOf<String>()
        var up: () -> Unit = {}
        override fun inputs() = listOf(MicDevice(1, InputKind.BUILTIN), MicDevice(2, InputKind.BLUETOOTH_SCO))
        override fun route(device: MicDevice, onUp: () -> Unit): Boolean {
            up = onUp
            return true
        }
        override fun prefer(device: MicDevice?) = Unit
        override fun clear() {
            log += "clear"
        }
    }

    /** Runs every timer it was given, also the cancelled ones: a late timer must be harmless by itself. */
    private class Timers : Scheduler {
        private val all = mutableListOf<() -> Unit>()
        override fun after(ms: Long, block: () -> Unit): () -> Unit {
            all += block
            return {}
        }
        fun fire() {
            val now = all.toList()
            all.clear()
            now.forEach { it() }
        }
    }

    private class Engine : SpeechToText {
        val log = mutableListOf<String>()
        lateinit var listener: SpeechToText.Listener
        override fun start(languageTag: String, listener: SpeechToText.Listener): Boolean {
            log += "start"
            this.listener = listener
            return true
        }
        override fun stop() { log += "stop" }
        override fun cancel() { log += "cancel" }
        override fun release() = Unit
    }

    private class Events : SpeechToText.Listener {
        val log = mutableListOf<String>()
        override fun onReady() { log += "ready" }
        override fun onBeginningOfSpeech() = Unit
        override fun onLevel(rmsDb: Float) = Unit
        override fun onPartial(text: String?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onResults(results: List<String>) { log += "results:$results" }
        override fun onError(error: VoiceError) { log += "error:$error" }
    }

    private class Headset {
        val router = Router()
        val timers = Timers()
        val engine = Engine()
        val events = Events()
        val mic = mutableListOf<MicEvent>()
        val stt = RoutedSpeechToText(engine, router, { MicMode.AUTO }, timers, 300) { mic += it }
        init {
            stt.start("ru-RU", events, ListenOptions(hold = true))
        }
    }

    @Test fun `V3 a stop before the Bluetooth link is up opens no microphone afterwards`() {
        val h = Headset()
        h.stt.stop()
        h.router.up()
        repeat(3) { h.timers.fire() }
        assertFalse("the microphone opened after the button was let go", "start" in h.engine.log)
        assertEquals("the session ends, nobody waits for it", listOf("results:[]"), h.events.log)
        assertTrue("the link is dropped", "clear" in h.router.log)
    }

    @Test fun `V3 a stop while the link settles, and a stop on a mute headset, open no microphone either`() {
        val settling = Headset()
        settling.router.up()
        settling.stt.stop()
        repeat(3) { settling.timers.fire() }
        assertFalse("start" in settling.engine.log)

        val mute = Headset()
        mute.router.up()
        mute.timers.fire()
        mute.stt.stop()
        repeat(3) { mute.timers.fire() }
        assertEquals("no second start on the phone's microphone", listOf("start", "stop"), mute.engine.log)
    }

    @Test fun `V8 a headset that sends only silence gives way to the phone's microphone`() {
        val h = Headset()
        h.router.up()
        h.timers.fire()
        repeat(10) { h.engine.listener.onLevel(-2f) }
        h.timers.fire()
        assertEquals(listOf("start", "cancel", "start"), h.engine.log)
        assertEquals(MicEvent.HEADSET_FAILED_FELL_BACK, h.mic.last())

        val live = Headset()
        live.router.up()
        live.timers.fire()
        live.engine.listener.onLevel(1f)
        live.timers.fire()
        assertEquals(listOf("start"), live.engine.log)
    }

    // ---- V4: the second pass never loses a «не» --------------------------------------------------------------------

    private fun chosen(first: String, second: String) = PhraseJoin.best(SecondPass.choose(first, second).text, first)

    @Test fun `V4 the second pass never drops a negation`() {
        for ((first, second) in listOf(
            "не отправляй" to "отправляй",
            "не звони маме" to "звони маме",
            "маме не звони сегодня вечером" to "маме звони сегодня вечером",
            "нет отправляй позже" to "отправляй позже",
            "ни в коем случае не удаляй" to "в коем случае не удаляй",
            "закажи кофе без сахара" to "закажи кофе сахара",
        )) assertEquals(first, chosen(first, second))
        // A «не» the second pass has heard on top is taken: the careful side.
        assertEquals("не отправляй", chosen("отправляй", "не отправляй"))
    }

    @Test fun `V4 a lost or cut word keeps the first pass, a fix of letters is taken`() {
        for ((first, second) in listOf(
            "найди в ютубе кофе" to "найди в ютубе ко",
            "найди в ютубе кофе и включи" to "найди в ютубе ко и включи",
            "напиши маме что я приеду к ней завтра вечером" to "напиши маме что я приеду к ней завтра",
            "поставь будильник на 7 утра" to "поставь будильник на утра",
        )) assertEquals(first, chosen(first, second))
        for ((first, second) in listOf(
            "открой ю туп" to "открой ютуб",
            "позвони сергей" to "позвони сергею",
            "открой ватсап бизнес" to "открой вотсап бизнес",
            "напиши мами что я приеду" to "напиши маме что я приеду",
            "найди кофе" to "найди кофе рядом",
        )) assertEquals(second, chosen(first, second))
    }

    @Test fun `V4 a final without the heard negation gives the heard phrase`() {
        assertEquals("не отправляй", PhraseJoin.best("отправляй", "не отправляй"))
        assertEquals("маме не звони", PhraseJoin.best("маме звони", "маме не звони"))
        // A word corrected into another is not a loss.
        assertEquals("позвони мне", PhraseJoin.best("позвони мне", "позвони не"))
    }

    // ---- V6, V7: slow speech ---------------------------------------------------------------------------------------

    /** Words as (text, start s, end s): each shows up in the text [lag] seconds after its end; endpoint 1 s after that. */
    private class Slow(private val words: List<Triple<String, Double, Double>>, private val lag: Double) : PhrasePipeline.Stream {
        private var t = 0.0
        override fun accept(samples: FloatArray) { t += samples.size / 16_000.0 }
        private fun shown() = words.filter { it.third + lag <= t }
        override fun text() = shown().joinToString(" ") { it.first }
        override fun endpoint() = shown().lastOrNull()?.let { t - it.third - lag >= 1.0 } ?: (t >= 2.4)
        override fun finish() = words.filter { it.third <= t }.joinToString(" ") { it.first }
    }

    /** The recording of [words]: a loud tone while they are said, a quiet room between them. */
    private fun recording(words: List<Triple<String, Double, Double>>, seconds: Double, room: Float = 0.0005f) =
        FloatArray((seconds * 16_000).toInt()) { i ->
            val t = i / 16_000.0
            val a = if (words.any { t >= it.second && t < it.third }) 0.1f else room
            if (i % 2 == 0) a else -a
        }

    private fun hear(words: List<Triple<String, Double, Double>>, options: ListenOptions, lag: Double = 0.3, seconds: Double = 30.0, room: Float = 0.0005f): Pair<PhrasePipeline.Heard, String> {
        val stream = Slow(words, lag)
        val heard = PhrasePipeline.hear(stream, PhrasePipeline.ArrayFeed(recording(words, seconds, room)), options, object : PhrasePipeline.Session {}, PhrasePipeline::sampleMs)
        return heard to stream.finish()
    }

    @Test fun `V6 the pause is counted from the end of the sound, a word being said is not cut`() {
        // «позвони» … 1.6 s … «маме»: under the 1.8 s pause, but the text of «маме» comes only 2.5 s after «позвони».
        val words = listOf(Triple("позвони", 0.5, 1.1), Triple("маме", 2.7, 3.3))
        assertEquals("позвони маме", hear(words, ListenOptions()).second)
        // A very long word: loud for 2 s, its text not there yet.
        val long = listOf(Triple("набери", 0.5, 1.1), Triple("константинопольский", 2.0, 4.2))
        assertEquals("набери константинопольский", hear(long, ListenOptions()).second)
    }

    @Test fun `V6 a short command ends no later than before, in a quiet and in a noisy room`() {
        val words = listOf(Triple("открой", 0.5, 0.9), Triple("погоду", 1.0, 1.5))
        for (room in listOf(0f, 0.0005f, 0.02f)) {
            val (heard, text) = hear(words, ListenOptions(), room = room)
            assertEquals("открой погоду", text)
            // Before K91: the last text change (1.5 + 0.3 s) and 1.8 s.
            assertTrue("room $room: ended at ${heard.speechMs} ms", heard.speechMs <= 3_700)
        }
    }

    // ---- V11: words finished after the task's end ------------------------------------------------------------------

    @Test fun `V11 words finished after the task ended are the next request`() {
        val m = ConversationMachine()
        m.follow(0)
        m.press(1)
        m.runEnded(2)
        m.heard("добавь молоко", 3)
        assertEquals(listOf(ConversationAction.Send("добавь молоко")), m.speechEnded(10))
    }

    @Test fun `V11 the microphone stays open for a phrase begun before the task's end, and a stop word is a stop`() {
        val m = ConversationMachine()
        m.follow(0)
        m.press(1)
        m.words(2)
        assertEquals("the phrase is not cut off", listOf(ConversationAction.AwaitAnswer), m.runEnded(3))
        assertTrue(m.micOpen)
        // Nothing to read: the conversation just goes on hearing it.
        assertTrue(m.speechEnded(4).isEmpty())
        assertEquals(listOf(ConversationAction.Send("добавь молоко")), m.heard("добавь молоко", 5))

        val s = ConversationMachine()
        s.follow(0)
        s.press(1)
        s.words(2)
        s.runEnded(3)
        assertEquals(listOf(ConversationAction.StopSpeech, ConversationAction.Listen(beep = true)), s.heard("стоп", 4))
    }

    @Test fun `V11 a phrase cut by the answer is kept and goes on after it`() {
        val m = ConversationMachine()
        m.follow(0)
        m.press(1)
        m.words(2)
        m.runEnded(3)
        assertTrue(m.micTaken("добавь", ownSpeech = true, now = 4).isEmpty())
        assertEquals(listOf(ConversationAction.Listen(beep = true)), m.speechEnded(9))
        assertEquals(listOf(ConversationAction.Send("добавь молоко")), m.heard("молоко", 10))
        // Said again from the start: once is enough. Never said on: it is still the request.
        assertEquals("добавь молоко", KeptWords().apply { add("добавь мол") }.join("добавь молоко"))
        assertEquals("добавь молоко", KeptWords().apply { add("добавь молоко") }.join(""))
    }

    // ---- V1: a stop while the voice loads ---------------------------------------------------------------------------

    @Test fun `V1 a stop while the voice loads leaves nothing speaking`() {
        val speaking = MutableStateFlow(false)
        val gate = ReadingGate(speaking)
        val id = gate.next()
        gate.stop()
        assertFalse("the reading that was stopped must not start", gate.start(id))
        assertFalse(speaking.value)
        // A replaced reading neither starts nor ends the new one.
        val old = gate.next()
        val new = gate.next()
        assertTrue(gate.start(new))
        gate.end(old)
        assertTrue(speaking.value)
        gate.end(new)
        assertFalse(speaking.value)
    }

    // ---- V2: the «speak» signal ---------------------------------------------------------------------------------------

    @Test fun `V2 a Bluetooth microphone is ready only when its sound comes`() {
        val h = Headset()
        h.router.up()
        h.timers.fire()
        h.engine.listener.onReady()
        h.engine.listener.onLevel(-2f)
        assertTrue("not ready while the headset is mute", h.events.log.isEmpty())
        h.engine.listener.onLevel(0f)
        h.engine.listener.onLevel(1f)
        assertEquals(listOf("ready"), h.events.log)

        val mute = Headset()
        mute.router.up()
        mute.timers.fire()
        mute.engine.listener.onReady()
        mute.timers.fire()
        assertTrue(mute.events.log.isEmpty())
        mute.engine.listener.onReady()
        assertEquals("ready with the phone's microphone", listOf("ready"), mute.events.log)
    }

    @Test fun `V2 V5 V12 the conversation signals only an open microphone and never listens over speech`() {
        val loop = source("assist/ConversationLoop.kt")
        assertEquals("one place gives the signal", 1, Regex("VoiceCue\\.START").findAll(loop).count())
        assertTrue(Regex("VoicePhase\\.LISTENING -> \\{[^}]*VoiceCue\\.START").containsMatchIn(loop))
        assertTrue(loop.indexOf("ReadAloud.speaking.first { !it }") in 0 until loop.indexOf("r.start(tag)"))
        assertFalse("MAX_READ_MS" in loop)
        assertFalse("MAX_READ_MS" in source("assist/HeadsetVoiceActivity.kt"))
    }

    // ---- V5, V9: the microphone and GOLOS's own speech, a call --------------------------------------------------------

    @Test fun `V5 any own speech closes the open microphones before it is heard`() {
        val mics = OpenMicrophones()
        val log = mutableListOf<String>()
        val owner = Any()
        lateinit var handle: ListenHandle
        handle = ListenHandle(stop = {}, close = { loss ->
            log += "closed:$loss"
            mics.listening(owner, false, handle)
        })
        mics.listening(owner, true, handle)
        assertEquals(listOf<FocusAction>(FocusAction.Request(FocusKind.ANSWER)), mics.speech(true))
        assertEquals(listOf("closed:OWN_SPEECH"), log)
        assertFalse(mics.focus.listening)
        // Barge-in stays: the user's press during an answer stops the answer.
        assertTrue(FocusAction.StopAnswer in mics.listening(owner, true, handle))
        assertEquals(listOf("closed:OWN_SPEECH"), log)
        assertTrue(FocusAction.StopListening in mics.focus.lost(FocusLoss.TRANSIENT))
    }

    @Test fun `V5 an instruction cut by a confirmation goes on after it`() {
        val m = ConversationMachine()
        m.follow(0)
        m.press(1)
        assertTrue(m.micTaken("и ещё", ownSpeech = true, now = 2).isEmpty())
        assertFalse(m.micOpen)
        assertEquals(listOf(ConversationAction.Listen(beep = true)), m.micBack(3))
        m.heard("купи хлеб", 4)
        assertEquals("и ещё купи хлеб", m.pending)
    }

    @Test fun `V9 a call during an instruction is told, and the button works again`() {
        val interrupted = listOf(ConversationAction.Say(ConversationLine.INTERRUPTED))
        val task = ConversationMachine()
        task.follow(0)
        task.press(1)
        assertEquals(interrupted, task.micTaken("напиши", ownSpeech = false, now = 2))
        task.lineDone(3)
        assertFalse(task.micOpen)
        assertEquals(listOf(ConversationAction.Listen(beep = true)), task.press(4))

        val talk = ConversationMachine()
        talk.follow(0)
        talk.runEnded(1)
        talk.speechEnded(2)
        assertEquals(interrupted, talk.micTaken("", ownSpeech = false, now = 3))
        talk.lineDone(4)
        assertTrue("the conversation waits for the button", talk.tick(20_000).isEmpty())
        assertEquals(listOf(ConversationAction.Listen(beep = true)), talk.press(21_000))
        talk.micTaken("", ownSpeech = false, now = 22_000)
        talk.lineDone(23_000)
        assertEquals(listOf(ConversationAction.End(ConversationEnd.SILENCE)), talk.tick(22_000 + ConversationMachine.PAUSED_MS))
    }

    // ---- V6, V7, V13: the times ----------------------------------------------------------------------------------------

    @Test fun `V6 without the screen the pause is long unless the user picked one`() {
        assertEquals(2_800L, ListenTuning.pause(null, eyesFree = true).silenceMs)
        assertEquals(EndPause.NORMAL, ListenTuning.pause(null, eyesFree = false))
        assertEquals(EndPause.SHORT, ListenTuning.pause("SHORT", eyesFree = true))
        assertEquals(EndPause.NORMAL, ListenTuning.pause("NORMAL", eyesFree = true))
    }

    @Test fun `V7 a late start is waited for`() {
        assertTrue(ListenTuning.WAIT_FOR_SPEECH_MS in 8_000L..10_000L)
        val options = ListenOptions(noSpeechMs = ListenTuning.WAIT_FOR_SPEECH_MS)
        for (start in listOf(4.9, 6.0, 7.5)) {
            val words = listOf(Triple("позвони", start, start + 0.6), Triple("маме", start + 0.7, start + 1.2))
            assertEquals("start at $start s", "позвони маме", hear(words, options).second)
        }
        assertTrue("noSpeechMs = ListenTuning.WAIT_FOR_SPEECH_MS" in source("voice/VoiceRecognizer.kt"))
        // The conversation's own silence time: a voice begun in its last second is not cut off, noise does not hold it for ever.
        val m = ConversationMachine(8_000)
        m.follow(0)
        m.runEnded(0)
        m.speechEnded(0)
        m.loud(7_800)
        assertTrue(m.tick(8_000).isEmpty())
        m.loud(12_000)
        assertEquals(ConversationAction.End(ConversationEnd.SILENCE), m.tick(12_000).last())
    }

    @Test fun `V13 a warning before the longest session ends, and what was said is taken`() {
        val words = (0 until 70).map { Triple("слово$it", it.toDouble(), it + 0.6) }
        val stream = Slow(words, 0.3)
        val feed = PhrasePipeline.ArrayFeed(recording(words, 70.0))
        val warnedAt = mutableListOf<Long>()
        val session = object : PhrasePipeline.Session {
            override fun onEndingSoon() { warnedAt += PhrasePipeline.sampleMs(feed.position.toLong()) }
        }
        val heard = PhrasePipeline.hear(stream, feed, ListenOptions(hold = true), session, PhrasePipeline::sampleMs)
        assertEquals("once", 1, warnedAt.size)
        assertTrue("at ${warnedAt[0]} ms", warnedAt[0] in 50_000L..55_000L)
        assertEquals(PhrasePipeline.Outcome.ENDED, heard.outcome)
        assertEquals(VoiceTrace.End.TOO_LONG, heard.end)
        assertTrue("слово58" in stream.finish())
    }

    // ---- V10, V12, V14, V16: never silent, never stuck -----------------------------------------------------------------

    @Test fun `V10 the signals differ, and a line no voice can say is signalled`() = runBlocking {
        assertEquals(VoiceCue.entries.size, VoiceCue.entries.map { it.tone }.toSet().size)
        val played = mutableListOf<VoiceCue>()
        assertFalse(VoiceCues.sayOrSignal(VoiceCue.ERROR, say = { false }, play = { played += it }))
        assertEquals(listOf(VoiceCue.ERROR), played)
        assertTrue(VoiceCues.sayOrSignal(VoiceCue.ERROR, say = { true }, play = { played += it }))
        assertEquals(1, played.size)
    }

    @Test fun `V10 an instruction not understood and the end by silence are said`() {
        val m = ConversationMachine()
        m.follow(0)
        m.press(1)
        assertEquals(listOf(ConversationAction.Say(ConversationLine.NOT_HEARD)), m.heardNothing(5_000))
        assertEquals(ConversationPhase.THINKING, m.phase)
        assertTrue("разговор закончен" in ConversationText.ended(ConversationEnd.SILENCE).orEmpty())
        assertNull(ConversationText.ended(ConversationEnd.CLOSED))
        assertTrue("занят" in VoiceError.AUDIO.message)
        val input = source("ui/voice/VoiceInput.kt")
        for (cue in listOf("START", "END", "ERROR")) assertTrue(cue, "VoiceCue.$cue" in input)
        // The headset's refusal is said, not only shown.
        assertTrue("VoiceCues.tell(app, VoiceCue.ERROR, said)" in source("assist/HeadsetVoiceActivity.kt"))
    }

    @Test fun `V12 an answer is waited for to its end`() = runBlocking {
        val speaking = MutableStateFlow(false)
        var done = false
        val waiting = launch {
            AnswerWait.untilRead(speaking, expect = true, startMs = 2_000)
            done = true
        }
        delay(50)
        speaking.value = true
        delay(300)
        assertFalse(done)
        speaking.value = false
        waiting.join()
        // Nothing starts: only the start is waited for.
        AnswerWait.untilRead(speaking, expect = true, startMs = 50)
    }

    @Test fun `V14 the home screen keeps what was said when a call comes`() {
        assertTrue("onInterrupted = onInterrupted" in source("ui/home/GolosHome.kt"))
        assertTrue("onInterrupted = onAppendSpeech" in source("ui/chat/ChatScreen.kt"))
    }

    @Test fun `V16 the system voice has a limit that no real reading meets`() {
        assertTrue(SpeechLimits.readMs(20) < 30_000)
        // 15 characters a second is the normal rate; three times slower still fits.
        assertTrue(SpeechLimits.readMs(3_000) > 3_000 * 1_000L / 5)
        val voice = source("voice/SystemTextToSpeech.kt")
        assertFalse("no wait without a limit", Regex("return done\\.await\\(\\)").containsMatchIn(voice))
    }

    private fun source(path: String): String {
        val rel = "src/main/java/com/phoneuse/$path"
        return listOf(File(rel), File("app/$rel")).first { it.isFile }.readText()
    }
}

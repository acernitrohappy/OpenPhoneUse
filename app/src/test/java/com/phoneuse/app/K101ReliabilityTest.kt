package com.phoneuse.app

import com.phoneuse.agent.UserGate
import com.phoneuse.assist.AssistSender
import com.phoneuse.assist.assistMicBlocker
import com.phoneuse.chat.InMemoryChatRepository
import com.phoneuse.chat.MessageRole
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.risk.RiskCategory
import com.phoneuse.voice.CallNow
import com.phoneuse.voice.ConfirmVoiceBusy
import com.phoneuse.voice.ListenWatch
import com.phoneuse.voice.OpenQuestion
import com.phoneuse.voice.QuestionEar
import com.phoneuse.voice.VoiceError
import com.phoneuse.voice.VoicePhase
import com.phoneuse.voice.headset.ListenHandle
import com.phoneuse.voice.headset.MicLoss
import com.phoneuse.voice.headset.OpenMicrophones
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** K101 «Не ломается и не молчит»: nothing hangs for ever, and nothing ends without the user hearing why. */
class K101ReliabilityTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun reset() = Lang.choose(null)

    private fun source(path: String): String {
        val rel = "src/main/java/com/phoneuse/$path"
        return listOf(File(rel), File("app/$rel")).first { it.isFile }.readText()
    }

    // The controller of a run

    /** A function with a default in the interface is silently "no" on the phone when the run's controller forgets it. */
    @Test fun theRunsControllerPassesEveryCallOn() {
        val fn = Regex("""fun (\w+)\(([^)]*)\)""")
        fun all(text: String) = fn.findAll(text).map { m -> m.groupValues[1] to m.groupValues[2].split(",").count { ':' in it } }.toSet()
        val asked = all(source("agent/DeviceController.kt").substringAfter("interface DeviceController {"))
        val passed = all(source("app/OverlaySession.kt").substringAfter("object LiveDeviceController"))
        // [click] has never run on a phone (every tap is a real touch); switching it on needs a check there first.
        assertEquals(setOf("click" to 2), asked - passed)
    }

    // The microphone after a question

    private class Card : UserGate {
        override suspend fun confirm(category: RiskCategory, summary: String): Boolean = awaitCancellation()
        override suspend fun ask(question: String, options: List<String>): String = awaitCancellation()
        override suspend fun handToUser(reason: String): Unit = awaitCancellation()
    }

    /** Says and hears as the phone does: [answers] are what the microphone hears after each thing said. */
    private class Voice(private vararg val answers: String?) : QuestionVoice {
        val log = mutableListOf<String>()
        override suspend fun begin(text: String, confirm: Boolean) {
            log += "said:$text"
        }

        override suspend fun converse(text: String, heard: (String?) -> String?) {
            var next: String? = text
            var i = 0
            while (next != null) {
                log += "said:$next"
                val a = answers.getOrNull(i++)
                log += "heard:$a"
                next = heard(a)
            }
        }

        override fun end() = Unit
    }

    private val ivans = listOf("Иван Петров", "Иван Сидоров")

    @Test fun aQuestionIsAnsweredWithoutAnyPress() = runBlocking {
        val voice = Voice("второй")
        assertEquals("Иван Сидоров", withTimeout(5_000) { SpokenQuestionGate(Card(), voice).ask("Какой Иван?", ivans) })
        assertEquals(listOf("said:Вопрос: Какой Иван? Варианты: Иван Петров, Иван Сидоров.", "heard:второй"), voice.log)
        assertFalse(OpenQuestion.open)
    }

    @Test fun anUnclearAnswerIsAskedAgainAndSilenceOnlyOnce() = runBlocking {
        val unclear = Voice("Иван", "Петров")
        assertEquals("Иван Петров", withTimeout(5_000) { SpokenQuestionGate(Card(), unclear).ask("Какой Иван?", ivans) })
        assertTrue(unclear.log[2], unclear.log[2].contains("1 — Иван Петров, 2 — Иван Сидоров"))
        // Nobody answers: said twice, then the card waits in silence.
        val silent = Voice()
        assertNull(withTimeoutOrNull(300) { SpokenQuestionGate(Card(), silent).ask("Какой Иван?", ivans) })
        assertEquals(2, silent.log.count { it.startsWith("said:") })
    }

    @Test fun stopInPlaceOfAnAnswerEndsTheTask() = runBlocking {
        val task = Job()
        val run = async(task) { SpokenQuestionGate(Card(), Voice("стоп"), onStop = { task.cancel() }).ask("Какой Иван?", ivans) }
        run.join()
        assertTrue(run.isCancelled)
    }

    @Test fun aConfirmationNeverListensHere() = runBlocking {
        val voice = Voice("да")
        assertNull(withTimeoutOrNull(200) { SpokenQuestionGate(Card(), voice).confirm(RiskCategory.SEND, "Маме: привет") })
        assertTrue(voice.log.none { it.startsWith("heard") })
    }

    @Test fun onALockedPhoneWordsAnswerNothing() = runBlocking {
        val voice = Voice("второй")
        assertNull(withTimeoutOrNull(200) { SpokenQuestionGate(Card(), voice, locked = { true }).ask("Какой Иван?", ivans) })
        val real = source("app/SpokenQuestionGate.kt").substringAfter("override suspend fun converse")
        // The microphone opens after the words, never before them, and the lock is looked at again in between.
        assertTrue(real.indexOf("say(next, by)") < real.indexOf("if (locked()) return@during") && real.indexOf("if (locked())") < real.indexOf("ear.hear(lang)"))
        assertTrue(real.contains("ConfirmVoiceBusy.during"))
    }

    @Test fun theUsersOwnMicrophoneWinsOverTheQuestions() {
        val mics = OpenMicrophones()
        val log = mutableListOf<String>()
        fun handle(owner: String, yields: Boolean): ListenHandle {
            lateinit var h: ListenHandle
            h = ListenHandle(stop = {}, close = { loss ->
                log += "$owner:$loss"
                mics.listening(owner, false, h)
            }, yields = yields)
            return h
        }
        mics.listening("question", true, handle("question", yields = true))
        mics.listening("home", true, handle("home", yields = false))
        assertEquals(listOf("question:TAKEN"), log)
        assertTrue(mics.focus.listening)
        // The other way round nothing is taken from the user.
        mics.listening("question", true, handle("question", yields = true))
        assertEquals(1, log.size)
        assertEquals(QuestionEar.Heard.Closed, QuestionEar.after(MicLoss.TAKEN))
        assertEquals(QuestionEar.Heard.Words(null), QuestionEar.after(VoiceError.NO_MATCH))
        assertEquals(QuestionEar.Heard.Closed, QuestionEar.after(VoiceError.AUDIO))
    }

    @Test fun theSideButtonsMicrophoneOpensForAQuestion() {
        assertNull(assistMicBlocker(AssistSender.BUSY, asks = true))
        assertEquals(AssistSender.BUSY, assistMicBlocker(AssistSender.BUSY, asks = false))
        assertEquals(AssistSender.NO_SERVICE, assistMicBlocker(AssistSender.NO_SERVICE, asks = true))
        assertTrue(source("assist/PhoneUseSession.kt").contains("assistMicBlocker(AssistSession.currentBlocker(), OpenQuestion.open)"))
    }

    // A call, a dead recognizer, a dead voice

    @Test fun noMicrophoneOpensByItselfInACall() {
        assertFalse(CallNow.isCall(0))
        for (mode in 1..3) assertTrue("$mode", CallNow.isCall(mode))
        assertFalse(CallNow.isCall(-1))
        for (f in listOf("assist/ConversationLoop.kt", "voice/AndroidConfirmVoice.kt", "voice/QuestionEar.kt")) assertTrue(f, source(f).contains("CallNow.on("))
    }

    @Test fun aRecognizerThatDiedIsNotListenedToForEver() {
        assertFalse(ListenWatch.dead(VoicePhase.STARTING, 6_000, hold = false))
        assertTrue(ListenWatch.dead(VoicePhase.STARTING, ListenWatch.START_MS, hold = true))
        assertFalse(ListenWatch.dead(VoicePhase.LISTENING, 12_000, hold = false))
        assertTrue(ListenWatch.dead(VoicePhase.LISTENING, ListenWatch.SILENT_MS, hold = false))
        assertFalse(ListenWatch.dead(VoicePhase.LISTENING, 60_000, hold = true))
        assertFalse(ListenWatch.dead(VoicePhase.PROCESSING, 60_000, hold = false))
    }

    @Test fun aSystemVoiceThatDiedIsStartedAnew() {
        val s = source("voice/SystemTextToSpeech.kt")
        val again = s.substringAfter("private fun sayOrRestart(").substringBefore("private var restarted")
        assertTrue(again.contains("startEngine()") && again.contains("VoiceCues.play(VoiceCue.ERROR)"))
        assertTrue(s.contains("dropIfLost(engine) && engine()"))
    }

    // Waiting and ending

    @Test fun aCardNobodyAnswersStopsTheTaskAndApprovesNothing() = runBlocking {
        for (kind in 0..2) {
            val task = Job()
            var told = 0
            var went: Any? = null
            val gate = PatientGate(Card(), answerMs = 30, handOffMs = 30) {
                told++
                task.cancel()
            }
            launch(task) {
                went = when (kind) {
                    0 -> gate.confirm(RiskCategory.SEND, "Маме: привет")
                    1 -> gate.ask("Какой?", ivans)
                    else -> gate.handToUser("Введите пароль")
                }
            }.join()
            assertEquals(1, told)
            assertNull("$kind", went)
        }
        assertTrue(PatientGate.HAND_OFF_MS > PatientGate.ANSWER_MS)
        assertTrue(source("app/AgentRunner.kt").contains("patient(source, RoutingUserGate("))
    }

    @Test fun anAnswerInTimePasses() = runBlocking {
        val answer = CompletableDeferred("да")
        val card = object : UserGate {
            override suspend fun confirm(category: RiskCategory, summary: String) = false
            override suspend fun ask(question: String, options: List<String>) = answer.await()
            override suspend fun handToUser(reason: String) = Unit
        }
        val gate = PatientGate(card) { error("not given up") }
        assertFalse(gate.confirm(RiskCategory.SEND, "x"))
        assertEquals("да", gate.ask("?", emptyList()))
        gate.handToUser("x")
    }

    @Test fun aTaskCutByTheLostServiceIsTold() {
        assertTrue(EndSpeech.due(Source.APP, cancelled = true, serviceLost = true))
        assertTrue(EndSpeech.due(Source.ASSIST, cancelled = false, serviceLost = false))
        assertFalse(EndSpeech.due(Source.APP, cancelled = true, serviceLost = false))
        assertFalse(EndSpeech.due(Source.ROUTINE, cancelled = false, serviceLost = true))
        val runner = source("app/AgentRunner.kt")
        // An Error too leaves a reply, and who listens does not wait for the overlay's last line.
        assertTrue(runner.substringAfter("private suspend fun runBody(").substringBefore("private suspend fun whereNow(").contains("catch (e: Throwable)"))
        assertTrue(runner.contains("if (e.cancelled || shouldReturn || aloud) 0 else RESULT_LINGER_MS"))
    }

    @Test fun aTaskCutByTheAppsDeathIsToldWhileItIsFresh() = runBlocking {
        var clock = 1_000L
        val repo = InMemoryChatRepository { clock }
        val id = repo.createConversation("a")
        repo.addMessage(id, MessageRole.USER, "позвони маме")
        clock = 5_000L
        val told = mutableListOf<Pair<Long, Long>>()
        ConversationStart.markInterrupted(repo, 4_000L, "прервано") { c, at -> told += c to at }
        assertEquals(listOf(id to 1_000L), told)
        assertTrue(InterruptedTask.fresh(1_000L, 4_000L))
        assertFalse(InterruptedTask.fresh(0, InterruptedTask.FRESH_MS + 1))
        assertFalse(InterruptedTask.fresh(5_000L, 4_000L))
        assertTrue(source("app/AppGraph.kt").contains("InterruptedTask.tell(app, id)"))
    }

    @Test fun theAnswerIsReadOnce() {
        for (f in listOf("assist/ConversationLoop.kt", "assist/HeadsetVoiceActivity.kt")) {
            assertFalse(f, source(f).contains("settings.readAloud.first()"))
            assertTrue(f, source(f).contains("if (!AppVoice.wanted())"))
        }
        assertFalse(ConfirmVoiceBusy.busy)
    }
}

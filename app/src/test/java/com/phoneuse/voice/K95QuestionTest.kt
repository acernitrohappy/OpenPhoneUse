package com.phoneuse.voice

import com.phoneuse.agent.LastAnswer
import com.phoneuse.agent.UserGate
import com.phoneuse.app.Announcement
import com.phoneuse.app.QuestionVoice
import com.phoneuse.app.SpeechRules
import com.phoneuse.app.SpokenQuestionGate
import com.phoneuse.assist.AssistSender
import com.phoneuse.assist.SubmitResult
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.risk.RiskCategory
import com.phoneuse.voice.AnswerPick.Pick
import com.phoneuse.voice.conversation.ConversationAction
import com.phoneuse.voice.conversation.ConversationLine
import com.phoneuse.voice.conversation.ConversationMachine
import com.phoneuse.voice.conversation.ConversationPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** GOLOS K95: a running task's question answered by voice, and «стоп» from every way in. */
class K95QuestionTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun restore() = Lang.choose(null)

    private class Card : UserGate {
        val typed = CompletableDeferred<String>()
        val confirmed = CompletableDeferred<Boolean>()
        var gone = false
        override suspend fun confirm(category: RiskCategory, summary: String): Boolean = confirmed.await()
        override suspend fun ask(question: String, options: List<String>): String = try {
            typed.await()
        } finally {
            gone = true
        }

        override suspend fun handToUser(reason: String) = Unit
    }

    private object Quiet : QuestionVoice {
        override suspend fun begin(text: String, confirm: Boolean) = Unit
        override fun end() = Unit
    }

    private val ivans = listOf("Иван Петров", "Иван Сидоров", "Отмена")

    /** Asks «Какой Иван?» through the run's gate and gives it to [block]. */
    private fun asking(options: List<String> = ivans, locked: Boolean = false, block: suspend (Deferred<String>, Card) -> Unit) = runBlocking {
        val card = Card()
        val gate = SpokenQuestionGate(card, Quiet, locked = { locked })
        val answer = async(start = CoroutineStart.UNDISPATCHED) { gate.ask("Какой Иван?", options) }
        yield()
        try {
            withTimeout(5_000) { block(answer, card) }
        } finally {
            answer.cancel()
        }
        Unit
    }

    private fun talking() = ConversationMachine(recordingPath = { false }).apply {
        follow(0)
        press(1)
    }

    // 2

    @Test fun theAnswerIsPickedByNumberByNameAndNeverGuessed() {
        fun pick(t: String, o: List<String> = ivans, q: String = "") = AnswerPick.pick(t, o, q)
        for (t in listOf("первый", "Первый, пожалуйста", "номер один", "давай первого", "один", "Петров", "Петрова", "Иван Петров", "мне Ивана Петрова", "первый Иван")) {
            assertEquals(t, "Иван Петров", (pick(t) as? Pick.Option)?.text)
        }
        for (t in listOf("второй", "вариант два", "Сидоров", "Сидорова", "Сидороф")) assertEquals(t, "Иван Сидоров", (pick(t) as? Pick.Option)?.text)
        for (t in listOf("Иван", "первый или второй", "пятый", "второй Петров", "")) assertEquals(t, Pick.Doubt, pick(t))
        for (t in listOf("не Петров", "не первый", "Петров или Сидоров", "позвони маме")) assertEquals(t, Pick.Other, pick(t))
        for (t in listOf("отмена", "стоп", "не надо")) assertEquals(t, Pick.Option("Отмена"), pick(t))
        for (t in listOf("отмена", "стоп", "не надо", "хватит")) assertEquals(t, Pick.Cancel, pick(t, listOf("Иван Петров", "Иван Сидоров")))
        // Close names are asked again, opposite options never mixed.
        assertEquals(Pick.Doubt, pick("Петрова", listOf("Петров", "Петрова")))
        assertFalse(pick("Марина", listOf("Карина", "Олег")) is Pick.Option)
        assertFalse(pick("Маша", listOf("Саша", "Олег")) is Pick.Option)
        val send = listOf("Отправлять", "Не отправлять")
        assertEquals(Pick.Option("Отправлять"), pick("отправлять", send))
        assertEquals(Pick.Option("Не отправлять"), pick("не отправляй", send))
        assertEquals(Pick.Option("Нет"), pick("не надо", listOf("Да", "Нет")))
        assertEquals(Pick.Option("Нет"), pick("да нет", listOf("Да", "Нет"))) // as the confirmation reads it (K89)
        // A count is not a place.
        assertEquals(Pick.Option("2 часа"), pick("два часа", listOf("1 час", "2 часа")))
        assertEquals(Pick.Other, pick("два", listOf("Утром", "Вечером"), "Во сколько?"))
        assertEquals(Pick.Option("Второй подъезд"), pick("второй", listOf("Второй подъезд", "Первый подъезд")))
    }

    @Test fun inTheConversationThePhraseAnswersTheTasksQuestion() = asking { answer, card ->
        val m = talking()
        assertEquals(emptyList<ConversationAction>(), m.heard("первый", 2))
        assertEquals("Иван Петров", answer.await())
        assertTrue(card.gone)
        assertEquals(ConversationPhase.THINKING, m.phase)
        assertNull(m.pending)
        // The question is over: the next words are a new request again.
        m.press(3)
        assertEquals(listOf(ConversationAction.Say(ConversationLine.ASK_FINISH_OR_CANCEL)), m.heard("найди кофе", 4))
    }

    @Test fun inDoubtItIsAskedAgainAndTheMicrophoneOpens() = asking { answer, _ ->
        val m = talking()
        assertEquals(listOf(ConversationAction.Say(ConversationLine.WHICH_OPTION)), m.heard("Иван", 2))
        assertTrue(OpenQuestion.again().contains("1 — Иван Петров, 2 — Иван Сидоров"))
        assertEquals(listOf(ConversationAction.Listen(beep = true)), m.lineDone(3))
        m.heard("второй", 4)
        assertEquals("Иван Сидоров", answer.await())
    }

    @Test fun stopInPlaceOfAnAnswerStopsTheTask() = asking(listOf("Иван Петров", "Иван Сидоров")) { _, _ ->
        for (t in listOf("стоп", "отмена")) {
            val m = talking()
            assertEquals(t, listOf(ConversationAction.StopRun, ConversationAction.Say(ConversationLine.STOPPED)), m.heard(t, 2))
        }
    }

    @Test fun wordsFromBeforeTheQuestionAreNotItsAnswer() = asking { answer, _ ->
        val m = talking()
        m.micTaken("Петров", ownSpeech = true, now = 2)
        m.micBack(3)
        m.heardNothing(4)
        assertTrue(OpenQuestion.open)
        m.press(5)
        m.heard("второй", 6)
        assertEquals("Иван Сидоров", answer.await())
    }

    @Test fun aFreeQuestionTakesTheWordsAsTheyAre() {
        asking(listOf("Отмена")) { answer, _ ->
            assertEquals(OpenQuestion.Said.ANSWERED, OpenQuestion.say("будильник на семь"))
            assertEquals("будильник на семь", answer.await())
        }
        asking { answer, _ ->
            assertEquals(OpenQuestion.Said.UNCLEAR, OpenQuestion.say("Кузнецов"))
            assertEquals(OpenQuestion.Said.ANSWERED, OpenQuestion.say("Кузнецов"))
            assertEquals("Кузнецов", answer.await())
        }
    }

    @Test fun aTypedOrdinalIsTheOptionAndATapStays() {
        asking { answer, card ->
            card.typed.complete("второй")
            assertEquals("Иван Сидоров", answer.await())
        }
        asking { answer, card ->
            card.typed.complete("Иван Петров с работы")
            assertEquals("Иван Петров с работы", answer.await())
        }
    }

    @Test fun aConfirmationIsNeverAnsweredHere() = runBlocking<Unit> {
        val card = Card()
        val gate = SpokenQuestionGate(card, Quiet)
        for (c in RiskCategory.entries) {
            val answer = async(start = CoroutineStart.UNDISPATCHED) { gate.confirm(c, "Отправить сообщение") }
            yield()
            assertFalse(OpenQuestion.open)
            assertEquals(OpenQuestion.Said.NONE, OpenQuestion.say("да"))
            // As before: another request, and the question what to do with it.
            assertEquals(listOf(ConversationAction.Say(ConversationLine.ASK_FINISH_OR_CANCEL)), talking().heard("да", 2))
            assertFalse(answer.isCompleted)
            answer.cancel()
        }
    }

    @Test fun onALockedPhoneOnlyTheCardAnswers() = asking(locked = true) { answer, _ ->
        assertEquals(OpenQuestion.Said.NONE, OpenQuestion.say("первый"))
        assertFalse(answer.isCompleted)
    }

    // 11

    @Test fun stopFromTheSideButtonStopsTheRunningTask() = runBlocking<Unit> {
        var stops = 0
        val sent = ArrayList<String>()
        val sender = AssistSender(
            this, send = { _, t -> sent += t; true }, blocker = { AssistSender.BUSY },
            forTask = { TaskWords.take(it, running = true) { stops++ } },
        )
        for (t in listOf("стоп", "Замолчи!", "отмена", "хватит, пожалуйста")) {
            var hidden = false
            assertEquals(t, SubmitResult.Taken(stopped = true), sender.submit(t, null) { hidden = true })
            assertTrue(hidden)
        }
        assertEquals(4, stops)
        for (t in listOf("открой ютуб", "не отменяй", "останови таймер")) assertEquals(t, SubmitResult.Blocked(AssistSender.BUSY), sender.submit(t, null) {})
        // A suggestion written by the model is never an order to the task.
        assertEquals(SubmitResult.Blocked(AssistSender.BUSY), sender.submit("стоп", null, suggested = true) {})
        assertEquals(4, stops)
        assertTrue(sent.isEmpty())
        // Nothing runs: the words are an ordinary message.
        assertNull(TaskWords.take("стоп", running = false) { stops++ })
        assertEquals(4, stops)
    }

    @Test fun theSideButtonAnswersTheQuestion() = asking { answer, _ ->
        assertTrue(TaskWords.take("Иван", running = true) { error("no stop") } is TaskWords.Taken.Unclear)
        assertEquals(TaskWords.Taken.Answered, TaskWords.take("первый", running = true) { error("no stop") })
        assertEquals("Иван Петров", answer.await())
    }

    @Test fun everyWayInAsksTheTaskFirst() {
        assertTrue(source("assist/PhoneUseSession.kt").contains("forTask = ::forTask"))
        assertTrue(source("ui/home/GolosHome.kt").contains("AssistSession.saidToTask(context, text)"))
        assertTrue(source("ui/MainActivity.kt").contains("AssistSession.saidToTask(context, spoken)"))
        val headset = source("assist/HeadsetVoiceActivity.kt")
        assertTrue(headset.contains("AssistSession.saidToTask(applicationContext, text)") && headset.contains("AssistSession.forTask(words)"))
        assertTrue(source("notify/NotifyActionReceiver.kt").contains("ConversationWords.stopsNow(text)"))
        assertTrue(source("ui/chat/ChatViewModel.kt").contains("ConversationWords.stopsNow(t)"))
        assertTrue(source("app/AgentRunner.kt").contains("locked = listening::locked,\n                    onStop = { stop() },"))
    }

    // Low

    @Test fun aDeletedChatIsNotRepeated() {
        LastAnswer.said("секрет")
        assertEquals("секрет", LastAnswer.reply("повтори"))
        LastAnswer.clear()
        assertFalse(LastAnswer.reply("повтори")!!.contains("секрет"))
        // Both deletions (one chat, all chats) forget it.
        assertEquals(2, Regex("LastAnswer\\.clear\\(\\)").findAll(source("ui/chat/ChatViewModel.kt")).count())
    }

    @Test fun aRefusalHeardWhenTheMicrophoneIsTakenStands() {
        for (t in listOf("нет", "стоп", "нет не отправляй")) assertEquals(t, ConfirmAnswerParser.fromInterrupted(t))
        for (t in listOf("да", "отправляй", "", null)) assertNull(ConfirmAnswerParser.fromInterrupted(t))
        val taken = source("voice/VoiceRecognizer.kt").substringAfter("private fun taken(").substringBefore("/** Shows [error]")
        assertTrue(taken.contains("ConfirmAnswerParser.fromInterrupted(heard)") && taken.contains("onUnfinished.invoke(refusal)"))
        // Before the failure, which counts as nothing heard.
        assertTrue(taken.indexOf("onUnfinished.invoke") < taken.indexOf("VoiceEvent.Failed"))
    }

    @Test fun theMicrophoneWaitsForTheScreenReader() {
        val said = Announcement("а".repeat(40), 1, at = 1_000)
        assertEquals(SpeechRules.READER_MIN_MS + 40 * SpeechRules.READER_CHAR_MS, SpeechRules.readerPause(said, 1_000))
        assertEquals(SpeechRules.READER_MIN_MS, SpeechRules.readerPause(said, 60_000))
        assertEquals(SpeechRules.READER_MIN_MS, SpeechRules.readerPause(null, 0))
        assertEquals(SpeechRules.READER_MAX_MS, SpeechRules.readerPause(said.copy(text = "а".repeat(900)), 1_000))
        for (f in listOf("assist/ConversationLoop.kt", "voice/AndroidConfirmVoice.kt", "ui/voice/VoiceInput.kt")) {
            assertTrue(f, source(f).contains("AppVoice.awaitReader("))
        }
    }

    private fun source(path: String): String =
        listOf("src/main/java/com/phoneuse/$path", "app/src/main/java/com/phoneuse/$path").map(::File).first { it.isFile }.readText()
}

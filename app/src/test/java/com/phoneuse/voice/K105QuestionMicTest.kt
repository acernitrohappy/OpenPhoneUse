package com.phoneuse.voice

import com.phoneuse.agent.UserGate
import com.phoneuse.app.QuestionTurn
import com.phoneuse.app.QuestionVoice
import com.phoneuse.app.QuestionWords
import com.phoneuse.app.SpokenQuestionGate
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.risk.RiskCategory
import com.phoneuse.voice.AnswerPick.Pick
import com.phoneuse.voice.conversation.ConversationAction
import com.phoneuse.voice.conversation.ConversationLine
import com.phoneuse.voice.conversation.ConversationMachine
import com.phoneuse.voice.headset.MicLoss
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** K105: the microphone the app opens by itself after a question does not take the room's talk for the answer. */
class K105QuestionMicTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun reset() = Lang.choose(null)

    private fun source(path: String): String {
        val rel = "src/main/java/com/phoneuse/$path"
        return listOf(File(rel), File("app/$rel")).first { it.isFile }.readText()
    }

    private object Card : UserGate {
        override suspend fun confirm(category: RiskCategory, summary: String): Boolean = awaitCancellation()
        override suspend fun ask(question: String, options: List<String>): String = awaitCancellation()
        override suspend fun handToUser(reason: String): Unit = awaitCancellation()
    }

    private class Voice(private val hears: String) : QuestionVoice {
        val said = mutableListOf<String>()
        var opened = 0
        var stops = 0
        override suspend fun begin(text: String, confirm: Boolean) {
            said += text
        }

        override suspend fun converse(text: String, heard: (String?) -> QuestionTurn?) {
            var next: QuestionTurn? = QuestionTurn(text, listen = true)
            while (next != null) {
                said += next.say
                if (!next.listen) return
                opened++
                next = heard(hears)
            }
        }

        override fun stopped() {
            stops++
        }

        override fun end() = Unit
    }

    private val ivans = listOf("Иван Петров", "Иван Сидоров")
    private val yesNo = listOf("Да", "Нет")

    private fun ask(voice: Voice, options: List<String>, onStop: () -> Unit = {}): String? = runBlocking {
        withTimeoutOrNull(200) { SpokenQuestionGate(Card, voice, onStop = onStop).ask("Нажать?", options) }
    }

    // 1

    @Test fun theRoomsTalkIsNoAnswer() {
        for ((said, options) in listOf(
            "да поехали домой" to yesNo, "да ну" to yesNo, "да?" to yesNo, "нет войны" to yesNo,
            "выступает иван петров народный артист" to ivans, "иван" to ivans, "первый канал" to ivans, "раз" to ivans, "второй иван" to ivans,
            "в эфире новости погоды" to ivans, "стоп снято" to ivans,
        )) {
            val voice = Voice(said)
            assertNull(said, ask(voice, options) { error("not stopped by «$said»") })
            // One microphone, then how to answer: never silence, never a second try with the TV.
            assertEquals(said, 1, voice.opened)
            assertEquals(said, OpenQuestion.NOT_AN_ANSWER, voice.said.last())
        }
        assertTrue(OpenQuestion.NOT_AN_ANSWER.contains("Вопрос ещё ждёт") && OpenQuestion.NOT_AN_ANSWER.contains("Коснитесь микрофона"))
    }

    @Test fun aShortExactAnswerIsTaken() {
        for ((said, want) in listOf("Да." to "Да", "да пожалуйста" to "Да", "нет" to "Нет", "второй" to "Нет", "номер один" to "Да")) {
            assertEquals(said, want, ask(Voice(said), yesNo))
        }
        for (said in listOf("Иван Петров", "Иван Петров, пожалуйста", "первый", "вариант один", "1")) assertEquals(said, "Иван Петров", ask(Voice(said), ivans))
        assertEquals("Да, удалить", ask(Voice("да"), listOf("Да, удалить", "Оставить")))
        assertNull(AnswerPick.exact("да", listOf("Да, всё", "Да, одно")))
        assertNull(AnswerPick.exact("два", listOf("Утром", "Вечером"), "Во сколько?"))
        assertEquals(Pick.Option("Отмена"), AnswerPick.exact("стоп", ivans + "Отмена"))
    }

    @Test fun freeWordsNeedTheUsersOwnMicrophone() {
        for (options in listOf(emptyList(), listOf(" "))) {
            val voice = Voice("в эфире новости погоды")
            assertNull(ask(voice, options))
            assertEquals(0, voice.opened)
            assertEquals("Вопрос: Нажать? " + QuestionWords.TOUCH, voice.said.single().replace("Варианты:  .", "").replace("  ", " "))
        }
        assertNull(ask(Voice("напиши привет"), listOf("Отмена")))
    }

    @Test fun theUsersOwnMicrophoneIsAsBefore() = runBlocking<Unit> {
        for (said in listOf("Петров", "мне Ивана Петрова", "первый Иван")) {
            val answer = async(start = CoroutineStart.UNDISPATCHED) { OpenQuestion.ask("Какой Иван?", ivans) { awaitCancellation() } }
            yield()
            assertEquals(said, OpenQuestion.Said.ANSWERED, OpenQuestion.say(said))
            assertEquals("Иван Петров", answer.await())
        }
    }

    @Test fun theConversationsReopenedMicrophoneIsStrictTooAndAPressIsNot() = runBlocking<Unit> {
        val answer = async(start = CoroutineStart.UNDISPATCHED) { OpenQuestion.ask("Какой Иван?", ivans) { awaitCancellation() } }
        yield()
        val m = ConversationMachine(recordingPath = { false }).apply {
            follow(0)
            press(1)
            micTaken("", ownSpeech = true, now = 2)
            micBack(3)
        }
        assertEquals(listOf(ConversationAction.Say(ConversationLine.QUESTION_WAITS)), m.heard("выступает иван петров народный артист", 4))
        assertTrue(m.lineDone(5).isEmpty())
        assertTrue(OpenQuestion.open)
        m.press(6)
        m.heard("Петров", 7)
        assertEquals("Иван Петров", answer.await())
    }

    // 2

    @Test fun aSpokenStopIsToldOnce() {
        val voice = Voice("стоп")
        var stopped = 0
        assertNull(ask(voice, ivans) { stopped++ })
        assertEquals(1, stopped)
        assertEquals(1, voice.stops)
        assertTrue(source("app/SpokenQuestionGate.kt").contains("override fun stopped() = StopTold.tell(app, byVoice = true)"))
        assertEquals("Остановлено.", TaskWords.STOPPED)
    }

    // 3

    @Test fun aCallThatBeginsClosesTheMicrophoneAndNothingHeardCounts() {
        assertEquals(QuestionEar.Heard.Interrupted, QuestionEar.after(MicLoss.TAKEN))
        val ear = source("voice/QuestionEar.kt")
        val listening = ear.substringAfter("recognizer.start(")
        assertTrue(ear.substringBefore("recognizer.start(").contains("CallNow.begins(app)"))
        assertTrue(listening.contains("if (CallNow.on(app)) return@withContext Heard.Interrupted"))
        assertTrue(source("voice/AndroidConfirmVoice.kt").contains("CallNow.begins(context)"))
        assertTrue(CallNow.CHECK_MS <= 500)
        // After the call the user hears that the question waits.
        val after = source("app/SpokenQuestionGate.kt").substringAfter("if (!interrupted) return")
        assertTrue(after.indexOf("while (CallNow.on(app))") in 0 until after.indexOf("say(OpenQuestion.WAITS, by)"))
        assertFalse(ConfirmVoiceBusy.busy)
    }
}

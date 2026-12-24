package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.PathMatch
import com.phoneuse.agent.skills.PathPhrases
import com.phoneuse.agent.skills.Selector
import com.phoneuse.agent.skills.Skill
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.agent.skills.SkillStep
import com.phoneuse.agent.skills.SkillStore
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import com.phoneuse.voice.conversation.ConversationWords
import com.phoneuse.voice.conversation.NewTaskChoice
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

private class K95Model : ModelClient {
    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
        ModelTurn("", listOf(InputItem.FunctionCall("end", "finish", """{"summary":"Модель","success":true}""")), null)
}

/** GOLOS K95 «Стыки»: paths, stops and refusals where K89–K93 meet. The questions of a task: K95QuestionTest. */
class K95Test {
    private val now = longArrayOf(1_000_000L)

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        PathDemo.clock = { now[0] }
        PathDemo.clear()
        FuzzyAsk.clear()
    }

    @After fun restore() {
        Lang.choose(null)
        PathDemo.clear()
        PathDemo.clock = { System.currentTimeMillis() }
        FuzzyAsk.clear()
    }

    private val app = "ru.school.diary"

    private fun path(title: String) = Skill(
        id = title, title = title,
        steps = listOf(SkillStep.OpenApp(app), SkillStep.Tap(Selector(text = listOf("Дневник")))),
    )

    private fun run(title: String, said: String): Pair<PathMatch.Match?, String> = PathMatch.best(said, listOf(path(title))) to "«$title» / «$said»"

    private fun book() = SkillBook(SkillStore(Files.createTempDirectory("k95").resolve("skills.json").toFile()))

    private fun say(book: SkillBook, text: String): String = runBlocking {
        val node = UiNode(
            windowId = 0, path = listOf(0), className = "android.widget.TextView", text = "Дневник", contentDescription = null, hint = null,
            viewId = null, bounds = Bounds(0, 0, 1080, 120), clickable = true, editable = false,
        )
        val device = FakeDeviceController(listOf(ScreenSnapshot(app, 1080, 2400, listOf(node))))
        device.apps = listOf(AppInfo(app, "Дневник"))
        val loop = AgentLoop(
            K95Model(), ToolExecutor(device, FakeUserGate()), SteeringQueue(), checkResults = false, quickCommands = true, skills = book,
            noModel = { "НЕТ МОДЕЛИ" },
        )
        when (val e = loop.run(emptyList(), text, observeFirst = false).toList().last()) {
            is AgentEvent.Finished -> e.summary + e.note.orEmpty()
            is AgentEvent.Failed -> e.message
            else -> e.toString()
        }
    }

    // 5

    @Test fun aPathRunsByItsOwnPhraseWhateverItBeginsWith() {
        for (name in listOf("голос мамы", "слушай радио", "давай домой", "эй такси", "включи голос", "ну погоди", "скажи спасибо")) {
            for (said in listOf(name, "Люцирион, $name", "$name, пожалуйста", "ну $name")) {
                val (m, what) = run(name, said)
                assertEquals(what, 1.0, m?.score ?: 0.0, 0.0)
            }
        }
        // As before: the cleaned phrase, a refusal, another phrase.
        assertTrue(run("отметь посещаемость", "слушай, отметь посещаемость, пожалуйста").first!!.sure)
        assertEquals(null, run("голос мамы", "не голос мамы").first)
        assertEquals(null, run("давай домой", "давай домой завтра").first)
        assertEquals(null, run("голос мамы", "включи радио").first)
    }

    @Test fun aNameIsKeptAsItWasSaid() {
        fun name(t: String) = (PathPhrases.parse(t) as? PathPhrases.Ask.Save)?.title
        assertEquals("включи голос", name("запомни как включи голос"))
        assertEquals("голос мамы", name("запомни как голос мамы"))
        assertEquals("скажи спасибо", name("запомни как скажи спасибо"))
        assertEquals("включи свет", name("Люцирион, запомни как включи свет, пожалуйста"))
        assertEquals("включи свет", name("запомни как включи свет, Люцирион"))
        assertEquals("включи свет", name("запомни как включи свет, спасибо"))
        assertEquals("включи голос", (PathPhrases.parse("смотри и запомни как включи голос") as PathPhrases.Ask.Teach).title)
        assertEquals("включи голос", (PathPhrases.parse("забудь путь включи голос") as PathPhrases.Ask.Forget).title)
        assertEquals(PathPhrases.Ask.Teach(null, false), PathPhrases.parse("смотри и запомни, голос"))
    }

    @Test fun aPathSavedAsSaidRuns() {
        for (name in listOf("включи голос", "голос мамы", "слушай радио", "давай домой", "эй такси")) {
            val b = book()
            b.lastPlan = path("x")
            assertTrue(say(b, "запомни как $name").contains("«$name»"))
            val done = say(b, name)
            assertTrue("$name: $done", done.contains("Все шаги") || done.contains("Готово") || done.contains("«$name»"))
        }
    }

    // 6

    @Test fun silenceDuringARecordingSaysTheRecordingGoesOn() {
        for (said in listOf("замолчи", "тихо", "стой")) {
            PathDemo.start(null, false)
            val answer = say(book(), said)
            assertTrue("$said: $answer", PathDemo.recording && answer.contains("запис") && answer.contains("готово"))
            // The conversation does not end on it either: the words go to the agent.
            assertFalse(said, ConversationWords.endsConversation(said))
            PathDemo.clear()
            assertTrue(said, ConversationWords.endsConversation(said))
        }
    }

    // Low: «стоп» without a model

    @Test fun stopWithoutAModelIsNotAboutPaths() {
        for (said in listOf("стоп", "хватит", "замолчи")) {
            val answer = say(book(), said)
            assertTrue("$said: $answer", !answer.contains("пут") && !answer.contains("НЕТ МОДЕЛИ"))
        }
        assertTrue(say(book(), "готово").contains("пут"))
    }

    // 9

    @Test fun aRefusedWordOrdersNothing() {
        for (t in listOf("не отменяй", "не отменяй задачу", "не надо отменять", "не добавляй", "не заканчивай", "не забудь", "ничего не отменяй", "don't cancel", "no canceles")) {
            assertEquals(t, NewTaskChoice.UNKNOWN, ConversationWords.choice(t))
        }
        assertEquals(NewTaskChoice.ADD, ConversationWords.choice("не отменяй, добавь"))
        assertEquals(NewTaskChoice.FINISH, ConversationWords.choice("не отменяй, сначала закончи"))
        assertEquals(NewTaskChoice.CANCEL, ConversationWords.choice("нет, отмени"))
        assertEquals(NewTaskChoice.CANCEL, ConversationWords.choice("отменяй"))
        assertEquals(NewTaskChoice.NEVERMIND, ConversationWords.choice("не надо"))
        assertEquals(NewTaskChoice.NEVERMIND, ConversationWords.choice("ничего"))
        for (t in listOf("не останавливайся", "не стоп", "не прекращай", "не отменяй")) {
            assertFalse(t, ConversationWords.stopsTask(t) || ConversationWords.stopsNow(t) || ConversationWords.endsConversation(t))
        }
    }
}

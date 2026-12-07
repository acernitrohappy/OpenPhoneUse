package com.phoneuse.diagnostics

import com.phoneuse.agent.AgentPrompt
import com.phoneuse.agent.CompactPrompt
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K52, S5: the sandbox calls the phone's model the way a real local task does (LocalAgentPath), and its report
 * says what was sent (the number of tools, the kind of prompt) and, when the model answered in words, their shape and
 * first characters (the sandbox is made up: no data of the owner).
 */
class K52SandboxPathTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private val tools = listOf("get_screen", "open_app", "tap", "finish").map { ToolSpec(it, "d", JsonObject(emptyMap())) }

    @Test fun theMeasuringModelKeepsWhatWasSentAndTheWordsOfATextReply() = runBlocking {
        val words = "Чтобы узнать версию Android, откройте «Настройки» → «О телефоне» → «Версия Android». " +
            "Там будет указана версия, например Android 14. Если нужно, могу помочь дальше."
        val replies = ArrayDeque(listOf(ModelTurn(words, emptyList(), null), ModelTurn(null, listOf(InputItem.FunctionCall("c", "tap", "{}")), null)))
        val inner = object : ModelClient {
            override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
                replies.removeFirst()
        }
        val m = MeasuringModel(inner)
        val compact = "Личное.\n\n" + CompactPrompt.FIRST_LINE + "\n\nLanguage: …"
        m.next(compact, listOf(InputItem.UserText(ModelSandbox.GOAL)), tools) {}
        m.next(compact, listOf(InputItem.UserText(ModelSandbox.GOAL)), tools) {}
        val (text, action) = m.steps
        assertEquals(4, text.tools)
        assertEquals(ModelSandbox.Prompt.LOCAL_AGENT, text.prompt)
        assertEquals(ModelSandbox.Reply.TEXT, text.reply)
        assertEquals("prose", text.shape)
        assertEquals(ModelSandbox.SAMPLE_CHARS, text.sample!!.length)
        assertTrue(text.sample!!.startsWith("Чтобы узнать версию Android, откройте «Настройки»"))
        // A call keeps no words.
        assertNull(action.sample)
        assertEquals(ModelSandbox.Prompt.FULL_AGENT, ModelSandbox.prompt("x " + AgentPrompt.INSTRUCTIONS))
        assertEquals(ModelSandbox.Prompt.OTHER, ModelSandbox.prompt("Answer briefly."))
    }

    @Test fun theReportSaysWhatWasSentAndShowsTheWords() {
        val step = ModelSandbox.Step(
            11_000, 1947, empty = false, reply = ModelSandbox.Reply.TEXT,
            tools = 12, prompt = ModelSandbox.Prompt.LOCAL_AGENT, shape = "tool_code", sample = "```tool_code tap(6) ```",
        )
        val o = ModelSandbox.Outcome(listOf(step), "x", null, false, 0, 16384, 1249, 1076, backend = "GPU + vision", setting = "Авто")
        val text = ModelSandbox.result(o, 12_000).lines.joinToString("\n") { it.text }
        assertTrue(text, text.contains("Инструментов передано: 12 · промпт: локальный агентный"))
        assertTrue(text, text.contains("Начало: как задача текстом или голосом (экран модель читает сама)"))
        assertTrue(text, text.contains("Ответ текстом (формат: tool_code): «```tool_code tap(6) ```»"))
        // Nothing sent, or another prompt: a warning.
        val none = ModelSandbox.result(o.copy(steps = listOf(step.copy(tools = 0))), 1).lines.first { it.text.startsWith("Инструментов передано") }
        assertEquals(CheckMark.WARN, none.mark)
        val other = ModelSandbox.result(o.copy(steps = listOf(step.copy(prompt = ModelSandbox.Prompt.OTHER))), 1).lines.first { it.text.startsWith("Инструментов передано") }
        assertEquals(CheckMark.WARN, other.mark)
        assertTrue(ModelSandbox.result(o.copy(observeFirst = true), 1).lines.any { it.text == "Начало: экран прочитан до первого шага" })
    }

    @Test fun aSampleIsOneLineAndCut() {
        assertEquals("a b c", ModelSandbox.sample(" a\n b\t c "))
        val long = ModelSandbox.sample("я".repeat(500))
        assertEquals(ModelSandbox.SAMPLE_CHARS, long.length)
        assertTrue(long.endsWith("…"))
    }
}

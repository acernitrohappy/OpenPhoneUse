package com.phoneuse.model.local

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ToolSpec
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * GOLOS K69 «Короткие ответы модели»: the parser reads the short shape a model told to write the call alone may use
 * (`tap{index:6}`) as well as every older one; the limits of a step; the setting is off by default everywhere.
 */
class K69ShortRepliesTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    private val known = setOf("tap", "open_app", "finish", "get_screen", "run_plan")

    private fun calls(text: String) = Gemma4ToolCalls.read(LocalReply(text, emptyList()), known)

    @Test fun theShortShapeWithoutCallIsRead() {
        val (c1, t1) = calls("tap{index:6}")
        assertEquals(listOf(LocalCall("tap", """{"index":6}""")), c1)
        assertEquals("", t1)
        val (c2, _) = calls("""finish{summary:<|"|>Версия Android: 14<|"|>,success:true}""")
        assertEquals("finish", c2.single().name)
        assertTrue(c2.single().argumentsJson.contains("Версия Android: 14"))
        val (c3, _) = calls("get_screen{}")
        assertEquals(listOf(LocalCall("get_screen", "{}")), c3)
        assertEquals("gemma4-short", Gemma4ToolCalls.shape("tap{index:6}"))
    }

    @Test fun theOlderShapesStillReadAsBefore() {
        assertEquals(listOf(LocalCall("tap", """{"index":6}""")), calls("<|tool_call>call:tap{index:6}<tool_call|>").first)
        assertEquals(listOf(LocalCall("tap", """{"index":6}""")), calls("call:tap{index:6}").first)
        assertEquals(listOf(LocalCall("tap", """{"index":6}""")), calls("""{"name":"tap","arguments":{"index":6}}""").first)
        assertEquals(listOf(LocalCall("tap", """{"index":6}""")), calls("""{"tap":{"index":6}}""").first)
        assertEquals(listOf(LocalCall("tap", """{"index":6}""")), calls("tap(index=6)").first)
        assertEquals("gemma4", Gemma4ToolCalls.shape("<|tool_call>call:tap{index:6}<tool_call|>"))
        assertEquals("gemma4-bare", Gemma4ToolCalls.shape("call:tap{index:6}"))
    }

    @Test fun proseAndToolsNotOfferedStayText() {
        val (c1, t1) = calls("Открыл раздел Wi-Fi{ничего не нажимал}")
        assertTrue(c1.isEmpty())
        assertTrue(t1.contains("Wi-Fi{"))
        val (c2, t2) = calls("delete_all{scope:1}")
        assertTrue(c2.isEmpty())
        assertEquals("delete_all{scope:1}", t2)
        // Only offered names, and not inside another word.
        assertTrue(calls("mytap{index:1}").first.isEmpty())
    }

    @Test fun theLimitsOfAStep() {
        val tools = listOf(ToolSpec("tap", "", JsonObject(emptyMap())))
        val plan = tools + ToolSpec(ShortReplies.RUN_PLAN, "", JsonObject(emptyMap()))
        val start = listOf(InputItem.UserText("Открой настройки"))
        val going = start + InputItem.FunctionCall("c1", "get_screen", "{}") + InputItem.FunctionOutput("c1", "# Screen")
        assertNull(ShortReplies.limits(start, tools).maxTokens)
        assertTrue(ShortReplies.limits(start, tools).noThinking)
        assertEquals(ShortReplies.ACTION_TOKENS, ShortReplies.limits(going, tools).maxTokens)
        assertEquals(ShortReplies.PLAN_TOKENS, ShortReplies.limits(going, plan).maxTokens)
        val once = ShortReplies.instructions("Rules.")
        assertTrue(once.endsWith(ShortReplies.RULE))
        assertEquals(once, ShortReplies.instructions(once))
        assertEquals(LocalLimits(), LocalLimits.NONE)
    }

    @Test fun whyAStepReadsEverythingAgain() {
        val user = LocalMessage.User("Открой настройки")
        val call = LocalMessage.Model("", listOf(LocalCall("get_screen", "{}")))
        val screen = LocalMessage.Tool(listOf(LocalToolResponse("get_screen", "# Screen\n" + "x".repeat(100))))
        val digest = LocalMessage.Tool(listOf(LocalToolResponse("get_screen", "# Screen\n[digest]")))
        val held = listOf(user, call, screen)
        assertEquals(Reopen.NEW, LocalRuntime.reopenReason(false, true, held, held, false).code)
        assertEquals(Reopen.PROMPT, LocalRuntime.reopenReason(true, false, held, held, false).code)
        assertEquals(Reopen.LENGTH, LocalRuntime.reopenReason(true, true, held, held.drop(1), false).code)
        assertEquals(Reopen.SHORTENED, LocalRuntime.reopenReason(true, true, held, listOf(user, call, digest), false).code)
        assertEquals(Reopen.NO_ROOM, LocalRuntime.reopenReason(true, true, held, listOf(user, call, digest), true).code)
        val words = LocalMessage.Model("Открываю экран.", listOf(LocalCall("get_screen", "{}")))
        assertEquals(Reopen.Why(Reopen.CHANGED, 1, "model"), LocalRuntime.reopenReason(true, true, held, listOf(user, words, screen), true))
    }

    private fun source(rel: String): String {
        val path = "src/main/java/com/phoneuse/$rel"
        return listOf(File(path), File("app/$path")).first { it.isFile }.readText()
    }

    @Test fun theSettingIsOffByDefault() {
        assertTrue(source("app/SettingsStore.kt").contains("it[SPEED_SHORT] ?: false"))
        val model = source("model/local/LocalModel.kt")
        assertTrue(model.contains("@Volatile var shortReplies: Boolean = false"))
        assertTrue(model.contains("@Volatile var short: Boolean = false"))
        assertTrue(model.contains("@Volatile var reuse: Boolean = false"))
        assertTrue(source("model/local/LocalModelClient.kt").contains("private val short: () -> Boolean = { false }"))
    }
}

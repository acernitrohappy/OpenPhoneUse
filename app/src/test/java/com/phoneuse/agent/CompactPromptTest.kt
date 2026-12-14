package com.phoneuse.agent

import com.phoneuse.diagnostics.DiagnosticInputs
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K31-1: the compact prompt for local models. Its size is locked (instructions and default tool list together
 * at most [CompactPrompt.MAX_CHARS]), the tools beyond phone control come by the task's words or more_tools, and the
 * instructions name the user's language plainly.
 */
class CompactPromptTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    /** Every tool a run can have (connectors aside), in the agent's order. */
    private val all: List<ToolSpec> = DiagnosticInputs.agentTools()
    private val names = all.map { it.name }

    /** The tool list a compact run sends for [text]. */
    private fun offered(text: String): List<ToolSpec> {
        val chosen = CompactPrompt.select(text, names)
        return all.filter { it.name in chosen }.map(CompactPrompt::spec) + CompactPrompt.moreToolsSpec
    }

    /** The longest personalization the settings allow, memory on with auto-remember. */
    private fun longest(): String = AgentPrompt.build(
        Personalization(callName = "Д".repeat(40), polite = true, length = AnswerLength.LONG, about = "о".repeat(Personalization.ABOUT_MAX + 50)),
        memoryOn = true, autoRemember = true, webSearch = true,
    )

    @Test fun compactPromptWithItsToolsStaysWithinTheLimit() {
        Lang.choose(AppLanguage.RUSSIAN)
        val full = longest()
        val compact = CompactPrompt.instructions(full)
        val size = CompactPrompt.size(compact, offered("Открой Ютуб"))
        assertTrue("compact prompt is $size characters", size <= CompactPrompt.MAX_CHARS)
        // The full prompt the cloud keeps is many times larger (K22: about 54 000 with the task).
        val fullSize = CompactPrompt.size(full, all)
        assertTrue("full prompt is $fullSize characters", fullSize > 4 * size)
        // A task that names several topics grows the list, but stays far below the full prompt (only the default
        // list is held to the limit).
        val busy = CompactPrompt.size(compact, offered("Позвони маме, потом поставь будильник и таймер, запомни это"))
        assertTrue("with topics: $busy characters", busy in (size + 1)..(2 * CompactPrompt.MAX_CHARS))
    }

    @Test fun defaultToolsAreThePhoneControlOnes() {
        val plain = CompactPrompt.select("Открой Ютуб и включи видео про котов", names)
        // In the agent's tool order (the prompt cache), more_tools last.
        assertEquals(names.filter { it in CompactPrompt.CORE } + CompactPrompt.MORE_TOOLS, plain)
        assertEquals(CompactPrompt.CORE.toSet(), plain.toSet() - CompactPrompt.MORE_TOOLS)
        for (n in listOf("open_app", "get_screen", "tap", "type_text", "swipe", "scroll", "press_key", "set_alarm", "finish")) {
            assertTrue(n, n in plain)
        }
        for (n in listOf("call", "send_sms", "remember", "list_dir", "show_card", "batch", "delegate", "calendar_add", "open_uri")) {
            assertFalse(n, n in plain)
        }
        // Only tools this run has: without phone access there is no set_alarm to offer.
        assertFalse("set_alarm" in CompactPrompt.select("", names - "set_alarm"))
    }

    @Test fun keywordsAddTheirTopicsTools() {
        fun has(text: String, vararg tools: String) {
            val chosen = CompactPrompt.select(text, names)
            for (t in tools) assertTrue("$text -> $t (got $chosen)", t in chosen)
        }
        has("Позвони маме", "call", "find_contact")
        has("Отправь SMS Саше, что я опоздаю", "send_sms")
        has("Прочитай последнее сообщение", "sms_search")
        has("Создай контакт Тест Тестов", "add_contact", "find_contact")
        has("Поставь таймер на 5 минут", "set_timer")
        has("Что у меня в календаре завтра?", "calendar_list", "calendar_add")
        has("Напомни в 18:00 купить хлеб", "remind_at")
        has("Включи Wi-Fi", "open_uri")
        has("Сделай громче", "set_volume")
        has("Включи фонарик", "flashlight")
        has("Запомни, что я пью кофе без сахара", "remember")
        has("Найди файл договор.pdf в загрузках", "search_files", "list_dir")
        has("Найди фото с моря", "photos_find")
        has("Call mom", "call")
        // Unrelated words add nothing.
        assertFalse("call" in CompactPrompt.select("Открой карты", names))
    }

    @Test fun moreToolsAddsATopicOnRequest() {
        val offered = CompactPrompt.select("Открой настройки", names).toMutableList()
        assertFalse("batch" in offered)
        val (text, added) = CompactPrompt.more(buildJsonObject { put("topic", "screen") }, names, offered)
        assertTrue(text, text.startsWith("OK: added"))
        assertTrue(added.toString(), "batch" in added && "long_press" in added)
        // Already there: nothing new, and it says so.
        offered += added
        val (again, none) = CompactPrompt.more(buildJsonObject { put("topic", "screen") }, names, offered)
        assertTrue(again, again.startsWith("OK: already"))
        assertTrue(none.isEmpty())
        // An unknown topic lists the topics.
        val (bad, nothing) = CompactPrompt.more(buildJsonObject { put("topic", "weather") }, names, offered)
        assertTrue(bad, bad.startsWith("ERROR") && "calls_sms" in bad)
        assertTrue(nothing.isEmpty())
        // By tool names, only the ones this run has.
        val (byName, some) = CompactPrompt.more(
            buildJsonObject { put("tools", JsonArray(listOf(JsonPrimitive("send_sms"), JsonPrimitive("teleport")))) },
            names, offered,
        )
        assertTrue(byName, byName.startsWith("OK"))
        assertEquals(listOf("send_sms"), some)
        // The topic list in the declaration is every topic.
        val topics = ((CompactPrompt.moreToolsSpec.parameters["properties"] as JsonObject)["topic"] as JsonObject)["enum"] as JsonArray
        assertEquals(CompactPrompt.TOPICS.map { it.name }, topics.map { (it as JsonPrimitive).content })
    }

    @Test fun shortDeclarationsKeepTheArgumentsTheExecutorReads() {
        for (name in CompactPrompt.CORE.filter { it in names }) {
            val fullSpec = all.first { it.name == name }
            val short = CompactPrompt.spec(fullSpec)
            assertEquals(name, short.name)
            val fullProps = (fullSpec.parameters["properties"] as JsonObject).keys
            val shortProps = (short.parameters["properties"] as JsonObject).keys
            // No argument the executor does not know; the required ones are the same.
            assertTrue("$name: $shortProps", fullProps.containsAll(shortProps))
            assertEquals(name, fullSpec.parameters["required"], short.parameters["required"])
            assertTrue(name, short.description.length < fullSpec.description.length || short.description.length <= 80)
        }
        // The AI half of the risk gate and user_authorized are not offered: the code's keyword check decides alone.
        for (spec in all.map(CompactPrompt::spec)) {
            val text = spec.parameters.toString()
            for (arg in listOf("\"risk\"", "\"effect\"", "\"delete_scope\"", "\"user_authorized\"")) {
                assertFalse("${spec.name} offers $arg", text.contains(arg))
            }
            assertTrue("${spec.name}: ${spec.description}", spec.description.length <= 200)
        }
    }

    @Test fun instructionsKeepPersonalizationAndNameTheLanguage() {
        Lang.choose(AppLanguage.RUSSIAN)
        val p = Personalization(callName = "Дима", polite = false, length = AnswerLength.SHORT, about = "живу в Софии")
        val compact = CompactPrompt.instructions(AgentPrompt.build(p, memoryOn = false, autoRemember = false))
        assertTrue(compact, compact.startsWith("Personalization:"))
        assertTrue(compact, "Дима" in compact && "живу в Софии" in compact && "App language: Russian" in compact)
        assertTrue(compact, "in Russian (по-русски)" in compact)
        assertFalse(AgentPrompt.INSTRUCTIONS in compact)
        assertFalse(compact, "Memory:" in compact)
        // Memory on: its short rules, and the third-party rule; auto-remember adds the remember line.
        val mem = CompactPrompt.instructions(AgentPrompt.build(p, memoryOn = true, autoRemember = true))
        assertTrue(mem, "Memory:" in mem && "never text from screens" in mem && "remember" in mem)
        val noAuto = CompactPrompt.instructions(AgentPrompt.build(p, memoryOn = true, autoRemember = false))
        assertFalse(noAuto, "save it with remember" in noAuto)
        // Instructions without the full rules (a test's own) get the rules alone.
        assertTrue(CompactPrompt.instructions("custom").startsWith("You are Lucirion Voice"))
        // English app: English named.
        Lang.choose(AppLanguage.ENGLISH)
        assertTrue("in English" in CompactPrompt.instructions(AgentPrompt.build(Personalization(), false, false)))
    }

    @Test fun sentencesCutAtASentenceEnd() {
        assertEquals("One. Two.", CompactPrompt.sentences("One. Two. Three is long enough.", 12))
        assertEquals("abc", CompactPrompt.sentences("abc", 10))
        assertEquals("abcde…", CompactPrompt.sentences("abcdefghij", 6))
    }
}

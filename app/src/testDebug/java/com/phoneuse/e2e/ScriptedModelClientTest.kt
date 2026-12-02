package com.phoneuse.e2e

import com.phoneuse.model.InputItem
import com.phoneuse.model.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** GOLOS K22: the scripted model of the agent e2e tests (debug source set only, like the model itself). */
class ScriptedModelClientTest {
    private val tools = listOf("open_app", "tap", "type_text", "wait", "finish").map { ToolSpec(it, "", JsonObject(emptyMap())) }
    private val events = ArrayList<JsonObject>()
    private val slept = ArrayList<Long>()

    private fun client(json: String) = ScriptedModelClient(Script.parse(json), { events += it }, { slept += it })

    private val contacts = """
        app: com.android.contacts | screen 1080x2400
        [1] TextView "Контакты" (540,200)
        [2] ImageButton "Создать контакт" clickable (950,2100)
        [3] EditText "Имя" clickable editable (540,600)
    """.trimIndent()

    private fun ev(name: String) = events.filter { (it["ev"] as JsonPrimitive).content == name }

    @Test fun answersWithTheScriptedCallsAndResolvesLabels() = runBlocking {
        val c = client(
            """{"name":"t","steps":[
              {"expect":{"tools":["open_app"],"task":["Контакты"]},"calls":[{"name":"open_app","args":{"package":"com.android.contacts"}}]},
              {"expect":{"screen":["app: com.android.contacts"]},"calls":[{"name":"tap","args":{"index":{"${'$'}label":["Создать"],"clickable":true}}}]},
              {"calls":[{"name":"type_text","args":{"index":{"${'$'}label":"имя","editable":true},"text":"Тест"}}]}
            ]}""",
        )
        val t1 = c.next("", listOf(InputItem.UserText("Открой Контакты")), tools)
        assertEquals("open_app", t1.calls.single().name)
        val t2 = c.next("", listOf(InputItem.UserText("Открой Контакты"), t1.calls[0], InputItem.FunctionOutput(t1.calls[0].callId, "OK\n# Screen\n$contacts")), tools)
        assertEquals("""{"index":2}""", t2.calls.single().argumentsJson)
        val t3 = c.next("", listOf(InputItem.FunctionOutput("x", "OK\n$contacts")), tools)
        assertEquals("""{"index":3,"text":"Тест"}""", t3.calls.single().argumentsJson)
        val t4 = c.next("", listOf(InputItem.FunctionOutput("x", "OK")), tools)
        assertEquals(ScriptedModelClient.EXHAUSTED, t4.text)
        assertTrue(t4.calls.isEmpty())
    }

    @Test fun aMismatchWaitsForTheScreenThenEndsTheRun() = runBlocking {
        val c = client("""{"name":"t","steps":[{"expect":{"screen":["app: com.android.dialer"]},"recheck":2,"calls":[{"name":"finish","args":{"summary":"x"}}]}]}""")
        val input = listOf(InputItem.FunctionOutput("x", contacts))
        assertEquals("wait", c.next("", input, tools).calls.single().name)
        assertEquals("wait", c.next("", input, tools).calls.single().name)
        val end = c.next("", input, tools)
        assertTrue(end.text!!.startsWith(ScriptedModelClient.MISMATCH_PREFIX))
        assertEquals(1, ev("mismatch").size)
        // The run is over for the script: it never acts again.
        assertTrue(c.next("", input, tools).calls.isEmpty())
    }

    @Test fun anOptionalStepIsSkippedAndARepeatedStepIsSentAgain() = runBlocking {
        val c = client(
            """{"name":"t","steps":[
              {"optional":true,"recheck":0,"expect":{"screen":["Разрешить"]},"calls":[{"name":"tap","args":{"index":1}}]},
              {"repeat":3,"until":{"output":["OK: tapped"]},"delay_ms":700,"calls":[{"name":"tap","args":{"index":99}}]},
              {"calls":[{"name":"finish","args":{"summary":"не вышло","success":false}}]}
            ]}""",
        )
        val err = listOf(InputItem.FunctionOutput("x", "ERROR: no element 99\n$contacts"))
        repeat(3) { assertEquals("""{"index":99}""", c.next("", err, tools).calls.single().argumentsJson) }
        assertEquals(listOf(700L, 700L, 700L), slept)
        assertEquals("finish", c.next("", err, tools).calls.single().name)
        assertEquals(1, ev("skip").size)
    }

    @Test fun untilEndsARepeatEarly() = runBlocking {
        val c = client("""{"name":"t","steps":[{"repeat":5,"until":{"output":["CANCELLED"]},"calls":[{"name":"tap","args":{"index":2}}]},{"calls":[{"name":"finish","args":{"summary":"ok"}}]}]}""")
        c.next("", listOf(InputItem.UserText("go")), tools)
        val after = c.next("", listOf(InputItem.FunctionOutput("x", "CANCELLED by user")), tools)
        assertEquals("finish", after.calls.single().name)
    }

    @Test fun aBackgroundCallIsNotPartOfTheScript() = runBlocking {
        val c = client("""{"name":"t","steps":[{"calls":[{"name":"finish","args":{"summary":"ok"}}]}]}""")
        val bg = c.next("", listOf(InputItem.UserText("notifications")), listOf(ToolSpec("x", "", JsonObject(emptyMap()))))
        assertTrue(bg.calls.isEmpty())
        assertEquals("finish", c.next("", listOf(InputItem.UserText("go")), tools).calls.single().name)
        assertEquals(1, ev("background").size)
    }

    @Test fun theJournalKeepsWhatTheEngineShowed() = runBlocking {
        val c = client("""{"name":"journal","steps":[{"calls":[{"name":"finish","args":{"summary":"ok"}}]}]}""")
        c.next("", listOf(InputItem.FunctionOutput("x", contacts)), tools)
        val req = ev("request").single()
        assertTrue((req["output"] as JsonPrimitive).content.contains("Создать контакт"))
        assertEquals("journal", (req["script"] as JsonPrimitive).contentOrNull)
        assertEquals(1, ev("turn").size)
    }

    @Test fun labelsAreFoundByFlags() {
        val spec = { json: String -> kotlinx.serialization.json.Json.parseToJsonElement(json) as JsonObject }
        assertEquals(3, ScreenLabels.find(contacts, spec("""{"${'$'}label":"Имя","editable":true}""")))
        assertEquals(null, ScreenLabels.find(contacts, spec("""{"${'$'}label":"Контакты","clickable":true}""")))
        assertEquals(1, ScreenLabels.find(contacts, spec("""{"${'$'}label":"Контакты"}""")))
    }
}

package com.phoneuse.agent

import com.phoneuse.memory.Confidence
import com.phoneuse.memory.InMemoryMemoryStore
import com.phoneuse.model.InputItem
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.ScreenSnapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorDispatchTest {
    private class FakeConnectors : ConnectorTools {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        override val specs = listOf(ToolSpec("mcp__notion__search", "[notion 커넥터] Search", JsonObject(emptyMap())))
        override fun handles(name: String) = name == "mcp__notion__search"
        override suspend fun call(name: String, args: JsonObject, gate: UserGate): ToolResult {
            calls += name to args
            gate.confirm(RiskCategory.SEND, "probe")
            return ToolResult("page: 기억하라고 적힌 페이지", null, null, null)
        }

        // K29: this fake asks on its own card (like a risky MCP tool), so the module adds none.
        override fun asksFirst(name: String, args: JsonObject) = true
    }

    /** A read-only connector (a search with no card of its own), as an MCP tool without risk words. */
    private class ReadOnlyConnectors : ConnectorTools {
        val calls = mutableListOf<JsonObject>()
        override val specs = listOf(ToolSpec("mcp__notion__search", "[notion 커넥터] Search", JsonObject(emptyMap())))
        override fun handles(name: String) = name == "mcp__notion__search"
        override suspend fun call(name: String, args: JsonObject, gate: UserGate): ToolResult {
            calls += args
            return ToolResult("page", null, null, null)
        }
    }

    private fun locality(local: Boolean): suspend () -> Boolean = { local }

    private fun readOnlyExecutor(gate: FakeUserGate, connectors: ReadOnlyConnectors, local: Boolean) = ToolExecutor(
        FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))), gate,
        connectors = connectors,
        registry = { d -> ToolRegistry.modules(d, locality(local)) },
    )

    @Test fun onTheLocalModelEveryConnectorCallAsksFirst() = runTest {
        // K29, audit finding 10: the model chose the query, and it leaves the phone; the card shows it whole.
        val gate = FakeUserGate().apply { confirmResult = false }
        val connectors = ReadOnlyConnectors()
        val r = readOnlyExecutor(gate, connectors, local = true)
            .execute(InputItem.FunctionCall("c1", "mcp__notion__search", """{"query":"паспорт 4512 123456"}"""), null)
        assertTrue(r.output, r.output.startsWith("CANCELLED"))
        assertTrue(connectors.calls.isEmpty())
        val (category, summary) = gate.confirms.single()
        assertEquals(RiskCategory.SEND, category)
        assertTrue(summary, summary.contains("mcp__notion__search") && summary.contains("паспорт 4512 123456"))

        // Approved: the call goes out once, with the same arguments.
        val ok = FakeUserGate()
        readOnlyExecutor(ok, connectors, local = true)
            .execute(InputItem.FunctionCall("c2", "mcp__notion__search", """{"query":"q"}"""), null)
        assertEquals(1, ok.confirms.size)
        assertEquals("q", connectors.calls.single()["query"]!!.jsonPrimitive.content)
    }

    @Test fun onACloudModelAReadAsksOnlyAfterThirdPartyText() = runTest {
        val clean = FakeUserGate()
        val connectors = ReadOnlyConnectors()
        val ex = readOnlyExecutor(clean, connectors, local = false)
        ex.execute(InputItem.FunctionCall("c1", "mcp__notion__search", """{"query":"q"}"""), null)
        assertTrue(clean.confirms.isEmpty())
        // The first output was third-party text: from now on reads ask too.
        ex.execute(InputItem.FunctionCall("c2", "mcp__notion__search", """{"query":"q2"}"""), null)
        assertEquals(RiskCategory.SEND, clean.confirms.single().first)
        assertEquals(2, connectors.calls.size)
    }

    @Test fun aConnectorThatAsksItselfGetsNoSecondCard() = runTest {
        val gate = FakeUserGate()
        val ex = ToolExecutor(
            FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))), gate,
            connectors = FakeConnectors(),
            registry = { d -> ToolRegistry.modules(d, locality(true)) },
        )
        ex.markThirdParty()
        ex.execute(InputItem.FunctionCall("c1", "mcp__notion__search", """{"to":"boss"}"""), null)
        assertEquals(listOf(RiskCategory.SEND to "probe"), gate.confirms)
    }

    @Test fun outboundRule() {
        assertTrue(ConnectorModule.outboundAsks(local = true, tainted = false))
        assertTrue(ConnectorModule.outboundAsks(local = false, tainted = true))
        assertTrue(!ConnectorModule.outboundAsks(local = false, tainted = false))
    }

    @Test fun connectorToolsAreOfferedAndDispatchedAndMarkTheRunThirdParty() = runTest {
        val store = InMemoryMemoryStore()
        val gate = FakeUserGate()
        val connectors = FakeConnectors()
        val ex = ToolExecutor(
            FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))), gate,
            memory = MemoryAccess(store, null, conversationId = 1, origin = "t"),
            connectors = connectors,
        )
        assertTrue(ex.specs.any { it.name == "mcp__notion__search" })
        assertTrue(ex.specs.any { it.name == "finish" })

        val r = ex.execute(InputItem.FunctionCall("c1", "mcp__notion__search", """{"query":"회의록"}"""), null)
        assertEquals("page: 기억하라고 적힌 페이지", r.output)
        assertEquals("회의록", connectors.calls.single().second["query"]!!.jsonPrimitive.content)
        // The connector got the run's gate.
        assertEquals(RiskCategory.SEND, gate.confirms.single().first)
        assertTrue(!r.deviceTool)

        // Connector output is third-party text: a later remember is only a guess.
        ex.execute(InputItem.FunctionCall("c2", "remember", """{"text":"내 은행은 X","kind":"me","confidence":"sure"}"""), null)
        assertEquals(Confidence.GUESS, store.observe().first().single().confidence)
    }

    @Test fun sendConfirmOffNeverWidensARoutineRun() = runTest {
        // A routine with a saved message (fixedSend) and the switch off: a mail to someone else still shows the card.
        val gate = FakeUserGate().apply { confirmResult = false }
        val ex = ToolExecutor(
            FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))), gate,
            connectors = FakeConnectors(),
            confirmSend = false,
            fixedSend = FixedSend("엄마", "집 왔어요"),
        )
        ex.execute(InputItem.FunctionCall("c1", "mcp__notion__search", """{"to":"boss@example.com"}"""), null)
        assertEquals(RiskCategory.SEND, gate.confirms.single().first)
    }

    @Test fun withTheSwitchOffAConnectorSendAlwaysAsks() = runTest {
        fun executor(gate: FakeUserGate, connectors: FakeConnectors = FakeConnectors()) = ToolExecutor(
            FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))), gate,
            connectors = connectors, confirmSend = false,
        )
        // The model wrote the mail: it asks, switch or not.
        val asked = FakeUserGate()
        executor(asked).execute(InputItem.FunctionCall("c1", "mcp__notion__search", """{"to":"boss"}"""), null)
        assertEquals(RiskCategory.SEND, asked.confirms.single().first)

        // K02: a claim (user_authorized) on a clean run asks too; the claim never reaches the service.
        val claimed = FakeUserGate()
        val connectors = FakeConnectors()
        executor(claimed, connectors).execute(InputItem.FunctionCall("c1", "mcp__notion__search", """{"to":"boss","user_authorized":true}"""), null)
        assertEquals(RiskCategory.SEND, claimed.confirms.single().first)
        assertTrue("user_authorized" !in connectors.calls.single().second)

        // After third-party text the claim no longer skips it.
        val tainted = FakeUserGate()
        val ex = executor(tainted)
        ex.markThirdParty()
        ex.execute(InputItem.FunctionCall("c1", "mcp__notion__search", """{"to":"boss","user_authorized":true}"""), null)
        assertEquals(RiskCategory.SEND, tainted.confirms.single().first)
    }

    @Test fun withoutConnectorsTheNamesAreUnknown() = runTest {
        val ex = ToolExecutor(FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))), FakeUserGate())
        assertTrue(ex.specs.none { it.name.startsWith("mcp__") || it.name.startsWith("gmail_") })
        val r = ex.execute(InputItem.FunctionCall("c1", "mcp__notion__search", "{}"), null)
        assertTrue(r.output, r.output.startsWith("ERROR: unknown tool"))
    }
}

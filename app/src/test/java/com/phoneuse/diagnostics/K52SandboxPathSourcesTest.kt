package com.phoneuse.diagnostics

import com.phoneuse.agent.CompactPrompt
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** K52 in the sources: S5 and a real task on the phone's model share one path ([com.phoneuse.app.LocalAgentPath]). */
class K52SandboxPathSourcesTest {
    private fun source(rel: String): String =
        listOf(java.io.File("src/main/java/com/phoneuse/$rel"), java.io.File("app/src/main/java/com/phoneuse/$rel"))
            .firstOrNull { it.exists() }?.readText() ?: error("$rel not found")

    @Test fun theSandboxAndARealLocalTaskUseTheSamePath() {
        val session = source("app/SelfCheckSession.kt")
        val run = session.substring(session.indexOf("private suspend fun sandboxRun("))
        for (needed in listOf(
            "val setup = LocalAgentPath.typedTask(AppGraph.settings)",
            "registry = { d -> LocalAgentPath.registry(d) }",
            "instructions = setup.instructions",
            "promptStyle = setup.style",
            "observeFirst = setup.observeFirst",
        )) assertTrue(needed, run.contains(needed))
        assertFalse(run.contains("PromptStyle.COMPACT"))
        assertFalse(run.contains("observeFirst = true"))

        val runner = source("app/AgentRunner.kt")
        assertTrue(runner.contains("if (onPhone) LocalAgentPath.registry(d) else PrivacyGuard.apply(ToolRegistry.modules(d, runIsLocal), cloudModel, d.gate)"))
        assertTrue(runner.contains("observeFirst = LocalAgentPath.observeFirst(source)"))
        assertTrue(runner.contains("val instructions = LocalAgentPath.instructions(personalization, policy, settings.webSearch.first())"))

        val path = source("app/LocalAgentPath.kt")
        assertTrue(path.contains("PrivacyGuard.apply(ToolRegistry.modules(d, ON_PHONE), null, d.gate)"))
        assertTrue(path.contains("fun observeFirst(source: Source): Boolean = source == Source.ASSIST"))
        assertTrue(path.contains("AgentPrompt.build(personalization, policy.inject, policy.offerRemember, webSearch)"))
        assertTrue(path.contains("PromptChoice.style(setting, AuthMode.LOCAL)"))
    }

    @Test fun theSandboxRegistryOffersTheScreenToolsAndNothingOfThePhone() {
        val gate = object : com.phoneuse.agent.UserGate {
            override suspend fun confirm(category: com.phoneuse.risk.RiskCategory, summary: String): Boolean = false
            override suspend fun ask(question: String, options: List<String>): String = ""
            override suspend fun handToUser(reason: String) = Unit
        }
        val executor = com.phoneuse.agent.ToolExecutor(
            SandboxDevice(), gate, null,
            trustUserAuthorized = false,
            screenshots = false,
            registry = { d -> com.phoneuse.app.LocalAgentPath.registry(d) },
        )
        val names = executor.specs.map { it.name }
        for (t in listOf("get_screen", "open_app", "tap", "type_text", "scroll", "press_key", "finish", "hand_to_user")) assertTrue(t, t in names)
        for (t in listOf("call", "send_sms", "sms_search", "find_contact", "remember", "recall", "notifications_recent", "read_messages", "daily_digest", "set_alarm", "flashlight")) {
            assertFalse(t, t in names)
        }
        // What the compact prompt offers at the first step of S5's task: the phone-control core, no dead ends.
        val offered = CompactPrompt.select(ModelSandbox.GOAL, names.filter { it !in executor.unavailable })
        for (t in listOf("get_screen", "open_app", "tap", "finish", CompactPrompt.MORE_TOOLS)) assertTrue(t, t in offered)
        assertTrue(offered.none { it in executor.unavailable })
    }
}

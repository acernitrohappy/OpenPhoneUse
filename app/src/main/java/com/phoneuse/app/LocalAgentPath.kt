package com.phoneuse.app

import com.phoneuse.agent.AgentPrompt
import com.phoneuse.agent.Personalization
import com.phoneuse.agent.ToolDeps
import com.phoneuse.agent.ToolModule
import com.phoneuse.agent.ToolRegistry
import com.phoneuse.model.PromptStyle
import com.phoneuse.privacy.PrivacyGuard
import kotlinx.coroutines.flow.first

/**
 * GOLOS K52: how a run on the phone's model («мозг: на телефоне») calls the model, in one place for the real run
 * ([AgentRunner]) and the S5 sandbox ([SelfCheckSession]), so that S5 measures the same path: the same tool registry,
 * the same system prompt (AgentPrompt → CompactPrompt, LocalPrompt, Gemma4ToolCalls behind the client), the same
 * prompt style and the same start (whether the screen is read before the first model call).
 *
 * K52 fact: in 0.6.9 S5 built its own registry (screen, questions, finish, plan), the default instructions without the
 * owner's personalization and memory rules, a fixed compact style and read the screen first (as only the side button
 * does), so its first step differed from a typed or spoken task's; there the model wrote words and S5 «did not act»,
 * while a real local task made seven steps with taps (0.6.4).
 */
internal object LocalAgentPath {
    /** daily_digest and the connectors are told the run's model is the on-phone one. */
    private val ON_PHONE: suspend () -> Boolean = { true }

    /**
     * The tool modules of a run on the phone's model: the app's registry as [AgentRunner] builds it for that brain
     * (no cloud guard: the on-phone model). With [d] of the sandbox (no phone, files, memory, messages, connectors,
     * no app context) the modules of the phone's data offer nothing, so only the screen tools reach [d]'s device.
     */
    fun registry(d: ToolDeps): List<ToolModule> = PrivacyGuard.apply(ToolRegistry.modules(d, ON_PHONE), null, d.gate)

    /** Whether a run reads the screen before its first model call: only from the side button (every brain). */
    fun observeFirst(source: Source): Boolean = source == Source.ASSIST

    /** The run's system prompt (the loop turns it into the compact one for a compact [PromptStyle]). */
    fun instructions(personalization: Personalization, policy: RunMemoryPolicy, webSearch: Boolean): String =
        AgentPrompt.build(personalization, policy.inject, policy.offerRemember, webSearch)

    /** The prompt style of the phone's model for Settings «Инструкция» (auto = compact). */
    fun style(setting: InstructionMode): PromptStyle = PromptChoice.style(setting, AuthMode.LOCAL)

    /** What a run on the phone's model would get now: its instructions, its style and its start. */
    data class Setup(val instructions: String, val style: PromptStyle, val observeFirst: Boolean)

    /** [Setup] of a task the owner types or says ([Source.APP]), read from [settings] as [AgentRunner] reads them. */
    suspend fun typedTask(settings: SettingsStore): Setup {
        val locked = com.phoneuse.voice.headset.LockedHandsFree.isActive
        val policy = RunMemoryPolicy.of(settings.memoryEnabled.first() && !locked, settings.autoRemember.first() && !locked, Source.APP, onPhone = true)
        return Setup(
            instructions(settings.personalization.first(), policy, settings.webSearch.first()),
            style(settings.instructionMode.first()),
            observeFirst(Source.APP),
        )
    }
}

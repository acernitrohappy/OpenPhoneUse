package com.phoneuse.privacy

import com.phoneuse.agent.ToolContext
import com.phoneuse.agent.ToolModule
import com.phoneuse.agent.ToolResult
import com.phoneuse.agent.UserGate
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.RiskCategory
import kotlinx.serialization.json.JsonObject

/**
 * A run on a cloud model: [name] is what the confirmation card calls it ("Claude (claude-sonnet-4-5)");
 * [allowed] reads Settings "Allow the cloud model" at each call, so switching it off stops the next read at once.
 *
 * GOLOS K80: [computer] marks the owner's paired GOLOS PC (not a cloud: the cards say "my computer"); [trusted] reads
 * "Trust my computer" at each screen (com.phoneuse.pc.PcTrust), always false for a cloud model.
 */
class CloudModel(
    val name: String,
    val computer: Boolean = false,
    val trusted: suspend () -> Boolean = { false },
    val allowed: suspend () -> Boolean,
)

/**
 * The gate in front of every tool that reads personal data ([PrivacyPolicy.TOOLS]) in a run on a cloud model. With
 * the cloud not allowed the call is refused and nothing is read. Otherwise the first call of each kind in the run
 * asks "Send <what> to the cloud model <name>?" on the run's own confirmation gate (the card, read out and answered
 * by voice where that is on); a "no" refuses that kind for the rest of the run, and nothing is read either way
 * until the user says yes. A local run is not wrapped at all.
 */
class PrivacyGuard(private val cloud: CloudModel, private val gate: UserGate) {
    private val allowedKinds = HashSet<PersonalData>()
    private val refusedKinds = HashSet<PersonalData>()

    /** The refusal for calling [tool] now, or null when the call may go ahead. */
    suspend fun check(tool: String): String? {
        val kind = PrivacyPolicy.personal(tool) ?: return null
        if (!cloud.allowed()) {
            return "ERROR: the cloud model is not allowed to read ${kind.model} (Settings › Privacy › Allow the cloud model is off). " +
                "Nothing was read. Do not try to get it another way; tell the user."
        }
        if (kind in allowedKinds) return null
        if (kind !in refusedKinds && gate.confirm(RiskCategory.SEND, PrivacyPolicy.ask(kind, cloud.name, cloud.computer))) {
            allowedKinds += kind
            return null
        }
        refusedKinds += kind
        return "ERROR: the user did not allow sending ${kind.model} to the cloud model. Nothing was read. " +
            "Do not try to get it another way (the screen, other tools); tell the user it stays on the phone."
    }

    /** [module] with this guard in front of its calls; its specs, offer and user-text set stay exactly as they were. */
    fun wrap(module: ToolModule): ToolModule = Guarded(module, this)

    private class Guarded(private val inner: ToolModule, private val guard: PrivacyGuard) : ToolModule {
        override val specs: List<ToolSpec> get() = inner.specs
        override val offered: Set<String> get() = inner.offered
        override val userText: Set<String> get() = inner.userText
        override val unavailable: Set<String> get() = inner.unavailable
        override fun handles(name: String): Boolean = inner.handles(name)

        override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
            // A tool this run does not offer is refused by the module itself, without a card.
            if (name in inner.offered) guard.check(name)?.let { return ToolResult(it, null, null, null) }
            return inner.run(name, args, context)
        }
    }

    companion object {
        /** [modules] as a run on [cloud] may use them; null (the on-phone model) leaves them as they are. */
        fun apply(modules: List<ToolModule>, cloud: CloudModel?, gate: UserGate): List<ToolModule> {
            if (cloud == null) return modules
            val guard = PrivacyGuard(cloud, gate)
            return modules.map(guard::wrap)
        }
    }
}

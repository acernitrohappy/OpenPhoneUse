package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.RiskCategory
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Tools from connected services (MCP servers, Google) for one run. Their names never clash with the built-in
 * tools (`mcp__…`, `gmail_…`, `drive_…`). Results are third-party content (ToolExecutor marks the run for memory, as for
 * any tool output); a call that
 * sends, deletes or pays asks [UserGate.confirm] first, whatever the model claims about authorization.
 */
interface ConnectorTools {
    val specs: List<ToolSpec>

    fun handles(name: String): Boolean

    suspend fun call(name: String, args: JsonObject, gate: UserGate): ToolResult

    /**
     * Whether [call] for [name] shows its own confirmation card before anything leaves the phone (a risky MCP tool,
     * gmail_send, gmail_draft). Such a call gets no second card from [ConnectorModule]; any other call may.
     */
    fun asksFirst(name: String, args: JsonObject): Boolean = false
}

/**
 * The run's [connectors] as a module (none when null). They ask the user themselves before sending, deleting or
 * paying, on [gate]. With the confirm switch off a send skips its card only when the call claimed user_authorized
 * on a run that has read no third-party text ([ConfirmPolicyGate.forClaim]; the gate checks the taint); the claim
 * is taken out of the arguments before they reach the service.
 */
internal class ConnectorModule(
    private val connectors: ConnectorTools?,
    private val gate: UserGate,
    /**
     * Whether this run's model is the on-phone one; null (not known) counts as local, the stricter case. K29 (audit
     * finding 10): in a local run every connector call leaves the phone with arguments the model chose, so each asks.
     */
    private val modelIsLocal: (suspend () -> Boolean)? = null,
    /** Whether third-party text entered the run (this one or the history): from then on reads ask too. */
    private val tainted: () -> Boolean = { false },
) : ToolModule {
    override val specs: List<ToolSpec> get() = connectors?.specs.orEmpty()

    override fun handles(name: String): Boolean = connectors?.handles(name) == true

    override suspend fun run(name: String, args: JsonObject, context: ToolContext): ToolResult {
        val c = connectors ?: return ToolResult("ERROR: unknown tool $name", null, null, null)
        val claimed = (args[CLAIM] as? JsonPrimitive)?.booleanOrNull == true
        val callGate = (gate as? ConfirmPolicyGate)?.forClaim(claimed) ?: gate
        val clean = if (CLAIM in args) JsonObject(args - CLAIM) else args
        // A read-only call (search, fetch) has no card of its own; on the local model or after third-party text it
        // asks as a SEND, showing the service, the tool and every argument that would leave the phone.
        if (!c.asksFirst(name, clean) && outboundAsks(modelIsLocal?.invoke() ?: true, tainted())) {
            if (!callGate.confirm(RiskCategory.SEND, outboundSummary(name, clean))) {
                return ToolResult("CANCELLED by user", null, null, null)
            }
        }
        return c.call(name, clean, callGate)
    }

    companion object {
        private const val CLAIM = "user_authorized"

        /** Long enough for a whole query or page edit; past it the card says how much is left out. */
        const val ARGS_PREVIEW = 4_000

        /** Whether a call without its own card asks first (finding 10): on the local model, or once the run is tainted. */
        fun outboundAsks(local: Boolean, tainted: Boolean): Boolean = local || tainted

        /** The card for such a call: the tool (its exposed name carries the server) and all of its arguments. */
        fun outboundSummary(name: String, args: JsonObject): String {
            val tool = name.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim().take(80)
            val all = args.toString().replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim()
            val body = if (all.length > ARGS_PREVIEW) {
                all.take(ARGS_PREVIEW) + tr("… (${all.length - ARGS_PREVIEW} more characters)", "… (${all.length - ARGS_PREVIEW}자 더 있음)")
            } else {
                all
            }
            return tr("Send a request to an outside service: $tool — $body", "외부 서비스로 요청 보내기: $tool — $body")
        }
    }
}

package com.phoneuse.app

import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelException
import com.phoneuse.model.ModelFailure
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.PromptStyled
import com.phoneuse.model.ToolSpec
import com.phoneuse.model.WebSearchCall
import com.phoneuse.pc.PcLink
import com.phoneuse.pc.PcPairing
import com.phoneuse.privacy.PrivacyPolicy
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/**
 * GOLOS K37: the owner's computer as the agent's model ("ГОЛОС ПК", Settings → AI → My computer). An extra
 * resource, never a requirement: a task goes to the computer only when it is paired, switched on and answers right
 * now; otherwise to the model the settings chose (the phone's), with a line saying so. A computer that stops
 * answering in the middle of a task hands the rest of it to the phone's model ([PcFallbackClient]).
 *
 * Privacy stays as K08 says for any OpenAI-compatible server: [mode] is [AuthMode.COMPATIBLE], so a task needs
 * "Allow the cloud model", personal data is asked for card by card, and background work never goes to the computer
 * ([PrivacyPolicy.background] is only ever given the phone's backend, see [PcBrain.forRun]). GOLOS K80: with the
 * owner's "Trust my computer" (com.phoneuse.pc.PcTrust) ordinary app screens go to it without the per-app card.
 */
class PcBackend(
    val pairing: PcPairing,
    private val link: PcLink,
    /** The settings' own backend, used when the computer stops answering; null = none. */
    val phone: ModelBackend?,
    override val promptStyle: PromptStyle,
    private val onFallback: (String) -> Unit,
) : ModelBackend {
    override val mode get() = AuthMode.COMPATIBLE
    override val lightModel: String? get() = null

    /** K108: the computer alone (never the phone's model instead) for one short phrase, without thinking aloud. */
    fun phraseClient(options: ModelOptions, http: OkHttpClient): ModelClient = link.client(pairing, options.copy(effort = "none"), http)

    override fun client(options: ModelOptions, http: OkHttpClient): ModelClient {
        // Mid-task only to the model on the phone: a cloud provider would need its own privacy decision.
        val fallback = phone?.takeIf { PrivacyPolicy.isLocal(it.mode) }
        return PcFallbackClient(
            link.client(pairing, options, http),
            fallback?.let { { it.client(options, http) } },
            promptStyle,
        ) { onFallback(PcBrain.FELL_BACK) }
    }
}

/**
 * The computer's client, then — once it is unreachable before any output (network error, the bridge's 502 when
 * Ollama is gone) — the phone's for this and every later turn of the task. Other errors (a refused code, a model
 * error) are the computer's answer and pass through.
 */
class PcFallbackClient(
    private val pc: ModelClient,
    private val phone: (() -> ModelClient)?,
    override val promptStyle: PromptStyle,
    private val onFallback: () -> Unit,
) : ModelClient, PromptStyled {
    @Volatile private var onPhone: ModelClient? = null

    val switched: Boolean get() = onPhone != null

    /** K48: once on the phone's model, its window is the one to budget for. */
    override val contextTokens: Int? get() = onPhone?.contextTokens ?: pc.contextTokens

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
        next(instructions, input, tools, onTextDelta) {}

    override suspend fun next(
        instructions: String,
        input: List<InputItem>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
        onSearch: (WebSearchCall) -> Unit,
    ): ModelTurn {
        onPhone?.let { return it.next(instructions, input, tools, onTextDelta, onSearch) }
        val failure = try {
            return pc.next(instructions, input, tools, onTextDelta, onSearch)
        } catch (e: ModelException) {
            e
        }
        val make = phone
        if (make == null || !PcBrain.unreachable(failure)) throw failure
        val client = make()
        onPhone = client
        onFallback()
        return client.next(instructions, input, tools, onTextDelta, onSearch)
    }
}

/** Where the pairing is kept and how a task picks the computer. */
object PcBrain {
    /** The pairing, sealed by the Keystore like the API keys (SettingsStore.writeSecret). */
    const val SECRET = "pc_brain"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun load(settings: SettingsStore): PcPairing? =
        settings.readSecret(SECRET)?.let { runCatching { json.decodeFromString(PcPairing.serializer(), it) }.getOrNull() }

    suspend fun save(settings: SettingsStore, pairing: PcPairing?) {
        settings.writeSecret(SECRET, pairing?.let { json.encodeToString(PcPairing.serializer(), it) })
    }

    /** Settings → AI → "My computer"; also how privacy cards name the computer. */
    val LABEL: String
        get() = tr("My computer", "내 컴퓨터")

    val UNREACHABLE: String
        get() = tr("The computer is not available — doing it on the phone.", "컴퓨터에 연결할 수 없어요. 휴대폰에서 할게요.")

    /** K80: the computer did not answer and the phone has no model of its own: the settings' own brain takes the task. */
    val UNREACHABLE_OWN: String
        get() = tr("The computer is not available.", "컴퓨터에 연결할 수 없어요.")

    val FELL_BACK: String
        get() = tr("The computer stopped answering — I finished on the phone's model.", "컴퓨터가 응답하지 않아 휴대폰 모델로 마쳤어요.")

    val CLOUD_OFF: String
        get() = tr(
            "The computer is not used: \"Allow the cloud model\" is off in privacy settings.",
            "컴퓨터를 쓰지 않았어요. 개인정보 설정에서 '클라우드 모델 허용'이 꺼져 있어요.",
        )

    /** The computer did not get the request at all, or its Ollama is gone: worth trying the phone. */
    fun unreachable(e: ModelException): Boolean =
        !e.afterOutput && (e.failure == ModelFailure.NETWORK || e.status == 502 || e.status == 503 || e.status == 504)

    /** The backend a task runs on and the line to show with its answer (null = nothing to say). */
    data class Choice(val backend: ModelBackend?, val notice: String?)

    /**
     * The computer when [pairing] is on, privacy allows a server ([cloudAllowed]) and [reachable] says it answers;
     * otherwise [phone] (the settings' own choice) with the reason. [style] is the agent prompt for the computer
     * (Settings "Instruction"; auto = compact, as for any model on the user's own hardware, K31).
     *
     * GOLOS K80: a computer that does not answer hands the task to the model on the phone: [phone] when it is the
     * phone's, else [phoneModel] (the phone's own model while the settings name another brain). Never to a cloud
     * because of the computer: only when the phone has no model at all does [phone], the owner's own choice, take it.
     * The same model takes the rest of a task when the computer stops answering in the middle ([PcBackend]).
     */
    suspend fun choose(
        pairing: PcPairing?,
        cloudAllowed: Boolean,
        phone: ModelBackend?,
        style: PromptStyle,
        link: PcLink,
        reachable: suspend (PcPairing) -> Boolean,
        phoneModel: ModelBackend? = null,
        onFallback: (String) -> Unit,
    ): Choice {
        if (pairing == null || !pairing.enabled || pairing.pin.isEmpty() || pairing.model.isEmpty()) return Choice(phone, null)
        if (!cloudAllowed) return Choice(phone, CLOUD_OFF)
        val onPhone = phone?.takeIf { PrivacyPolicy.isLocal(it.mode) } ?: phoneModel?.takeIf { PrivacyPolicy.isLocal(it.mode) }
        if (!reachable(pairing)) return if (onPhone != null || phone == null) Choice(onPhone, UNREACHABLE) else Choice(phone, UNREACHABLE_OWN)
        return Choice(PcBackend(pairing, link, onPhone ?: phone, style, onFallback), null)
    }

    /**
     * [choose] with the stored pairing and settings: AgentRunner's interactive tasks only. [reachWithinMs]: the longest
     * wait for the computer's answer (GOLOS K42, the hybrid brain: 3 s, then the phone); null = the probe's own limit.
     */
    suspend fun forRun(
        settings: SettingsStore,
        http: OkHttpClient,
        phone: ModelBackend?,
        reachWithinMs: Long? = null,
        phoneModel: ModelBackend? = null,
        onNotice: (String) -> Unit,
    ): ModelBackend? {
        val pairing = load(settings) ?: return phone
        val link = PcLink(http)
        val style = PromptChoice.style(settings.instructionMode.first(), AuthMode.LOCAL)
        val probe: suspend (PcPairing) -> Boolean = { link.reachable(it) }
        val c = choose(pairing, settings.cloudAllowed.first(), phone, style, link, if (reachWithinMs == null) probe else within(reachWithinMs, probe), phoneModel, onNotice)
        c.notice?.let(onNotice)
        return c.backend
    }

    /** K42: [probe], or "not reachable" when it has not answered in [ms]. */
    fun within(ms: Long, probe: suspend (PcPairing) -> Boolean): suspend (PcPairing) -> Boolean =
        { p -> kotlinx.coroutines.withTimeoutOrNull(ms) { probe(p) } ?: false }

    /** Two notices of one answer, one per line. */
    fun join(a: String?, b: String?): String? = listOfNotNull(a, b).distinct().joinToString("\n").ifEmpty { null }
}

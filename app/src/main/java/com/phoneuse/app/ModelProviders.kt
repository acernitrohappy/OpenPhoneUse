package com.phoneuse.app

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.phoneuse.i18n.tr
import com.phoneuse.model.ChatCompletionsClient
import com.phoneuse.model.ClaudeClient

/** What each [AuthMode] (the model provider) brings: where its key and chosen model are kept, its model ids. */
object ModelProviders {
    const val KEY_CLAUDE = "claude_api_key"
    const val KEY_XAI = "xai_api_key"
    const val KEY_GEMINI = "gemini_api_key"
    const val KEY_COMPATIBLE = "compatible_api_key"

    /** Fallbacks until the user picks from the provider's own list. */
    const val GROK_DEFAULT = "grok-4"
    /**
     * GOLOS K55: Flash-Lite, not the "gemini-flash-latest" alias. The agent needs a fast model with function calling and
     * the largest free daily limit; the alias follows the newest Flash (thinking by default, a smaller free limit, and
     * its limits change with each release, Google's note on "-latest"). Google's model page lists
     * "gemini-3.5-flash-lite" as stable with function calling. A key that cannot use it gets another model
     * ([com.phoneuse.model.CloudWait.pickModel]) with a line saying so.
     */
    const val GEMINI_DEFAULT = "gemini-3.5-flash-lite"

    const val XAI_BASE_URL = "https://api.x.ai/v1/"
    const val GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/openai/"

    /** The Chat Completions backend of Grok and Gemini; null for the others. */
    fun endpoint(mode: AuthMode): ChatCompletionsClient.Endpoint? = when (mode) {
        AuthMode.GROK -> ChatCompletionsClient.Endpoint(XAI_BASE_URL, tr("Check your xAI API key", "xAI API 키를 확인해 주세요"))
        AuthMode.GEMINI -> ChatCompletionsClient.Endpoint(GEMINI_BASE_URL, tr("Check your Gemini API key", "Gemini API 키를 확인해 주세요"))
        else -> null
    }

    /** The Chat Completions backend of [AuthMode.COMPATIBLE] at the base URL the user saved. */
    fun compatibleEndpoint(baseUrl: String): ChatCompletionsClient.Endpoint =
        ChatCompletionsClient.Endpoint(
            baseUrl, tr("Check the API key for this server", "이 서버의 API 키를 확인해 주세요"),
            // K34: Ollama or LM Studio on the user's own hardware gets a bounded answer; a remote server its own limit.
            maxTokens = if (PromptChoice.localHost(baseUrl)) LOCAL_MAX_TOKENS else null,
        )

    /**
     * The longest answer asked of a local OpenAI-compatible server: room for a tool call with its arguments, a
     * thinking model's reasoning and a full reply, but a bounded wait on a CPU (about 2–7 min at 5–15 tokens/s).
     */
    const val LOCAL_MAX_TOKENS = 2048

    /** The encrypted secret that holds this provider's API key; null for the ChatGPT sign-in. */
    fun secretName(mode: AuthMode): String? = when (mode) {
        AuthMode.CHATGPT -> null
        AuthMode.API_KEY -> SettingsStore.KEY_API
        AuthMode.CLAUDE -> KEY_CLAUDE
        AuthMode.GROK -> KEY_XAI
        AuthMode.GEMINI -> KEY_GEMINI
        AuthMode.COMPATIBLE -> KEY_COMPATIBLE
        AuthMode.LOCAL -> null
    }

    /** Both OpenAI modes share one chosen model; each other provider keeps its own. */
    fun modelPref(mode: AuthMode): Preferences.Key<String> = when (mode) {
        AuthMode.CHATGPT, AuthMode.API_KEY -> MODEL_OPENAI
        AuthMode.CLAUDE -> MODEL_CLAUDE
        AuthMode.GROK -> MODEL_GROK
        AuthMode.GEMINI -> MODEL_GEMINI
        AuthMode.COMPATIBLE -> MODEL_COMPATIBLE
        AuthMode.LOCAL -> MODEL_LOCAL
    }

    fun defaultModel(mode: AuthMode): String = when (mode) {
        AuthMode.CHATGPT, AuthMode.API_KEY -> SettingsStore.DEFAULT_MODEL
        AuthMode.CLAUDE -> ClaudeClient.DEFAULT_MODEL
        AuthMode.GROK -> GROK_DEFAULT
        AuthMode.GEMINI -> GEMINI_DEFAULT
        // No id fits every server: the one model a server lists, or the one the user picks (see [upgrades]).
        AuthMode.COMPATIBLE -> ""
        AuthMode.LOCAL -> localModel()
    }

    /** [defaultModel], or the newer one of its family the provider's own list showed last (see [ModelUpgrade]). */
    fun defaultModel(prefs: Preferences, mode: AuthMode): String =
        prefs[autoPref(mode)]?.takeIf { it.isNotBlank() } ?: defaultModel(mode)

    /** The quick model for the helper, routines and side calls; null = the chosen model (no reliable light id). */
    fun lightModel(mode: AuthMode): String? = when (mode) {
        AuthMode.CHATGPT, AuthMode.API_KEY -> SettingsStore.ROUTINE_LIGHT_MODEL
        AuthMode.CLAUDE -> ClaudeClient.LIGHT_MODEL
        AuthMode.GROK, AuthMode.GEMINI, AuthMode.COMPATIBLE, AuthMode.LOCAL -> null
    }

    /** [lightModel], or the newer one of its family the provider's own list showed last. */
    fun lightModel(prefs: Preferences, mode: AuthMode): String? =
        lightModel(mode)?.let { prefs[autoLightPref(mode)]?.takeIf { id -> id.isNotBlank() } ?: it }

    /** The newest default and light model [listed] holds for [mode]; null where nothing is newer than the built-in. */
    fun upgrades(mode: AuthMode, listed: List<String>): Pair<String?, String?> =
        // A server listing a single model (a local Ollama or LM Studio with one loaded) needs no picking.
        if (mode == AuthMode.COMPATIBLE) listed.singleOrNull() to null
        else ModelUpgrade.newest(defaultModel(mode), listed) to lightModel(mode)?.let { ModelUpgrade.newest(it, listed) }

    /** Ids offered before (and beside) the provider's own list. */
    fun presets(mode: AuthMode): List<String> = when (mode) {
        AuthMode.CHATGPT, AuthMode.API_KEY -> MODEL_PRESETS
        AuthMode.CLAUDE -> ClaudeClient.MODELS
        AuthMode.GROK, AuthMode.GEMINI, AuthMode.COMPATIBLE -> emptyList()
        AuthMode.LOCAL -> listOf(localModel())
    }

    /** Fast mode is OpenAI's priority tier: the ChatGPT plan and an API key can ask for it, other providers have none. */
    fun supportsFast(mode: AuthMode): Boolean = mode == AuthMode.CHATGPT || mode == AuthMode.API_KEY

    /** Hosted web search is OpenAI's and Claude's. */
    fun supportsWebSearch(mode: AuthMode): Boolean = mode == AuthMode.CHATGPT || mode == AuthMode.API_KEY || mode == AuthMode.CLAUDE

    fun chosenModel(prefs: Preferences, mode: AuthMode): String =
        // The local model is whatever file is on the phone; a name picked before another model was connected is stale.
        if (mode == AuthMode.LOCAL) localModel()
        else prefs[modelPref(mode)]?.takeIf { it.isNotBlank() } ?: defaultModel(prefs, mode)

    fun routineModel(prefs: Preferences, mode: AuthMode, light: Boolean): String =
        if (light) lightModel(prefs, mode) ?: chosenModel(prefs, mode) else chosenModel(prefs, mode)

    /** What the key field shows while empty: the start every key of that provider has. */
    fun keyHint(mode: AuthMode): String = when (mode) {
        AuthMode.CLAUDE -> "sk-ant-…"
        AuthMode.GROK -> "xai-…"
        AuthMode.GEMINI -> "AIza…"
        else -> "sk-…"
    }

    fun label(mode: AuthMode): String = when (mode) {
        AuthMode.CHATGPT -> tr("ChatGPT subscription", "ChatGPT 구독")
        AuthMode.API_KEY -> tr("OpenAI API key", "OpenAI API 키")
        AuthMode.CLAUDE -> "Claude"
        AuthMode.GROK -> "Grok"
        AuthMode.GEMINI -> "Gemini"
        AuthMode.COMPATIBLE -> tr("OpenAI-compatible", "OpenAI 호환")
        AuthMode.LOCAL -> localLabel()
    }

    /** The on-device provider (model/local, LiteRT-LM): no key, no server, nothing leaves the phone. */
    const val LOCAL_ID = "local"

    /** The model the local provider is built and tested for; any .litertlm file the user picks is what runs. */
    const val LOCAL_MODEL = "gemma-4-E2B-it"

    /**
     * The catalog model the model manager connected (model/manager), named by its file without ".litertlm", e.g.
     * "gemma-4-E4B-it"; null when none is (no model, or a file the user picked). The app sets it where it has a
     * context ([SettingsStore]); the default knows none.
     */
    @Volatile
    var connectedLocalModel: () -> String? = { null }

    /** The local provider's model: the connected catalog model (Gemma 4 E2B or E4B), else [LOCAL_MODEL]. */
    fun localModel(): String =
        runCatching { connectedLocalModel() }.getOrNull()?.takeIf { it.isNotBlank() } ?: LOCAL_MODEL

    fun localLabel(): String = tr("Local model (on this phone)", "로컬 모델 (휴대폰에서)")

    /** A provider as Settings lists it; [online] is false only for the local model ([AuthMode.LOCAL]). */
    data class Provider(val id: String, val label: String, val mode: AuthMode?, val online: Boolean)

    /** Every provider: one per [AuthMode], the local model ([LOCAL_ID]) last. */
    fun providers(): List<Provider> =
        AuthMode.entries.map { Provider(it.name.lowercase(), label(it), it, online = it != AuthMode.LOCAL) }

    /**
     * The model ids [mode]'s own models endpoint lists for [apiKey], chat models only; empty for OpenAI (its
     * presets are the list). [baseUrl] is [AuthMode.COMPATIBLE]'s server. Throws [com.phoneuse.model.ModelException]
     * on a bad key or a network error.
     */
    suspend fun listModels(mode: AuthMode, apiKey: String, http: okhttp3.OkHttpClient, baseUrl: String = ""): List<String> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            when (mode) {
                AuthMode.CLAUDE -> ClaudeClient.listModels(ClaudeClient.sdkClient(apiKey))
                AuthMode.GROK, AuthMode.GEMINI -> ChatCompletionsClient.listModels(endpoint(mode)!!, apiKey, http).filter(::chatCapable)
                AuthMode.COMPATIBLE -> ChatCompletionsClient.listModels(compatibleEndpoint(baseUrl), apiKey, http).filter(::chatCapable)
                // [apiKey] is the plan sign-in's access token: the account's own catalog, in the server's order.
                AuthMode.CHATGPT -> com.phoneuse.auth.PlanModels.list(http, apiKey)
                AuthMode.API_KEY -> com.phoneuse.auth.PlanModels.list(http, apiKey).filter(::openAiChatModel).sorted()
                // The model file on the phone is the only one; nothing to ask a server for.
                AuthMode.LOCAL -> listOf(localModel())
            }
        }

    /** Model ids a provider's list holds that cannot drive the agent (embeddings, image and speech models). */
    fun chatCapable(id: String): Boolean {
        val lower = id.lowercase()
        return NOT_CHAT.none { it in lower }
    }

    /** An OpenAI API model that can drive the agent: the gpt, chatgpt and o families, without speech or search ones. */
    fun openAiChatModel(id: String): Boolean {
        val lower = id.lowercase()
        val family = lower.startsWith("gpt-") || lower.startsWith("chatgpt-") || OPENAI_O.containsMatchIn(lower)
        return family && chatCapable(lower) && OPENAI_NOT_CHAT.none { it in lower }
    }

    private val OPENAI_O = Regex("""^o\d""")
    private val OPENAI_NOT_CHAT = listOf("transcribe", "search", "realtime", "moderation", "instruct")

    private val NOT_CHAT = listOf("embedding", "imagen", "imagine", "-image", "veo", "tts", "aqa", "audio", "live", "lyria", "robotics")

    private val MODEL_OPENAI = stringPreferencesKey("model")
    private val MODEL_CLAUDE = stringPreferencesKey("model_claude")
    private val MODEL_GROK = stringPreferencesKey("model_grok")
    private val MODEL_GEMINI = stringPreferencesKey("model_gemini")
    private val MODEL_COMPATIBLE = stringPreferencesKey("model_compatible")
    private val MODEL_LOCAL = stringPreferencesKey("model_local")

    /** Where the newer default and light model found in [mode]'s own list are kept. */
    fun autoPref(mode: AuthMode): Preferences.Key<String> = stringPreferencesKey("auto_model_" + mode.name.lowercase())
    fun autoLightPref(mode: AuthMode): Preferences.Key<String> = stringPreferencesKey("auto_light_model_" + mode.name.lowercase())
}

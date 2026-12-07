package com.phoneuse.app

import android.content.Context
import com.phoneuse.auth.ApiKeyAuth
import com.phoneuse.auth.SettingsPlanStore
import com.phoneuse.model.ChatCompletionsClient
import com.phoneuse.model.ClaudeClient
import com.phoneuse.model.ModelAuth
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.OpenAiResponsesClient
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.styled
import com.phoneuse.model.local.LocalModel
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

/** Where a run's model calls go, as the settings say (see [AgentRunner.resolveBackend]); [client] builds one. */
sealed interface ModelBackend {
    val mode: AuthMode

    /** A client for [options]. */
    fun client(options: ModelOptions, http: OkHttpClient): ModelClient

    /** The quick model for side calls (helper, suggestions, briefs); null = this provider has none, use the chosen one. */
    val lightModel: String?

    /** GOLOS K31: the agent prompt its clients carry (see [PromptChoice]); FULL leaves the client as it was. */
    val promptStyle: PromptStyle

    class OpenAi(
        override val mode: AuthMode,
        val auth: ModelAuth,
        override val lightModel: String? = ModelProviders.lightModel(mode),
        override val promptStyle: PromptStyle = PromptStyle.FULL,
    ) : ModelBackend {
        override fun client(options: ModelOptions, http: OkHttpClient): ModelClient =
            OpenAiResponsesClient(auth, options, http).styled(promptStyle)
    }

    class Claude(
        private val apiKey: String,
        override val lightModel: String? = ModelProviders.lightModel(AuthMode.CLAUDE),
        override val promptStyle: PromptStyle = PromptStyle.FULL,
    ) : ModelBackend {
        override val mode get() = AuthMode.CLAUDE

        // Fast mode is OpenAI's priority tier.
        override fun client(options: ModelOptions, http: OkHttpClient): ModelClient =
            ClaudeClient(ClaudeClient.sdkClient(apiKey), options.copy(fast = false)).styled(promptStyle)
    }

    class Chat(
        override val mode: AuthMode,
        private val endpoint: ChatCompletionsClient.Endpoint,
        private val apiKey: String,
        override val promptStyle: PromptStyle = PromptStyle.FULL,
    ) : ModelBackend {
        override val lightModel: String? get() = null

        override fun client(options: ModelOptions, http: OkHttpClient): ModelClient =
            ChatCompletionsClient(endpoint, apiKey, options.copy(fast = false, webSearch = false), http).styled(promptStyle)

        /** GOLOS K55: the ids the key's own models endpoint lists (another model when the chosen one is refused). Blocking. */
        fun listModels(http: OkHttpClient): List<String> = ChatCompletionsClient.listModels(endpoint, apiKey, http)
    }

    /**
     * The model file on this phone ([com.phoneuse.model.local.LocalModel]): no key, no server, no hosted tools, no
     * light model. [screenshots] false = the "text only" screen setting. Every client shares the one loaded model.
     */
    class Local(
        private val model: LocalModelSource,
        val screenshots: Boolean,
        override val promptStyle: PromptStyle = PromptStyle.COMPACT,
    ) : ModelBackend {
        override val mode get() = AuthMode.LOCAL
        override val lightModel: String? get() = null

        override fun client(options: ModelOptions, http: OkHttpClient): ModelClient = model.client(screenshots).styled(promptStyle)
    }
}

/** The on-device model as a backend needs it; [of] is the app's own ([com.phoneuse.model.local.LocalModel]). */
interface LocalModelSource {
    /** Whether a model file is in place. */
    fun installed(): Boolean

    fun client(screenshots: Boolean): ModelClient

    companion object {
        /**
         * GOLOS K22: the stand-in model of the emulator tests, set only by the debug build's adb hook (in the debug
         * source set, app/src/debug). Never read in a release build: BuildConfig.DEBUG is false there.
         */
        @Volatile
        var debugOverride: LocalModelSource? = null

        fun of(context: Context): LocalModelSource = (if (com.phoneuse.BuildConfig.DEBUG) debugOverride else null) ?: object : LocalModelSource {
            private val app = context.applicationContext
            override fun installed() = LocalModel.isInstalled(app)
            override fun client(screenshots: Boolean) = LocalModel.client(app, screenshots)
        }
    }
}

/**
 * The provider and sign-in these settings choose, or null when it has nothing configured (signed out, no key, no
 * model file). [planAuth] is the caller's one plan sign-in; [local] the on-device model (null = none on this build).
 */
internal suspend fun SettingsStore.chosenBackend(planAuth: ModelAuth, local: LocalModelSource? = null): ModelBackend? =
    backendFor(authMode.first(), planAuth, local)

/**
 * The backend of provider [mode] as these settings have it, whichever provider is chosen now, or null when it has
 * nothing configured (GOLOS K42: the hybrid brain's cloud run uses the provider set up in Settings › Cloud).
 */
internal suspend fun SettingsStore.backendFor(mode: AuthMode, planAuth: ModelAuth, local: LocalModelSource? = null): ModelBackend? {
    // GOLOS K31: Settings "Instruction" (auto = compact for a local model, full for the cloud).
    val style = PromptChoice.style(instructionMode.first(), mode, if (mode == AuthMode.COMPATIBLE) compatibleBaseUrl.first() else "")
    val light = lightModelOf(mode).first()
    return when (mode) {
        AuthMode.CHATGPT -> if (SettingsPlanStore(this).load() != null) ModelBackend.OpenAi(mode, planAuth, light, style) else null
        AuthMode.API_KEY -> apiKey.first().takeIf { it.isNotBlank() }?.let { ModelBackend.OpenAi(mode, ApiKeyAuth(it), light, style) }
        AuthMode.CLAUDE -> providerKey(mode).first().takeIf { it.isNotBlank() }?.let { ModelBackend.Claude(it, light, style) }
        AuthMode.GROK, AuthMode.GEMINI -> providerKey(mode).first().takeIf { it.isNotBlank() }?.let { key ->
            ModelBackend.Chat(mode, ModelProviders.endpoint(mode)!!, key, style)
        }
        // A local server may take no key; a server and a model are what it needs.
        AuthMode.COMPATIBLE -> compatibleBaseUrl.first().takeIf { it.isNotBlank() && modelOf(mode).first().isNotBlank() }?.let { base ->
            ModelBackend.Chat(mode, ModelProviders.compatibleEndpoint(base), providerKey(mode).first(), style)
        }
        AuthMode.LOCAL -> local?.takeIf { it.installed() }?.let { ModelBackend.Local(it, screenContent.first() == ScreenContent.ALL, style) }
    }
}

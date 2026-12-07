package com.phoneuse.app

import com.phoneuse.agent.CompactPrompt
import com.phoneuse.model.CloudWait
import com.phoneuse.model.CloudWaitClient
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.ToolSpec
import com.phoneuse.privacy.PrivacyPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * GOLOS K55: the client of a run on a cloud Chat Completions provider (Gemini, Grok) under [CloudWait]'s limits; any
 * other backend's client as it is. [phone]: the hybrid brain's own backend; when it is the phone's model, a cloud that
 * stopped answering hands the rest of the task to it (as K37 does for the computer, [PcFallbackClient]). [onWait] gets
 * the lines for the chat and the overlay; [onFallback] the line for the result.
 */
internal object CloudRun {
    fun client(
        backend: ModelBackend,
        options: ModelOptions,
        http: OkHttpClient,
        phone: ModelBackend?,
        onWait: (String) -> Unit,
        onFallback: (String) -> Unit,
    ): ModelClient {
        val base = backend.client(options, http)
        if (backend !is ModelBackend.Chat || backend.mode !in WAITED) return base
        val gemini = backend.mode == AuthMode.GEMINI
        val provider = ModelProviders.label(backend.mode)
        val local = phone?.takeIf { PrivacyPolicy.isLocal(it.mode) }
        val switch: suspend (String) -> Pair<String, ModelClient>? = { failed ->
            val listed = withContext(Dispatchers.IO) { backend.listModels(http) }.filter(ModelProviders::chatCapable)
            CloudWait.pickModel(failed, listed)?.let { id -> id to backend.client(options.copy(model = id), http) }
        }
        return CloudWaitClient(
            base, provider, options.model, free = gemini, onWait = onWait,
            switchModel = switch.takeIf { gemini },
            fallback = local?.let { b -> { b.client(options, http) } },
            adapt = ::compact,
            onFallback = {
                val line = CloudWait.fellBackLine(provider)
                onWait(line)
                onFallback(line)
            },
        )
    }

    /** The cloud run's prompt and tools as the phone's model takes them: the compact prompt and the core tools. */
    private fun compact(instructions: String, tools: List<ToolSpec>): Pair<String, List<ToolSpec>> =
        CompactPrompt.instructions(instructions) to tools.filter { it.name in CompactPrompt.CORE }.map(CompactPrompt::spec)

    private val WAITED = setOf(AuthMode.GEMINI, AuthMode.GROK)
}

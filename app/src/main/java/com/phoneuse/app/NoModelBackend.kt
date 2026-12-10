package com.phoneuse.app

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.ToolSpec
import okhttp3.OkHttpClient

/**
 * GOLOS K86: the stand-in backend of a run when no model is set up (no phone model, no computer, no cloud). The run
 * still goes through the agent loop, so the quick commands, the skills and the saved paths work without any model
 * (K85's «модель не настроена» no longer stops them); anything that needs a model ends there with the honest reason
 * (AgentLoop's noModel), so [client] is never called. It is local: nothing can leave the phone through it.
 */
object NoModelBackend : ModelBackend {
    override val mode: AuthMode get() = AuthMode.LOCAL
    override val lightModel: String? get() = null
    override val promptStyle: PromptStyle get() = PromptStyle.COMPACT

    override fun client(options: ModelOptions, http: OkHttpClient): ModelClient = Never

    /** The stand-in for a run whose own words may be done without a model ([quickOn]), else null (as before). */
    fun stub(quickOn: Boolean): ModelBackend? = if (quickOn) this else null

    /** Never called (AgentLoop ends a run that needs a model before its first call); if it were, it says so. */
    private object Never : ModelClient {
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
            throw IllegalStateException("no model is set up")
    }
}

package com.phoneuse.model

/**
 * GOLOS K31: which system prompt and tool list the agent sends a model. [FULL] is the long prompt with every tool
 * (the cloud models' default, unchanged); [COMPACT] is the short prompt with the phone-control tools only, the rest
 * offered by the task's keywords or on the model's request (agent/CompactPrompt). Only the text and the tool list
 * differ: every safety check runs in code the same way in both.
 */
enum class PromptStyle { FULL, COMPACT }

/** A client that carries the [PromptStyle] its backend chose (see [StyledModelClient]). */
interface PromptStyled {
    val promptStyle: PromptStyle
}

/** [inner] with a [promptStyle] attached; every call goes to [inner] unchanged. */
class StyledModelClient(val inner: ModelClient, override val promptStyle: PromptStyle) : ModelClient by inner, PromptStyled

/** The style this client was built for; a client without one gets the full prompt, as before K31. */
val ModelClient.promptStyle: PromptStyle get() = (this as? PromptStyled)?.promptStyle ?: PromptStyle.FULL

/** This client marked [style]; [PromptStyle.FULL] returns it as it is (nothing changes for the cloud models). */
fun ModelClient.styled(style: PromptStyle): ModelClient = if (style == PromptStyle.FULL) this else StyledModelClient(this, style)

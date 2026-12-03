package com.phoneuse.app

import com.phoneuse.model.PromptStyle
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * GOLOS K31: the agent prompt a provider gets ([PromptStyle]) from Settings "Instruction". Only the prompt text and
 * the tool list depend on it; privacy (K08: a compatible server counts as cloud) and the safety checks do not.
 */
object PromptChoice {
    fun style(setting: InstructionMode, mode: AuthMode, compatibleBaseUrl: String = ""): PromptStyle = when (setting) {
        InstructionMode.COMPACT -> PromptStyle.COMPACT
        InstructionMode.FULL -> PromptStyle.FULL
        InstructionMode.AUTO -> if (localModel(mode, compatibleBaseUrl)) PromptStyle.COMPACT else PromptStyle.FULL
    }

    /**
     * Whether the model runs on the user's own hardware: the phone's model file, or an OpenAI-compatible server on this
     * phone, the emulator's host, or the local network (Ollama or LM Studio on the user's PC, also through adb reverse).
     */
    fun localModel(mode: AuthMode, compatibleBaseUrl: String): Boolean = when (mode) {
        AuthMode.LOCAL -> true
        AuthMode.COMPATIBLE -> localHost(compatibleBaseUrl)
        else -> false
    }

    /** Loopback, the emulator's host, a private IPv4 range or a .local name. */
    fun localHost(baseUrl: String): Boolean {
        val host = baseUrl.trim().toHttpUrlOrNull()?.host?.lowercase() ?: return false
        if (host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1" || host.endsWith(".local")) return true
        val parts = host.split('.').map { it.toIntOrNull() ?: return false }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        return when {
            parts[0] == 127 || parts[0] == 10 -> true
            parts[0] == 192 && parts[1] == 168 -> true
            parts[0] == 172 && parts[1] in 16..31 -> true
            else -> false
        }
    }
}

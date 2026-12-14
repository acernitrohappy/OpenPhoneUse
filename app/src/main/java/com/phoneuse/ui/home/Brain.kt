package com.phoneuse.ui.home

import com.phoneuse.app.AuthMode
import com.phoneuse.i18n.tr

/**
 * GOLOS K36: where GOLOS thinks, in the owner's words. Settings groups the providers this way, the home screen's chip
 * and the conversation list say it. The providers themselves (AuthMode) are unchanged.
 */
enum class Brain {
    /** The model file on this phone (AuthMode.LOCAL). */
    PHONE,

    /** An OpenAI-compatible server, usually the owner's own computer (Ollama, LM Studio, llama.cpp). */
    COMPUTER,

    /** ChatGPT, an OpenAI key, Claude, Grok, Gemini: only with Settings "Allow the cloud model" on. */
    CLOUD,

    /**
     * GOLOS K42: the phone first (or the paired computer); a task its model could not do goes to the cloud only after
     * a "yes" for that task (com.phoneuse.privacy.HybridBrain). Stored as AuthMode.LOCAL plus the hybrid setting.
     */
    AUTO;

    val title: String
        get() = when (this) {
            PHONE -> tr("On the phone", "휴대폰에서")
            COMPUTER -> tr("My computer", "내 컴퓨터")
            CLOUD -> tr("Cloud", "클라우드")
            AUTO -> tr("Auto (hybrid)", "자동 (하이브리드)")
        }

    companion object {
        /** K42: the brain the settings choose; [hybrid] is the "Auto (hybrid)" setting, which counts with the phone only. */
        fun of(mode: AuthMode, hybrid: Boolean): Brain = if (hybrid && mode == AuthMode.LOCAL) AUTO else of(mode)

        fun of(mode: AuthMode): Brain = when (mode) {
            AuthMode.LOCAL -> PHONE
            AuthMode.COMPATIBLE -> COMPUTER
            AuthMode.CHATGPT, AuthMode.API_KEY, AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI -> CLOUD
        }

        /** The cloud providers, in Settings' "Cloud" page order. */
        val CLOUD_MODES = listOf(AuthMode.CHATGPT, AuthMode.API_KEY, AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI)

        /** Settings' section title. */
        val SECTION: String get() = tr("Brain (where Lucirion Voice thinks)", "두뇌 (Lucirion Voice가 생각하는 곳)")

        /**
         * The home screen's chip: "On the phone · Gemma 4 E2B", "My computer", "Cloud · Claude", or "Cloud is off"
         * while the cloud is chosen but not allowed (no provider name, no sign-in nag on the home screen).
         */
        fun chip(mode: AuthMode, modelName: String, cloudAllowed: Boolean, hybrid: Boolean = false): String {
            val brain = of(mode, hybrid)
            return when {
                brain == CLOUD && !cloudAllowed -> tr("Cloud is off", "클라우드 꺼짐")
                brain == CLOUD -> brain.title + " · " + cloudName(mode)
                modelName.isBlank() -> brain.title
                else -> brain.title + " · " + modelName
            }
        }

        /** The conversation list's line under Settings, in place of the provider's sign-in state. */
        fun summary(mode: AuthMode, ready: Boolean, cloudAllowed: Boolean, hybrid: Boolean = false): String {
            val brain = of(mode, hybrid)
            val state = when {
                brain == CLOUD && !cloudAllowed -> tr("off in Settings", "설정에서 꺼짐")
                ready -> tr("ready", "준비됨")
                else -> tr("needs setting up", "설정이 필요해요")
            }
            return tr("Brain: ", "두뇌: ") + brain.title + " · " + state
        }

        /** A cloud provider's short name; the subscription wording stays in the Cloud page. */
        fun cloudName(mode: AuthMode): String = when (mode) {
            AuthMode.CHATGPT, AuthMode.API_KEY -> "OpenAI"
            AuthMode.CLAUDE -> "Claude"
            AuthMode.GROK -> "Grok"
            AuthMode.GEMINI -> "Gemini"
            AuthMode.LOCAL, AuthMode.COMPATIBLE -> ""
        }
    }
}

package com.phoneuse.agent

import com.phoneuse.screen.CompressedScreen

/**
 * Whether the screen of an app may go to this run's model (GOLOS K20, audit finding 4). The executor asks it before
 * every screen it hands the model (an action's result, get_screen, screenshot, the first look of a run); a refused
 * screen is replaced by the app's package and the refusal, with no element, text or picture of it.
 */
interface ScreenPrivacy {
    /** Null when the screen of [packageName] may go to the model, else what the model is told instead. [label] names the app. */
    suspend fun refusal(packageName: String?, label: suspend () -> String): String?

    /**
     * GOLOS K80: the same with what [screen] shows, so a gate can also refuse by content (a password field, a one-time
     * code). The executor calls this one; by default only the package decides.
     */
    suspend fun refusal(screen: CompressedScreen, label: suspend () -> String): String? = refusal(screen.packageName, label)
}

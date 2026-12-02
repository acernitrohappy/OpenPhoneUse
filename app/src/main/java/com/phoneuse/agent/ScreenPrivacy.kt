package com.phoneuse.agent

/**
 * Whether the screen of an app may go to this run's model (GOLOS K20, audit finding 4). The executor asks it before
 * every screen it hands the model (an action's result, get_screen, screenshot, the first look of a run); a refused
 * screen is replaced by the app's package and the refusal, with no element, text or picture of it.
 */
interface ScreenPrivacy {
    /** Null when the screen of [packageName] may go to the model, else what the model is told instead. [label] names the app. */
    suspend fun refusal(packageName: String?, label: suspend () -> String): String?
}

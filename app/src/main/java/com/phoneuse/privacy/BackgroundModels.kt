package com.phoneuse.privacy

import com.phoneuse.app.ModelBackend
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import okhttp3.OkHttpClient

/**
 * The model client of each background task that sends personal data (GOLOS K08 data-flow map), built only for the
 * on-phone model: a cloud [ModelBackend] gives null, so the task makes no model call at all, whatever "Allow the
 * cloud model" says. The callers already get their backend from AgentRunner.automaticBackend, which applies the
 * same rule; this is the second lock, and the place the tests check task by task.
 */
object BackgroundModels {
    /** understand/UnderstandWorker: notification titles and texts, to sort payments, parcels and replies. */
    fun understand(backend: ModelBackend?, chosenModel: String, http: OkHttpClient): Pair<ModelClient, String>? =
        PrivacyPolicy.background(backend)?.let { b ->
            val model = b.lightModel ?: chosenModel
            b.client(ModelOptions(model, fast = false, effort = "low"), http) to model
        }

    /** widget/BriefWork: today's events, alarm, reminders, parcels, unread counts, routines, for the home-screen brief. */
    fun brief(backend: ModelBackend?, chosenModel: String, http: OkHttpClient): ModelClient? =
        PrivacyPolicy.background(backend)?.let { b ->
            b.client(ModelOptions(b.lightModel ?: chosenModel, fast = false, effort = "low"), http)
        }

    /** assist/PhoneUseSession: the text of the screen under the side-button sheet, for three suggestions. */
    fun suggestions(backend: ModelBackend?, chosenModel: String, http: OkHttpClient): ModelClient? =
        PrivacyPolicy.background(backend)?.let { b ->
            // A light call: the light preset, effort low, never the priority tier, whatever the chat uses.
            b.client(ModelOptions(b.lightModel ?: chosenModel, fast = false, effort = "low"), http)
        }

    /** proactive/ProactiveSystem: the briefing's weather line, asked with the user's district and today's date. */
    fun weather(backend: ModelBackend?, options: ModelOptions, http: OkHttpClient): ModelClient? =
        PrivacyPolicy.background(backend)?.client(options, http)
}

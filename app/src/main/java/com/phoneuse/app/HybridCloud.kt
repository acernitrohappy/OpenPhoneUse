package com.phoneuse.app

import com.phoneuse.model.ModelAuth
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.PromptStyle
import com.phoneuse.ui.home.Brain
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

/**
 * GOLOS K42: the cloud side of the "Auto (hybrid)" brain (the rules are in [com.phoneuse.privacy.HybridBrain]): which
 * provider it offers, built from the sign-in or key the owner entered in Settings › Cloud. No key is ever entered
 * or kept here.
 */
object HybridCloud {
    /** Whether the hybrid brain is on: its setting, with the phone as the chosen brain. */
    fun active(hybrid: Boolean, mode: AuthMode): Boolean = hybrid && mode == AuthMode.LOCAL

    /** The provider offered for one task: its [backend] and the model chosen for it in Settings. */
    class Offer(val mode: AuthMode, val backend: ModelBackend, val model: String) {
        /** How the question and the result name it: "Claude", "OpenAI", "Gemini", "Grok". */
        val name: String get() = Brain.cloudName(mode)
    }

    /** The order providers are looked at: the one chosen for the hybrid brain first, then Settings' cloud page order. */
    fun order(chosen: AuthMode?): List<AuthMode> = (listOfNotNull(chosen) + Brain.CLOUD_MODES).filter { it in Brain.CLOUD_MODES }.distinct()

    /**
     * GOLOS K42: the stand-in cloud model of the emulator tests, set only by the debug build's adb hook (app/src/debug).
     * Never read in a release build: BuildConfig.DEBUG is false there.
     */
    @Volatile
    var debugCloud: ((ModelOptions) -> ModelClient)? = null

    /** The provider the hybrid brain offers now, or null when none has a sign-in or a key. */
    suspend fun provider(settings: SettingsStore, planAuth: ModelAuth): Offer? {
        if (com.phoneuse.BuildConfig.DEBUG) debugCloud?.let { make -> return Offer(AuthMode.CLAUDE, StandInCloud(make), "stand-in") }
        for (mode in order(settings.hybridCloud.first())) {
            val backend = settings.backendFor(mode, planAuth) ?: continue
            return Offer(mode, backend, settings.modelOf(mode).first())
        }
        return null
    }

    /** The provider [provider] would offer (Settings' Auto card), read without building a client; null = none set up. */
    suspend fun configured(settings: SettingsStore): AuthMode? = order(settings.hybridCloud.first()).firstOrNull { mode ->
        when (mode) {
            AuthMode.CHATGPT -> com.phoneuse.auth.SettingsPlanStore(settings).load() != null
            AuthMode.API_KEY -> settings.apiKey.first().isNotBlank()
            AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI -> settings.providerKey(mode).first().isNotBlank()
            AuthMode.COMPATIBLE, AuthMode.LOCAL -> false
        }
    }
}

/** K42: whether the phone has a network now ([any]) and one meant for the internet ([internet]). */
object Network {
    fun any(context: android.content.Context): Boolean = caps(context) != null

    fun internet(context: android.content.Context): Boolean =
        caps(context)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    private fun caps(context: android.content.Context): android.net.NetworkCapabilities? = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    }.getOrNull()
}

/** The emulator tests' stand-in for a cloud provider (debug builds only, see [HybridCloud.debugCloud]). */
internal class StandInCloud(private val make: (ModelOptions) -> ModelClient) : ModelBackend {
    override val mode: AuthMode get() = AuthMode.CLAUDE
    override val lightModel: String? get() = null
    override val promptStyle: PromptStyle get() = PromptStyle.FULL

    override fun client(options: ModelOptions, http: OkHttpClient): ModelClient = make(options)
}

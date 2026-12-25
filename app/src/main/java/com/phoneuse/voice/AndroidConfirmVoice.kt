package com.phoneuse.voice

import android.Manifest
import android.content.Context
import android.app.LocaleManager
import android.content.pm.PackageManager
import android.os.Build
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.app.AppVoice
import com.phoneuse.app.ReadAloud
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * [ConfirmVoice] on the phone: speech through [ReadAloud] and listening through [VoiceRecognizer], each the
 * on-phone sherpa-onnx engine when its model is installed ([VoiceEngines]), else the system one. Speaks and
 * listens in the language chosen in the app (Settings "App language") when there is one, else in the system
 * language, when it is one of [SpeechLang] and the engine has it, else in English. While Settings "Only local voice"
 * is on only the local engines count: without them [language] is null and the card waits for a tap (GOLOS K13).
 */
class AndroidConfirmVoice(
    context: Context,
    device: (() -> Locale)? = null,
) : ConfirmVoice {
    private val context = context.applicationContext
    private val device: () -> Locale = device ?: { spokenLocale(chosenLanguage(this.context), Locale.getDefault()) }

    override suspend fun language(): SpeechLang? {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
        if (CallNow.on(context)) return null // K101: the card alone decides during a call
        val engines = VoiceEngines.of(context)
        val system by lazy { VoiceRecognizer.detectEngine(context) != VoiceEngine.Dialog }
        return withContext(Dispatchers.Main) {
            confirmLanguage(
                wanted = SpeechLang.of(device()),
                canHear = { canHear(engines, it.tag(device())) { system } },
                canSpeak = { ReadAloud.canSpeak(context, it.locale(device())) },
            )
        }
    }

    override suspend fun say(text: String, lang: SpeechLang): Boolean = ConfirmVoiceBusy.during {
        withContext(Dispatchers.Main) { ReadAloud.speakAndWait(context, text, lang.locale(device())) }
    }

    override suspend fun listen(lang: SpeechLang): String? = ConfirmVoiceBusy.during { listenNow(lang) }

    private suspend fun listenNow(lang: SpeechLang): String? = withContext(Dispatchers.Main) {
        val heard = CompletableDeferred<String?>()
        val recognizer = VoiceRecognizer(
            context,
            onText = { heard.complete(it) },
            onPartial = {},
            // K89 (S6): cut short after some words: never a consent, only a refusal already heard.
            onInterrupted = { heard.complete(ConfirmAnswerParser.fromInterrupted(it)) },
            onAudioActivity = {},
            onUnfinished = { heard.complete(ConfirmAnswerParser.fromInterrupted(it)) },
        )
        val failed = launch {
            val error = recognizer.state.first { it.phase == VoicePhase.ERROR }.error
            try {
                heard.complete(heardAfter(error))
            } catch (e: VoiceUnavailableException) {
                heard.completeExceptionally(e)
            }
        }
        // K105: a call that begins while it listens: a «да» to the other person is no consent, the card decides.
        val call = launch {
            CallNow.begins(context)
            heard.completeExceptionally(VoiceUnavailableException(VoiceError.BUSY))
        }
        try {
            AppVoice.awaitReader(context) // K95: TalkBack may still be reading the card
            if (CallNow.on(context)) throw VoiceUnavailableException(VoiceError.BUSY) // K101: it began meanwhile
            recognizer.start(lang.tag(device()))
            withTimeoutOrNull(LISTEN_MS) { heard.await() }
        } finally {
            failed.cancel()
            call.cancel()
            recognizer.destroy()
        }
    }

    override fun announce(text: String, lang: SpeechLang) {
        ReadAloud.speak(context, text, lang.tag(device()))
    }

    companion object {
        /** The recognizer ends on silence itself; this only guards against one that never answers. */
        const val LISTEN_MS = 15_000L

        /**
         * Whether [languageTag] can be heard: a local model for it, or the system recognizer ([systemRecognizer])
         * unless Settings "Only local voice" is on; then the system one is not even looked for.
         */
        fun canHear(engines: VoiceEngines, languageTag: String, systemRecognizer: () -> Boolean): Boolean =
            engines.canListenLocally(languageTag) || (engines.systemListeningAllowed() && systemRecognizer())

        /**
         * What a listen that ended in [error] heard: nothing (null, which the confirmation counts as not understood),
         * except when nothing may listen at all ([VoiceError.NEEDS_MODEL]): then [VoiceUnavailableException], so the
         * spoken path gives up and the card decides; a missing model never counts as "no".
         */
        fun heardAfter(error: VoiceError?): String? {
            if (error == VoiceError.NEEDS_MODEL) throw VoiceUnavailableException(error)
            return null
        }

        /**
         * The language to confirm in: [wanted] when it can be heard and spoken, else English when it can, else null
         * (no spoken confirmation). Hearing is the system recognizer (any language) or a local model for that
         * language ([VoiceEngines]); without local models this is the choice made before GOLOS K10.
         */
        suspend fun confirmLanguage(
            wanted: SpeechLang,
            canHear: (SpeechLang) -> Boolean,
            canSpeak: suspend (SpeechLang) -> Boolean,
        ): SpeechLang? = when {
            canHear(wanted) && canSpeak(wanted) -> wanted
            wanted != SpeechLang.EN && canHear(SpeechLang.EN) && canSpeak(SpeechLang.EN) -> SpeechLang.EN
            else -> null
        }

        /**
         * The locale to speak in: the app's chosen language, keeping the device's region when the device speaks it
         * too (es-CO stays es-CO); the device's own when nothing is chosen.
         */
        fun spokenLocale(chosen: AppLanguage?, device: Locale): Locale = when {
            chosen == null -> device
            device.language == chosen.tag -> device
            else -> Locale.forLanguageTag(chosen.tag)
        }

        /** The language chosen in the app: Android 13+ keeps it as the app's own locale, Android 11–12 on [Lang]. */
        private fun chosenLanguage(context: Context): AppLanguage? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val locales = runCatching { context.getSystemService(LocaleManager::class.java)?.applicationLocales }.getOrNull()
                if (locales == null || locales.isEmpty) null else Lang.detect(locales.get(0))
            } else {
                Lang.chosen
            }
    }
}

/** Listening cannot be used at all ([error]); [VoiceConfirmGate] then leaves the decision to the card. */
class VoiceUnavailableException(val error: VoiceError) : Exception("voice input unavailable: $error")

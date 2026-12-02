package com.phoneuse.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.phoneuse.app.ReadAloud
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * [ConfirmVoice] on the phone: the system text-to-speech through [ReadAloud] and Android's SpeechRecognizer
 * through [VoiceRecognizer]. Speaks and listens in the system language when it is one of [SpeechLang] and the
 * engine has it, else in English.
 */
class AndroidConfirmVoice(
    context: Context,
    private val device: () -> Locale = { Locale.getDefault() },
) : ConfirmVoice {
    private val context = context.applicationContext

    override suspend fun language(): SpeechLang? {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
        if (VoiceRecognizer.detectEngine(context) == VoiceEngine.Dialog) return null
        val wanted = SpeechLang.of(device())
        return withContext(Dispatchers.Main) {
            when {
                ReadAloud.canSpeak(context, wanted.locale(device())) -> wanted
                wanted != SpeechLang.EN && ReadAloud.canSpeak(context, SpeechLang.EN.locale(device())) -> SpeechLang.EN
                else -> null
            }
        }
    }

    override suspend fun say(text: String, lang: SpeechLang): Boolean =
        withContext(Dispatchers.Main) { ReadAloud.speakAndWait(context, text, lang.locale(device())) }

    override suspend fun listen(lang: SpeechLang): String? = withContext(Dispatchers.Main) {
        val heard = CompletableDeferred<String?>()
        val recognizer = VoiceRecognizer(
            context,
            onText = { heard.complete(it) },
            onPartial = {},
            // An error after some words: use them; the parser only takes a plain answer.
            onInterrupted = { heard.complete(it) },
            onAudioActivity = {},
        )
        val failed = launch {
            recognizer.state.first { it.phase == VoicePhase.ERROR }
            heard.complete(null)
        }
        try {
            recognizer.start(lang.tag(device()))
            withTimeoutOrNull(LISTEN_MS) { heard.await() }
        } finally {
            failed.cancel()
            recognizer.destroy()
        }
    }

    override fun announce(text: String, lang: SpeechLang) {
        ReadAloud.speak(context, text, lang.tag(device()))
    }

    companion object {
        /** The recognizer ends on silence itself; this only guards against one that never answers. */
        const val LISTEN_MS = 15_000L
    }
}

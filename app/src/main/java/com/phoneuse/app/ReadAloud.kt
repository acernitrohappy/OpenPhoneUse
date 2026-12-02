package com.phoneuse.app

import android.content.Context
import com.phoneuse.voice.SherpaTextToSpeech
import com.phoneuse.voice.SystemTextToSpeech
import com.phoneuse.voice.TextToSpeechEngine
import com.phoneuse.voice.TtsModel
import com.phoneuse.voice.VoiceEngines
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * "소리 내어 읽기": replies read aloud, one at a time (a new one replaces the last). [VoiceEngines] picks the voice
 * for each language: the downloaded on-phone voice ([SherpaTextToSpeech]) when it speaks that language, else the
 * system text-to-speech ([SystemTextToSpeech]). Engines start on first use.
 */
object ReadAloud {
    private val _speaking = MutableStateFlow(false)

    /** True while a reply is being read; the chat's menu offers "읽기 멈추기" then. */
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private var system: SystemTextToSpeech? = null

    /** The local voice and the choice it was made for. */
    private var local: Pair<VoiceEngines.Choice, TextToSpeechEngine>? = null

    /** Reads [text] (Markdown marks dropped) in [language] (a BCP-47 tag; null = the device language). */
    fun speak(context: Context, text: String, language: String? = null) {
        val plain = plain(text)
        if (plain.isBlank()) return
        val locale = language?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()
        engineFor(context, locale).speak(plain, locale)
    }

    @Synchronized
    fun stop() {
        system?.stop()
        local?.second?.stop()
        _speaking.value = false
    }

    /** Whether [locale] can be spoken (starting the engine if needed). */
    suspend fun canSpeak(context: Context, locale: Locale): Boolean = engineFor(context, locale, silenceOthers = false).canSpeak(locale)

    /**
     * Speaks [text] in [locale] and returns once it has been said: true, or false when it could not be (no engine,
     * an error, or another reading replaced it). Cancelling the caller silences it. Used by the spoken confirmation,
     * which listens only after the question has been read, so the microphone does not hear the speaker.
     */
    suspend fun speakAndWait(context: Context, text: String, locale: Locale): Boolean {
        val plain = plain(text)
        if (plain.isBlank()) return false
        return engineFor(context, locale).speakAndWait(plain, locale)
    }

    /** The voice for [locale]; the other one is silenced first so two readings never overlap. */
    @Synchronized
    private fun engineFor(context: Context, locale: Locale, silenceOthers: Boolean = true): TextToSpeechEngine {
        val engines = VoiceEngines.of(context)
        val choice = engines.forSpeaking(locale.toLanguageTag())
        val engine = when (choice) {
            VoiceEngines.Choice.System -> systemVoice(context)
            is VoiceEngines.Choice.Local -> local?.takeIf { it.first == choice }?.second ?: engines.create<TextToSpeechEngine>(
                choice,
                local = { model ->
                    SherpaTextToSpeech(model as TtsModel, _speaking, fallback = { systemVoice(context) }, onBroken = engines::markBroken)
                },
                system = { systemVoice(context) },
            ).also { made ->
                local?.second?.stop()
                local = choice to made
            }
        }
        if (silenceOthers) {
            if (engine !== system) system?.stop()
            local?.second?.takeIf { it !== engine }?.stop()
        }
        return engine
    }

    @Synchronized
    private fun systemVoice(context: Context): SystemTextToSpeech =
        system ?: SystemTextToSpeech(context.applicationContext, _speaking).also { system = it }

    /** The reply as it should sound: no Markdown marks, links read by their text. */
    fun plain(markdown: String): String =
        markdown
            .replace(Regex("""```[\s\S]*?```"""), " ")
            .replace(Regex("""!?\[([^\]]*)]\((?:[^()]|\([^()]*\))*\)"""), "$1")
            .replace(Regex("""(?m)^\s{0,3}(#{1,6}\s+|>\s?|[-*+]\s+|\d+\.\s+)"""), "")
            .replace(Regex("""[*_`~|]"""), "")
            .replace(Regex("""[ \t]+"""), " ")
            .trim()
}

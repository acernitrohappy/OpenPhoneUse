package com.phoneuse.app

import android.content.Context
import com.phoneuse.voice.LocalVoiceModel
import com.phoneuse.voice.SherpaTextToSpeech
import com.phoneuse.voice.SystemTextToSpeech
import com.phoneuse.voice.TextToSpeechEngine
import com.phoneuse.voice.TtsModel
import com.phoneuse.voice.VoiceCue
import com.phoneuse.voice.VoiceCues
import com.phoneuse.voice.VoiceEngines
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * "소리 내어 읽기": replies read aloud, one at a time (a new one replaces the last). [VoiceEngines] picks the voice
 * for each language: the downloaded on-phone voice ([SherpaTextToSpeech]) when it speaks that language, else the
 * system text-to-speech ([SystemTextToSpeech]). While Settings "Only local voice" is on and no local voice is
 * downloaded, the system one reads only with a voice that works on the device, never a network one (GOLOS K92); without
 * such a voice nothing is read and [canSpeak] is false. Engines start on first use.
 */
object ReadAloud {
    private val _speaking = MutableStateFlow(false)

    /** True while a reply is being read; the chat's menu offers "읽기 멈추기" then. */
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private var voices: ReadAloudVoices? = null

    /** Reads [text] (Markdown marks dropped) in [language] (a BCP-47 tag; null = the device language). */
    fun speak(context: Context, text: String, language: String? = null) {
        val plain = plain(text)
        if (plain.isBlank()) return
        val locale = language?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()
        com.phoneuse.speed.SpeedMarks.speakAsked() // K62: the voice reply's delay, until the engine starts speaking
        // K101: no voice may read it: a signal, not silence.
        if (!voicesOf(context).speak(VoiceEngines.of(context), plain, locale)) VoiceCues.play(VoiceCue.ERROR)
    }

    @Synchronized
    fun stop() {
        voices?.stop()
        _speaking.value = false
    }

    /** Whether [locale] can be spoken (starting the engine if needed); false without a voice that may be used. */
    suspend fun canSpeak(context: Context, locale: Locale): Boolean = voicesOf(context).canSpeak(VoiceEngines.of(context), locale)

    /**
     * Speaks [text] in [locale] and returns once it has been said: true, or false when it could not be (no engine,
     * an error, or another reading replaced it). Cancelling the caller silences it. Used by the spoken confirmation,
     * which listens only after the question has been read, so the microphone does not hear the speaker.
     */
    suspend fun speakAndWait(context: Context, text: String, locale: Locale): Boolean {
        val plain = plain(text)
        if (plain.isBlank()) return false
        return voicesOf(context).speakAndWait(VoiceEngines.of(context), plain, locale)
    }

    @Synchronized
    private fun voicesOf(context: Context): ReadAloudVoices = voices ?: run {
        val app = context.applicationContext
        // K40: while an answer is heard the audio focus lowers other sound; a press of the headset button stops it.
        com.phoneuse.voice.headset.HandsFree.install(app)
        ReadAloudVoices(
            system = { SystemTextToSpeech(app, _speaking) },
            offline = { SystemTextToSpeech(app, _speaking, offlineOnly = true) },
            local = { model, fallback, onBroken -> SherpaTextToSpeech(model, _speaking, fallback = fallback, onBroken = onBroken) },
        ).also { voices = it }
    }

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

/**
 * The voices behind [ReadAloud]: the system one and the local one, each made once by its factory and kept. Which
 * one reads is [VoiceEngines.speaking]'s choice; with none (Settings "Only local voice" on and no local voice for
 * the language) [system] is never called and [offline] reads: the system's text-to-speech held to the voices that work
 * on the device (GOLOS K92, UX-01; null: nothing reads). A local voice made then gets no system fallback.
 * Pure apart from the factories, so it is tested on the JVM with fakes.
 */
internal class ReadAloudVoices(
    private val system: () -> TextToSpeechEngine,
    private val offline: (() -> TextToSpeechEngine)? = null,
    private val local: (
        model: TtsModel,
        fallback: (() -> TextToSpeechEngine)?,
        onBroken: (LocalVoiceModel) -> Unit,
    ) -> TextToSpeechEngine,
) {
    private var systemVoice: TextToSpeechEngine? = null
    private var offlineVoice: TextToSpeechEngine? = null

    /** The local voice, the choice it was made for, and whether "Only local voice" was on then. */
    private var localVoice: Triple<VoiceEngines.Choice, Boolean, TextToSpeechEngine>? = null

    /** False when no voice may read it (K101). */
    fun speak(engines: VoiceEngines, text: String, locale: Locale): Boolean {
        val engine = engineFor(engines, locale) ?: return false
        engine.speak(text, locale)
        return true
    }

    suspend fun canSpeak(engines: VoiceEngines, locale: Locale): Boolean =
        engineFor(engines, locale, silenceOthers = false)?.canSpeak(locale) ?: false

    suspend fun speakAndWait(engines: VoiceEngines, text: String, locale: Locale): Boolean =
        engineFor(engines, locale)?.speakAndWait(text, locale) ?: false

    @Synchronized
    fun stop() {
        systemVoice?.stop()
        offlineVoice?.stop()
        localVoice?.third?.stop()
    }

    /** The voice for [locale], or null when none may be used; the other one is silenced first so two readings never overlap. */
    @Synchronized
    fun engineFor(engines: VoiceEngines, locale: Locale, silenceOthers: Boolean = true): TextToSpeechEngine? {
        val engine = when (val choice = engines.speaking(locale.toLanguageTag())) {
            // Only local voice, and none downloaded (or it does not load).
            null -> offlineEngine()
            VoiceEngines.Choice.System -> engines.create<TextToSpeechEngine>(choice, local = { error("not a local choice") }, system = ::systemEngine)
            is VoiceEngines.Choice.Local -> {
                val onlyLocal = engines.onlyLocal
                localVoice?.takeIf { it.first == choice && it.second == onlyLocal }?.third ?: engines.create<TextToSpeechEngine>(
                    choice,
                    local = { model ->
                        local(model as TtsModel, if (onlyLocal) null else ::systemEngine, engines::markBroken)
                    },
                    system = ::systemEngine,
                )?.also { made ->
                    if (made !== systemVoice) {
                        localVoice?.third?.stop()
                        localVoice = Triple(choice, onlyLocal, made)
                    }
                } ?: if (onlyLocal) offlineEngine() else null
            }
        }
        if (silenceOthers) {
            systemVoice?.takeIf { it !== engine }?.stop()
            offlineVoice?.takeIf { it !== engine }?.stop()
            localVoice?.third?.takeIf { it !== engine }?.stop()
        }
        return engine
    }

    @Synchronized
    private fun offlineEngine(): TextToSpeechEngine? = offlineVoice ?: offline?.invoke()?.also { offlineVoice = it }

    @Synchronized
    private fun systemEngine(): TextToSpeechEngine = systemVoice ?: system().also { systemVoice = it }
}

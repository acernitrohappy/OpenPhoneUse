package com.phoneuse.voice

import java.util.Locale

/** What [OfflineSystemVoice] needs to know about one voice of Android's text-to-speech (android.speech.tts.Voice). */
data class SystemVoice(
    val name: String,
    val locale: Locale,
    /** Voice.isNetworkConnectionRequired: the text would go to a server. */
    val networkRequired: Boolean,
    /** TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED: the voice's data is not on the phone. */
    val notInstalled: Boolean = false,
    val quality: Int = 0,
)

/**
 * GOLOS K92 (UX-01): until a local voice is downloaded, the app speaks with the phone's own text-to-speech, but only with
 * a voice that works on the device. The owner's rule "nothing leaves the phone" stays: a network voice, or one whose
 * data is not installed, is never picked; without another one nothing is said. Pure.
 */
object OfflineSystemVoice {
    /** The voice for [wanted]'s language: its own country first, then the better quality; null when none works offline. */
    fun pick(voices: Collection<SystemVoice>, wanted: Locale): SystemVoice? =
        voices
            .filter { !it.networkRequired && !it.notInstalled && sameLanguage(it.locale, wanted) }
            .sortedWith(
                compareByDescending<SystemVoice> { wanted.country.isNotEmpty() && it.locale.country.equals(wanted.country, ignoreCase = true) }
                    .thenByDescending { it.quality }
                    .thenBy { it.name },
            )
            .firstOrNull()

    /** Some engines name a language by three letters ("rus"), some by two ("ru"). */
    private fun sameLanguage(a: Locale, b: Locale): Boolean = code(a) == code(b)

    private fun code(l: Locale): String = runCatching { l.isO3Language }.getOrNull()?.takeIf { it.isNotEmpty() } ?: l.language.lowercase()
}

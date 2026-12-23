package com.phoneuse.voice

/**
 * GOLOS K73: Settings → Voice → "Pause at the end of a phrase". How long a silence after speech ends the phrase:
 * a short pause between «WhatsApp» and «Business» or «ответь» and «на сообщение» must not end it. [NORMAL] is the
 * default.
 */
enum class EndPause(val silenceMs: Long) {
    SHORT(1_000L),
    NORMAL(1_800L),
    LONG(2_800L),
}

/** How one listening session runs (GOLOS K73). */
data class ListenOptions(
    val endPause: EndPause = EndPause.NORMAL,
    /** Push to talk: it listens while the mic is held, and a pause never ends the phrase; letting go does. */
    val hold: Boolean = false,
    /** Words the recognizer should expect (app names, frequent commands); only Android 13+ recognizers take them. */
    val biasing: List<String> = emptyList(),
    /** GOLOS K91 (V7): how long the on-phone recognizer waits for the first word; the mic gives [ListenTuning.WAIT_FOR_SPEECH_MS]. */
    val noSpeechMs: Long = ListenTuning.NO_SPEECH_MS,
)

/**
 * The pure part of K73's listening rules: the system recognizer's intent extras and when the on-phone recognizer
 * ([SherpaSpeechToText]) ends a phrase. No Android, tested on the JVM.
 */
object ListenTuning {
    /** RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS (the platform's own value). */
    const val EXTRA_COMPLETE_SILENCE = "android.speech.extras.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS"

    /** RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS. */
    const val EXTRA_POSSIBLY_COMPLETE_SILENCE = "android.speech.extras.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS"

    /** RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS. */
    const val EXTRA_MINIMUM_LENGTH = "android.speech.extras.SPEECH_INPUT_MINIMUM_LENGTH_MILLIS"

    /** RecognizerIntent.EXTRA_BIASING_STRINGS (Android 13, API 33). */
    const val EXTRA_BIASING_STRINGS = "android.speech.extra.BIASING_STRINGS"

    const val BIASING_MIN_SDK = 33

    /** A phrase is never ended before this much listening (the recognizer's minimum length). */
    const val MIN_LENGTH_MS = 1_500L

    /** While the mic is held: only letting go ends the phrase (the engines still need some number). */
    const val HOLD_SILENCE_MS = 10_000L

    /** The on-phone recognizer ends a session in which nothing was said after this long (its own rule: 2.4 s). */
    const val NO_SPEECH_MS = 5_000L

    /** GOLOS K91 (V7): the same for a person at the mic, who may think before speaking or start late after the signal. */
    const val WAIT_FOR_SPEECH_MS = 9_000L

    /**
     * GOLOS K91 (V6): the text follows the sound this much later: a word that has just appeared was still being said
     * this long ago, even when it was too quiet for [SoundMeter].
     */
    const val TEXT_LAG_MS = 500L

    /** GOLOS K91 (V6): how much longer than the pause a loud room (a TV) may keep a phrase whose text stands still. */
    private const val LOUD_GRACE_MS = 1_500L
    private const val LOUD_GRACE_LONG_MS = 3_000L

    /** At most this many biasing strings: the recognizer weighs fewer of them better. */
    const val MAX_BIASING = 40

    /** Frequent commands and app names spoken in Russian sessions (the card's examples first). */
    val COMMON_RU = listOf(
        "WhatsApp", "WhatsApp Business", "ответь на сообщение", "Инстаграм", "Instagram", "Телеграм", "Telegram",
        "открой", "напиши", "позвони", "отправь сообщение", "прочитай сообщения", "вотсап бизнес",
    )

    /** The same for other languages. */
    val COMMON_OTHER = listOf("WhatsApp", "WhatsApp Business", "Instagram", "Telegram", "reply to the message")

    /** The silence that ends a phrase in a session run with [options]. */
    fun silenceMs(options: ListenOptions): Long = if (options.hold) HOLD_SILENCE_MS else options.endPause.silenceMs

    /**
     * The extras the system recognizer's intent gets (key → Long or ArrayList<String>). Not every engine honours the
     * silence extras (Google's recognizers often ignore them); [VoiceRecognizer] keeps what was heard either way.
     */
    fun systemExtras(options: ListenOptions, sdk: Int): Map<String, Any> {
        val silence = silenceMs(options)
        val out = linkedMapOf<String, Any>(
            EXTRA_COMPLETE_SILENCE to silence,
            EXTRA_POSSIBLY_COMPLETE_SILENCE to silence,
            EXTRA_MINIMUM_LENGTH to MIN_LENGTH_MS,
        )
        if (sdk >= BIASING_MIN_SDK && options.biasing.isNotEmpty()) out[EXTRA_BIASING_STRINGS] = ArrayList(options.biasing)
        return out
    }

    /**
     * The biasing strings for a session in [languageTag]: the common commands, then the launcher's app [labels];
     * no duplicates (case ignored), at most [MAX_BIASING].
     */
    fun biasing(languageTag: String, labels: List<String>): List<String> {
        val common = if (languageTag.lowercase().startsWith("ru")) COMMON_RU else COMMON_OTHER
        val seen = HashSet<String>()
        return (common + labels)
            .map { it.trim() }
            .filter { it.length in 2..40 && seen.add(it.lowercase()) }
            .take(MAX_BIASING)
    }

    /**
     * Whether the on-phone recognizer's phrase has ended: its own endpoint rule fired ([endpoint]: some trailing
     * silence) and, after words were heard, the text has not changed for the chosen pause, after at least
     * [MIN_LENGTH_MS] of listening; with nothing heard, after [ListenOptions.noSpeechMs]. Never while the mic is held.
     *
     * GOLOS K91 (V6): with [sinceSoundMs] (how long ago the last loud sound was, [SoundMeter]) the pause is counted from
     * the end of the sound, not from the text: a long or slow word being said has no text yet. A room that stays loud
     * holds the phrase only a little longer than the pause.
     */
    fun sherpaEnded(
        endpoint: Boolean,
        sinceStartMs: Long,
        sinceTextChangeMs: Long,
        heard: Boolean,
        options: ListenOptions,
        sinceSoundMs: Long? = null,
    ): Boolean {
        if (options.hold || !endpoint) return false
        if (!heard) return sinceStartMs >= options.noSpeechMs
        if (sinceStartMs < MIN_LENGTH_MS) return false
        val pause = options.endPause.silenceMs
        if (sinceSoundMs == null) return sinceTextChangeMs >= pause
        val grace = if (options.endPause == EndPause.LONG) LOUD_GRACE_LONG_MS else LOUD_GRACE_MS
        return minOf(sinceSoundMs, sinceTextChangeMs + TEXT_LAG_MS) >= pause || sinceTextChangeMs >= pause + grace
    }

    /** sherpa-onnx's endpoint rules (seconds): trailing silence without words, after words, the longest phrase. */
    /** Rule 1 as sherpa-onnx ships it; [sherpaEnded] waits [NO_SPEECH_MS] on top. */
    const val SHERPA_RULE1_SILENCE_S = 2.4f

    /** Rule 2 at the shortest pause ([EndPause.SHORT]); the chosen pause is waited for on top ([sherpaEnded]). */
    const val SHERPA_RULE2_SILENCE_S = 1.0f

    /** Rule 3 at [SherpaAudio.MAX_SESSION_MS] (sherpa-onnx's own 20 s cut a long dictation). */
    const val SHERPA_RULE3_MAX_S = 60f

    /** The stored name of a pause; an unknown or missing one is [EndPause.NORMAL]. */
    fun parsePause(name: String?): EndPause = EndPause.entries.firstOrNull { it.name == name } ?: EndPause.NORMAL

    /** GOLOS K91 (V6): as [parsePause], but with «Without the screen» on the pause nobody has picked is [EndPause.LONG]. */
    fun pause(name: String?, eyesFree: Boolean): EndPause =
        EndPause.entries.firstOrNull { it.name == name } ?: if (eyesFree) EndPause.LONG else EndPause.NORMAL
}

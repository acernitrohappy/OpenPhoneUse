package com.phoneuse.voice

/**
 * GOLOS K77: the on-phone recognizer's way from samples to a phrase's text, one for the microphone
 * ([SherpaSpeechToText]) and for the self-check's recordings (S9, [com.phoneuse.diagnostics.VoiceLoopback]): the
 * first pass is fed chunk by chunk, the end of the phrase is decided by [ListenTuning.sherpaEnded], then the rest is
 * decoded, the second pass hears the phrase again and [SecondPass.choose] picks the text. Where the samples come from
 * ([Feed]) and what time it is ([hear]'s clock) are the caller's: the microphone and the wall clock on the phone, an
 * array and its sample count in S9 and the tests. Pure: the model is behind [Stream], tested on the JVM with fakes.
 */
object PhrasePipeline {
    /**
     * K77: after a stop (the held mic let go, «Готово») this much more of the microphone is heard before the phrase
     * ends: what is still in the microphone's buffer and the last syllable the finger was quicker than. Before K77 a
     * stop ended at once, and that audio was dropped («…поставь лайки» → «…поставь»).
     */
    const val STOP_TAIL_SAMPLES = SherpaAudio.SAMPLE_RATE * 4 / 10

    /** The streaming recognizer of one phrase (sherpa-onnx's OnlineRecognizer and OnlineStream on the phone). */
    interface Stream {
        /** Takes 16 kHz mono samples and decodes what it can. */
        fun accept(samples: FloatArray)

        /** The text so far, trimmed. */
        fun text(): String

        /** The model's own endpoint rule fired (some silence after the words). */
        fun endpoint(): Boolean

        /** No more audio: decodes the rest (after some silence) and gives the final text, trimmed. */
        fun finish(): String
    }

    /** One read of a [Feed]. */
    sealed interface Read {
        class Samples(val samples: FloatArray) : Read
        /** Nothing this time; read again. */
        data object Empty : Read
        /** The source has no more samples (a recording's end): the phrase ends as stopped. */
        data object End : Read
        /** The microphone failed. */
        data object Failed : Read
    }

    fun interface Feed {
        fun read(): Read
    }

    /** What the session around the pipeline says and is told. All calls on the pipeline's thread. */
    interface Session {
        /** The session was cancelled: stop quietly. */
        fun cancelled(): Boolean = false

        /** The user asked to stop: finish with what was heard (and [STOP_TAIL_SAMPLES] more). */
        fun stopAsked(): Boolean = false

        fun onBeginningOfSpeech() {}

        fun onPartial(text: String) {}

        /** GOLOS K91 (V13): the session's time is nearly over ([WARN_BEFORE_MS] left). Once. */
        fun onEndingSoon() {}
    }

    /** GOLOS K91 (V13): how long before [SherpaAudio.MAX_SESSION_MS] the speaker is warned. */
    const val WARN_BEFORE_MS = 8_000L

    enum class Outcome { ENDED, CANCELLED, FAILED }

    /**
     * How listening ended: [outcome] and why ([end]); [speechMs] how long it listened; [partial] the last text shown;
     * [fedSamples] the samples given to the first pass (the pre-roll included); [stopAtSample] where the stop was asked.
     */
    data class Heard(
        val outcome: Outcome,
        val end: VoiceTrace.End,
        val speechMs: Long,
        val partial: String,
        val fedSamples: Long,
        val stopAtSample: Long? = null,
    )

    /**
     * The finished phrase: [streamed] the first pass's final text, [text] the phrase's text (the second pass's when
     * [SecondPass.choose] took it), [taken] why (null: no second pass), [secondWords] how many words the second pass had.
     */
    data class Phrase(val streamed: String, val text: String, val taken: SecondPass.Source?, val secondWords: Int?)

    /** Milliseconds of [samples] at 16 kHz: the clock of a recording (S9, tests). */
    fun sampleMs(samples: Long): Long = samples * 1000 / SherpaAudio.SAMPLE_RATE

    /**
     * Feeds [early] (the pre-roll) and then [feed] to [stream] until the phrase ends: [ListenTuning.sherpaEnded] (the
     * model's endpoint and the chosen pause), a stop (then [stopTail] samples more), a cancel, the feed's end or
     * [SherpaAudio.MAX_SESSION_MS]. [clock] gives «now» in ms from the samples fed so far (the microphone ignores them
     * and reads the wall clock). [audio], when given, keeps the phrase's samples for the second pass.
     */
    fun hear(
        stream: Stream,
        feed: Feed,
        options: ListenOptions,
        session: Session,
        clock: (fedSamples: Long) -> Long,
        audio: PhraseAudio? = null,
        early: FloatArray = FloatArray(0),
        stopTail: Int = STOP_TAIL_SAMPLES,
    ): Heard {
        var fed = 0L
        val started = clock(0)
        var shown = ""
        var changed = started
        var speech = false
        var stopAt: Long? = null
        var speechMs = 0L
        val sound = SoundMeter()
        var loudAt: Long? = null
        var warned = false
        var pending: FloatArray? = early.takeIf { it.isNotEmpty() }
        fun heard(outcome: Outcome, end: VoiceTrace.End) = Heard(outcome, end, speechMs, shown, fed, stopAt)
        while (true) {
            if (session.cancelled()) return heard(Outcome.CANCELLED, VoiceTrace.End.STOPPED)
            if (stopAt == null && session.stopAsked()) stopAt = fed
            val stoppedAt = stopAt
            val stopEnd = if (options.hold) VoiceTrace.End.RELEASED else VoiceTrace.End.STOPPED
            if (stoppedAt != null && fed - stoppedAt >= stopTail) return heard(Outcome.ENDED, stopEnd)
            val samples = pending ?: when (val r = feed.read()) {
                is Read.Samples -> r.samples.takeIf { it.isNotEmpty() }
                Read.Empty -> null
                Read.End -> return heard(Outcome.ENDED, if (stoppedAt != null) stopEnd else VoiceTrace.End.STOPPED)
                Read.Failed -> return heard(Outcome.FAILED, VoiceTrace.End.STOPPED)
            } ?: continue
            pending = null
            stream.accept(samples)
            audio?.append(samples)
            fed += samples.size
            val text = stream.text()
            val now = clock(fed)
            if (text != shown && text.isNotEmpty()) {
                shown = text
                changed = now
                if (!speech) {
                    speech = true
                    session.onBeginningOfSpeech()
                }
                session.onPartial(text)
            }
            speechMs = now - started
            if (sound.loud(samples)) loudAt = now
            if (!warned && speechMs >= SherpaAudio.MAX_SESSION_MS - WARN_BEFORE_MS) {
                warned = true
                session.onEndingSoon()
            }
            // After a stop only the tail is heard: a pause does not end it sooner.
            if (stoppedAt == null && ListenTuning.sherpaEnded(stream.endpoint(), now - started, now - changed, speech, options, loudAt?.let { now - it })) {
                return heard(Outcome.ENDED, VoiceTrace.End.PAUSE)
            }
            if (now - started > SherpaAudio.MAX_SESSION_MS) return heard(Outcome.ENDED, VoiceTrace.End.TOO_LONG)
        }
    }

    /**
     * The phrase's text once listening [heard] it: the rest is decoded ([Stream.finish]); when [pass] is given and the
     * first pass heard words, the second pass hears [audio] again and [SecondPass.choose] picks ([SecondPass.refine]).
     * Nothing streamed: nothing was said, and the second pass is not asked to find words in the noise.
     */
    fun finish(stream: Stream, pass: SecondPass?, audio: PhraseAudio?, cancelled: () -> Boolean = { false }): Phrase {
        val streamed = stream.finish()
        if (pass == null || audio == null || streamed.isEmpty() || cancelled()) return Phrase(streamed, streamed, null, null)
        val refined = pass.refine(audio, streamed)
        return Phrase(streamed, refined.text, refined.source, VoiceTrace.words(refined.text))
    }

    /**
     * The text the user gets, as the screen joins it ([finalText]: [PhraseJoin.best] of the final and the last
     * partial shown); null when there is none.
     */
    fun joined(phrase: Phrase, heard: Heard): String? =
        phrase.text.takeIf { it.isNotBlank() }?.let { PhraseJoin.best(it, heard.partial) } ?: heard.partial.takeIf { it.isNotBlank() }

    /** A recording as a [Feed]: [CHUNK][SherpaAudio.CHUNK]-sized reads, then [Read.End]. */
    class ArrayFeed(private val samples: FloatArray, private val chunk: Int = SherpaAudio.CHUNK) : Feed {
        private var at = 0

        /** Samples read so far. */
        val position: Int get() = at

        override fun read(): Read {
            if (at >= samples.size) return Read.End
            val end = minOf(samples.size, at + chunk)
            val out = samples.copyOfRange(at, end)
            at = end
            return Read.Samples(out)
        }
    }
}

/**
 * GOLOS K91 (V6): whether a chunk of the microphone's audio is louder than the room: well above the quietest sound heard
 * so far (which rises slowly, so a steady noise becomes the room) and not far below the loudest. One per phrase.
 */
class SoundMeter {
    private var room = Double.NaN
    private var peak = SILENT_DB

    fun loud(samples: FloatArray): Boolean {
        if (samples.isEmpty()) return false
        val db = SherpaAudio.dbfs(samples)
        val seconds = samples.size.toDouble() / SherpaAudio.SAMPLE_RATE
        room = if (room.isNaN()) minOf(db, FIRST_ROOM_DB) else minOf(db, room + ROOM_RISE_DB_PER_S * seconds)
        peak = maxOf(peak, db)
        return db >= SILENT_DB && db - room >= maxOf(MIN_ABOVE_DB, (peak - room) * SHARE_OF_PEAK)
    }

    private companion object {
        /** Quieter than this is never speech. */
        const val SILENT_DB = -55.0

        /** The room is never taken for louder than this from the first chunk: the speaker may already be talking. */
        const val FIRST_ROOM_DB = -45.0
        const val ROOM_RISE_DB_PER_S = 3.0
        const val MIN_ABOVE_DB = 8.0
        const val SHARE_OF_PEAK = 0.5
    }
}

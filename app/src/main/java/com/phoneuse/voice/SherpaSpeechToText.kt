package com.phoneuse.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineStream

/**
 * [SpeechToText] on the phone: the microphone is read into memory and fed to a sherpa-onnx streaming model
 * ([SttModel]); nothing leaves the phone and no audio is written anywhere. The model speaks one language, so
 * [VoiceEngines] gives this engine only that language. It ends by itself after a pause (the model's endpoint
 * rules). When the model does not load, [onBroken] is told and this and later sessions use [fallback]; without one
 * (Settings "Only local voice", GOLOS K13) the session ends with [VoiceError.NEEDS_MODEL] and nothing else listens.
 * Called on the main thread; the microphone and the model run on a worker thread, events come back on main
 * ([onMain]). [load] and [onMain] are replaced in JVM tests.
 *
 * GOLOS K41, two passes: when [secondPass] gives one for the session's language (GigaAM downloaded and Settings →
 * Voice → Recognition allows it), the phrase's audio is also kept in memory ([PhraseAudio]) and, once the phrase has
 * ended, heard again by it ([SecondPass]); its text is the result, or this model's own when the second pass is not
 * there in time. The partial text on screen is always this model's, so the answer to speaking stays instant.
 */
class SherpaSpeechToText internal constructor(
    private val micAllowed: () -> Boolean,
    private val model: SttModel,
    private val fallback: (() -> SpeechToText)?,
    private val onBroken: (LocalVoiceModel) -> Unit,
    private val load: (SttModel) -> OnlineRecognizer,
    private val onMain: (() -> Unit) -> Unit,
    /** The second pass for a session's language, or null (GOLOS K41). */
    private val secondPass: (String) -> SecondPass? = { null },
) : SpeechToText {
    constructor(
        context: Context,
        model: SttModel,
        fallback: (() -> SpeechToText)?,
        onBroken: (LocalVoiceModel) -> Unit,
        secondPass: (String) -> SecondPass? = { null },
    ) : this(
        micAllowed = { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
        model = model,
        fallback = fallback,
        onBroken = onBroken,
        load = SherpaModels::recognizer,
        onMain = onMainThread(),
        secondPass = secondPass,
    )

    /** Bumped by every start, cancel and release, so a worker from an older session stops and stays quiet. */
    @Volatile
    private var session = 0

    /** The session whose listener asked to stop: finish with what was heard. */
    @Volatile
    private var stopping = -1

    /** Used instead once the model failed to load. */
    private var delegate: SpeechToText? = null

    override fun start(languageTag: String, listener: SpeechToText.Listener): Boolean {
        delegate?.let { return it.start(languageTag, listener) }
        val id = ++session
        if (!micAllowed()) {
            onMain { if (id == session) listener.onError(VoiceError.PERMISSION) }
            return true
        }
        Thread({ listen(id, languageTag, listener) }, "sherpa-stt").apply { isDaemon = true }.start()
        return true
    }

    override fun stop() {
        delegate?.let { return it.stop() }
        stopping = session
    }

    override fun cancel() {
        delegate?.let { return it.cancel() }
        session++
    }

    override fun release() {
        session++
        delegate?.release()
        delegate = null
    }

    private fun post(id: Int, block: () -> Unit) {
        onMain { if (id == session) block() }
    }

    private fun listen(id: Int, languageTag: String, listener: SpeechToText.Listener) {
        val recognizer = try {
            load(model)
        } catch (t: Throwable) {
            warn("local speech model did not load", t)
            onMain { useFallback(id, languageTag, listener) }
            return
        }
        // GOLOS K41: the second pass starts loading now, so it is ready when the phrase ends.
        val pass = runCatching { secondPass(languageTag) }.getOrNull()?.also { it.prepare() }
        val audio = pass?.let { PhraseAudio() }
        val record = openMicrophone() ?: run {
            post(id) { listener.onError(VoiceError.AUDIO) }
            return
        }
        val stream = recognizer.createStream()
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                post(id) { listener.onError(VoiceError.AUDIO) }
                return
            }
            post(id) { listener.onReady() }
            val outcome = hear(id, recognizer, stream, record, listener, audio)
            record.stop()
            if (outcome == Outcome.CANCELLED || id != session) return
            if (outcome == Outcome.FAILED) {
                post(id) { listener.onError(VoiceError.AUDIO) }
                return
            }
            post(id) { listener.onEndOfSpeech() }
            // Decode what is still buffered, then say the result.
            stream.acceptWaveform(FloatArray(SherpaAudio.TAIL_PADDING), SherpaAudio.SAMPLE_RATE)
            stream.inputFinished()
            while (recognizer.isReady(stream)) recognizer.decode(stream)
            val streamed = recognizer.getResult(stream).text.trim()
            // Nothing streamed: nothing was said, and the second pass is not asked to find words in the noise.
            val text = if (pass != null && audio != null && streamed.isNotEmpty() && id == session) {
                val t0 = SystemClock.elapsedRealtime()
                val refined = pass.refine(audio, streamed)
                // For the check on the phone (K41): which text was taken and how long the user waited; never the words.
                runCatching { Log.i(TAG, "second pass: ${refined.source} after ${SystemClock.elapsedRealtime() - t0} ms, ${audio.sampleCount / 16} ms of speech") }
                refined.text
            } else {
                streamed
            }
            post(id) { listener.onResults(listOfNotNull(text.takeIf { it.isNotEmpty() })) }
        } catch (t: Throwable) {
            warn("local speech recognition failed", t)
            post(id) { listener.onError(VoiceError.UNAVAILABLE) }
        } finally {
            runCatching { record.release() }
            stream.release()
        }
    }

    private enum class Outcome { ENDED, CANCELLED, FAILED }

    /** Feeds the microphone to the model until a pause, a stop or a cancel. */
    private fun hear(
        id: Int,
        recognizer: OnlineRecognizer,
        stream: OnlineStream,
        record: AudioRecord,
        listener: SpeechToText.Listener,
        audio: PhraseAudio?,
    ): Outcome {
        val pcm = ShortArray(SherpaAudio.CHUNK)
        val started = SystemClock.elapsedRealtime()
        var shown = ""
        var speech = false
        while (true) {
            if (id != session) return Outcome.CANCELLED
            if (stopping == id) return Outcome.ENDED
            val n = record.read(pcm, 0, pcm.size)
            if (n < 0) return Outcome.FAILED
            if (n == 0) continue
            val samples = SherpaAudio.toFloat(pcm, n)
            val level = SherpaAudio.levelDb(samples)
            post(id) { listener.onLevel(level) }
            stream.acceptWaveform(samples, SherpaAudio.SAMPLE_RATE)
            audio?.append(samples)
            while (recognizer.isReady(stream)) recognizer.decode(stream)
            val text = recognizer.getResult(stream).text.trim()
            if (text != shown && text.isNotEmpty()) {
                shown = text
                if (!speech) {
                    speech = true
                    post(id) { listener.onBeginningOfSpeech() }
                }
                post(id) { listener.onPartial(text) }
            }
            if (recognizer.isEndpoint(stream)) return Outcome.ENDED
            if (SystemClock.elapsedRealtime() - started > SherpaAudio.MAX_SESSION_MS) return Outcome.ENDED
        }
    }

    @SuppressLint("MissingPermission") // Checked in start().
    private fun openMicrophone(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(SherpaAudio.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SherpaAudio.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(min, SherpaAudio.CHUNK * 2 * 4),
            )
        } catch (e: RuntimeException) {
            warn("microphone could not be opened", e)
            return null
        }
        if (record.state == AudioRecord.STATE_INITIALIZED) {
            // K40: the headset (or, Settings "Microphone: phone", the phone's own) microphone, when one was chosen.
            com.phoneuse.voice.headset.MicRouting.preferredInput?.let { runCatching { record.setPreferredDevice(it) } }
            return record
        }
        record.release()
        return null
    }

    private fun useFallback(id: Int, languageTag: String, listener: SpeechToText.Listener) {
        onBroken(model)
        val other = delegate ?: fallback?.invoke()?.also { delegate = it }
        if (id != session) return
        when {
            // "Only local voice": no system recognizer, the user is told to (re)install a model.
            other == null -> listener.onError(VoiceError.NEEDS_MODEL)
            !other.start(languageTag, listener) -> listener.onError(VoiceError.UNAVAILABLE)
        }
    }

    /** android.util.Log is a stub that throws in JVM tests; a log line must never end a session. */
    private fun warn(message: String, t: Throwable) {
        runCatching { Log.w(TAG, message, t) }
    }

    private companion object {
        const val TAG = "SherpaSpeechToText"

        fun onMainThread(): (() -> Unit) -> Unit {
            val main = Handler(Looper.getMainLooper())
            return { block -> main.post { block() } }
        }
    }
}

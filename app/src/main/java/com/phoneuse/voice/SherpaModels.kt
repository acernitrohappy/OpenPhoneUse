package com.phoneuse.voice

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineToneCtcModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * Loads the sherpa-onnx engines from a model folder ([LocalVoiceModels]) and keeps the last one of each kind, since
 * loading takes a while and the models are large. Loading reads only the model's own files; nothing is fetched.
 * Throws (an Exception, or UnsatisfiedLinkError without the native library) when the model does not load.
 * Call off the main thread.
 */
object SherpaModels {
    private const val THREADS = 2

    private var recognizer: Pair<String, OnlineRecognizer>? = null
    private var refiner: Pair<String, OfflineRecognizer>? = null
    private var tts: Pair<String, OfflineTts>? = null

    @Synchronized
    fun recognizer(model: SttModel): OnlineRecognizer {
        val key = key(model)
        recognizer?.let { (k, r) -> if (k == key) return r }
        // The one replaced is freed by its finalizer once no session uses it.
        recognizer = null
        return OnlineRecognizer(null, recognizerConfig(model)).also { recognizer = key to it }
    }

    /** The second-pass recognizer of whole phrases (GigaAM, GOLOS K41); kept like the streaming one. */
    @Synchronized
    fun refiner(model: RefinerModel): OfflineRecognizer {
        val key = key(model)
        refiner?.let { (k, r) -> if (k == key) return r }
        refiner = null
        return OfflineRecognizer(null, refinerConfig(model)).also { refiner = key to it }
    }

    @Synchronized
    /**
     * GOLOS K78: one generate() at a time on the shared voice ([tts]): the replies, the voice check and S9 run on their
     * own threads, and sherpa-onnx's OfflineTts is not made to be used by two at once.
     */
    val TTS_LOCK = Any()

    @Synchronized
    fun tts(model: TtsModel): OfflineTts {
        val key = key(model)
        tts?.let { (k, t) -> if (k == key) return t }
        tts = null
        return OfflineTts(null, ttsConfig(model)).also { tts = key to it }
    }

    private fun key(model: LocalVoiceModel) = "${model.dir.absolutePath}#${model.fingerprint}"

    /**
     * GOLOS K73: rule 2 (silence after words) at the shortest pause and rule 3 at the session's own cap; the pause
     * the user chose is waited for on top of rule 2 ([ListenTuning.sherpaEnded]), so no reload is needed to change it.
     */
    private fun endpoint() = EndpointConfig(
        EndpointRule(false, ListenTuning.SHERPA_RULE1_SILENCE_S, 0f),
        EndpointRule(true, ListenTuning.SHERPA_RULE2_SILENCE_S, 0f),
        EndpointRule(false, 0f, ListenTuning.SHERPA_RULE3_MAX_S),
    )

    private fun recognizerConfig(model: SttModel): OnlineRecognizerConfig = when (val kind = model.kind) {
        is SttModel.Kind.Transducer -> OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = kind.encoder.absolutePath,
                    decoder = kind.decoder.absolutePath,
                    joiner = kind.joiner.absolutePath,
                ),
                tokens = model.tokens.absolutePath,
                numThreads = THREADS,
                provider = "cpu",
                // Empty: read from the model's metadata (zipformer2 for the Vosk models).
                modelType = "",
            ),
            endpointConfig = endpoint(),
            enableEndpoint = true,
            decodingMethod = "greedy_search",
        )
        // T-one was trained on 8 kHz telephone audio; the recognizer resamples the 16 kHz microphone input.
        is SttModel.Kind.ToneCtc -> OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 8_000, featureDim = 80),
            modelConfig = OnlineModelConfig(
                toneCtc = OnlineToneCtcModelConfig(model = kind.model.absolutePath),
                tokens = model.tokens.absolutePath,
                numThreads = THREADS,
                provider = "cpu",
            ),
            endpointConfig = endpoint(),
            enableEndpoint = true,
            decodingMethod = "greedy_search",
        )
    }

    // GigaAM v3 RNN-T as sherpa-onnx ships it: a NeMo transducer on 16 kHz audio (the bench, bench/voice, uses the same).
    private fun refinerConfig(model: RefinerModel) = OfflineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
        modelConfig = OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(
                encoder = model.encoder.absolutePath,
                decoder = model.decoder.absolutePath,
                joiner = model.joiner.absolutePath,
            ),
            tokens = model.tokens.absolutePath,
            numThreads = THREADS,
            provider = "cpu",
            modelType = "nemo_transducer",
        ),
        decodingMethod = "greedy_search",
    )

    private fun ttsConfig(model: TtsModel) = OfflineTtsConfig(
        model = OfflineTtsModelConfig(
            supertonic = OfflineTtsSupertonicModelConfig(
                durationPredictor = model.durationPredictor.absolutePath,
                textEncoder = model.textEncoder.absolutePath,
                vectorEstimator = model.vectorEstimator.absolutePath,
                vocoder = model.vocoder.absolutePath,
                ttsJson = model.ttsJson.absolutePath,
                unicodeIndexer = model.unicodeIndexer.absolutePath,
                voiceStyle = model.voiceStyle.absolutePath,
            ),
            numThreads = THREADS,
            provider = "cpu",
        ),
    )
}

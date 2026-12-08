package com.phoneuse.voice

import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineStream

/**
 * GOLOS K77: sherpa-onnx's streaming recognizer as [PhrasePipeline.Stream], the same for the microphone
 * ([SherpaSpeechToText]) and the self-check's recordings (S9). The caller releases it ([release]).
 */
class SherpaStream(private val recognizer: OnlineRecognizer) : PhrasePipeline.Stream {
    private val stream: OnlineStream = recognizer.createStream()

    override fun accept(samples: FloatArray) {
        stream.acceptWaveform(samples, SherpaAudio.SAMPLE_RATE)
        while (recognizer.isReady(stream)) recognizer.decode(stream)
    }

    override fun text(): String = recognizer.getResult(stream).text.trim()

    override fun endpoint(): Boolean = recognizer.isEndpoint(stream)

    override fun finish(): String {
        // Decode what is still buffered, then the result.
        stream.acceptWaveform(FloatArray(SherpaAudio.TAIL_PADDING), SherpaAudio.SAMPLE_RATE)
        stream.inputFinished()
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        return text()
    }

    fun release() {
        stream.release()
    }
}

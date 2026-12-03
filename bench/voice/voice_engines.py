"""Loading and running the sherpa-onnx engines listed in engines.json (GOLOS K32 voice bench).

Settings follow the app where it has the engine (voice/SherpaModels.kt): 2 threads, CPU, greedy search, 16 kHz
features (8 kHz for T-one), Supertonic with the default generation settings and voice style 0. Piper needs phonemes
from espeak-ng; the bench takes them from the piper-tts wheel's espeakbridge (GPL-3.0, used only here, never in
the app), loaded alone so that piper's own onnxruntime is not imported next to sherpa-onnx's.
"""
import importlib.machinery
import importlib.util
import os

import numpy as np
import sherpa_onnx

THREADS = 2
TAIL_PADDING_S = 0.3  # SherpaAudio.TAIL_PADDING in the app


def _p(d, e, key):
    return os.path.join(d, e["files"][key])


# ---------------------------------------------------------------- speech to text

def make_stt(e: dict, d: str):
    k = e["kind"]
    if k == "online-transducer":
        return sherpa_onnx.OnlineRecognizer.from_transducer(
            tokens=_p(d, e, "tokens"), encoder=_p(d, e, "encoder"), decoder=_p(d, e, "decoder"),
            joiner=_p(d, e, "joiner"), num_threads=THREADS, sample_rate=16000, feature_dim=80,
            decoding_method="greedy_search")
    if k == "online-tone-ctc":
        return sherpa_onnx.OnlineRecognizer.from_t_one_ctc(
            tokens=_p(d, e, "tokens"), model=_p(d, e, "model"), num_threads=THREADS, sample_rate=8000,
            feature_dim=80, decoding_method="greedy_search")
    if k == "offline-transducer":
        return sherpa_onnx.OfflineRecognizer.from_transducer(
            encoder=_p(d, e, "encoder"), decoder=_p(d, e, "decoder"), joiner=_p(d, e, "joiner"),
            tokens=_p(d, e, "tokens"), num_threads=THREADS, decoding_method="greedy_search")
    if k == "offline-nemo-transducer":
        return sherpa_onnx.OfflineRecognizer.from_transducer(
            encoder=_p(d, e, "encoder"), decoder=_p(d, e, "decoder"), joiner=_p(d, e, "joiner"),
            tokens=_p(d, e, "tokens"), num_threads=THREADS, decoding_method="greedy_search",
            model_type="nemo_transducer")
    if k == "offline-nemo-ctc":
        return sherpa_onnx.OfflineRecognizer.from_nemo_ctc(
            model=_p(d, e, "model"), tokens=_p(d, e, "tokens"), num_threads=THREADS)
    if k == "offline-whisper":
        return sherpa_onnx.OfflineRecognizer.from_whisper(
            encoder=_p(d, e, "encoder"), decoder=_p(d, e, "decoder"), tokens=_p(d, e, "tokens"),
            language="ru", task="transcribe", num_threads=THREADS)
    raise ValueError(f"unknown STT kind {k}")


def transcribe(rec, kind: str, samples: np.ndarray, sr: int) -> str:
    """Whole utterance in, text out. A streaming model gets 100 ms chunks, like the app's microphone loop."""
    if kind.startswith("online"):
        s = rec.create_stream()
        chunk = sr // 10
        for i in range(0, len(samples), chunk):
            s.accept_waveform(sr, samples[i:i + chunk])
            while rec.is_ready(s):
                rec.decode_stream(s)
        s.accept_waveform(sr, np.zeros(int(sr * TAIL_PADDING_S), dtype=np.float32))
        s.input_finished()
        while rec.is_ready(s):
            rec.decode_stream(s)
        return rec.get_result(s).strip()
    s = rec.create_stream()
    s.accept_waveform(sr, samples)
    rec.decode_stream(s)
    return s.result.text.strip()


# ---------------------------------------------------------------- text to speech

_espeak = None


def _espeak_bridge():
    """piper-tts's espeak-ng binding, without importing the piper package (and its onnxruntime)."""
    global _espeak
    if _espeak is None:
        spec = importlib.util.find_spec("piper")
        if spec is None or spec.origin is None:
            raise RuntimeError("piper-tts is not installed (pip install piper-tts) - needed for Piper phonemes")
        d = os.path.dirname(spec.origin)
        loader = importlib.machinery.ExtensionFileLoader("espeakbridge", os.path.join(d, "espeakbridge.so"))
        mod = importlib.util.module_from_spec(importlib.util.spec_from_loader("espeakbridge", loader))
        loader.exec_module(mod)
        mod.initialize(os.path.join(d, "espeak-ng-data"))
        _espeak = mod
    return _espeak


def piper_phonemes(text: str, voice: str = "ru") -> list:
    """Sentences of phoneme code points the way Piper makes them: espeak-ng IPA, punctuation kept, NFD."""
    import unicodedata
    bridge = _espeak_bridge()
    bridge.set_voice(voice)
    sentences, cur = [], []
    for phonemes, terminator, end in bridge.get_phonemes(text):
        part = phonemes + terminator + (" " if terminator in (",", ":", ";") else "")
        cur.extend(unicodedata.normalize("NFD", part))
        if end:
            sentences.append([ord(c) for c in cur])
            cur = []
    if cur:
        sentences.append([ord(c) for c in cur])
    return sentences


def make_tts(e: dict, d: str):
    k = e["kind"]
    if k == "supertonic":
        f = {key: _p(d, e, key) for key in e["files"]}
        model = sherpa_onnx.OfflineTtsModelConfig(
            supertonic=sherpa_onnx.OfflineTtsSupertonicModelConfig(**f), num_threads=THREADS, provider="cpu")
    elif k in ("piper", "mms"):
        model = sherpa_onnx.OfflineTtsModelConfig(
            vits=sherpa_onnx.OfflineTtsVitsModelConfig(model=_p(d, e, "model"), tokens=_p(d, e, "tokens")),
            num_threads=THREADS, provider="cpu")
    else:
        raise ValueError(f"unknown TTS kind {k}")
    cfg = sherpa_onnx.OfflineTtsConfig(model=model)
    if not cfg.validate():
        raise RuntimeError(f"bad TTS config for {e['id']}")
    return sherpa_onnx.OfflineTts(cfg)


def synthesize(tts, e: dict, text: str, sid: int = 0):
    """(samples float32, sample_rate) for [text] in Russian."""
    g = sherpa_onnx.GenerationConfig()
    g.sid = sid
    g.speed = 1.0
    if e["kind"] == "supertonic":
        g.extra["lang"] = "ru"
        audio = tts.generate(text, g)
    elif e["kind"] == "piper":
        g.phoneme_codepoints = piper_phonemes(text)
        audio = tts.generate("", g)
    else:  # MMS: character tokens, lower case
        audio = tts.generate(text.lower(), g)
    return np.asarray(audio.samples, dtype=np.float32), audio.sample_rate

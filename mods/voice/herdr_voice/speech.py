"""The two models, loaded once in the daemon: Whisper large-v3-turbo on MLX (Metal) and Kokoro v1.0 (ONNX, CPU).

CoreML can't run Kokoro's dynamic shapes, and the int8 Kokoro on the CPU says a sentence in ~0.5 s on an M-series Mac.
"""

from __future__ import annotations

import io
import re
import wave

import numpy as np

from herdr_voice import codeswitch, speechcheck
from herdr_voice.config import KOKORO_LANG, VOICES, Config

SAMPLE_RATE = 16_000
LANGS = ("pt", "en")


def wav_to_float(data: bytes) -> np.ndarray:
    """16 kHz mono PCM16 WAV (what the phone records) to float32 samples."""
    with wave.open(io.BytesIO(data)) as w:
        if w.getsampwidth() != 2 or w.getnchannels() != 1 or w.getframerate() != SAMPLE_RATE:
            raise ValueError("expected 16 kHz mono 16-bit WAV")
        pcm = w.readframes(w.getnframes())
    return np.frombuffer(pcm, dtype=np.int16).astype(np.float32) / 32768.0


def float_to_wav(samples: np.ndarray, rate: int) -> bytes:
    out = io.BytesIO()
    with wave.open(out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes((np.clip(samples, -1.0, 1.0) * 32767).astype(np.int16).tobytes())
    return out.getvalue()


# Names said that Whisper doesn't know: a hint, not a script (keep it short, it biases spelling).
VOCABULARY = {lang: ", ".join(speechcheck.VOCABULARY) + "." for lang in ("pt", "en")}
NO_SPEECH_MAX = 0.6
LOGPROB_MIN = -1.0
COMPRESSION_MAX = 2.4


def confident(segment: dict) -> bool:
    """Whisper's own doubt about a segment, with its usual thresholds."""
    if segment.get("no_speech_prob", 0.0) > NO_SPEECH_MAX and segment.get("avg_logprob", 0.0) < LOGPROB_MIN:
        return False
    return segment.get("avg_logprob", 0.0) >= LOGPROB_MIN - 0.5 and segment.get("compression_ratio", 0.0) <= COMPRESSION_MAX


class Stt:
    def __init__(self, config: Config) -> None:
        import mlx_whisper

        self._whisper = mlx_whisper
        self._model = config.whisper

    def transcribe(self, audio: np.ndarray, lang: str) -> tuple[str, str]:
        """Text in [lang] (pt or en): pinned, so a short clip can't flip the language. Segments Whisper
        itself doubts (likely no speech, low confidence, or looping text) are left out: that is what
        background talk and noise turn into."""
        lang = lang if lang in LANGS else "pt"
        result = self._run(audio, lang)
        return " ".join(s["text"].strip() for s in result.get("segments", []) if confident(s)).strip(), lang

    def _run(self, audio: np.ndarray, lang: str | None) -> dict:
        return self._whisper.transcribe(audio, path_or_hf_repo=self._model, language=lang,
                                        initial_prompt=VOCABULARY.get(lang or "pt"),
                                        condition_on_previous_text=False, verbose=None)


class Tts:
    def __init__(self, config: Config) -> None:
        import onnxruntime as ort
        from kokoro_onnx import Kokoro
        from phonemizer.backend import EspeakBackend

        session = ort.InferenceSession(str(config.kokoro_model), providers=["CPUExecutionProvider"])
        self._kokoro = Kokoro.from_session(session, str(config.kokoro_voices))
        self._phonemizers = {lang: EspeakBackend(KOKORO_LANG[lang], preserve_punctuation=True, with_stress=True)
                             for lang in LANGS}

    def speak(self, text: str, lang: str) -> bytes:
        lang = lang if lang in LANGS else "en"
        if lang == "pt" and codeswitch.has_english(text):
            samples, rate = self._kokoro.create(self._mixed_phonemes(text), voice=VOICES[lang],
                                                lang=KOKORO_LANG[lang], is_phonemes=True)
        else:
            samples, rate = self._kokoro.create(text, voice=VOICES[lang], lang=KOKORO_LANG[lang])
        return float_to_wav(samples, rate)

    def _mixed_phonemes(self, text: str) -> str:
        """Each run in its own language's phonemes, so English words sound English in the same voice."""
        parts = []
        for lang, chunk in codeswitch.runs(text):
            if any(c.isalnum() for c in chunk):
                parts.append(self._phonemizers[lang].phonemize([chunk])[0])
            else:
                parts.append(chunk)
        phonemes = re.sub(r"\s+", " ", " ".join(p.strip() for p in parts)).strip()
        return self._kokoro.tokenizer.known(phonemes)


class Models:
    def __init__(self, config: Config) -> None:
        self.stt = Stt(config)
        self.tts = Tts(config)

    def warm_up(self) -> None:
        """The first call of each model is slow: pay it at start, not on the first turn."""
        self.stt.transcribe(np.zeros(SAMPLE_RATE, dtype=np.float32), "pt")
        self.tts.speak("Olá.", "pt")

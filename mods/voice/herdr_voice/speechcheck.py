"""Is there speech in the clip, and is Whisper's text real? Whisper makes up words on silence and noise
("You", "Obrigado.", "Legendas pela comunidade Amara.org"), so those never reach the agent."""

from __future__ import annotations

import io
import os
import re
import wave

import numpy as np

FRAME_MS = 30
MIN_VOICED_MS = 300
MIN_LEVEL = 0.012  # RMS of a voiced frame, at least
OVER_FLOOR = 3.0  # and this many times the clip's noise floor
LOUD = 0.05  # always voiced: a clip that is speech from start to end has no quiet floor to compare with

PHANTOMS = {
    # Real short answers like "ok", "sim" or "valeu" are not here: the person may mean them.
    "you", "thank you", "thanks for watching", "thank you for watching",
    "obrigado", "obrigada", "tchau", "legendas pela comunidade amaraorg", "amaraorg",
    "subtitles by the amaraorg community", "music", "música", "silence", "silêncio",
}


def _frames_rms(wav: bytes) -> np.ndarray | None:
    try:
        with wave.open(io.BytesIO(wav)) as w:
            rate = w.getframerate()
            pcm = w.readframes(w.getnframes())
    except (wave.Error, EOFError):
        return None
    samples = np.frombuffer(pcm[: len(pcm) // 2 * 2], dtype=np.int16).astype(np.float32) / 32768.0
    size = max(1, rate * FRAME_MS // 1000)
    usable = len(samples) // size * size
    if usable == 0:
        return np.zeros(0, dtype=np.float32)
    return np.sqrt(np.mean(samples[:usable].reshape(-1, size) ** 2, axis=1))


def has_speech(wav: bytes) -> bool:
    """At least ~300 ms of frames well above the clip's own noise floor. Not a WAV: let Whisper say so."""
    rms = _frames_rms(wav)
    if rms is None:
        return True
    if rms.size == 0:
        return False
    floor = float(np.percentile(rms, 20))
    voiced = rms > max(MIN_LEVEL, min(floor * OVER_FLOOR, LOUD))
    return int(voiced.sum()) * FRAME_MS >= MIN_VOICED_MS


def stats(wav: bytes) -> dict:
    """Numbers about the clip for the turn log (never the audio): length, voiced time, levels."""
    rms = _frames_rms(wav)
    if rms is None or rms.size == 0:
        return {}
    db = lambda v: round(20 * float(np.log10(max(float(v), 1e-6))), 1)  # noqa: E731
    head = rms[: max(1, 300 // FRAME_MS)]
    floor = float(np.percentile(rms, 20))
    voiced = rms > max(MIN_LEVEL, min(floor * OVER_FLOOR, LOUD))
    return {"clip_ms": int(rms.size * FRAME_MS), "voiced_ms": int(voiced.sum()) * FRAME_MS,
            "first_voiced_ms": int(np.argmax(voiced)) * FRAME_MS if voiced.any() else -1,
            "head_db": db(head.max()), "floor_db": db(floor), "peak_db": db(rms.max())}


# Words Whisper doesn't know, as a hint (speech.py builds the prompt from this). Add your own, comma
# separated, in HERDR_VOICE_VOCABULARY ("Acme, Grafana, deploy"). The first one is the wake word.
# On noise Whisper can read the hint back ("Cláudio, Claude, herdr, ..."): a transcript made mostly of
# these words is that echo.
VOCABULARY = ["Cláudio", "Claude", "herdr", "Rebanho", "PR", "LGTM"] + [
    term.strip() for term in os.environ.get("HERDR_VOICE_VOCABULARY", "").split(",") if term.strip()]
_TERMS = {term.lower() for term in VOCABULARY}
_NAME = VOCABULARY[0].lower()


def is_vocab_echo(text: str) -> bool:
    """Whisper reading its hint back on noise: a list of hint terms ("Claude, herdr, Rebanho,").
    Judged by comma-separated items, not words, so "Cláudio, PR" or "abre o PR do herdr" stay."""
    items = [i.strip().lower() for i in re.split(r"[,.;]", text) if i.strip()]
    terms = [i for i in items if i in _TERMS and i != _NAME]
    return len(terms) >= 2 and (len(terms) + items.count(_NAME)) / len(items) >= 0.75


def strip_echo(text: str) -> str:
    """Drops a leading run of hint terms (Whisper prepending its hint to a noisy clip: "Cláudio, Claude,
    herdr, Rebanho, ..., <real talk>"). The hint starts with the name, so the name inside such a
    run is part of the echo, not a wake word. A run needs 2+ terms besides the name to count."""
    parts = re.split(r"([,.;])", text)
    terms = 0
    for i in range(0, len(parts), 2):
        item = parts[i].strip().lower()
        if item not in _TERMS:
            break
        terms += item != _NAME
    else:
        i = len(parts)
    if terms < 2:
        return text
    return "".join(parts[i:]).lstrip(" ,.;").strip()


def is_phantom(text: str) -> bool:
    words = re.sub(r"[^\w\s]", "", text.lower()).strip()
    return not words or re.sub(r"\s+", " ", words) in PHANTOMS

import io
import math
import wave

from herdr_voice import speechcheck


def _wav(samples: list[int]) -> bytes:
    out = io.BytesIO()
    with wave.open(out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(16_000)
        w.writeframes(b"".join(max(-32768, min(32767, s)).to_bytes(2, "little", signed=True) for s in samples))
    return out.getvalue()


def _tone(seconds: float, amp: int) -> list[int]:
    return [int(amp * math.sin(i / 8)) for i in range(int(16_000 * seconds))]


def test_silence_has_no_speech():
    assert not speechcheck.has_speech(_wav([0, 3, -2, 1] * 4000))


def test_steady_noise_has_no_speech():
    assert not speechcheck.has_speech(_wav(_tone(2, 250)))


def test_a_short_blip_is_not_speech():
    assert not speechcheck.has_speech(_wav([0] * 16_000 + _tone(0.1, 9000) + [0] * 16_000))


def test_speech_between_quiet_parts():
    assert speechcheck.has_speech(_wav([0] * 8000 + _tone(0.6, 6000) + [0] * 8000))


def test_speech_from_start_to_end():
    assert speechcheck.has_speech(_wav(_tone(1.5, 6000)))


def test_garbage_goes_to_whisper():
    assert speechcheck.has_speech(b"not a wav")


def test_phantoms():
    assert speechcheck.is_phantom(" You")
    assert speechcheck.is_phantom("Obrigado.")
    assert speechcheck.is_phantom("Legendas pela comunidade Amara.org")
    assert speechcheck.is_phantom("...")
    assert not speechcheck.is_phantom("Você pode rodar os testes?")


def test_stats_describe_the_clip_without_audio():
    s = speechcheck.stats(_wav([0] * 8000 + _tone(0.6, 6000) + [0] * 8000))
    assert 1500 <= s["clip_ms"] <= 1700 and 500 <= s["voiced_ms"] <= 700
    assert 450 <= s["first_voiced_ms"] <= 560
    assert s["peak_db"] > s["floor_db"]

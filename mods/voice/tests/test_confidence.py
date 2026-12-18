from herdr_voice.speech import confident


def test_clear_speech_is_kept():
    assert confident({"no_speech_prob": 0.02, "avg_logprob": -0.2, "compression_ratio": 1.3})


def test_likely_no_speech_with_low_confidence_is_dropped():
    assert not confident({"no_speech_prob": 0.8, "avg_logprob": -1.2, "compression_ratio": 1.1})


def test_very_low_confidence_is_dropped():
    assert not confident({"no_speech_prob": 0.1, "avg_logprob": -1.7, "compression_ratio": 1.2})


def test_looping_text_is_dropped():
    assert not confident({"no_speech_prob": 0.1, "avg_logprob": -0.3, "compression_ratio": 3.1})

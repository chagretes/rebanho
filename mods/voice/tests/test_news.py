import json

from herdr_voice import agent, news


def _line(entry: dict) -> bytes:
    return json.dumps(entry, ensure_ascii=False).encode() + b"\n"


def _say(text: str) -> bytes:
    return _line({"type": "assistant", "message": {"content": [{"type": "text", "text": text}], "stop_reason": "end_turn"}})


CROSS = _line({"type": "attachment", "attachment": {"type": "queued_command", "prompt": "<cross-session-message>slack</cross-session-message>"}})
VOICE = _line({"type": "user", "message": {"content": "🎙 e aí?"}})


def test_news_from_a_turn_started_by_another_session_is_found_once():
    data = CROSS + _say("Novidade: o deploy terminou.\n---\nDetalhes.")
    found, cursor, _ = news.scan(data, 100, False)
    assert found.text.startswith("Novidade: o deploy terminou.") and cursor == 100 + len(data)
    again, _, _ = news.scan(b"", cursor, False)
    assert again is None


def test_a_reply_to_his_voice_is_not_news_even_with_the_prefix():
    found, _, voice = news.scan(VOICE + _say("Novidade: respondendo tua pergunta."), 0, False)
    assert found is None and voice is True


def test_plain_replies_are_not_news():
    assert news.scan(CROSS + _say("Ok, anotado."), 0, False)[0] is None


def test_an_unfinished_line_waits_for_the_next_read():
    data = CROSS + _say("News: the build broke.")
    found, cursor, _ = news.scan(data[:-10], 0, False)
    assert found is None and cursor == len(CROSS)
    found, _, _ = news.scan(data[cursor:], cursor, False)
    assert found.text.startswith("News:")


def test_old_news_is_never_replayed():
    """A cursor of 0 used to replay every news item in the transcript, one after another."""
    old = json.dumps({"type": "assistant", "timestamp": "2026-12-17T12:00:00.000Z",
                      "message": {"content": [{"type": "text", "text": "Novidade: de manhã."}]}}).encode() + b"\n"
    found, cursor, _ = news.scan(CROSS + old, 0, False)
    assert found is None and cursor == len(CROSS + old)


def test_a_transcript_it_cant_read_keeps_the_cursor(monkeypatch):
    monkeypatch.setattr(news.time, "sleep", lambda s: None)
    monkeypatch.setattr(agent, "_hc", lambda *a, **k: {"status": {"app": "shell"}})
    assert news.watch("t3", None, 0) == (None, None)  # not 0: 0 means "from the top of the transcript"
    assert news.watch("t3", 1234, 0) == (None, 1234)

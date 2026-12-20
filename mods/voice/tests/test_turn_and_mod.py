import base64
import json
from pathlib import Path

import pytest

from herdr_voice import agent, daemon, mod, turn
from herdr_voice.config import Config
from tests.test_silence import _tone, _wav

SPEECH = _wav([0] * 4000 + _tone(0.8, 6000) + [0] * 4000)


@pytest.fixture
def config(tmp_path: Path) -> Config:
    config = Config(models=tmp_path, state=tmp_path / "state", whisper="w", kokoro_model=tmp_path / "k.onnx",
                    kokoro_voices=tmp_path / "v.bin", idle_exit_s=60, agent_wait_s=30)
    config.ensure_state()
    return config


@pytest.fixture
def heard(monkeypatch):
    """A fake daemon: what Whisper 'hears' is set by the test; TTS returns the text as bytes."""
    state = {"text": "qual o status?", "calls": []}

    def call(_config, header, payload=b"", timeout=60):
        state["calls"].append((header["op"], header.get("lang")))
        if header["op"] == "stt":
            return {"ok": True, "text": state["text"], "lang": header["lang"]}, b""
        if header["op"] == "tts":
            return {"ok": True}, b"WAV:" + header["text"].encode()
        return {"ok": True}, b""

    monkeypatch.setattr(daemon, "call", call)
    monkeypatch.setattr(daemon, "ensure_running", lambda _c: True)
    return state


def test_turn_speaks_only_the_spoken_part(config, heard, monkeypatch):
    sent = {}

    def ask(terminal, prompt, marker, wait_s):
        sent.update(terminal=terminal, prompt=prompt)
        return agent.Turn("done", "Tudo verde.\n---\nDetalhes longos aqui.\n\nPronto.")

    monkeypatch.setattr(agent, "ask", ask)
    result = turn.run(config, SPEECH, "t7", "pt")
    assert sent["terminal"] == "t7" and sent["prompt"].startswith("🎙 qual o status?")
    assert result.short == "Tudo verde."
    assert "Detalhes longos" in result.full
    assert base64.b64decode(result.audio) == b"WAV:Tudo verde."
    assert set(result.timings) == {"daemon", "stt", "agent", "tts"}


def test_language_is_pinned(config, heard, monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: agent.Turn("done", "Ok."))
    assert turn.run(config, SPEECH, "t7", "xx").lang == "pt"
    assert ("stt", "pt") in heard["calls"]
    assert turn.run(config, SPEECH, "t7", "en").lang == "en"


def test_blocked_agent_says_so(config, heard, monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: agent.Turn("blocked", "Allow rm -rf build?", "permission"))
    result = turn.run(config, SPEECH, "t7", "pt")
    assert result.status == "blocked" and result.short == turn.BLOCKED["pt"]
    assert "Allow rm -rf build?" in result.full


def test_done_without_a_reply_says_no_answer_yet(config, heard, monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: agent.Turn("done", "", source="none"))
    result = turn.run(config, SPEECH, "t7", "pt")
    assert result.short == turn.NO_REPLY["pt"]
    assert json.loads(config.turn_log.read_text())["source"] == "none"


def test_silence_never_reaches_whisper_or_the_agent(config, heard, monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: pytest.fail("the agent must not be asked"))
    result = turn.run(config, _wav([0] * 16_000), "t7", "pt")
    assert result.status == "empty" and result.short == turn.NOTHING_HEARD["pt"]
    assert ("stt", "pt") not in heard["calls"]


def test_whisper_phantom_never_reaches_the_agent(config, heard, monkeypatch):
    heard["text"] = " You"
    monkeypatch.setattr(agent, "ask", lambda *a: pytest.fail("the agent must not be asked"))
    assert turn.run(config, SPEECH, "t7", "pt").status == "empty"


def test_a_merged_turn_says_nothing(config, heard, monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: agent.Turn("merged", "", source="transcript"))
    result = turn.run(config, SPEECH, "t7", "pt")
    assert result.status == "merged" and result.short == "" and result.audio == ""
    assert not any(op == "tts" for op, _ in heard["calls"])


def test_tts_failure_keeps_the_text(config, heard, monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: agent.Turn("done", "Feito."))
    real = daemon.call

    def call(c, header, payload=b"", timeout=60):
        if header["op"] == "tts":
            raise RuntimeError("tts broke")
        return real(c, header, payload, timeout)

    monkeypatch.setattr(daemon, "call", call)
    result = turn.run(config, SPEECH, "t7", "pt")
    assert result.short == "Feito." and result.audio == ""


def test_turn_log_has_no_words(config, heard, monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: agent.Turn("done", "Segredo aqui."))
    turn.run(config, SPEECH, "t7", "pt")
    line = config.turn_log.read_text()
    assert "Segredo" not in line and "qual" not in line
    assert json.loads(line)["status"] == "done"


def test_mod_rejects_a_bad_terminal(config):
    for bad in ("", "--force", "t1; rm -rf ~"):
        out = mod.handle({"terminal": bad, "action": {"name": "voice.turn", "args": {"audio": ""}}}, config)
        assert out == {"keep": True, "error": mod.TEXT["en"]["no_terminal"]}


def test_mod_rejects_bad_base64(config):
    out = mod.handle({"terminal": "t1", "action": {"name": "voice.turn", "args": {"audio": "%%%"}}}, config)
    assert out["error"] == mod.TEXT["en"]["bad_audio"]


def test_mod_turn_returns_voice_in_the_chosen_language(config, heard, monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: agent.Turn("done", "Ok."))
    req = {"locale": "pt-BR", "terminal": "t3",
           "action": {"name": "voice.turn", "args": {"audio": base64.b64encode(SPEECH).decode(), "lang": "en"}}}
    out = mod.handle(req, config)
    assert out["keep"] is True and out["voice"]["short"] == "Ok." and out["voice"]["lang"] == "en"
    json.dumps(out)


def test_mod_screen_when_no_action(config):
    out = mod.handle({"locale": "pt-BR"}, config)
    assert out["title"] == "Voz"
    assert out["sections"][0]["items"][0]["actions"][0]["action"]["run"] == "voice.warm"


def test_a_watch_with_no_cursor_sends_none_back(config, monkeypatch):
    from herdr_voice import news
    monkeypatch.setattr(news, "watch", lambda terminal, cursor, **k: (None, None))
    out = mod.handle({"action": {"name": "voice.watch", "args": {"terminal": "t3"}}}, config)
    assert "cursor" not in out  # the phone keeps what it had (or starts from now)


def test_relay_hear_then_answer(config, heard, monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: pytest.fail("a relayed turn never talks to hc here"))
    h = mod.handle({"action": {"name": "voice.hear", "args": {"audio": base64.b64encode(SPEECH).decode(), "lang": "pt"}}}, config)
    got = h["heard"]
    assert got["transcript"] == "qual o status?" and got["prompt"].startswith("🎙 qual o status?")
    screen = f"old stuff\n❯ {got['prompt'].splitlines()[0]}\n  {got['marker']}\n⏺ Tudo verde.\n---\nDetalhes.\n╭─────"
    a = mod.handle({"action": {"name": "voice.answer", "args": {"lang": "pt", "status": "idle", "screen": screen,
                                                               "anchor": got["anchor"], "marker": got["marker"]}}}, config)
    assert a["voice"]["short"] == "Tudo verde."
    assert base64.b64decode(a["voice"]["audio"]) == b"WAV:Tudo verde."


def test_relay_hear_nothing_ends_the_turn(config, heard):
    heard["text"] = ""
    h = mod.handle({"action": {"name": "voice.hear", "args": {"audio": base64.b64encode(SPEECH).decode()}}}, config)
    assert "heard" not in h and h["voice"]["status"] == "empty" and h["voice"]["short"]


def test_relay_answer_blocked_and_unread(config, heard):
    a = mod.handle({"action": {"name": "voice.answer", "args": {"lang": "en", "status": "blocked", "screen": "",
                                                               "anchor": "x", "marker": "y", "message": "Allow Edit?"}}}, config)
    assert a["voice"]["status"] == "blocked" and "permission" in a["voice"]["short"] and "Allow Edit?" in a["voice"]["full"]
    a = mod.handle({"action": {"name": "voice.answer", "args": {"lang": "pt", "status": "done", "screen": "nada"}}}, config)
    assert a["voice"]["short"] and a["voice"]["status"] == "done"

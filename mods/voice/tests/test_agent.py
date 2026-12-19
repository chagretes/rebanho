import json
import subprocess

import pytest

from herdr_voice import agent
from herdr_voice.transcript import ENDED, MERGED, OPEN, Window


class _Out:
    def __init__(self, code: int, stdout: str, stderr: str = "") -> None:
        self.returncode, self.stdout, self.stderr = code, stdout, stderr


def test_hc_errors_raise(monkeypatch):
    err = json.dumps({"error": {"kind": "not_found", "message": 'no terminal "t9"'}})
    monkeypatch.setattr(agent.subprocess, "run", lambda *a, **k: _Out(3, err))
    with pytest.raises(agent.HcError, match="no terminal"):
        agent._hc("get", "t9")


def test_hc_timeout_never_shows_the_prompt(monkeypatch):
    def run(*a, **k):
        raise subprocess.TimeoutExpired(a[0], 5)

    monkeypatch.setattr(agent.subprocess, "run", run)
    with pytest.raises(agent.HcError) as e:
        agent._hc("send", "t1", "🎙 segredo", timeout=5)
    assert "segredo" not in str(e.value) and e.value.kind == "timeout"


def test_screen_answer_is_the_answer_to_our_prompt(monkeypatch):
    screen = ("❯ 🎙 Alô!\n  details after it.]\n⏺ Alô, tô te ouvindo.\n"
              "❯ 🎙 Tá me ouvindo?\n  details after it.]\n⏺ Sim, alto e claro.\n───────\n❯ \n")
    monkeypatch.setattr(agent.subprocess, "run", lambda *a, **k: _Out(0, screen))
    assert agent.screen_answer("t1", "🎙 Alô!", "it.]") == "Alô, tô te ouvindo."
    assert agent.screen_answer("t1", "🎙 Tá me ouvindo?", "it.]") == "Sim, alto e claro."
    assert agent.screen_answer("t1", "🎙 never said", "it.]") == ""


class _FakeTranscript:
    def __init__(self, windows):
        self.windows = list(windows)
        self.found = True

    def read(self):
        return self.windows.pop(0) if len(self.windows) > 1 else self.windows[0]


@pytest.fixture
def claude(monkeypatch):
    """A Claude Code terminal: sends never wait; the transcript is faked per test."""
    sends = []

    def hc(*args, timeout=30):
        if args[0] == "send":
            sends.append(args)
            return {"started": True}
        return {"status": {"app": "claude-code", "state": "working"}, "foreground": {"pid": 1, "argv": ["claude"]}}

    monkeypatch.setattr(agent, "_hc", hc)
    monkeypatch.setattr(agent.time, "sleep", lambda s: None)
    monkeypatch.setattr(agent, "screen_answer", lambda *a: pytest.fail("no screen for Claude Code"))
    return sends


def test_claude_turn_is_followed_in_the_transcript_without_waiting_for_idle(claude, monkeypatch):
    fake = _FakeTranscript([Window([], OPEN), Window(["Sim.\n---\nmais"], ENDED)])
    monkeypatch.setattr(agent, "ClaudeTranscript", lambda *a: fake)
    turn = agent.ask("t1", "🎙 oi", "it.]", 30)
    assert turn.status == "done" and turn.answer == "Sim.\n---\nmais" and turn.source == "transcript"
    assert "--wait" not in claude[0]


def test_a_merged_turn_is_silent(claude, monkeypatch):
    monkeypatch.setattr(agent, "ClaudeTranscript", lambda *a: _FakeTranscript([Window([], MERGED)]))
    assert agent.ask("t1", "🎙 oi", "it.]", 30).status == "merged"


def test_no_transcript_means_no_answer_never_the_screen(claude, monkeypatch):
    fake = _FakeTranscript([Window()])
    fake.found = False
    monkeypatch.setattr(agent, "ClaudeTranscript", lambda *a: fake)
    turn = agent.ask("t1", "🎙 oi", "it.]", 30)
    assert turn.answer == "" and turn.source == "none"

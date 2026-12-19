import threading
import time

import pytest

from herdr_voice import agent, speechcheck, turn, wake
from tests.test_turn_and_mod import SPEECH, heard  # noqa: F401  (fixture)
from tests.test_turn_and_mod import config as off_config  # noqa: F401


@pytest.fixture
def config(off_config):  # noqa: F811
    (off_config.state / "wake-on").touch()  # the wake word on (off by default)
    return off_config


@pytest.mark.parametrize("text,rest", [
    ("Cláudio, roda os testes", "roda os testes"),
    ("Claudio roda os testes", "roda os testes"),
    ("Cláudia, abre o MR", "abre o MR"),
    ("Clávio: deploy", "deploy"),
    ("Claude, roda o review", "roda o review"),
    ("Ei, Cláudio, tudo certo?", "tudo certo?"),
    ("E aí, Cláudio, como tá o build?", "como tá o build?"),
    ("Cláudio.", ""),
])
def test_the_name_starts_the_message(text, rest):
    assert wake.strip_name(text) == rest


@pytest.mark.parametrize("text", ["Claro, vamos lá", "Então ele falou", "a Cláudia disse", "oi tudo bem",
                                  "Bye, rapaz.", "Hã? Nunca pensei. Dois. Foi dois.", "Cadete Reduz.", ""])
def test_anything_else_is_not_for_the_agent(text):
    assert wake.strip_name(text) is None


def _asks(monkeypatch):
    sent = []
    monkeypatch.setattr(agent, "ask", lambda t, prompt, *a: sent.append(prompt) or agent.Turn("done", "Ok."))
    return sent


def test_side_talk_is_dropped_silently(config, heard, monkeypatch):  # noqa: F811
    heard["text"] = "então ele falou que vai chover"
    monkeypatch.setattr(agent, "ask", lambda *a: pytest.fail("side talk must not reach the agent"))
    result = turn.run(config, SPEECH, "t3", "pt")
    assert result.status == "ignored" and result.audio == "" and result.transcript == ""
    log = config.turn_log.read_text()
    assert "chover" not in log and '"gate": "no-name"' in log


def _later(monkeypatch, seconds):
    now = time.time() + seconds
    monkeypatch.setattr(wake.time, "time", lambda: now)


def test_a_conversation_starts_with_the_name_and_follow_ups_need_none(config, heard, monkeypatch):  # noqa: F811
    sent = _asks(monkeypatch)
    heard["text"] = "Cláudio, deu uma forma de resolver isso?"
    assert turn.run(config, SPEECH, "t3", "pt").status == "done"
    for follow_up in ("e o deploy?", "Bye, rapaz.", "Hã? Nunca pensei. Dois. Foi dois."):
        heard["text"] = follow_up
        assert turn.run(config, SPEECH, "t3", "pt").status == "done"
    assert len(sent) == 4 and sent[0].startswith("🎙 deu uma forma") and sent[3].startswith("🎙 Hã?")
    assert config.turn_log.read_text().count('"gate": "follow-up"') == 3


def test_after_35_s_of_silence_the_next_message_needs_the_name(config, heard, monkeypatch):  # noqa: F811
    sent = _asks(monkeypatch)
    heard["text"] = "Cláudio, qual o status?"
    turn.run(config, SPEECH, "t3", "pt")
    _later(monkeypatch, 35)
    heard["text"] = "e o deploy?"
    assert turn.run(config, SPEECH, "t3", "pt").status == "ignored"
    heard["text"] = "Cláudio, e o deploy?"
    assert turn.run(config, SPEECH, "t3", "pt").status == "done" and len(sent) == 2


def test_the_30_s_count_from_the_end_of_the_answer(config, heard, monkeypatch):  # noqa: F811
    monkeypatch.setattr(turn, "audio_seconds", lambda audio: 20.0 if audio else 0.0)  # a 20 s answer
    _asks(monkeypatch)
    heard["text"] = "Cláudio, qual o status?"
    turn.run(config, SPEECH, "t3", "pt")
    _later(monkeypatch, 45)  # 25 s after the answer ended: still on
    assert wake.awake(config, "t3")
    _later(monkeypatch, 51)
    assert not wake.awake(config, "t3")


@pytest.mark.parametrize("phantom", sorted(speechcheck.PHANTOMS) + [
    "Claude, herdr, Rebanho, PR, LGTM,", ""])
def test_phantoms_never_pass_and_never_keep_it_going(config, heard, monkeypatch, phantom):  # noqa: F811
    monkeypatch.setattr(agent, "ask", lambda *a: pytest.fail("a phantom must not reach the agent"))
    wake.keep_alive(config, "t3")
    until = (config.state / "awake" / "t3").read_text()
    heard["text"] = phantom
    assert turn.run(config, SPEECH, "t3", "pt").status == "ignored"
    assert (config.state / "awake" / "t3").read_text() == until


@pytest.mark.parametrize("command", ["Cláudio, PR.", "Cláudio, LGTM", "Cláudio, abre o PR do herdr", "Cláudio, Rebanho"])
def test_a_short_command_made_of_hint_words_is_not_an_echo(config, heard, monkeypatch, command):  # noqa: F811
    """Counting words would make "Cláudio, PR" 100% hint words and drop it."""
    sent = _asks(monkeypatch)
    heard["text"] = command
    assert turn.run(config, SPEECH, "t3", "pt").status == "done" and len(sent) == 1


@pytest.mark.parametrize("echo", [
    "Claude, herdr, Rebanho, PR, LGTM,",
    "Cláudio, Claude, herdr, Rebanho.",
    "Cláudio, Claude, herdr.",
])
def test_whisper_reading_the_hint_back_is_dropped_even_starting_with_the_name(config, heard, monkeypatch, echo):  # noqa: F811
    heard["text"] = echo
    monkeypatch.setattr(agent, "ask", lambda *a: pytest.fail("an echo of the hint must not reach the agent"))
    assert turn.run(config, SPEECH, "t3", "pt").status == "ignored"
    assert '"gate": "echo"' in config.turn_log.read_text()


def test_just_the_name_answers_and_opens_the_conversation(config, heard, monkeypatch):  # noqa: F811
    sent = _asks(monkeypatch)
    heard["text"] = "Cláudio."
    result = turn.run(config, SPEECH, "t3", "pt")
    assert result.status == "awake" and result.short == turn.LISTENING["pt"] and not sent
    heard["text"] = "qual o status?"
    assert turn.run(config, SPEECH, "t3", "pt").status == "done" and len(sent) == 1


def test_without_the_on_file_every_message_goes_through(config, heard, monkeypatch):  # noqa: F811
    config.ensure_state()
    (config.state / "wake-on").unlink()
    heard["text"] = "qual o status?"
    monkeypatch.setattr(agent, "ask", lambda *a: agent.Turn("done", "Ok."))
    assert turn.run(config, SPEECH, "t3", "pt").status == "done"


def test_a_reply_marked_ignorado_says_nothing_and_closes_the_conversation(config, heard, monkeypatch):  # noqa: F811
    """Side talk that reached the agent inside a conversation: its "[ignorado]" reply must not keep it open."""
    replies = iter([agent.Turn("done", "Ok, olhando."), agent.Turn("done", "[ignorado] conversa do lado.")])
    monkeypatch.setattr(agent, "ask", lambda *a: next(replies))
    heard["text"] = "Cláudio, olha o build"
    turn.run(config, SPEECH, "t3", "pt")
    heard["text"] = "Não. Não, contou não."
    result = turn.run(config, SPEECH, "t3", "pt")
    assert result.status == "ignored" and result.short == "" and result.audio == ""
    assert not wake.awake(config, "t3")
    assert '"gate": "dismissed"' in config.turn_log.read_text()
    monkeypatch.setattr(agent, "ask", lambda *a: pytest.fail("the conversation is closed"))
    heard["text"] = "Ela deve estar mantendo"
    assert turn.run(config, SPEECH, "t3", "pt").status == "ignored"


def test_only_a_reply_starting_with_the_marker_is_dismissed(config, heard, monkeypatch):  # noqa: F811
    monkeypatch.setattr(agent, "ask", lambda *a: agent.Turn("done", "Feito. Antes eu tinha [ignorado] isso."))
    heard["text"] = "Cláudio, olha o build"
    result = turn.run(config, SPEECH, "t3", "pt")
    assert result.status == "done" and result.audio and wake.awake(config, "t3")


LEAK = ("Cláudio, Claude, herdr, Rebanho, PR, LGTM, "
        "aí ele falou que o anime novo é bom demais, a gente foi ver com os amigos ontem")


def test_a_hint_echo_in_front_of_side_talk_does_not_count_as_the_name(config, heard, monkeypatch):  # noqa: F811
    """Whisper can prepend its hint (which starts with "Cláudio") to side talk: that name is not the wake word."""
    monkeypatch.setattr(agent, "ask", lambda *a: pytest.fail("side talk behind an echo must not reach the agent"))
    heard["text"] = LEAK
    assert turn.run(config, SPEECH, "t3", "pt").status == "ignored"
    assert '"gate": "no-name+echo"' in config.turn_log.read_text()


def test_what_follows_an_echo_passes_by_the_normal_rule(config, heard, monkeypatch):  # noqa: F811
    sent = _asks(monkeypatch)
    heard["text"] = "Cláudio, qual o status do build?"
    turn.run(config, SPEECH, "t3", "pt")
    heard["text"] = LEAK  # inside a conversation: a follow-up, minus the echo
    turn.run(config, SPEECH, "t3", "pt")
    assert sent[1].startswith("🎙 aí ele falou")


@pytest.mark.parametrize("text", ["Cláudio, revisa o PR", "Cláudio, PR, depois o deploy", "PR, depois vê o herdr"])
def test_a_real_message_is_not_cut(text):
    assert speechcheck.strip_echo(text) == text


def test_with_the_wake_word_the_agent_is_told_how_to_dismiss_side_talk(config, heard, monkeypatch):  # noqa: F811
    sent = _asks(monkeypatch)
    heard["text"] = "Cláudio, qual o status?"
    turn.run(config, SPEECH, "t3", "pt")
    assert "[ignorado]" in sent[0]


class _AgentThinking:
    """The agent still answering the first message: ask() blocks until the test lets it reply."""

    def __init__(self, monkeypatch, first_reply):
        self.first_reply, self.sent = first_reply, []
        self.started, self.release = threading.Event(), threading.Event()
        monkeypatch.setattr(agent, "ask", self.ask)

    def ask(self, _terminal, prompt, *_):
        self.sent.append(prompt)
        if len(self.sent) == 1:
            self.started.set()
            assert self.release.wait(5)
            return agent.Turn("done", self.first_reply)
        return agent.Turn("done", "Ok.")


def _in_background(config, heard, text):  # noqa: F811
    heard["text"] = text
    out = {}
    thread = threading.Thread(target=lambda: out.update(result=turn.run(config, SPEECH, "t3", "pt")))
    thread.start()
    return thread, out


def test_a_follow_up_heard_while_side_talk_is_with_the_agent_waits_and_is_dropped(config, heard, monkeypatch):  # noqa: F811
    """Two side talks in a row: the second used to reach the agent before the first came back [ignorado]."""
    agent_ = _AgentThinking(monkeypatch, "[ignorado] música.")
    wake.keep_alive(config, "t3")
    first, _ = _in_background(config, heard, "letra da música tocando")
    assert agent_.started.wait(5)
    second, out = _in_background(config, heard, "gente falando do lado")
    time.sleep(0.5)
    assert second.is_alive()  # waiting for the first answer
    agent_.release.set()
    first.join(5), second.join(5)
    assert out["result"].status == "ignored" and len(agent_.sent) == 1
    assert '"gate": "closed"' in config.turn_log.read_text() and not wake.awake(config, "t3")


def test_after_a_real_answer_the_waiting_follow_up_goes_to_the_agent(config, heard, monkeypatch):  # noqa: F811
    agent_ = _AgentThinking(monkeypatch, "Build verde.")
    first, _ = _in_background(config, heard, "Cláudio, olha o build")
    assert agent_.started.wait(5)
    second, out = _in_background(config, heard, "e o deploy?")
    time.sleep(0.5)
    agent_.release.set()
    first.join(5), second.join(5)
    assert out["result"].status == "done" and agent_.sent[1].startswith("🎙 e o deploy?")


def test_a_follow_up_waits_at_most_the_bound_then_goes_as_before(config, heard, monkeypatch):  # noqa: F811
    monkeypatch.setattr(wake, "FOLLOW_UP_WAIT_S", 0.3)
    agent_ = _AgentThinking(monkeypatch, "Ok.")
    first, _ = _in_background(config, heard, "Cláudio, roda os testes")
    assert agent_.started.wait(5)
    heard["text"] = "e manda no canal"
    assert turn.run(config, SPEECH, "t3", "pt").status == "done" and len(agent_.sent) == 2
    agent_.release.set()
    first.join(5)


def test_a_message_with_the_name_never_waits(config, heard, monkeypatch):  # noqa: F811
    agent_ = _AgentThinking(monkeypatch, "[ignorado] conversa do lado.")
    wake.keep_alive(config, "t3")
    first, _ = _in_background(config, heard, "conversa do lado")
    assert agent_.started.wait(5)
    heard["text"] = "Cláudio, para"
    started = time.monotonic()
    assert turn.run(config, SPEECH, "t3", "pt").status == "done"
    assert time.monotonic() - started < 1 and agent_.sent[1].startswith("🎙 para")
    agent_.release.set()
    first.join(5)


def test_the_lock_is_free_again_once_a_turn_ends(config, heard, monkeypatch):  # noqa: F811
    _asks(monkeypatch)
    heard["text"] = "Cláudio, olha o build"
    turn.run(config, SPEECH, "t3", "pt")
    with wake.answering(config, "t3") as got:
        assert got
    lock = config.state / "awake" / "t3.lock"
    assert oct(lock.stat().st_mode & 0o777) == "0o600"

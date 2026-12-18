import time

import pytest

from herdr_voice import agent, lastnews, mod, news, turn
from tests.test_turn_and_mod import SPEECH, heard  # noqa: F401  (fixture)
from tests.test_wake import (
    config,  # noqa: F401  (fixture: wake word on)
    off_config,  # noqa: F401
)

NEWS = "Novidade: a revisão do PR terminou e os testes passaram todos.\n---\nDetalhes da revisão."


def _played(config, ago_s: float, seconds: float = 10.0) -> None:  # noqa: F811
    lastnews._save(config, "t3", lastnews.LastNews(NEWS, time.time() - ago_s, seconds))


def _watch(config):  # noqa: F811
    """The call's open watch, with the transcript side stubbed: only the replay can come out."""
    def fake(terminal, cursor, replay):
        again = replay()
        return (news.News(again, 0, replay=True), 0) if again else (None, 0)
    return fake


def _no_agent(monkeypatch):
    monkeypatch.setattr(agent, "ask", lambda *a: pytest.fail("must not reach the agent"))


def test_news_he_talked_over_plays_again_once_after_the_answer(config, heard, monkeypatch):  # noqa: F811
    """A news item started, the person talked at the same time, barge-in cut it."""
    monkeypatch.setattr(news, "watch", _watch(config))
    _played(config, ago_s=2)  # the person starts talking 2 s into a 10 s news item
    heard["text"] = "então ele falou que vai chover"  # side talk: ignored, but it cut the news
    _no_agent(monkeypatch)
    assert turn.run(config, SPEECH, "t3", "pt").status == "ignored"
    out = mod.handle({"action": {"name": "voice.watch", "args": {"terminal": "t3"}}}, config)
    assert out["voice"]["status"] == "news" and "revisão" in out["voice"]["short"]
    again = mod.handle({"action": {"name": "voice.watch", "args": {"terminal": "t3"}}}, config)
    assert "voice" not in again  # once


def test_the_replay_is_not_cut_off_again_into_a_loop(config, heard, monkeypatch):  # noqa: F811
    _played(config, ago_s=2)
    _no_agent(monkeypatch)
    turn.run(config, SPEECH, "t3", "pt")
    assert lastnews.take_pending(config, "t3")
    turn.run(config, SPEECH, "t3", "pt")  # talks over the replay too
    assert lastnews.take_pending(config, "t3") is None


def test_talking_after_the_news_ended_does_not_replay_it(config, heard, monkeypatch):  # noqa: F811
    _played(config, ago_s=20)  # a 10 s item that ended 10 s ago
    _no_agent(monkeypatch)
    turn.run(config, SPEECH, "t3", "pt")
    assert lastnews.take_pending(config, "t3") is None


def test_a_cut_off_news_older_than_10_min_is_dropped(config, monkeypatch):  # noqa: F811
    _played(config, ago_s=2)
    lastnews.mark_if_cut_off(config, "t3", time.time() - 1)
    later = time.time() + lastnews.REPLAY_MAX_AGE_S + 1
    monkeypatch.setattr(lastnews.time, "time", lambda: later)
    assert lastnews.take_pending(config, "t3") is None


@pytest.mark.parametrize("asked", ["Repete a novidade.", "repete", "Cláudio, repete a novidade", "Repita, por favor."])
def test_repete_plays_the_last_news_without_the_name_or_the_agent(config, heard, monkeypatch, asked):  # noqa: F811
    _played(config, ago_s=120)
    _no_agent(monkeypatch)
    heard["text"] = asked
    result = turn.run(config, SPEECH, "t3", "pt")
    assert result.status == "news" and "revisão" in result.short and result.full == NEWS
    assert '"gate": "repeat"' in config.turn_log.read_text()


def test_repete_with_no_news_says_so(config, heard, monkeypatch):  # noqa: F811
    _no_agent(monkeypatch)
    heard["text"] = "repete a novidade"
    assert turn.run(config, SPEECH, "t3", "pt").short == turn.NO_NEWS["pt"]


def test_repete_cancels_the_automatic_replay(config, heard, monkeypatch):  # noqa: F811
    _played(config, ago_s=2)
    heard["text"] = "repete a novidade"  # said over the news: it plays now, not twice
    turn.run(config, SPEECH, "t3", "pt")
    assert lastnews.take_pending(config, "t3") is None


@pytest.mark.parametrize("text", ["repete o que ele disse no jogo", "vou repetir a novidade pra ela", "a novidade"])
def test_other_sentences_are_not_a_repeat(text):
    assert not lastnews.is_repeat(text)


def test_the_watch_remembers_what_it_played(config, heard, monkeypatch):  # noqa: F811
    monkeypatch.setattr(news, "watch", lambda terminal, cursor, replay: (news.News(NEWS, 10), 10))
    mod.handle({"action": {"name": "voice.watch", "args": {"terminal": "t3"}}}, config)
    last = lastnews.load(config, "t3")
    assert last.text == NEWS and last.seconds > 0 and not last.replayed
    path = config.state / "news" / "t3"
    assert oct(path.stat().st_mode & 0o777) == "0o600"

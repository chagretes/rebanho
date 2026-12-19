"""The last news played on a terminal, so it isn't lost when the person talks over it.

- Cut off: when the person starts talking while it is playing, the phone stops it (barge-in). The turn marks it
  `pending` and the call's open watch plays it again, once, behind the answer to what they said.
  Only within REPLAY_MAX_AGE_S of when it first played.
- "Repete a novidade" (or just "repete") plays it again on request, without going to the agent.

Kept in the state dir (0600 in a 0700 dir): the agent's own text, never what was said. A tap-to-skip
can't be seen from the Mac, so a skipped one comes back only on "repete".
"""

from __future__ import annotations

import json
import re
import time
import unicodedata
from dataclasses import asdict, dataclass
from pathlib import Path

from herdr_voice.config import Config

REPLAY_MAX_AGE_S = 600
PLAY_MARGIN_S = 3.0  # the phone gets it a little after the Mac sends it
REPEAT_VERBS = {"repete", "repita", "repetir", "repeat"}
REPEAT_REST = {"a", "ai", "essa", "ultima", "novidade", "noticia", "de", "novo", "por", "favor",
               "the", "news", "that", "again", "please", "last"}


@dataclass
class LastNews:
    text: str
    played_at: float  # when the Mac handed it to the phone
    seconds: float  # how long it plays
    replayed: bool = False  # the automatic replay happens once
    pending: bool = False  # cut off: the watch plays it again


def _path(config: Config, terminal: str) -> Path:
    return config.state / "news" / terminal.replace("/", "_")


def load(config: Config, terminal: str) -> LastNews | None:
    try:
        return LastNews(**json.loads(_path(config, terminal).read_text()))
    except (OSError, ValueError, TypeError):
        return None


def _save(config: Config, terminal: str, news: LastNews) -> None:
    path = _path(config, terminal)
    try:
        config.ensure_state()
        path.parent.mkdir(mode=0o700, exist_ok=True)
        path.write_text(json.dumps(asdict(news), ensure_ascii=False))
        path.chmod(0o600)
    except OSError:
        pass  # losing a replay must never fail a turn or a watch


def remember(config: Config, terminal: str, text: str, seconds: float) -> None:
    """A new news item was just handed to the phone."""
    _save(config, terminal, LastNews(text, time.time(), seconds))


def mark_if_cut_off(config: Config, terminal: str, speech_start: float) -> None:
    """The person started talking at [speech_start] (epoch): if the last news was playing then, it was cut off."""
    news = load(config, terminal)
    if news is None or news.replayed or news.pending:
        return
    if news.played_at <= speech_start <= news.played_at + news.seconds + PLAY_MARGIN_S:
        news.pending = True
        _save(config, terminal, news)


def take_pending(config: Config, terminal: str) -> str | None:
    """The cut-off news to play again now (once), or None. Too old: dropped."""
    news = load(config, terminal)
    if news is None or not news.pending:
        return None
    news.pending, news.replayed = False, True
    _save(config, terminal, news)
    return news.text if time.time() - news.played_at <= REPLAY_MAX_AGE_S else None


def take_for_repeat(config: Config, terminal: str) -> str | None:
    """The last news, asked for by voice; an automatic replay still waiting is not needed any more."""
    news = load(config, terminal)
    if news is None:
        return None
    if news.pending:
        news.pending, news.replayed = False, True
        _save(config, terminal, news)
    return news.text


def is_repeat(text: str) -> bool:
    """ "Repete a novidade", "repete", "repita, por favor", "repeat the news"."""
    plain = "".join(c for c in unicodedata.normalize("NFD", text.lower()) if unicodedata.category(c) != "Mn")
    words = re.findall(r"\w+", plain)
    return bool(words) and words[0] in REPEAT_VERBS and set(words[1:]) <= REPEAT_REST

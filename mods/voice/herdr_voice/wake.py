"""The wake word: during a call a conversation starts with "Cláudio" (side conversations in the car don't
reach the agent). While it goes on, follow-ups need no name; after AWAKE_S with nothing going on (counted
from the end of the last spoken answer, or from the person's last message when there was none) it closes, and the
next message needs the name again. Noise, phantoms and hint echoes never count as activity. A follow-up
heard while an earlier message is still with the agent waits for that answer (up to FOLLOW_UP_WAIT_S):
an "[ignorado]" there closes the conversation, and the follow-up then needs the name too.

Off by default: `herdr-voice wake on` turns it on (a `wake-on` file in the state folder), `herdr-voice wake off`
turns it off.
"""

from __future__ import annotations

import fcntl
import os
import re
import time
import unicodedata
from collections.abc import Iterator
from contextlib import contextmanager
from pathlib import Path

from herdr_voice.config import Config

AWAKE_S = 30
FOLLOW_UP_WAIT_S = 30  # longest a follow-up waits for the answer to the message before it
# Cláudio as Whisper writes it: Claudio, Cláudia, Clávio, Clau, Claud, Claude, Cloud... ("claro" is not one).
NAME = re.compile(r"^cl[aeo]u?[dv]?i?[oaue]?$")
GREETINGS = {"ei", "oi", "ok", "o", "hey", "ola", "e", "ai", "eai", "fala", "alo", "hei"}
NAME_WITHIN = 3  # words: "E aí, Cláudio, ..."
_WORD = re.compile(r"\w+", re.UNICODE)


def enabled(config: Config) -> bool:
    return (config.state / "wake-on").exists()


def _plain(word: str) -> str:
    return "".join(c for c in unicodedata.normalize("NFD", word.lower()) if unicodedata.category(c) != "Mn")


def is_name(word: str) -> bool:
    plain = _plain(word)
    return len(plain) >= 4 and bool(NAME.match(plain))


def strip_name(text: str) -> str | None:
    """The message after the wake word (maybe empty), or None when the text doesn't start with it.
    The name may come first or after greetings ("Ei, Cláudio, ...", "E aí, Cláudio, ...")."""
    for word in list(_WORD.finditer(text))[:NAME_WITHIN]:
        if is_name(word.group()):
            return text[word.end():].lstrip(" ,.!?;:-—").strip()
        if _plain(word.group()) not in GREETINGS:
            return None
    return None


def _awake_file(config: Config, terminal: str) -> Path:
    return config.state / "awake" / terminal.replace("/", "_")


def awake(config: Config, terminal: str) -> bool:
    """Whether a conversation is going on there."""
    return time.time() < _until(_awake_file(config, terminal))


def keep_alive(config: Config, terminal: str, speech_s: float = 0) -> None:
    """Activity: open for AWAKE_S after now plus [speech_s] (the answer about to play). Never shortens it
    (two turns can overlap) and never fails a turn."""
    path = _awake_file(config, terminal)
    try:
        config.ensure_state()
        path.parent.mkdir(mode=0o700, exist_ok=True)
        path.write_text(str(max(_until(path), time.time() + speech_s + AWAKE_S)))
        path.chmod(0o600)
    except OSError:
        pass


def close(config: Config, terminal: str) -> None:
    """Ends the conversation now: the next message needs the name."""
    _awake_file(config, terminal).unlink(missing_ok=True)


def _until(path: Path) -> float:
    try:
        return float(path.read_text())
    except (OSError, ValueError):
        return 0.0


@contextmanager
def answering(config: Config, terminal: str, wait_s: float = 0) -> Iterator[bool]:
    """Held while a message is with the agent there, so a follow-up can wait up to [wait_s] for that
    answer. Yields whether it got the lock; the OS drops it if the process dies. Never fails a turn."""
    path = _awake_file(config, terminal)
    try:
        config.ensure_state()
        path.parent.mkdir(mode=0o700, exist_ok=True)
        fd = os.open(path.parent / (path.name + ".lock"), os.O_RDWR | os.O_CREAT, 0o600)
    except OSError:
        yield False
        return
    try:
        yield _lock(fd, time.monotonic() + wait_s)
    finally:
        os.close(fd)  # releases the lock


def _lock(fd: int, deadline: float) -> bool:
    while True:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            return True
        except BlockingIOError:
            if time.monotonic() >= deadline:
                return False
            time.sleep(0.2)

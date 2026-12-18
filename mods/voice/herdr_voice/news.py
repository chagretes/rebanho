"""News during a call: turns the agent ends on its own (started by a message from another session, not by
the person's voice) whose reply starts with "Novidade:" or "News:". The phone keeps one
`voice.watch` request open while a call is on; it returns the first new one, or nothing after a while.

The cursor is a byte offset in the agent's transcript, always at the end of a whole line: each piece of
news is returned once.
"""

from __future__ import annotations

import json
import time
from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime

from herdr_voice import agent
from herdr_voice.transcript import ClaudeTranscript

PREFIXES = ("Novidade:", "News:")
WATCH_S = 25.0
POLL_S = 0.5
MAX_AGE_S = 300


@dataclass
class News:
    text: str  # the whole reply that carries it
    cursor: int  # where to look from next time
    replay: bool = False  # one the person talked over, played again (see lastnews.py)


def scan(data: bytes, start: int, voice_turn: bool) -> tuple[News | None, int, bool]:
    """Looks through whole lines of [data] (the transcript from byte [start]). Returns the first news,
    the cursor after what was read, and whether the turn in progress was started by the person's voice."""
    pos = 0
    while True:
        end = data.find(b"\n", pos)
        if end < 0:
            return None, start + pos, voice_turn  # an unfinished line is read next time
        raw, pos = data[pos:end], end + 1
        try:
            entry = json.loads(raw)
        except ValueError:
            continue
        if not isinstance(entry, dict):
            continue
        voice_turn = _turn_owner(entry, voice_turn)
        if voice_turn or entry.get("type") != "assistant" or _stale(entry):
            continue
        for block in (entry.get("message") or {}).get("content") or []:
            text = str(block.get("text", "")).strip() if isinstance(block, dict) and block.get("type") == "text" else ""
            if text.startswith(PREFIXES):
                return News(text, start + pos), start + pos, voice_turn


def _stale(entry: dict) -> bool:
    """Written more than MAX_AGE_S ago: whatever cursor led here, it's not news any more."""
    try:
        written = datetime.fromisoformat(str(entry["timestamp"])).timestamp()
    except (KeyError, ValueError):
        return False
    return time.time() - written > MAX_AGE_S


def _turn_owner(entry: dict, voice_turn: bool) -> bool:
    """Whether the turn now running answers the person's voice: set by each prompt-like entry."""
    if entry.get("type") == "attachment":
        attachment = entry.get("attachment") or {}
        if attachment.get("type") == "queued_command":
            return str(attachment.get("prompt", "")).lstrip().startswith("🎙")
        return voice_turn
    if entry.get("type") == "user":
        content = (entry.get("message") or {}).get("content")
        if isinstance(content, str):  # a prompt, a message from another session, a notification
            return content.lstrip().startswith("🎙") and not entry.get("isMeta")
    return voice_turn


def watch(terminal: str, cursor: int | None, wait_s: float = WATCH_S,
          replay: Callable[[], str | None] = lambda: None) -> tuple[News | None, int | None]:
    """The next news after [cursor] (None: start from now), waiting up to [wait_s]. When the transcript
    can't be read right now the cursor comes back as it was: never 0, which would replay the whole day.
    [replay] gives a news item the person talked over, to play again: checked on every poll."""
    info = agent._hc("get", terminal)
    if (info.get("status") or {}).get("app") != "claude-code":
        time.sleep(wait_s)  # only Claude Code transcripts can be watched; don't make the phone spin
        return None, cursor
    foreground = info.get("foreground") or {}
    path = ClaudeTranscript(foreground.get("pid"), foreground.get("argv") or [], "").path
    if path is None:
        time.sleep(wait_s)
        return None, cursor
    size = path.stat().st_size
    position = size if cursor is None or cursor > size else cursor
    voice_turn = False
    deadline = time.monotonic() + wait_s
    while True:
        again = replay()
        if again:
            return News(again, position, replay=True), position
        with path.open("rb") as f:
            f.seek(position)
            news, position, voice_turn = scan(f.read(), position, voice_turn)
        if news or time.monotonic() > deadline:
            return news, position
        time.sleep(POLL_S)

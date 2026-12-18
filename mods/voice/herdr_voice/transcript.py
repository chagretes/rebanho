"""Reading one voice turn out of Claude Code's transcript (~/.claude/projects/*/<session>.jsonl).

The turn's window starts at the entry that carries our prompt (a user line, or a queued_command
attachment when the agent was busy) and ends with our turn: the end_turn reply and its message, or the
`turn_duration` entry, or the next real prompt. Lines Claude Code adds inside a turn (an image read, a
skill body, a message from another session, a task notification) are not prompts. Only assistant text
blocks are read: never tool inputs, tool results, hooks or attachments. The file is read as bytes,
because Claude Code may be halfway through writing a line.
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass, field
from pathlib import Path

CLAUDE_HOME = Path("~/.claude").expanduser()
SESSION_ID = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f-]{4,36})?")
_SEPARATOR_LINE = re.compile(r"^\s*-{3,}\s*$|\s-{3,}\s", re.MULTILINE)
_ENDS = ("end_turn", "stop_sequence")

OPEN, ENDED, MERGED = "open", "ended", "merged"


@dataclass
class Window:
    texts: list[str] = field(default_factory=list)
    # open: still being answered; ended: our turn is over; merged: the next prompt (another utterance of
    # the same person, queued right behind ours) closed it before any reply: that turn answers both.
    state: str = OPEN


def pick_reply(texts: list[str]) -> str:
    """The agent's reply among the turn's texts: notes like "checking the screenshots" come first."""
    with_separator = [t for t in texts if _SEPARATOR_LINE.search(t)]
    return (with_separator or texts or [""])[-1]


def attached_session(argv: list[str]) -> str | None:
    """The session id after `attach` / `--resume` in the terminal's own foreground argv (from hc, for
    that one process), and nothing else from it. Never logged or stored."""
    for flag, value in zip(argv, argv[1:]):
        if flag in ("attach", "--resume", "-r", "--session-id") and SESSION_ID.fullmatch(value):
            return value
    return None


def prompt_key(prompt: str) -> str:
    """Enough of our prompt to find where it entered the transcript (Claude Code keeps it verbatim)."""
    return prompt[:60]


def _carries(entry: dict, key: str) -> bool:
    if entry.get("type") == "attachment":
        attachment = entry.get("attachment") or {}
        return attachment.get("type") == "queued_command" and key in str(attachment.get("prompt", ""))
    if entry.get("type") != "user":
        return False
    content = (entry.get("message") or {}).get("content")
    if isinstance(content, list):
        content = " ".join(str(b.get("text", "")) for b in content if isinstance(b, dict))
    return key in str(content)


VOICE, TYPED = "voice", "typed"
_NOT_PROMPTS = ("<cross-session-message", "<task-notification", "<system-reminder")


def _prompt_kind(entry: dict) -> str | None:
    """VOICE: another utterance of the person (it may answer ours too); TYPED: something typed at the
    terminal. Messages from other sessions, task notifications and meta lines are not prompts: they
    arrive as queued commands or user lines too, but they don't end the person's turn."""
    if entry.get("type") == "attachment":
        attachment = entry.get("attachment") or {}
        text = str(attachment.get("prompt", "")) if attachment.get("type") == "queued_command" else ""
    elif entry.get("type") == "user" and not entry.get("isMeta") and not entry.get("isCompactSummary"):
        content = (entry.get("message") or {}).get("content")
        text = content if isinstance(content, str) else ""
    else:
        return None
    text = re.sub(r"^\s*<hc [^>]*>", "", text).lstrip()  # hc may wrap what it types for agents
    if not text or text.startswith(_NOT_PROMPTS):
        return None
    return VOICE if text.startswith("🎙") else TYPED


def _texts(message: dict) -> list[str]:
    return [b["text"].strip() for b in message.get("content") or []
            if isinstance(b, dict) and b.get("type") == "text" and str(b.get("text", "")).strip()]


def _entries(lines: list[bytes]):
    for raw in lines:
        try:
            entry = json.loads(raw)
        except ValueError:  # an unfinished last line, or not JSON at all
            continue
        if isinstance(entry, dict):
            yield entry


def _reply(entry: dict) -> dict | None:
    """The agent's message on this line. Claude Code writes API errors as assistant lines too: they are
    not the agent's reply."""
    message = entry.get("message") or {}
    if entry.get("type") == "assistant" and isinstance(message.get("content"), list) \
            and not entry.get("isApiErrorMessage"):
        return message
    return None


def _cut_by(entry: dict, texts: list[str]) -> str | None:
    """How this line ends our turn, if it does: another prompt, or the turn's end marker."""
    kind = _prompt_kind(entry)
    if kind == VOICE:  # the person spoke again before (or while) we were answered
        return ENDED if texts else MERGED
    if not texts:
        return None
    if kind == TYPED or (entry.get("type") == "system" and entry.get("subtype") == "turn_duration"):
        return ENDED
    return None


def turn_window(lines: list[bytes], key: str) -> Window:
    entries = _entries(lines)
    if not any(_carries(e, key) for e in entries):  # consumes up to and including our prompt
        return Window()
    texts: list[str] = []
    final_id: object = None  # the message that ended our turn: later lines of it are still ours
    for entry in entries:
        message = _reply(entry)
        if final_id is not None:
            if message is None or message.get("id") != final_id:
                return Window(texts, ENDED)
            texts += _texts(message)
            continue
        cut = _cut_by(entry, texts)
        if cut:
            return Window(texts, cut)
        found = _texts(message) if message is not None else []
        texts += found
        # A thinking-only line can carry end_turn before its text line: only a text-bearing end counts.
        if found and message.get("stop_reason") in _ENDS:
            final_id = message.get("id") or object()
    return Window(texts, ENDED if final_id is not None else OPEN)


class ClaudeTranscript:
    """The transcript of the Claude Code session a terminal shows, read from where it was before the send."""

    def __init__(self, pid: int | None, argv: list[str], prompt: str) -> None:
        self._pid = pid
        self._attached = attached_session(argv)  # only the id is kept: argv may hold secrets
        self._key = prompt_key(prompt)
        self._path = self._find()
        self._offset = self._size()

    def _session_id(self) -> str | None:
        """Where the conversation is: the job a session was parked into (it goes on there, in the
        background), else the session's own id, else the id it attached to or resumed (`claude attach
        11111111` is a client of a background session and has no sessions file)."""
        try:
            session = json.loads((CLAUDE_HOME / "sessions" / f"{self._pid}.json").read_text(encoding="utf-8"))
        except (OSError, ValueError, TypeError):
            return self._attached
        parked = str(session.get("parkedJobId") or "")
        if SESSION_ID.fullmatch(parked):
            return parked
        return session.get("sessionId") or self._attached

    def _find(self) -> Path | None:
        sid = self._session_id()
        if not sid:
            return None
        found = sorted((CLAUDE_HOME / "projects").glob(f"*/{sid}*.jsonl"))
        return found[0] if len(found) == 1 else None  # a prefix that matches two sessions is no answer

    def _size(self) -> int:
        try:
            return self._path.stat().st_size if self._path else 0
        except OSError:
            return 0

    @property
    def found(self) -> bool:
        return self._path is not None

    @property
    def path(self) -> Path | None:
        return self._path

    def read(self) -> Window:
        if self._path is None:
            return Window()
        try:
            with self._path.open("rb") as f:
                f.seek(self._offset)
                return turn_window(f.read().split(b"\n"), self._key)
        except OSError:
            return Window()

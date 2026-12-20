"""Talking to the agent through herdr-core's `hc`: send the prompt, follow the turn, read the answer.

Claude Code: the prompt is sent and the turn is followed in its transcript until OUR turn ends (an agent
that is always busy may not go idle for minutes after answering). Its answer comes from the transcript
or not at all: the screen may show another turn's answer. Other agents: `hc send --wait`, then the
screen after our own prompt line.
"""

from __future__ import annotations

import json
import shutil
import subprocess
import time
from dataclasses import dataclass
from pathlib import Path

from herdr_voice.transcript import ENDED, MERGED, ClaudeTranscript, pick_reply

SCREEN_LINES = 400
POLL_S = 0.3
STATUS_EVERY_S = 2.0


class HcError(RuntimeError):
    def __init__(self, message: str, kind: str = "") -> None:
        super().__init__(message)
        self.kind = kind


@dataclass
class Turn:
    status: str  # done, merged, blocked, error, working (still at it when the wait ran out)
    answer: str  # the reply to speak from: the last text with a `---` line, else the last text
    message: str = ""  # what the agent's status says (an error, the question it blocks on)
    full: str = ""  # every text of the turn, to read on the phone (empty: same as answer)
    source: str = ""  # where the answer came from: transcript, screen (non-Claude agents) or none


def hc_path() -> str:
    return shutil.which("hc") or str(Path("~/.local/bin/hc").expanduser())


def _hc(*args: str, timeout: float = 30) -> dict:
    """hc's JSON. hc reports errors as {"error": {...}} with a non-zero exit: those raise HcError."""
    try:
        out = subprocess.run([hc_path(), *args, "--json"], capture_output=True, text=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise HcError(f"hc {args[0]} took longer than {int(timeout)}s", "timeout") from None
    try:
        data = json.loads(out.stdout) if out.stdout.strip() else {}
    except ValueError:
        data = {}
    error = data.get("error") if isinstance(data, dict) else None
    if out.returncode != 0 or error:
        error = error if isinstance(error, dict) else {}
        raise HcError(error.get("message") or out.stderr.strip()[:300] or f"hc {args[0]} failed", error.get("kind", ""))
    return data


def screen_answer(terminal: str, anchor: str, marker: str) -> str:
    """What the screen shows after OUR prompt (see [answer_on_screen])."""
    text = subprocess.run([hc_path(), "read", terminal, "--lines", str(SCREEN_LINES)],
                          capture_output=True, text=True, timeout=30).stdout
    return answer_on_screen(text, anchor, marker)


def prompt_anchor(prompt: str) -> str:
    """The prompt's first words, to find it on the screen."""
    return prompt.split("\n", 1)[0][:24]


def answer_on_screen(text: str, anchor: str, marker: str) -> str:
    """The last line holding [anchor] (the prompt's first words), then the first [marker] after it, up to
    the prompt box or the next voice prompt. Never another turn's answer."""
    lines = text.splitlines()
    start = max((i for i, line in enumerate(lines) if anchor in line), default=-1)
    idx = next((i for i in range(max(start, 0), len(lines)) if marker in lines[i]), -1) if start >= 0 else -1
    if idx < 0:
        return ""
    body: list[str] = []
    for line in lines[idx + 1:]:
        if line.lstrip().startswith(("❯", "╭", "────")) or "🎙" in line:
            break
        body.append(line.strip().removeprefix("⏺").strip())
    return "\n".join(body).strip()


def _send(terminal: str, prompt: str, *wait: str, timeout: float = 30) -> dict | Turn:
    """The send itself; a refusal because the agent is blocked (or a timeout) becomes that Turn."""
    try:
        return _hc("send", terminal, prompt, *wait, timeout=timeout)
    except HcError as e:
        if e.kind == "timeout":
            return Turn("working", "")
        if "block" in str(e).lower():
            return Turn("blocked", "", str(e))
        raise


def _follow(terminal: str, transcript: ClaudeTranscript, wait_s: int) -> Turn:
    """Polls the transcript until our turn ends; hc's status says when the agent blocked or failed."""
    deadline = time.monotonic() + wait_s
    checked = time.monotonic()
    while True:
        window = transcript.read()
        if window.state == MERGED:
            return Turn("merged", "", source="transcript")
        if window.state == ENDED:
            return Turn("done", pick_reply(window.texts), full="\n\n".join(window.texts), source="transcript")
        if time.monotonic() > deadline:
            return Turn("working", "", source="none")
        if time.monotonic() - checked > STATUS_EVERY_S:
            checked = time.monotonic()
            status = _hc("get", terminal).get("status") or {}
            if status.get("state") in ("blocked", "error"):
                return Turn(status["state"], "", status.get("msg", ""), source="none")
        time.sleep(POLL_S)


def ask(terminal: str, prompt: str, marker: str, wait_s: int) -> Turn:
    info = _hc("get", terminal)
    foreground = info.get("foreground") or {}
    if (info.get("status") or {}).get("app") == "claude-code":
        transcript = ClaudeTranscript(foreground.get("pid"), foreground.get("argv") or [], prompt)
        sent = _send(terminal, prompt)
        if isinstance(sent, Turn):
            return sent
        if not transcript.found:
            return Turn("done", "", source="none")  # sent, but no transcript to read it from: say so
        return _follow(terminal, transcript, wait_s)

    sent = _send(terminal, prompt, "--wait", "--timeout", str(wait_s), timeout=wait_s + 30)
    if isinstance(sent, Turn):
        return sent
    status = (sent.get("wait") or {}).get("status") or "working"
    message = (_hc("get", terminal).get("status") or {}).get("msg", "")
    screen = screen_answer(terminal, prompt_anchor(prompt), marker)
    return Turn(status=status, answer=screen, message=message, source="screen" if screen else "none")

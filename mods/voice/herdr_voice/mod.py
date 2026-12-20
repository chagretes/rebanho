"""The Rebanho mobile mod: the app finds it by `"voice": true` in mod.json and calls it with the audio.

Actions (request `action.name`):
- `voice.turn`: `args.audio` is a base64 16 kHz mono WAV; the reply carries `voice` (see turn.TurnResult).
- `voice.warm`: start the daemon without waiting (the app sends it when the voice panel opens).
- `voice.watch`: during a call, waits up to ~25 s for news the agent sends on its own (see news.py).
- `voice.hear` / `voice.answer`: a turn for an agent on another computer, in two halves (see turn.hear):
  `hear` gives `heard` (the prompt to send) or a `voice` that ends the turn; the app sends the prompt
  there, waits, reads the screen; `answer` (status, screen, anchor, marker) gives the `voice`.
- anything else: a small status screen (is the daemon warm, where the models are).
"""

from __future__ import annotations

import base64
import binascii
import json
import re
import sys

from herdr_voice import daemon, lastnews, news, turn
from herdr_voice.config import Config

TEXT = {
    "pt": {"title": "Voz", "warm": "Modelos carregados", "cold": "Modelos descansando (carregam na primeira fala)",
           "warm_up": "Carregar agora", "warming": "Carregando…", "no_terminal": "Abra um terminal antes de falar.",
           "bad_audio": "O áudio chegou incompleto. Tente de novo.",
           "note": "Fale no botão de microfone de um terminal. A resposta curta é falada; a completa aparece para ler."},
    "en": {"title": "Voice", "warm": "Models loaded", "cold": "Models resting (they load on the first turn)",
           "warm_up": "Load now", "warming": "Loading…", "no_terminal": "Open a terminal before speaking.",
           "bad_audio": "The audio arrived incomplete. Try again.",
           "note": "Use the mic button in a terminal. The short answer is spoken; the full one shows up to read."},
}


TERMINAL = re.compile(r"^[A-Za-z0-9_][A-Za-z0-9_./-]{0,63}$")  # t7, a name, machine/t7: never an hc flag


def _lang(request: dict) -> str:
    """The screen's language, from the app's locale."""
    return "pt" if str(request.get("locale", "")).lower().startswith("pt") else "en"


def _spoken_lang(args: dict) -> str:
    """The language the person speaks: chosen on the phone, Portuguese unless it says English."""
    return "en" if args.get("lang") == "en" else "pt"


def _is_warm(config: Config) -> bool:
    try:
        daemon.call(config, {"op": "ping"}, timeout=2)
        return True
    except (OSError, RuntimeError, ConnectionError):
        return False


def _screen(config: Config, t: dict) -> dict:
    warm = _is_warm(config)
    return {
        "title": t["title"],
        "note": t["note"],
        "sections": [{"items": [{
            "icon": "🎙",
            "title": t["warm"] if warm else t["cold"],
            "subtitle": f"Whisper large-v3-turbo · Kokoro v1.0 ({config.kokoro_model.name})",
            "badge": {"text": "●", "tone": "done" if warm else "muted"},
            "actions": [] if warm else [{"title": t["warm_up"], "tone": "primary",
                                         "action": {"run": "voice.warm", "busy": t["warming"]}}],
        }]}],
    }


def _watch(config: Config, request: dict, args: dict, t: dict) -> dict:
    """News from the agent during a call (see news.py), spoken like a reply."""
    terminal = str(args.get("terminal") or request.get("terminal") or "")
    if not TERMINAL.match(terminal):
        return {"keep": True, "error": t["no_terminal"]}
    cursor = args.get("cursor")
    found, position = news.watch(terminal, int(cursor) if isinstance(cursor, int) and cursor >= 0 else None,
                                 replay=lambda: lastnews.take_pending(config, terminal))
    out: dict = {"keep": True}
    if position is not None:
        out["cursor"] = position
    if found:
        spoken = turn.speak_news(config, found.text, _spoken_lang(args))
        if not found.replay:
            lastnews.remember(config, terminal, found.text, turn.audio_seconds(spoken.audio))
        out["voice"] = spoken.to_json()
    return out


def handle(request: dict, config: Config) -> dict:
    t = TEXT[_lang(request)]
    action = request.get("action") or {}
    name = action.get("name")
    if name == "voice.turn":
        args = action.get("args") or {}
        terminal = str(args.get("terminal") or request.get("terminal") or "")
        if not TERMINAL.match(terminal):
            return {"keep": True, "error": t["no_terminal"]}
        try:
            wav = base64.b64decode(args.get("audio", ""), validate=True)
        except (binascii.Error, ValueError):
            wav = b""
        if not wav:
            return {"keep": True, "error": t["bad_audio"]}
        result = turn.run(config, wav, terminal, _spoken_lang(args))
        return {"keep": True, "voice": result.to_json()}
    if name == "voice.hear":
        args = action.get("args") or {}
        try:
            wav = base64.b64decode(args.get("audio", ""), validate=True)
        except (binascii.Error, ValueError):
            wav = b""
        if not wav:
            return {"keep": True, "error": t["bad_audio"]}
        heard = turn.hear(config, wav, _spoken_lang(args))
        return {"keep": True, "voice": heard.to_json()} if isinstance(heard, turn.TurnResult) else {"keep": True, "heard": heard}
    if name == "voice.answer":
        args = action.get("args") or {}
        result = turn.answer(config, _spoken_lang(args), str(args.get("status") or ""), str(args.get("screen") or ""),
                             str(args.get("anchor") or ""), str(args.get("marker") or ""),
                             str(args.get("message") or ""), str(args.get("transcript") or ""))
        return {"keep": True, "voice": result.to_json()}
    if name == "voice.watch":
        return _watch(config, request, action.get("args") or {}, t)
    if name == "voice.warm":
        daemon.ensure_running(config)
        return _screen(config, t)
    return _screen(config, t)


def main() -> None:
    try:
        config = Config.from_env()
        request = json.loads(sys.stdin.read() or "{}")
        out = handle(request, config)
    except Exception as e:  # the app shows `error`; never a stack trace
        out = {"keep": True, "error": f"{type(e).__name__}: {e}"[:400]}
    sys.stdout.write(json.dumps(out, ensure_ascii=False) + "\n")

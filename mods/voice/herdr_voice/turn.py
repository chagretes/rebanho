"""One voice turn: audio in → transcript → agent (voice mode) → short spoken answer + full text."""

from __future__ import annotations

import base64
import contextlib
import json
import time
from dataclasses import asdict, dataclass, field

from herdr_voice import agent, daemon, lastnews, reply, speechcheck, wake
from herdr_voice.config import Config

LISTENING = {"pt": "Pode falar.", "en": "Go ahead."}
NOTHING_HEARD = {"pt": "Não entendi. Pode repetir?", "en": "I didn't catch that. Can you say it again?"}
BLOCKED = {"pt": "O agente está pedindo sua permissão. Veja a tela.", "en": "The agent is asking for your permission. Check the screen."}
FAILED = {"pt": "O agente deu erro. Veja a tela.", "en": "The agent hit an error. Check the screen."}
STILL_WORKING = {"pt": "Ainda está trabalhando. Veja a tela daqui a pouco.", "en": "It's still working. Check the screen in a bit."}
ON_SCREEN = {"pt": "Respondeu na tela.", "en": "It answered on screen."}
SEE_SCREEN = {"pt": "Veja a tela.", "en": "Check the screen."}
NO_NEWS = {"pt": "Não tenho novidade para repetir.", "en": "I have no news to repeat."}
NO_REPLY = {"pt": "Sem resposta ainda.", "en": "No answer yet."}
LANGS = ("pt", "en")


@dataclass
class TurnResult:
    transcript: str
    lang: str
    status: str
    short: str
    full: str
    audio: str = ""  # base64 WAV of `short`; empty when speech synthesis failed (the text is still there)
    timings: dict[str, float] = field(default_factory=dict)
    clip: dict = field(default_factory=dict)  # numbers about the clip heard, for the turn log only
    source: str = ""  # where the reply came from (turn log only)

    def to_json(self) -> dict:
        out = asdict(self)
        out.pop("clip")
        out.pop("source")
        return out


def audio_seconds(audio_b64: str) -> float:
    """How long a base64 24 kHz 16-bit mono WAV plays."""
    return max(0.0, (len(audio_b64) * 3 / 4 - 44) / 48_000)


def _say(config: Config, text: str, lang: str) -> str:
    try:
        _, wav = daemon.call(config, {"op": "tts", "text": text, "lang": lang})
    except (OSError, RuntimeError, ConnectionError):
        return ""  # the phone shows the text without audio
    return base64.b64encode(wav).decode()


def _outcome(turn: agent.Turn, lang: str) -> tuple[str, str]:
    """(short, full) for each way a turn can end. A merged turn says nothing: the next one answers both."""
    if turn.status == "merged":
        return "", ""
    if turn.status in ("done", "idle"):
        if not turn.answer:
            return NO_REPLY[lang], ""
        return reply.speakable(reply.spoken_part(turn.answer), lang) or ON_SCREEN[lang], turn.full or turn.answer
    canned = {"blocked": BLOCKED, "error": FAILED, "working": STILL_WORKING}.get(turn.status, SEE_SCREEN)
    full = "\n\n".join(part for part in (turn.message, turn.answer) if part)
    return canned[lang], full


def _log(config: Config, result: TurnResult, terminal: str, error: str = "", gate: str = "") -> None:
    """Timings and outcome only: never what was said or answered."""
    entry = {"at": time.strftime("%Y-%m-%dT%H:%M:%S"), "terminal": terminal, "status": result.status, "lang": result.lang,
             "heard_chars": len(result.transcript), "short_chars": len(result.short), "full_chars": len(result.full),
             "audio": bool(result.audio), "timings": result.timings, "clip": result.clip, "source": result.source}
    if error:
        entry["error"] = error
    if gate:
        entry["gate"] = gate
    try:
        config.ensure_state()
        with open(config.turn_log, "a", encoding="utf-8") as f:
            f.write(json.dumps(entry) + "\n")
    except OSError:
        pass


def speak_news(config: Config, text: str, lang: str) -> TurnResult:
    """News the agent sent on its own: its spoken part, said like a reply."""
    lang = lang if lang in LANGS else "pt"
    short = reply.speakable(reply.spoken_part(text), lang)
    result = TurnResult("", lang, "news", short, text, _say(config, short, lang) if short else "")
    _log(config, result, "watch")
    return result


def _news_cut_off(config: Config, terminal: str, clip: dict) -> None:
    """The person started talking (the phone sends a clip only when it heard speech): a news playing then was cut."""
    if clip.get("voiced_ms"):
        lead_s = (clip.get("clip_ms", 0) - clip.get("first_voiced_ms", 0)) / 1000
        lastnews.mark_if_cut_off(config, terminal, time.time() - lead_s)


@dataclass
class _Turn:
    """What one turn carries between its steps: where it goes, timings, and why the gate decided."""
    config: Config
    terminal: str
    lang: str
    clip: dict
    timings: dict[str, float] = field(default_factory=dict)
    gate: str = ""  # why the wake word let it through or not (logged; never the words)
    echo_cut: bool = False  # a hint echo was cut off the front
    clock: float = field(default_factory=time.monotonic)
    held: contextlib.ExitStack = field(default_factory=contextlib.ExitStack)  # wake.answering, while with the agent

    def lap(self, name: str) -> None:
        now = time.monotonic()
        self.timings[name] = round(now - self.clock, 2)
        self.clock = now

    def result(self, status: str, short: str = "", full: str = "", transcript: str = "") -> TurnResult:
        """A result with [short] spoken (nothing to say: no audio)."""
        audio = _say(self.config, short, self.lang) if short else ""
        return TurnResult(transcript, self.lang, status, short, full or short, audio, self.timings, self.clip)

    def log_gate(self) -> str:
        return self.gate + "+echo" * self.echo_cut


def _repeat_news(t: _Turn, transcript: str) -> TurnResult:
    text = lastnews.take_for_repeat(t.config, t.terminal)
    short = (reply.speakable(reply.spoken_part(text), t.lang) if text else "") or NO_NEWS[t.lang]
    return t.result("news", short, text or short, transcript)


def _hear(t: _Turn, wav: bytes) -> str:
    """The transcript, or "" for silence, noise, a phantom or Whisper reading its hint back."""
    if not speechcheck.has_speech(wav):
        return ""
    t.lap("daemon" if daemon.ensure_running(t.config) else "daemon_cold_start")
    heard, _ = daemon.call(t.config, {"op": "stt", "lang": t.lang}, wav)
    text = heard["text"]
    after_echo = speechcheck.strip_echo(text)  # the rest still has to pass the wake word
    if not after_echo or speechcheck.is_vocab_echo(after_echo):
        t.gate = "echo"
        return ""
    if speechcheck.is_phantom(after_echo):
        t.gate = "phantom"
        return ""
    t.echo_cut = after_echo != text
    return after_echo


def _wake_gate(t: _Turn, transcript: str) -> tuple[TurnResult | None, str]:
    """A conversation starts with the name; follow-ups pass while it's going on (see wake.py). Noise,
    phantoms and hint echoes are always silent and never keep it going. Returns the turn's result when
    it ends here, else the message to send."""
    rest = wake.strip_name(transcript) if transcript else None
    if rest == "":
        t.gate = "name-only"
        result = t.result("awake", LISTENING[t.lang])
        wake.keep_alive(t.config, t.terminal, audio_seconds(result.audio))
        return result, ""
    if rest is not None:
        t.gate, transcript = "name", rest
        t.held.enter_context(wake.answering(t.config, t.terminal))  # the name never waits
    elif transcript and wake.awake(t.config, t.terminal):
        # The message before may still be with the agent and come back [ignorado]: wait for it.
        t.held.enter_context(wake.answering(t.config, t.terminal, wake.FOLLOW_UP_WAIT_S))
        t.lap("wait")
        t.gate = "follow-up" if wake.awake(t.config, t.terminal) else "closed"
    else:
        t.gate = t.gate or ("no-name" if transcript else "silence")
    if t.gate not in ("name", "follow-up"):
        return t.result("ignored"), ""
    wake.keep_alive(t.config, t.terminal)  # the person's message is activity, even before the answer comes
    return None, transcript


def _ask_agent(t: _Turn, transcript: str, wait_s: int) -> TurnResult:
    prompt = reply.voice_prompt(transcript, t.lang, side_talk=wake.enabled(t.config))
    turn = agent.ask(t.terminal, prompt, reply.prompt_marker(t.lang), wait_s)
    t.lap("agent")
    if turn.answer.lstrip().startswith(reply.DISMISSED):
        # The agent judged it side talk: nothing is said and the conversation closes now, so the
        # next message needs the name again.
        wake.close(t.config, t.terminal)
        t.gate = "dismissed"
        return TurnResult(transcript, t.lang, "ignored", "", turn.answer, "", t.timings, t.clip, turn.source)
    short, full = _outcome(turn, t.lang)
    result = t.result(turn.status, short, full, transcript)
    result.source = turn.source
    t.lap("tts")
    if wake.enabled(t.config):
        wake.keep_alive(t.config, t.terminal, audio_seconds(result.audio))  # from the end of the answer
    return result


def run(config: Config, wav: bytes, terminal: str, lang: str) -> TurnResult:
    """[lang] is pinned (pt or en): a short clip must not flip the answer's language."""
    started = time.monotonic()
    t = _Turn(config, terminal, lang if lang in LANGS else "pt", speechcheck.stats(wav))
    _news_cut_off(config, terminal, t.clip)
    result = TurnResult("", t.lang, "failed", "", "", clip=t.clip)
    try:
        transcript = _hear(t, wav)
        t.lap("stt")
        if transcript and lastnews.is_repeat(wake.strip_name(transcript) or transcript):
            t.gate = "repeat"  # only replays to the person: no name needed
            result = _repeat_news(t, transcript)
            return result
        if wake.enabled(config):
            ended, transcript = _wake_gate(t, transcript)
            if ended:
                result = ended
                return result
        if not transcript:
            result = t.result("empty", NOTHING_HEARD[t.lang])
            return result
        result = _ask_agent(t, transcript, max(30, config.agent_wait_s - int(time.monotonic() - started)))
        return result
    except Exception as e:
        _log(config, result, terminal, type(e).__name__, t.log_gate())
        raise
    finally:
        if result.status != "failed":
            _log(config, result, terminal, gate=t.log_gate())
        t.held.close()


# An agent on another computer (the app relays): this computer hears and speaks, the app sends the
# prompt there, waits for the agent and reads its screen. No wake word or news there: they need hc here.

def hear(config: Config, wav: bytes, lang: str) -> TurnResult | dict:
    """`voice.hear`: what to send the agent ({transcript, prompt, anchor, marker}), or the TurnResult that
    ends the turn here (nothing heard)."""
    t = _Turn(config, "relay", lang if lang in LANGS else "pt", speechcheck.stats(wav))
    transcript = _hear(t, wav)
    t.lap("stt")
    if not transcript:
        result = t.result("empty", NOTHING_HEARD[t.lang])
        _log(config, result, "relay", gate=t.log_gate())
        return result
    prompt = reply.voice_prompt(transcript, t.lang)
    return {"transcript": transcript, "prompt": prompt, "anchor": agent.prompt_anchor(prompt),
            "marker": reply.prompt_marker(t.lang), "timings": t.timings}


def answer(config: Config, lang: str, status: str, screen: str, anchor: str, marker: str,
           message: str = "", transcript: str = "") -> TurnResult:
    """`voice.answer`: the agent's screen after the app's wait, said like a turn's answer."""
    t = _Turn(config, "relay", lang if lang in LANGS else "pt", {})
    text = agent.answer_on_screen(screen, anchor, marker) if anchor and marker else ""
    status = status if status in ("done", "idle", "blocked", "error", "working") else "working"
    short, full = _outcome(agent.Turn(status, text, message, source="screen" if text else "none"), t.lang)
    result = t.result(status, short, full, transcript)
    result.source = "relay-screen" if text else "relay-none"
    t.lap("tts")
    _log(config, result, "relay")
    return result

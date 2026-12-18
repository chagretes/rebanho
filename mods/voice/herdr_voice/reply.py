"""What the agent is asked in voice mode, and how its answer splits into the spoken part and the rest."""

from __future__ import annotations

import re

MAX_SPOKEN_CHARS = 320

_INSTRUCTION = {
    "pt": ("[modo voz: responda em português. Comece com 1 ou 2 frases curtas para serem faladas em voz alta, "
           "em palavras simples, sem markdown, código ou listas. Se houver mais, coloque uma linha só com --- "
           "e os detalhes depois.]"),
    "en": ("[voice mode: answer in English. Start with 1 or 2 short sentences to be spoken aloud, in plain words, "
           "no markdown, code or lists. If there is more, add a line with only --- and the details after it.]"),
}


# With the wake word on, a side conversation can still reach the agent inside an open conversation.
# Its reply to that starts with DISMISSED: nothing is spoken and the conversation closes (turn.py).
DISMISSED = ("[ignorado]", "[ignored]")
_SIDE_TALK = {
    "pt": "[se isso for conversa com outra pessoa e não com você, responda só: [ignorado]]",
    "en": "[if this is talk to someone else and not to you, reply only: [ignored]]",
}


def voice_prompt(transcript: str, lang: str, side_talk: bool = False) -> str:
    """[side_talk]: the agent may answer DISMISSED (only with the wake word on). It goes before the
    instruction, whose last word marks where the answer starts on the screen."""
    hint = f"{_SIDE_TALK.get(lang, _SIDE_TALK['en'])}\n" if side_talk else ""
    return f"🎙 {transcript}\n\n{hint}{_INSTRUCTION.get(lang, _INSTRUCTION['en'])}"


def prompt_marker(lang: str) -> str:
    """The prompt's last word: on the agent's screen the answer starts below it (one word: survives wrapping)."""
    return _INSTRUCTION.get(lang, _INSTRUCTION["en"]).rsplit(" ", 1)[-1]


_SEPARATOR = re.compile(r"^\s*-{3,}\s*$|\s-{3,}\s", re.MULTILINE)


def spoken_part(answer: str) -> str:
    """What comes before the first `---` (the whole turn's text, tool calls or not), else two sentences."""
    text = answer.strip()
    parts = _SEPARATOR.split(text, maxsplit=1)
    if len(parts) == 2:
        if parts[0].strip():
            return parts[0].strip()
        text = parts[1].strip()
    return " ".join(re.split(r"(?<=[.!?])\s+", text)[:2]).strip()


# Abbreviations Kokoro reads wrong in Portuguese ("MR" came out as "míster").
_SAY_PT = [(re.compile(r"\bMRs\b"), "eme erres"), (re.compile(r"\bMR\b"), "eme erre")]


def speakable(text: str, lang: str = "pt") -> str:
    """Markdown and code out, so Kokoro says words, not symbols. Long text is cut at a sentence end."""
    t = re.sub(r"```.*?```", " ", text, flags=re.DOTALL)
    if lang == "pt":
        for pattern, said in _SAY_PT:
            t = pattern.sub(said, t)
    t = re.sub(r"!\[[^\]]*\]\([^)]*\)", " ", t)
    t = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", t)
    t = re.sub(r"`([^`]*)`", r"\1", t)
    t = re.sub(r"^\s{0,3}(#{1,6}|[-*+]|\d+[.)])\s+", "", t, flags=re.MULTILINE)
    t = re.sub(r"[*_~>#|]+", "", t)
    t = re.sub(r"https?://\S+", "", t)
    t = re.sub(r"\s+", " ", t).strip()
    if len(t) <= MAX_SPOKEN_CHARS:
        return t
    cut = t[:MAX_SPOKEN_CHARS]
    end = max(cut.rfind(". "), cut.rfind("! "), cut.rfind("? "))
    return cut[: end + 1] if end > 0 else cut.rsplit(" ", 1)[0] + "…"

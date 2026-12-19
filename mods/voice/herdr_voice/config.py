"""Where things live. Everything is local: models on disk, a private folder for the daemon's socket."""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path

VOICES = {"pt": "pf_dora", "en": "af_heart"}
KOKORO_LANG = {"pt": "pt-br", "en": "en-us"}


@dataclass(frozen=True)
class Config:
    models: Path
    state: Path
    whisper: str
    kokoro_model: Path
    kokoro_voices: Path
    idle_exit_s: int
    agent_wait_s: int

    @property
    def socket(self) -> Path:
        return self.state / "daemon.sock"

    @property
    def log(self) -> Path:
        return self.state / "daemon.log"

    @property
    def turn_log(self) -> Path:
        return self.state / "turns.log"

    @property
    def lock(self) -> Path:
        return self.state / "daemon.lock"

    @classmethod
    def from_env(cls) -> "Config":
        models = Path(os.environ.get("HERDR_VOICE_MODELS", "~/.local/share/herdr-voice/models")).expanduser()
        state = Path(os.environ.get("HERDR_VOICE_STATE", "~/.cache/herdr-voice")).expanduser()
        kokoro = os.environ.get("HERDR_VOICE_KOKORO", "kokoro-v1.0.int8.onnx")
        return cls(
            models=models,
            state=state,
            whisper=os.environ.get("HERDR_VOICE_WHISPER", str(models / "whisper-large-v3-turbo")),
            kokoro_model=models / "kokoro" / kokoro,
            kokoro_voices=models / "kokoro" / "voices-v1.0.bin",
            idle_exit_s=int(os.environ.get("HERDR_VOICE_IDLE_EXIT", "7200")),
            agent_wait_s=int(os.environ.get("HERDR_VOICE_AGENT_WAIT", "540")),
        )

    def ensure_state(self) -> None:
        """A folder this creates is private to this user (0700); one that was already there keeps its
        permissions. The socket itself is 0600 either way: nobody else can talk to the daemon."""
        try:
            self.state.mkdir(parents=True)
        except FileExistsError:
            return
        os.chmod(self.state, 0o700)

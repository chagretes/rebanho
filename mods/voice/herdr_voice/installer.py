"""Setting up on a Mac: the models, the mod that puts the mic key in Rebanho, and taking it all away.

- `models`: Whisper large-v3-turbo (MLX) from Hugging Face at a pinned revision, Kokoro v1.0 from the
  kokoro-onnx release, each checked against its SHA-256. ~1.6 GB, once.
- `on` / `off`: write or remove `~/.config/herdr-app/mobile/voice/mod.json` (the app shows the mic key
  while it exists). Models and settings stay.
- `uninstall`: off, stop the daemon, delete the state folder and the downloaded models.
"""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import signal
import sys
import tempfile
import urllib.request
from pathlib import Path

from herdr_voice.config import Config

MOD_NAME = "voice"
WHISPER_REPO = "mlx-community/whisper-large-v3-turbo"
WHISPER_REVISION = "a4aaeec0636e6fef84abdcbe3544cb2bf7e9f6fb"
WHISPER_FILES = {"config.json": None,
                 "weights.safetensors": "951ed3fc1203e6a62467abb2144a96ce7eafca8fa77e3704fdb8635ff3e7f8a6"}
MARKER = ".herdr-voice-download"  # in a folder this tool downloaded into: uninstall may clean it
KOKORO_RELEASE = "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0/"
KOKORO_FILES = {"kokoro-v1.0.int8.onnx": "6e742170d309016e5891a994e1ce1559c702a2ccd0075e67ef7157974f6406cb",
                "voices-v1.0.bin": "bca610b8308e8d99f32e6fe4197e7ec01679264efed0cac9140fe9c29f1fbf7d"}


def mod_dir() -> Path:
    return Path(os.environ.get("HERDR_APP_HOME", "~/.config/herdr-app")).expanduser() / "mobile" / MOD_NAME


def _exe() -> str:
    return str(Path(sys.executable).parent / "herdr-voice")


def _ours(mod_json: Path) -> bool:
    """A mod.json this install wrote: it runs this very `herdr-voice`."""
    try:
        return json.loads(mod_json.read_text()).get("run", [None])[0] == _exe()
    except (OSError, ValueError, AttributeError, IndexError, KeyError, TypeError):
        return False


def turn_on(config: Config) -> Path:
    """The mod the app runs over SSH: this install's own `herdr-voice mod`. Never over someone else's."""
    home = mod_dir()
    target = home / "mod.json"
    if target.exists() and not _ours(target):
        raise SystemExit(f"{target} belongs to another mod or install: remove it first")
    home.mkdir(parents=True, exist_ok=True)
    mod = {
        "title": "Voice",
        "icon": "🎙",
        "description": "Talk to the agent in a terminal: Whisper in, Kokoro out",
        "run": [_exe(), "mod"],
        "voice": True,
    }
    target.write_text(json.dumps(mod, ensure_ascii=False, indent=2) + "\n")
    return target


def turn_off() -> bool:
    """Removes our mod.json (the mic key goes away), then the folder if nothing else is in it."""
    target = mod_dir() / "mod.json"
    if not _ours(target):
        return False
    target.unlink()
    _rmdir_if_empty(target.parent)
    return True


def missing_models(config: Config) -> list[Path]:
    whisper = Path(config.whisper) / "weights.safetensors"
    return [p for p in (whisper, config.kokoro_model, config.kokoro_voices) if not p.exists()]


def download_models(config: Config) -> None:
    whisper = Path(config.whisper)
    if not (whisper / "weights.safetensors").exists():
        from huggingface_hub import hf_hub_download  # comes with mlx-whisper
        for name, sha in WHISPER_FILES.items():
            print(f"downloading {WHISPER_REPO}/{name}", flush=True)
            path = Path(hf_hub_download(WHISPER_REPO, name, revision=WHISPER_REVISION, local_dir=whisper))
            if sha:
                _check(path, sha)
        (whisper / MARKER).touch()
    for name, sha in KOKORO_FILES.items():
        target = config.kokoro_model.parent / name
        if not target.exists():
            print(f"downloading kokoro {name}", flush=True)
            _fetch(KOKORO_RELEASE + name, target, sha)
            (target.parent / MARKER).touch()


def _fetch(url: str, target: Path, sha: str) -> None:
    """Downloads next to [target], checks it, then moves it in place: never a half file, even when the
    download breaks."""
    target.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=target.parent, prefix=".download-")
    try:
        with os.fdopen(fd, "wb") as out, urllib.request.urlopen(url, timeout=60) as response:  # fixed https URL
            shutil.copyfileobj(response, out)
        _check(Path(tmp), sha)
        os.replace(tmp, target)
    finally:
        Path(tmp).unlink(missing_ok=True)


def _check(path: Path, sha: str) -> None:
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)
    if digest.hexdigest() != sha:
        path.unlink(missing_ok=True)
        raise SystemExit(f"checksum mismatch for {path.name}: deleted, try again")


# What the daemon and the turns write in the state folder: uninstall removes these and nothing else.
STATE_FILES = ("daemon.sock", "daemon.log", "daemon.lock", "start.lock", "turns.log", "wake-on")
STATE_DIRS = ("awake", "news")


def stop_daemon(config: Config) -> None:
    """The daemon that answers on our own socket, if any."""
    from herdr_voice import daemon
    try:
        header, _ = daemon.call(config, {"op": "ping"}, timeout=5)
        pid = int(header["pid"])
    except (OSError, KeyError, ValueError, TypeError, RuntimeError):
        return
    if pid > 1:  # never 0 or -1: those would signal a whole group, or every process of the user
        try:
            os.kill(pid, signal.SIGTERM)
        except OSError:
            pass


def _rmdir_if_empty(folder: Path) -> None:
    try:
        folder.rmdir()
    except OSError:
        pass


def uninstall(config: Config) -> bool:
    """Only what this tool made: the mod, the files it keeps in the state folder, the models it
    downloaded (a marker says so). Folders go only when that leaves them empty, so a path pointed at an
    existing folder or model (HERDR_VOICE_STATE, _MODELS, _WHISPER) keeps everything else.
    False when a mod.json that isn't ours was left in place."""
    removed_mod = turn_off()
    left = (mod_dir() / "mod.json").exists() and not removed_mod
    stop_daemon(config)
    for name in STATE_FILES:
        (config.state / name).unlink(missing_ok=True)
    for name in STATE_DIRS:
        folder = config.state / name
        for f in folder.glob("*") if folder.is_dir() else ():
            f.unlink(missing_ok=True)
        _rmdir_if_empty(folder)
    _rmdir_if_empty(config.state)
    whisper = Path(config.whisper)
    if (whisper / MARKER).exists():  # never a copy that was there before
        for name in (*WHISPER_FILES, MARKER):
            (whisper / name).unlink(missing_ok=True)
        shutil.rmtree(whisper / ".cache" / "huggingface", ignore_errors=True)  # hf_hub_download's own notes
        _rmdir_if_empty(whisper / ".cache")
        _rmdir_if_empty(whisper)
    kokoro = config.kokoro_model.parent
    if (kokoro / MARKER).exists():
        for name in (*KOKORO_FILES, MARKER):
            (kokoro / name).unlink(missing_ok=True)
        for leftover in kokoro.glob(".download-*"):  # a download killed hard
            leftover.unlink(missing_ok=True)
        _rmdir_if_empty(kokoro)
    _rmdir_if_empty(config.models)
    return not left

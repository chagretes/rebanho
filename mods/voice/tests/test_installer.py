import hashlib
import json
from pathlib import Path

import pytest

from herdr_voice import installer
from herdr_voice.config import Config
from tests.test_turn_and_mod import config  # noqa: F401  (fixture)


@pytest.fixture
def app_home(tmp_path, monkeypatch):
    monkeypatch.setenv("HERDR_APP_HOME", str(tmp_path / "herdr-app"))
    return tmp_path / "herdr-app" / "mobile" / "voice"


def test_on_writes_a_voice_mod_that_runs_this_install(config, app_home):  # noqa: F811
    path = installer.turn_on(config)
    mod = json.loads(path.read_text())
    assert path == app_home / "mod.json" and mod["voice"] is True
    assert mod["run"][0].endswith("/herdr-voice") and mod["run"][1] == "mod"


def test_off_removes_only_our_mod_json(config, app_home):  # noqa: F811
    installer.turn_on(config)
    (app_home / "notes.txt").write_text("someone's")
    assert installer.turn_off() and not (app_home / "mod.json").exists() and (app_home / "notes.txt").exists()


@pytest.mark.parametrize("other", ['{"title": "a screen mod"}', '{"voice": true, "run": ["/elsewhere/herdr-voice", "mod"]}'])
def test_another_mod_is_never_touched(config, app_home, other):  # noqa: F811
    app_home.mkdir(parents=True)
    (app_home / "mod.json").write_text(other)
    assert not installer.turn_off()
    with pytest.raises(SystemExit):
        installer.turn_on(config)
    assert (app_home / "mod.json").read_text() == other


def test_on_needs_the_whisper_weights_not_just_the_folder(tmp_path):
    layout = _layout(tmp_path)
    Path(layout.whisper).mkdir(parents=True)  # a download that broke
    assert Path(layout.whisper) / "weights.safetensors" in installer.missing_models(layout)


@pytest.mark.parametrize("pid", [0, -1, 1])
def test_the_daemon_stop_never_signals_a_group(tmp_path, monkeypatch, pid):
    from herdr_voice import daemon
    monkeypatch.setattr(daemon, "call", lambda *a, **k: ({"ok": True, "pid": pid}, b""))
    monkeypatch.setattr(installer.os, "kill", lambda *a: pytest.fail("must not signal"))
    installer.stop_daemon(_layout(tmp_path))


def test_a_broken_download_leaves_no_temp_file(tmp_path, monkeypatch):
    class Broken:
        def __enter__(self):
            return self
        def __exit__(self, *a):
            return False
        def read(self, *a):
            raise OSError("connection reset")
    monkeypatch.setattr(installer.urllib.request, "urlopen", lambda url, timeout: Broken())
    target = tmp_path / "kokoro" / "voices-v1.0.bin"
    with pytest.raises(OSError):
        installer._fetch("https://example.invalid/voices", target, "0" * 64)
    assert list(target.parent.iterdir()) == []


def test_a_download_with_the_wrong_checksum_is_deleted(tmp_path, monkeypatch):
    monkeypatch.setattr(installer.urllib.request, "urlopen", lambda url, timeout: open(__file__, "rb"))  # noqa: SIM115
    target = tmp_path / "kokoro" / "voices-v1.0.bin"
    with pytest.raises(SystemExit):
        installer._fetch("https://example.invalid/voices", target, "0" * 64)
    assert not target.exists() and list(target.parent.iterdir()) == []


def test_a_good_download_lands_in_place(tmp_path, monkeypatch):
    monkeypatch.setattr(installer.urllib.request, "urlopen", lambda url, timeout: open(__file__, "rb"))  # noqa: SIM115
    with open(__file__, "rb") as f:
        sha = hashlib.sha256(f.read()).hexdigest()
    target = tmp_path / "kokoro" / "voices-v1.0.bin"
    installer._fetch("https://example.invalid/voices", target, sha)
    assert target.exists() and len(list(target.parent.iterdir())) == 1


def _layout(tmp_path, models=None, state=None, whisper=None):
    models = models or tmp_path / "models"
    return Config(models=models, state=state or tmp_path / "state", whisper=str(whisper or models / "whisper-large-v3-turbo"),
                  kokoro_model=models / "kokoro" / "kokoro-v1.0.int8.onnx",
                  kokoro_voices=models / "kokoro" / "voices-v1.0.bin", idle_exit_s=60, agent_wait_s=30)


def _made_by_us(layout):
    layout.ensure_state()
    for name in ("daemon.log", "turns.log", "wake-on"):
        (layout.state / name).write_text("x")
    (layout.state / "news").mkdir()
    (layout.state / "news" / "t3").write_text("x")
    whisper = Path(layout.whisper)
    whisper.mkdir(parents=True, exist_ok=True)
    for name in installer.WHISPER_FILES:
        (whisper / name).write_bytes(b"w")
    (whisper / ".cache" / "huggingface").mkdir(parents=True)
    (whisper / installer.MARKER).touch()
    layout.kokoro_model.parent.mkdir(parents=True, exist_ok=True)
    for name in installer.KOKORO_FILES:
        (layout.kokoro_model.parent / name).write_bytes(b"k")
    (layout.kokoro_model.parent / installer.MARKER).touch()
    (layout.kokoro_model.parent / ".download-abc").write_bytes(b"half")


def test_uninstall_removes_what_it_made(tmp_path, app_home, monkeypatch):
    layout = _layout(tmp_path)
    monkeypatch.setattr(installer, "stop_daemon", lambda _config: None)
    installer.turn_on(layout)
    _made_by_us(layout)
    installer.uninstall(layout)
    assert not app_home.exists() and not layout.state.exists() and not layout.models.exists()


def test_uninstall_keeps_the_persons_files_in_folders_it_was_pointed_at(tmp_path, app_home, monkeypatch):
    """HERDR_VOICE_STATE / _MODELS / _WHISPER set to folders that already held other things."""
    shared = tmp_path / "shared"
    layout = _layout(tmp_path, models=shared, state=shared / "state", whisper=shared / "my-whisper")
    monkeypatch.setattr(installer, "stop_daemon", lambda _config: None)
    _made_by_us(layout)
    keep = [shared / "notes.md", shared / "state" / "mine.txt", shared / "my-whisper" / "tokenizer.json",
            shared / "kokoro" / "kokoro-v1.0.onnx"]
    for f in keep:
        f.write_text("not ours")
    installer.uninstall(layout)
    assert all(f.exists() for f in keep)
    assert not (shared / "state" / "turns.log").exists() and not (shared / "my-whisper" / "weights.safetensors").exists()


def test_uninstall_never_deletes_models_it_did_not_download(tmp_path, app_home, monkeypatch):
    """HERDR_VOICE_WHISPER pointed at a copy that was already there: install skipped it, so does uninstall."""
    layout = _layout(tmp_path, whisper=tmp_path / "their-whisper")
    monkeypatch.setattr(installer, "stop_daemon", lambda _config: None)
    whisper = Path(layout.whisper)
    whisper.mkdir()
    for name in installer.WHISPER_FILES:
        (whisper / name).write_bytes(b"theirs")
    installer.uninstall(layout)
    assert all((whisper / name).exists() for name in installer.WHISPER_FILES)


def test_uninstall_says_when_a_mod_json_that_isnt_ours_stays(tmp_path, app_home, monkeypatch):
    monkeypatch.setattr(installer, "stop_daemon", lambda _config: None)
    app_home.mkdir(parents=True)
    (app_home / "mod.json").write_text('{"voice": true, "run": ["/moved/clone/herdr-voice", "mod"]}')
    assert installer.uninstall(_layout(tmp_path)) is False


@pytest.mark.parametrize("broken", ['{"run": {}}', '{"run": null}', '{"run": []}', "[]", "not json"])
def test_a_broken_mod_json_is_just_not_ours(app_home, broken):
    app_home.mkdir(parents=True)
    (app_home / "mod.json").write_text(broken)
    assert not installer.turn_off()


def test_an_existing_state_folder_keeps_its_permissions(tmp_path):
    shared = tmp_path / "shared"
    shared.mkdir(mode=0o755)
    _layout(tmp_path, state=shared).ensure_state()
    assert oct(shared.stat().st_mode & 0o777) == "0o755"
    fresh = _layout(tmp_path, state=tmp_path / "fresh")
    fresh.ensure_state()
    assert oct(fresh.state.stat().st_mode & 0o777) == "0o700"

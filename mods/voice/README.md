# Voice mod (Mac)

Talk to an agent in a herdr terminal from Rebanho. Tap the mic key for a call that keeps listening,
or hold it for a menu (one turn, language, pause, audio). Your speech goes to the Mac over the SSH link the app already uses. The
agent gets the text and is asked for a short spoken answer, then a `---` line, then the details. The
phone speaks the short part and shows the rest.

- Speech to text: Whisper large-v3-turbo on MLX (Metal), about 0.5 s for a short sentence.
- Text to speech: Kokoro v1.0 (ONNX, CPU), Portuguese and English voices.
- The models stay loaded in a small daemon that listens only on a Unix socket in a private folder
  (`~/.cache/herdr-voice/`). It starts on the first turn and exits after 2 h idle. There is no new port,
  no server and no key. The turn log (`turns.log`) keeps timings, sizes and loudness, never what was
  said or answered.

## Requirements

- A Mac with Apple Silicon (MLX needs Metal).
- [uv](https://docs.astral.sh/uv/) (`brew install uv`).
- herdr with `hc` on the `PATH` or in `~/.local/bin`, and Remote Login on (Rebanho already needs it).
- An agent in the terminal. Claude Code works best: the exact answer is read from its transcript.
  Other agents work through the screen text.
- About 1.6 GB of disk for the models.

## Install

```sh
cd mods/voice                    # in a clone of this repo
uv sync
.venv/bin/herdr-voice install    # downloads the models once (checked by SHA-256) and turns it on
```

The models go to `~/.local/share/herdr-voice/models` (set `HERDR_VOICE_MODELS` to change it).
`install` writes `~/.config/herdr-app/mobile/voice/mod.json`, a mobile mod with `"voice": true`.
Within 30 s the mic key shows up in the bar of every terminal in Rebanho.

## Agents on your other computers

One Mac with the mod is enough: the mic key shows up in the terminals of every computer the app is
connected to. For a terminal on a computer without the mod, the Mac only hears and speaks
(`voice.hear`, `voice.answer`); the app sends the prompt over that computer's own link, follows the
agent until its turn ends and reads the answer from its screen. The wake word and news (they need `hc`
next to the agent) work only on the Mac's own terminals.

## The app

Voice mode is part of the app in this repo. Build it and install the APK:

```sh
./gradlew :app:assembleDebug     # JDK 17 and the Android SDK; APK in app/build/outputs/apk/debug/
```

## Turn on, turn off

```sh
.venv/bin/herdr-voice off        # the mic key goes away (models and settings stay)
.venv/bin/herdr-voice on         # it comes back
```

### Wake word (optional, off by default)

In a call, the wake word ignores side conversations: a conversation starts with "Cláudio, …" (fixed for
now: Portuguese for Claude, which Whisper hears reliably; "Claudio" or "Claude" count too). Follow-ups
need no name while it goes on, and it closes after 30 s with nothing said. Noise and Whisper's
made-up phrases are always dropped. With the wake word on, the agent is also told that if a message
was meant for someone else it should reply only `[ignorado]` (`[ignored]` in English): nothing is
spoken and the conversation closes.

```sh
.venv/bin/herdr-voice wake on
.venv/bin/herdr-voice wake off
```

### Your words

Whisper gets a short hint with names it may not know. Add yours, comma-separated, in
`HERDR_VOICE_VOCABULARY` in the environment the SSH session sees (for example `~/.zshenv`):
`export HERDR_VOICE_VOCABULARY="Acme, Grafana, deploy"`.

### News during a call

While a call is on, a reply the agent writes on its own (not to your voice) that starts with
`Novidade:` or `News:` is spoken. If you talk over it, it plays once more after the answer.
"Repete a novidade" or "repeat the news" plays the last one again.

## Uninstall

```sh
.venv/bin/herdr-voice uninstall  # the mod, the daemon, its state and the models it downloaded
rm -rf .venv
```

## Try it without the phone

```sh
.venv/bin/herdr-voice say "Olá, tudo certo." -o hi.wav
.venv/bin/herdr-voice turn -t t1 -o answer.wav < question.wav   # 16 kHz mono 16-bit WAV
uv run --group dev pytest -q
```

Other settings (environment): `HERDR_VOICE_AGENT_WAIT` (seconds to wait for the agent, default
540), `HERDR_VOICE_IDLE_EXIT` (daemon idle exit, default 7200), `HERDR_VOICE_STATE` (default
`~/.cache/herdr-voice`).

"""herdr-voice: voice turns for herdr agents, run by the Rebanho app over its own SSH link.

  herdr-voice install            download the models (once) and turn it on
  herdr-voice on | off           add or remove the mic key in Rebanho (~/.config/herdr-app/mobile/voice)
  herdr-voice wake on | off      the wake word: in a call, only what starts with "Cláudio" goes through
  herdr-voice uninstall          off, stop the daemon, delete its state and the downloaded models
  herdr-voice warm               load the models now (the daemon stays warm, Unix socket only)
  herdr-voice turn -t t7 < a.wav one turn from the terminal: prints JSON (audio saved with --out)
  herdr-voice say "text" -o a.wav  Kokoro only, to hear a voice
  herdr-voice mod                what the app runs (JSON request on stdin)
  herdr-voice serve              the daemon itself (started on demand)
"""

from __future__ import annotations

import argparse
import base64
import json
import sys
from pathlib import Path

from herdr_voice.config import Config


def _setup(config: Config, args: argparse.Namespace) -> None:
    from herdr_voice import installer
    if args.cmd == "install":
        installer.download_models(config)
    if args.cmd in ("install", "on"):
        missing = installer.missing_models(config)
        if missing:
            raise SystemExit("missing models, run `herdr-voice install`: " + ", ".join(p.name for p in missing))
        print(f"on: {installer.turn_on(config)} (the mic key shows up in Rebanho within 30 s)")
    elif args.cmd == "off":
        print("off: the mic key is gone" if installer.turn_off() else "already off")
    elif args.cmd == "uninstall":
        if installer.uninstall(config):
            print("uninstalled: mod, state and downloaded models removed (now: rm -rf .venv)")
        else:
            print(f"uninstalled state and models; left {installer.mod_dir() / 'mod.json'}: it isn't this install's")
    elif args.cmd == "wake":
        config.ensure_state()
        flag = config.state / "wake-on"
        if args.state == "on":
            flag.touch(mode=0o600)
        else:
            flag.unlink(missing_ok=True)
        print(f"wake word {args.state}")


def main() -> None:
    parser = argparse.ArgumentParser(prog="herdr-voice", description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="cmd", required=True)
    sub.add_parser("serve")
    sub.add_parser("mod")
    sub.add_parser("install")
    sub.add_parser("on")
    sub.add_parser("off")
    sub.add_parser("uninstall")
    p_wake = sub.add_parser("wake")
    p_wake.add_argument("state", choices=("on", "off"))
    sub.add_parser("warm")
    p_turn = sub.add_parser("turn")
    p_turn.add_argument("-t", "--terminal", required=True)
    p_turn.add_argument("--lang", default="pt", choices=("pt", "en"), help="the language spoken (pinned)")
    p_turn.add_argument("-o", "--out", help="write the spoken answer here (WAV)")
    p_say = sub.add_parser("say")
    p_say.add_argument("text")
    p_say.add_argument("--lang", default="pt")
    p_say.add_argument("-o", "--out", required=True)
    args = parser.parse_args()
    config = Config.from_env()

    if args.cmd == "serve":
        from herdr_voice import daemon
        daemon.serve(config)
    elif args.cmd == "mod":
        from herdr_voice import mod
        mod.main()
    elif args.cmd in ("install", "on", "off", "uninstall", "wake"):
        _setup(config, args)
    elif args.cmd == "warm":
        from herdr_voice import daemon
        print("already warm" if daemon.ensure_running(config) else "warm")
    elif args.cmd == "turn":
        from herdr_voice import turn
        result = turn.run(config, sys.stdin.buffer.read(), args.terminal, args.lang).to_json()
        audio = base64.b64decode(result.pop("audio"))
        if args.out:
            Path(args.out).write_bytes(audio)
        print(json.dumps(result, ensure_ascii=False, indent=2))
    elif args.cmd == "say":
        from herdr_voice import daemon
        daemon.ensure_running(config)
        _, wav = daemon.call(config, {"op": "tts", "text": args.text, "lang": args.lang})
        Path(args.out).write_bytes(wav)


if __name__ == "__main__":
    main()

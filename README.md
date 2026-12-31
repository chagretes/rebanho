<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="art/logo.svg">
    <img alt="rebanho" src="art/logo-light.svg" width="440">
  </picture>
</p>

<p align="center"><b>English</b> · <a href="README.pt-BR.md">Português</a></p>

<p align="center">Native Android client for <a href="https://github.com/herdrdev/herdr">herdr</a>: your computer's terminals and AI coding agents, on your phone.</p>

---

Rebanho ("flock" in Portuguese) talks straight to herdr-core on your computer over SSH
(`hc connect`) and shows spaces, terminals and agents in a dashboard made for tall screens. The
terminals run in a native emulator, with shortcuts for what you use most with agents.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="Dashboard with spaces and agents" width="250">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="Terminal with permission shortcuts" width="250">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" alt="A mobile mod" width="250">
</p>

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" alt="Appearance settings" width="250">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" alt="Catppuccin Mocha with the sheep backdrop" width="250">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" alt="A light theme" width="250">
</p>

## What it does

- **Dashboard with spaces and agents** side by side with the terminal (adjustable divider), with
  each agent's state: working, asking for permission, done.
- **New spaces and tabs** from the phone: ＋ next to SPACES makes a space (name, folder, and
  a shell or an agent such as `claude`); ＋ next to a space adds a tab to it. With the Herdr
  window open on that computer it shows up there too, named, without moving you.
- **Several servers:** save as many computers as you like and switch between them from the
  connection line at the top of the dashboard. Each keeps its own trusted host key.
- **Native terminal** with a shortcut bar: Ctrl, Alt, Esc, Tab, arrows, and the usual permission
  answers (yes, always, no) when an agent asks.
- **Send images** from the gallery or camera into a terminal.
- **Answer from the notification:** yes, always, no or a typed reply, without opening the app.
  While agents work, an ongoing notification shows for how long (a Live Update on Android 16).
- **Compose box:** "Later" queues a message until the agent finishes; saved prompts are one tap
  away; typing `/` suggests the agent's commands; a mic button dictates when the phone has speech
  recognition.
- **Terminal tools** (terminal menu):
  - **Code changes:** the diff of the terminal's git repository, file by file, with "mark as
    reviewed", discard, commit and push.
  - **Open a local server:** lists what is listening on the computer (dev servers first) and opens
    it in the phone's browser through the SSH connection, without exposing it on the network.
  - **Claude usage:** tokens per day, project and model, read from Claude Code's logs on that
    computer.
  - **Restart agent:** quits a stuck agent and brings it back on the same conversation, or first
    has it write a handoff and starts a new one from it.
- **Two terminals at once** on wide screens ("Open beside" in a terminal's menu): drag the bar between
  them to resize, tap it to swap them or stack one above the other.
- **Diagnostics** in settings: errors, crashes and the app's recent log, to share straight from the phone.
- **Widget and quick settings tile** with how many agents need you; tapping opens the one asking.
- **App lock** with fingerprint, face or PIN, also asked before answering from the lock screen.
- **Reconnects right away** when the network changes (Wi-Fi ↔ mobile data).
- **Notifications with the app closed** (optional): through a UnifiedPush app such as
  [ntfy](https://ntfy.sh), each computer tells the phone when an agent needs you.
- **Links and images:** tapping a link opens the browser; tapping an image path
  (`~/Desktop/screen.png`, `./out/chart.png`) opens the image from your computer full screen, with
  zoom and sharing.
- **Gamepad:** A Enter · B Esc · X Tab · Y ⇧Tab · d-pad/stick arrows · L1/R1 previous/next
  terminal · L2/R2 scroll · L3 Ctrl+C · R3 back to bottom · Start shortcuts · Select dashboard.
- **Mobile mods:** screens that you (or an agent) write in any language and that run on your
  computer. See below.
- **Voice:** with the voice mod on a Mac, a mic key in the terminal's bar lets you talk to the
  agent and hear a short answer, one turn at a time or as a call. See [`mods/voice/`](mods/voice/).
- **Appearance** (palette icon on the dashboard): 17 themes (Dracula, Nord, Tokyo Night,
  Catppuccin, Gruvbox, Solarized…), any accent color, solid, gradient, aurora, pattern (sheep
  included) or photo backgrounds with blur, translucent panels, terminal font and colors, cursor,
  roundness, interface and text size, and per-state colors. Everything changes live, there's a
  "surprise me" button, and a theme becomes a short code you can send to someone.
- **Languages:** English, Portuguese, Spanish, French and German.

## Getting started

Download the APK from [Releases](https://github.com/chagretes/rebanho/releases). Its signing
certificate's SHA-256 is:

```
30:D9:83:15:60:5F:30:79:F3:93:F7:C4:74:57:53:ED:32:E4:96:7F:89:5E:4A:AD:37:9A:4F:AB:38:41:89:CB
```

1. On your computer: install [herdr](https://github.com/herdrdev/herdr) (the `hc` command must
   exist) and enable SSH (on macOS: **Remote Login** in System Settings › General › Sharing; on Linux:
   `openssh-server`).
2. In the app: pick your computer from the ones found on the network (or type the host: IP,
   `name.local` or a Tailscale address), then the user.
3. Type the computer's password once: the app logs in with it, adds its own SSH key to
   `~/.ssh/authorized_keys` and forgets the password. From then on it uses only the key. If you'd
   rather not type the password, "Or add the key by hand" gives a command to run in the Terminal.
4. On the first connection, confirm the computer's key fingerprint. If it changes later, the app
   warns you before connecting.

The private key stays in the app's storage, out of backups. The app talks to no server other than
your own computer: no accounts, no analytics, no ads. The one exception is push with the app
closed, if you turn it on: the terminal's name and state go through the UnifiedPush app you pick.

## Mobile mods

Each mod is a folder in `~/.config/herdr-app/mobile/<name>/` with a `mod.json` and a program. The
app runs the program over SSH, sends a JSON request on stdin (including the phone's language), and
the program answers with the whole screen as JSON: sections, cards, badges, tabs and buttons. The
app draws everything with its own components. There is no HTML and no UI code.

- **＋ New mod** on the dashboard: the first time, the app sets up the folder on your computer with
  the guide (`AGENTS.md`) and an example mod. Then describe what you want and pick **Create with
  agent**: the app opens `claude`, `codex` or `gemini` (whichever is installed) in a terminal in
  the mods folder, with the task written out. You follow along on the phone, and the mod shows up
  when it's ready.
- **✎** inside a mod asks for a change the same way.
- The full format is in [`app/src/main/assets/modkit/AGENTS.md`](app/src/main/assets/modkit/AGENTS.md);
  the example in [`app/src/main/assets/modkit/`](app/src/main/assets/modkit/) uses every part.

Mobile mods are independent from the herdr desktop mods. A mod can exist only on the phone, or
reuse a script from a desktop mod.

A mod with `"voice": true` takes voice turns instead of drawing a screen (see "Voice mods" in
`AGENTS.md`). [`mods/voice/`](mods/voice/) is one for Apple Silicon Macs: Whisper in, Kokoro out,
installed with a few commands.

## Translations

Strings live in `app/src/main/res/values*/strings_*.xml` (`values/` is English). To add a
language, copy the files from `values/` to `values-<code>/` and translate them, then add the code
to `L10n.LANGUAGES`, `res/xml/locales_config.xml` and `resourceConfigurations` in
`app/build.gradle.kts`. The store listing is in `fastlane/metadata/android/<locale>/`.

## Building

Requirements: JDK 17 and the Android SDK (`local.properties` with `sdk.dir`, or `ANDROID_HOME`).

```sh
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease        # unsigned, and reproducible: the same bytes as the release APK minus its signature
./gradlew :protocol:test -PnoHc       # tests that don't need a local herdr
./gradlew :protocol:test              # includes integration with this computer's hc
```

Android 9 (API 28) or newer.

## iOS (preview)

`ios/` holds a native SwiftUI version with the same setup, dashboard and terminal
(SwiftTerm over swift-nio-ssh). It has no mods, notifications or themes yet, and iOS
drops the connection when the app leaves the screen. To build it you need Xcode 26 and
[xcodegen](https://github.com/yonaskolb/XcodeGen):

```sh
cd ios
python3 scripts/strings.py   # texts come from the Android strings
xcodegen generate
open Rebanho.xcodeproj
```

## Layout

| Module | What |
|---|---|
| `protocol/` | herdr-core JSON-RPC, SSH (JSch), models, link and image detection. Pure Kotlin, testable on the JVM. |
| `terminal/` | Terminal emulator from [Termux](https://github.com/termux/termux-app) (Apache 2.0), with small changes. |
| `app/` | Jetpack Compose UI: dashboard, terminal, image viewer, mods, gamepad, appearance, voice. |
| `mods/voice/` | The voice mod for the Mac (Python): speech to text, the agent, text to speech. |
| `art/` | Icon and logo, drawn by `art/brand.py`, which also generates the Android icon. |
| `fastlane/` | Store listing (F-Droid) in every language. |

## License

[Apache 2.0](LICENSE). The emulator in `terminal/` comes from Termux, also Apache 2.0; see
[`terminal/NOTICE.md`](terminal/NOTICE.md).

The terminal fonts in `app/src/main/assets/fonts/` (JetBrains Mono, Fira Code, IBM Plex Mono,
Source Code Pro, Space Mono, Victor Mono, Martian Mono) are under the
[SIL Open Font License 1.1](https://openfontlicense.org); each one's license sits next to the file
(`*.OFL.txt`).

# Rebanho mobile mods

<!-- Written by the Rebanho app (Android client for herdr). Updated with the app: edits here are overwritten.
     Put your own notes in AGENTS.local.md. -->

This folder holds **mobile mods** for Rebanho, the Android client of herdr. Each subfolder is one
mod: the phone shows a chip per mod on its dashboard, and tapping it opens the mod where the
terminal usually goes. Mods run **on this computer** (over SSH), print a screen as JSON, and the
phone draws it with its own touch-friendly parts. There is no HTML and no UI code: you describe
sections, cards, badges and buttons, and the app draws them.

Mobile mods are independent from the herdr desktop app's mods (`../mods/`): a mobile mod may exist
only here. If a desktop mod already has a helper script that fetches the data (for example
`../mods/<name>/<helper>.py`), a mobile mod may call it, but never edit `../mods`.

When someone asks for a mod ("show my open PRs", "a button to restart the dev server", "the build
status of my branch"), create or change a folder here. The phone picks up a new or changed mod
within 30 seconds; no app update or restart is needed.

## Files

```
<name>/                 lowercase, letters, digits and dashes
  mod.json              { "title": "PRs", "icon": "🔀", "description": "one short line",
                          "run": ["python3", "-I", "main.py"], "refresh": 120 }
  main.py               or any program: `run` is executed inside the folder
```

- `title`: short (one or two words): it is a chip on a phone.
- `icon`: one emoji.
- `run`: the command, as a list. Prefer `python3` with the standard library only (no pip installs:
  the mod must work on any machine that has the folder). Any language works.
- `refresh` (optional, seconds): reload while the mod is on screen. Leave it out for static mods.

The program runs in the person's **login shell** (full PATH: Homebrew, git, gh/glab, adb...), with
`REBANHO=1`, and with the same `HC_SESSION` as the app's herdr-core, so `hc` reaches the core the
phone shows.

## Request (stdin, JSON)

```json
{ "locale": "pt-BR", "terminal": "t3", "tab": "review", "state": {},
  "action": { "name": "send", "args": {}, "text": "typed text" } }
```

- `locale`: the language the app is in, as a BCP 47 tag (`"en-US"`, `"pt-BR"`, `"es"`, `"fr-FR"`, `"de"`...).
  Match on the part before the `-` and fall back to English. Missing on older apps: treat it as English.
- `terminal`: the terminal last opened on the phone (may be missing).
- `tab`: the selected tab (the last `tab` the mod returned, or the one tapped).
- `state`: whatever the mod returned as `state` last time (the app keeps it while the mod is open).
  For anything that must last longer, write a file inside the mod's folder.
- `action`: present only when the person tapped a `run` action: its `name`, its `args`, and `text`
  when the action asked for input. Tapping refresh sends `{"name": "refresh"}`.
  No `action` = just draw the screen (opening the mod, switching tabs, automatic refresh).

## Reply (stdout: exactly one JSON object, the whole screen)

```json
{
  "title": "PRs", "subtitle": "3 waiting for review",
  "tabs": [ { "id": "review", "title": "To review", "count": "3" }, { "id": "mine", "title": "Mine" } ],
  "tab": "review",
  "note": "free text shown above the list",
  "sections": [ {
    "title": "Open", "empty": "Nothing here",
    "items": [ {
      "icon": "🔀", "title": "#42 Fix login", "subtitle": "api · ana · 2h",
      "detail": "fix/login → main · 💬 3",
      "badge": { "text": "CI failed", "tone": "error" },
      "tap": { "open": "https://..." },
      "actions": [ { "title": "Open", "tone": "primary", "action": { "open": "https://..." } },
                   { "title": "Copy link", "action": { "copy": "https://..." } } ]
    } ]
  } ],
  "state": {}, "refresh": 60,
  "toast": "short message", "then": { "terminal": "t9" },
  "error": "shown instead of the list"
}
```

- Every key is optional. `"keep": true` keeps the screen as it is and only shows `toast` / runs
  `then` (use it after an action that changes nothing visible).
- Badge tones: `done` (green), `working` (blue), `blocked` (orange), `error` (red), `muted`, `accent`.
- On failure print `{"error": "what went wrong, in a sentence the person can act on"}`; never a
  stack trace. Anything on stderr is shown only if stdout has no JSON.

## Actions

| action | what the phone does |
|---|---|
| `{"open": url}` | opens it in the phone's browser |
| `{"copy": text}` | copies to the phone's clipboard |
| `{"image": "/absolute/path.png"}` | shows an image from this computer full screen (zoom, share) |
| `{"terminal": "t3"}` | opens that terminal |
| `{"send": {"terminal": "t3", "text": "ls"}}` | pastes the text into a terminal and presses Enter (without `terminal`: the request's) |
| `{"tab": "id"}` | switches tab |
| `{"run": "name", "args": {}}` | calls the mod again with `action` |
| `{"run": "name", "args": {}, "input": {"title": "Message", "placeholder": "...", "value": ""}}` | asks for text first; it arrives as `action.text` |
| `{"run": "name", "confirm": "Delete it?", "busy": "Deleting…"}` | asks first; shows the busy line while it runs |
| `{"refresh": true}` | reloads |

## Making it good on a phone

- Keep it fast: the screen should come back in a few seconds. Cache slow data in a file in the
  mod's folder (see the example mod) and refetch it only on `{"name": "refresh"}`.
- Short titles; put secondary facts in `subtitle` and `detail`. At most three actions per card,
  the main one with `"tone": "primary"`. Use `tap` for the obvious thing.
- Put what needs attention first (failed, blocked, waiting) and say so with a badge.
- Use tabs instead of very long lists.
- After an action, return the updated screen and a short `toast` ("Restarted", "Sent").
- Ask with `confirm` before anything destructive.
- Language: write the text the person sees (titles, labels, toasts, errors) in the language of
  `locale` when practical, falling back to English. A small dictionary of strings keyed by language
  is enough (the example mod does this). A personal mod written in just one language is fine.
  Text that comes from elsewhere (file names, PR titles, command output) stays as it is.

## Voice mods

A mod with `"voice": true` in `mod.json` puts a mic key in the terminal's shortcut bar (tap: a call
that keeps listening; hold: a menu with one turn, the language, the pause and the audio). The phone
sends the person's speech as a request:

```json
{ "terminal": "t3", "action": { "name": "voice.turn",
  "args": { "terminal": "t3", "lang": "pt", "audio": "<base64 WAV, 16 kHz mono 16-bit>" } } }
```

and expects `{"keep": true, "voice": {"transcript", "status", "short", "full", "audio"}}`: what was
heard, `done` / `blocked` / `error` / `working` / `empty`, the short answer to speak, the full answer
to read, and the short answer as a base64 WAV (16-bit PCM; empty plays nothing). On failure,
`{"error": "..."}`. `voice.warm` (no audio) is sent ahead of a call so slow models can load. One
voice mod per computer is used.

`"status": "merged"` means this turn was answered together with the next one: the app plays nothing
for it and shows a short note. Any other status (the Mac voice mod in `mods/voice` also uses `ignored`,
`awake` and `news`) is handled like `done`: `audio` is played and `full` is shown.

During a call the app also keeps one `voice.watch` request open, for news the agent sends on its own:

```json
{ "terminal": "t3", "action": { "name": "voice.watch",
  "args": { "terminal": "t3", "lang": "pt", "cursor": 1234 } } }
```

Hold it until there is news (or ~25 s) and answer `{"keep": true, "cursor": 1240, "voice": {...}}`:
`voice` is spoken like a reply (leave it out when there is none), and `cursor` is any number the app
sends back on the next watch (leave it out to keep the old one). A mod without news can answer
`{"keep": true}` at once; the app then waits a few seconds before asking again.

## herdr-core from a mod

`hc ls --json` lists terminals: `{"terminals": [{"address", "name", "agent", "cwd", "state",
"status", "where"}]}` (`agent` is the program in front, e.g. `claude-code` or `zsh`; `status` is `working`,
`blocked`, `done` or `idle`). `hc read t3 --lines 50`, `hc send t3 "text"` (pastes and presses Enter), `hc interrupt t3`,
`hc run --json --cwd DIR --name NAME -- cmd args` (returns the new terminal: open it with
`"then": {"terminal": address}`). `hc --help` for the rest.

## Check before you finish

Run it the way the phone does, from the mod's folder, and make sure it prints one valid JSON object:

```sh
cd <name> && echo '{}' | python3 -I main.py | python3 -m json.tool
cd <name> && echo '{"action": {"name": "refresh"}}' | python3 -I main.py | python3 -m json.tool
cd <name> && echo '{"locale": "en-US"}' | python3 -I main.py | python3 -m json.tool
```

Also try each `run` action with its `args`. Then tell the person the chip will show up on the phone
within 30 seconds (or right away when they tap ＋ or reopen the app).

The example mod `exemplo/` ("My Mac") uses every part above, including `locale`; copy from it.

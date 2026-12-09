# terminal module

Vendored from Termux (`termux-app` v0.118.1, `terminal-emulator` and `terminal-view`),
licensed under the Apache License 2.0 (see `LICENSE-APACHE-2.0.txt`).

Changes from upstream:
- `TerminalSession` no longer spawns a local process through JNI: it is fed by a
  `TerminalSession.Transport` (bytes in from the network, keys/resize out).
- `JNI.java` and the native subprocess code were removed.
- `TerminalView` gained `scrollRows(int)` and `scrollToBottom()` for gamepad/key-bar scrolling.
- `TerminalEmulator` swallows APC strings (`ESC _ … ST`, kitty graphics) and `CSI <` / `CSI =` sequences instead of printing them.
- OSC 8 hyperlinks: each cell keeps its link target (`TerminalRow.mLinks`), read back with `TerminalBuffer.getLinkAt`; `TerminalBuffer.getRowText` gives one char per column for finding plain URLs.

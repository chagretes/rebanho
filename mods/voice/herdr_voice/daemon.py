"""Keeps the models warm. Listens only on a Unix socket in a 0700 folder; exits after a long idle time.

Requests: `stt` (WAV in, {"text", "lang"} out), `tts` ({"text", "lang"}, WAV out), `ping`.
Nothing about what was said is logged: only timings and errors.

One daemon at a time: it holds `daemon.lock` for its whole life and exits at once if another has it.
Callers that start it take `start.lock` first, so two turns arriving during a cold start launch one.
"""

from __future__ import annotations

import fcntl
import logging
import os
import socket
import subprocess
import sys
import threading
import time
from contextlib import contextmanager
from typing import Iterator

from herdr_voice import wire
from herdr_voice.config import Config

log = logging.getLogger("herdr_voice.daemon")
START_TIMEOUT_S = 120
PING_TIMEOUT_S = 2


@contextmanager
def _start_lock(config: Config) -> Iterator[None]:
    config.ensure_state()
    fd = os.open(config.state / "start.lock", os.O_RDWR | os.O_CREAT, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        yield
    finally:
        os.close(fd)


def serve(config: Config) -> None:
    from herdr_voice.speech import Models, wav_to_float

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s")
    config.ensure_state()
    fd = os.open(config.lock, os.O_RDWR | os.O_CREAT, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        log.info("another daemon is running, exiting")
        os.close(fd)
        return

    started = time.monotonic()
    models = Models(config)
    models.warm_up()
    log.info("models ready in %.1fs", time.monotonic() - started)

    config.socket.unlink(missing_ok=True)
    server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    old_umask = os.umask(0o177)
    try:
        server.bind(str(config.socket))
    finally:
        os.umask(old_umask)
    bound_inode = os.stat(config.socket).st_ino
    server.listen(4)
    server.settimeout(60)
    lock = threading.Lock()
    last_used = time.monotonic()

    def handle(conn: socket.socket) -> None:
        with conn:
            try:
                header, payload = wire.recv(conn)
                op = header.get("op")
                if op == "ping":  # never behind the models: a busy daemon is still alive
                    wire.send(conn, {"ok": True, "pid": os.getpid()})
                    return
                started_op = time.monotonic()
                with lock:
                    if op == "stt":
                        text, lang = models.stt.transcribe(wav_to_float(payload), header.get("lang", "pt"))
                        wire.send(conn, {"ok": True, "text": text, "lang": lang})
                    elif op == "tts":
                        wire.send(conn, {"ok": True}, models.tts.speak(header["text"], header.get("lang", "pt")))
                    else:
                        wire.send(conn, {"ok": False, "error": f"unknown op {op!r}"})
                log.info("%s %.2fs", op, time.monotonic() - started_op)
            except Exception as e:  # one bad request must not take the daemon down
                log.warning("request failed: %s", type(e).__name__)
                try:
                    wire.send(conn, {"ok": False, "error": type(e).__name__})
                except OSError:
                    pass

    while True:
        try:
            conn, _ = server.accept()
        except socket.timeout:
            if time.monotonic() - last_used > config.idle_exit_s:
                log.info("idle for %ds, exiting", config.idle_exit_s)
                break
            continue
        last_used = time.monotonic()
        threading.Thread(target=handle, args=(conn,), daemon=True).start()
    server.close()
    try:
        if os.stat(config.socket).st_ino == bound_inode:  # only our own socket
            config.socket.unlink()
    except FileNotFoundError:
        pass
    os.close(fd)


def _alive(config: Config) -> bool:
    try:
        call(config, {"op": "ping"}, timeout=PING_TIMEOUT_S)
        return True
    except (OSError, RuntimeError, ConnectionError, ValueError):
        return False


def call(config: Config, header: dict, payload: bytes = b"", timeout: float = 60) -> tuple[dict, bytes]:
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(timeout)
        sock.connect(str(config.socket))
        wire.send(sock, header, payload)
        reply, data = wire.recv(sock)
    if not reply.get("ok"):
        raise RuntimeError(reply.get("error", "daemon error"))
    return reply, data


def ensure_running(config: Config) -> bool:
    """True if it was already warm. Otherwise starts it detached (one starter at a time) and waits for it."""
    if _alive(config):
        return True
    with _start_lock(config):
        if _alive(config):  # another turn started it while we waited for the lock
            return False
        with open(config.log, "ab") as out:
            subprocess.Popen([sys.executable, "-m", "herdr_voice.cli", "serve"], stdin=subprocess.DEVNULL,
                             stdout=out, stderr=out, start_new_session=True, close_fds=True, cwd=str(config.state))
        deadline = time.monotonic() + START_TIMEOUT_S
        while time.monotonic() < deadline:
            time.sleep(0.5)
            if _alive(config):
                return False
    raise RuntimeError(f"the voice daemon did not start; see {config.log}")

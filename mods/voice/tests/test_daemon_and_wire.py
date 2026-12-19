import socket
import threading

import pytest

from herdr_voice import daemon, wire
from tests.test_turn_and_mod import config  # noqa: F401  (fixture)


def test_wire_round_trip():
    a, b = socket.socketpair()
    with a, b:
        wire.send(a, {"op": "tts", "text": "olá"}, b"\x00\x01")
        header, payload = wire.recv(b)
    assert header == {"op": "tts", "text": "olá"} and payload == b"\x00\x01"


def test_wire_short_payload():
    a, b = socket.socketpair()
    with b:
        a.sendall(b'{"len": 10}\nabc')
        a.close()
        with pytest.raises(ConnectionError):
            wire.recv(b)


def test_two_cold_starts_launch_one_daemon(config, monkeypatch):  # noqa: F811
    launched = []
    alive = threading.Event()
    monkeypatch.setattr(daemon, "_alive", lambda _c: alive.is_set())
    monkeypatch.setattr(daemon.time, "sleep", lambda _s: None)

    def popen(*a, **k):
        launched.append(1)
        alive.set()

    monkeypatch.setattr(daemon.subprocess, "Popen", popen)
    results = []
    threads = [threading.Thread(target=lambda: results.append(daemon.ensure_running(config))) for _ in range(4)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert len(launched) == 1 and len(results) == 4

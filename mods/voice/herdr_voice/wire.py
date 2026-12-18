"""The daemon's framing over its Unix socket: one JSON header line with the payload's length, then the payload."""

from __future__ import annotations

import json
import socket

MAX_PAYLOAD = 32 * 1024 * 1024
MAX_HEADER = 64 * 1024


def send(sock: socket.socket, header: dict, payload: bytes = b"") -> None:
    line = json.dumps({**header, "len": len(payload)}).encode() + b"\n"
    sock.sendall(line + payload)


def recv(sock: socket.socket) -> tuple[dict, bytes]:
    reader = sock.makefile("rb")
    line = reader.readline(MAX_HEADER)
    if not line.endswith(b"\n"):
        raise ConnectionError("no header")
    header = json.loads(line)
    size = int(header.pop("len", 0))
    if not 0 <= size <= MAX_PAYLOAD:
        raise ValueError("payload too large")
    payload = reader.read(size)
    if len(payload) != size:
        raise ConnectionError("short payload")
    return header, payload

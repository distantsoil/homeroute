#!/usr/bin/env python3
# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Capture and operate an emulator through its existing local QMP socket."""
import argparse
import json
from pathlib import Path
import socket
import sys


class QMP:
    def __init__(self, path):
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.settimeout(10)
        self.stream = None
        self.sequence = 0
        try:
            self.sock.connect(str(path))
            self.stream = self.sock.makefile("rwb")
            if "QMP" not in self.read():
                raise RuntimeError("Missing QMP greeting")
            self.command("qmp_capabilities")
        except Exception:
            self.close()
            raise

    def close(self):
        if self.stream is not None:
            self.stream.close()
        self.sock.close()

    def read(self):
        line = self.stream.readline(1024 * 1024 + 1)
        if not line:
            raise EOFError("QMP disconnected before replying")
        if len(line) > 1024 * 1024:
            raise ValueError("QMP reply exceeds 1 MiB")
        message = json.loads(line)
        if not isinstance(message, dict):
            raise ValueError("QMP reply is not an object")
        return message

    def command(self, name, arguments=None):
        self.sequence += 1
        request = {"execute": name, "id": self.sequence}
        if arguments is not None:
            request["arguments"] = arguments
        self.stream.write(json.dumps(request).encode() + b"\n")
        self.stream.flush()
        while True:
            reply = self.read()
            if "event" in reply:
                continue
            if reply.get("id") != self.sequence:
                raise RuntimeError("Unexpected QMP response id")
            if "error" in reply:
                raise RuntimeError(json.dumps(reply["error"]))
            if "return" not in reply:
                raise RuntimeError("QMP reply contains neither return nor error")
            return reply["return"]

    def tap(self, x, y, width, height):
        if width < 2 or height < 2 or not 0 <= x < width or not 0 <= y < height:
            raise ValueError("Tap must be inside the framebuffer")
        self.command("input-send-event", {"events": [
            {"type": "abs", "data": {"axis": "x", "value": round(x * 32767 / (width - 1))}},
            {"type": "abs", "data": {"axis": "y", "value": round(y * 32767 / (height - 1))}},
            {"type": "btn", "data": {"down": True, "button": "left"}},
        ]})
        self.command("input-send-event", {"events": [
            {"type": "btn", "data": {"down": False, "button": "left"}},
        ]})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("socket", type=Path)
    sub = parser.add_subparsers(dest="action", required=True)
    sub.add_parser("status")
    capture = sub.add_parser("capture")
    capture.add_argument("output", type=Path, help="Absolute PPM path on the QEMU host")
    tap = sub.add_parser("tap")
    for field in ("x", "y", "width", "height"):
        tap.add_argument(field, type=int)
    sub.add_parser("quit", help="Stop only the emulator owning this socket")
    args = parser.parse_args()
    if not hasattr(socket, "AF_UNIX"):
        parser.error("Run this tool on the emulator host; Unix sockets are required")
    if args.action == "capture" and not args.output.is_absolute():
        parser.error("capture output must be an absolute path on the QEMU host")
    client = None
    try:
        client = QMP(args.socket)
        if args.action == "capture":
            result = client.command("screendump", {"filename": str(args.output)})
        elif args.action == "tap":
            result = client.tap(args.x, args.y, args.width, args.height)
        else:
            result = client.command("query-status" if args.action == "status" else "quit")
        print(json.dumps(result))
    except (OSError, ValueError, RuntimeError, EOFError) as error:
        print(str(error), file=sys.stderr)
        return 1
    finally:
        if client is not None:
            client.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())

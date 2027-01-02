# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
import importlib.util
import json
from pathlib import Path
import socket
import tempfile
import threading
import unittest
from contextlib import contextmanager

spec = importlib.util.spec_from_file_location("qmp", Path(__file__).parents[1] / "tools/qmp.py")
qmp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(qmp)


@contextmanager
def server(handler):
    with tempfile.TemporaryDirectory(prefix="eh-") as directory:
        path = str(Path(directory) / "qmp")
        listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        listener.bind(path)
        listener.listen(1)
        listener.settimeout(3)
        failures = []

        def run():
            try:
                connection, _ = listener.accept()
                with connection, connection.makefile("rwb") as stream:
                    connection.settimeout(3)
                    stream.write(b'{"QMP": {}}\n')
                    stream.flush()
                    handler(stream)
            except Exception as error:
                failures.append(error)

        worker = threading.Thread(target=run, daemon=True)
        worker.start()
        try:
            yield path
        finally:
            worker.join(4)
            listener.close()
            if worker.is_alive():
                raise AssertionError("QMP test peer did not finish")
            if failures:
                raise failures[0]


def reply(stream, request, value):
    stream.write(json.dumps({"id": request["id"], "return": value}).encode() + b"\n")
    stream.flush()


def capabilities(stream):
    request = json.loads(stream.readline())
    if request["execute"] != "qmp_capabilities":
        raise AssertionError(request)
    reply(stream, request, {})


@unittest.skipUnless(hasattr(socket, "AF_UNIX"), "Run QMP tests on the Unix emulator host")
class QMPTests(unittest.TestCase):
    def test_events_do_not_consume_command_reply(self):
        def handle(stream):
            capabilities(stream)
            request = json.loads(stream.readline())
            self.assertEqual(request["execute"], "query-status")
            stream.write(b'{"event":"RESUME"}\n')
            reply(stream, request, {"running": True})

        with server(handle) as path:
            client = qmp.QMP(path)
            try:
                self.assertEqual(client.command("query-status"), {"running": True})
            finally:
                client.close()

    def test_error_and_disconnect_are_not_success(self):
        for error in (True, False):
            with self.subTest(error=error):
                def handle(stream):
                    capabilities(stream)
                    request = json.loads(stream.readline())
                    if error:
                        stream.write(json.dumps({"id": request["id"], "error": {
                            "class": "GenericError", "desc": "capture denied"
                        }}).encode() + b"\n")
                        stream.flush()

                with server(handle) as path:
                    client = qmp.QMP(path)
                    try:
                        expected = RuntimeError if error else EOFError
                        with self.assertRaises(expected):
                            client.command("screendump", {"filename": "/out.ppm"})
                    finally:
                        client.close()

    def test_tap_edges_and_invalid_coordinates(self):
        requests = []

        def handle(stream):
            capabilities(stream)
            for _ in range(4):
                request = json.loads(stream.readline())
                requests.append(request)
                reply(stream, request, {})

        with server(handle) as path:
            client = qmp.QMP(path)
            try:
                for args in ((-1, 0, 1920, 720), (1920, 0, 1920, 720),
                             (0, 720, 1920, 720), (0, 0, 1, 720)):
                    with self.assertRaises(ValueError):
                        client.tap(*args)
                client.tap(0, 0, 1920, 720)
                client.tap(1919, 719, 1920, 720)
            finally:
                client.close()
        for index, value in ((0, 0), (2, 32767)):
            events = requests[index]["arguments"]["events"]
            self.assertEqual([event["data"]["value"] for event in events[:2]], [value, value])
            self.assertTrue(events[2]["data"]["down"])
            self.assertFalse(requests[index + 1]["arguments"]["events"][0]["data"]["down"])

    def test_wrong_reply_id_is_rejected(self):
        def handle(stream):
            capabilities(stream)
            request = json.loads(stream.readline())
            request["id"] += 1
            reply(stream, request, {"running": True})

        with server(handle) as path:
            client = qmp.QMP(path)
            try:
                with self.assertRaisesRegex(RuntimeError, "response id"):
                    client.command("query-status")
            finally:
                client.close()


if __name__ == "__main__":
    unittest.main()

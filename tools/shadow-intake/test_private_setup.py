import hashlib
import json
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch
from contextlib import closing
from http.client import HTTPConnection
import threading

from private_setup import generate, probe
from receiver import Intake, IntakeServer, mac


class PrivateSetupTests(unittest.TestCase):
    def test_generated_pair_disabled_and_unique(self):
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory) / "private"
            generate(target, "fixture", "global", "https://example.invalid/v1/collect")
            server = json.loads((target / "shadow-private.json").read_text())
            desktop = json.loads((target / "receiver.shadow-private.json").read_text())
            self.assertFalse(server["enabled"])
            self.assertFalse(server["notice_confirmed"])
            self.assertFalse(desktop["notice_confirmed"])
            self.assertEqual(3, len({server[k] for k in ("alias_key", "send_key", "receipt_key")}))
            self.assertEqual(server["send_key"], desktop["send_key"])
            self.assertEqual(server["receipt_key"], desktop["receipt_key"])
            self.assertNotIn("alias_key", desktop)
            with self.assertRaises(FileExistsError):
                generate(target, "fixture", "global", "https://example.invalid/v1/collect")
            with self.assertRaises(ValueError):
                generate(Path(directory) / "bad", "fixture", "global", "http://example.invalid/v1/collect")

    def test_actual_http_probe_does_not_store_chat(self):
        with tempfile.TemporaryDirectory() as directory:
            intake = Intake(Path(directory) / "private.sqlite", "fixture", "global",
                            bytes([2])*32, bytes([3])*32)
            intake.provision()
            with IntakeServer(("127.0.0.1", 0), intake) as server:
                thread = threading.Thread(target=server.serve_forever, daemon=True)
                thread.start()
                try:
                    def call(data, key):
                        raw = json.dumps(data).encode()
                        conn = HTTPConnection("127.0.0.1", server.server_port, timeout=3)
                        try:
                            conn.request("POST", "/v1/probe", raw, {
                                "Content-Type": "application/json",
                                "X-Shadow-MAC": mac(key, "shadow-probe-v1", raw)})
                            resp = conn.getresponse()
                            resp.read()
                            return resp.status, resp.getheader("X-Shadow-Receipt"), raw
                        finally:
                            conn.close()
                    data = dict(scope="fixture", channel="global", nonce="a"*32,
                                time_ms=int(time.time()*1000))
                    status, receipt, raw = call(data, bytes([2])*32)
                    self.assertEqual(204, status)
                    self.assertEqual(mac(bytes([3])*32, "shadow-probe-ok-v1",
                                         hashlib.sha256(raw).hexdigest().encode()), receipt)
                    self.assertEqual(401, call(data, bytes([9])*32)[0])
                    self.assertEqual(400, call(data | {"scope": "other"}, bytes([2])*32)[0])
                    self.assertEqual(400, call(data | {"time_ms": 1}, bytes([2])*32)[0])
                    with closing(intake.connect()) as db:
                        self.assertEqual(0, db.execute("SELECT COUNT(*) FROM events").fetchone()[0])
                finally:
                    server.shutdown()
                    thread.join(5)

    def test_probe_client_requires_verified_exact_receipt(self):
        config = dict(scope="fixture", channel="global", endpoint="https://example.invalid/v1/collect",
                      send_key="02"*32, receipt_key="03"*32, access_client_id="fixture.access",
                      access_client_secret="fixture-secret")
        class Response:
            status = 204
            def __enter__(self): return self
            def __exit__(self, *_): pass
        class Opener:
            def __init__(self, correct): self.correct = correct
            def open(self, request, timeout):
                from email.message import Message
                self_headers = {k.lower(): v for k, v in request.header_items()}
                assert request.full_url == "https://example.invalid/v1/probe"
                assert self_headers["user-agent"] == "RoseChatShadow/1.0"
                assert self_headers["cf-access-client-id"] == "fixture.access"
                assert self_headers["cf-access-client-secret"] == "fixture-secret"
                assert self_headers["x-shadow-mac"] == mac(bytes([2])*32, "shadow-probe-v1", request.data)
                response = Response()
                response.headers = Message()
                response.headers["X-Shadow-Receipt"] = mac(bytes([3])*32, "shadow-probe-ok-v1",
                    hashlib.sha256(request.data).hexdigest().encode()) if self.correct else "bad"
                return response
        with patch("private_setup.urllib.request.build_opener", return_value=Opener(True)):
            probe(config)
        with patch("private_setup.urllib.request.build_opener", return_value=Opener(False)):
            with self.assertRaises(ValueError):
                probe(config)
        with self.assertRaises(ValueError):
            probe(config | {"access_client_secret": ""})


if __name__ == "__main__":
    unittest.main()

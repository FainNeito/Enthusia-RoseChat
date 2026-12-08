"""Private loopback-only shadow intake. No moderation enforcement or training."""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import re
import sqlite3
import time
import uuid
from contextlib import closing
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

MAX_BODY = 32 * 8192 + 33
MAX_ROWS = 100_000
MAX_AGE_MS = 72 * 3600 * 1000
RETENTION_MS = 7 * 24 * 3600 * 1000
ID = re.compile(r"[a-z0-9][a-z0-9_-]{0,63}")
HEX = re.compile(r"[0-9a-f]{32}")
FIELDS = {"event_id", "scope", "channel", "occurred_ms", "speaker", "text", "source"}


def mac(key, domain, body):
    return hmac.new(key, domain.encode("ascii") + b"\n" + body, hashlib.sha256).hexdigest()


def strict_object(pairs):
    out = {}
    for k, v in pairs:
        if k in out:
            raise ValueError("duplicate field")
        out[k] = v
    return out


def parse_batch(raw, scope, channel, now):
    if not 1 <= len(raw) <= MAX_BODY:
        raise ValueError("invalid body size")
    rows = json.loads(raw.decode("utf-8"), object_pairs_hook=strict_object)
    if not isinstance(rows, list) or not 1 <= len(rows) <= 32:
        raise ValueError("invalid batch")
    ids = set()
    for r in rows:
        validate_row(r, scope, channel, now)
        if r["event_id"] in ids:
            raise ValueError("duplicate batch event")
        ids.add(r["event_id"])
    return rows


def validate_row(r, scope, channel, now):
    if not isinstance(r, dict) or set(r) != FIELDS:
        raise ValueError("invalid record")
    eid = r["event_id"]
    if not isinstance(eid, str) or str(uuid.UUID(eid)) != eid:
        raise ValueError("invalid event")
    if r["scope"] != scope or r["channel"] != channel or r["source"] != "minecraft_public_attempt":
        raise ValueError("invalid origin")
    if not isinstance(r["speaker"], str) or not HEX.fullmatch(r["speaker"]):
        raise ValueError("invalid speaker")
    stamp = r["occurred_ms"]
    if type(stamp) is not int or not now - MAX_AGE_MS - 60_000 <= stamp <= now + 60_000:
        raise ValueError("invalid event time")
    text = r["text"]
    if not isinstance(text, str) or not text.strip() or len(text.encode("utf-8")) > 8192:
        raise ValueError("invalid text")


class Intake:
    def __init__(self, path, scope, channel, send_key, receipt_key):
        if (not isinstance(scope, str) or not isinstance(channel, str)
                or not ID.fullmatch(scope) or not ID.fullmatch(channel)):
            raise ValueError("invalid source binding")
        if len(send_key) != 32 or len(receipt_key) != 32 or send_key == receipt_key:
            raise ValueError("distinct 32-byte keys required")
        self.path = Path(path).resolve()
        self.scope, self.channel = scope, channel
        self.send_key, self.receipt_key = send_key, receipt_key
        self.binding = hashlib.sha256(
            (scope + "\n" + channel + "\n").encode("ascii")
            + hashlib.sha256(send_key).digest() + hashlib.sha256(receipt_key).digest()
        ).hexdigest()

    def provision(self):
        fd = os.open(self.path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        os.close(fd)
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute("PRAGMA synchronous=FULL")
            db.execute("CREATE TABLE binding (id INTEGER PRIMARY KEY CHECK(id=1), fingerprint TEXT NOT NULL)")
            db.execute("INSERT INTO binding VALUES(1,?)", (self.binding,))
            db.execute("""CREATE TABLE events (
                event_id TEXT PRIMARY KEY, occurred_ms INTEGER NOT NULL,
                payload TEXT NOT NULL, digest TEXT NOT NULL,
                training_approved INTEGER NOT NULL DEFAULT 0 CHECK(training_approved=0))""")
            db.execute("CREATE INDEX event_time ON events(occurred_ms)")

    def connect(self):
        db = sqlite3.connect(self.path.as_uri() + "?mode=rw", uri=True, timeout=2)
        try:
            db.execute("PRAGMA synchronous=FULL")
            db.execute("PRAGMA secure_delete=ON")
            row = db.execute("SELECT fingerprint FROM binding WHERE id=1").fetchone()
            if row != (self.binding,):
                raise ValueError("intake binding mismatch")
            return db
        except BaseException:
            db.close()
            raise

    def probe(self, raw, signature, now=None):
        if not isinstance(signature, str) or not re.fullmatch(r"[0-9a-f]{64}", signature):
            raise PermissionError("invalid authentication")
        if not hmac.compare_digest(mac(self.send_key, "shadow-probe-v1", raw), signature):
            raise PermissionError("invalid authentication")
        data = json.loads(raw.decode("utf-8"), object_pairs_hook=strict_object)
        now = int(time.time() * 1000) if now is None else now
        if (not isinstance(data, dict) or set(data) != {"scope", "channel", "nonce", "time_ms"}
                or data["scope"] != self.scope or data["channel"] != self.channel
                or not isinstance(data["nonce"], str) or not HEX.fullmatch(data["nonce"])
                or type(data["time_ms"]) is not int or abs(data["time_ms"] - now) > 60_000):
            raise ValueError("invalid probe")
        with closing(self.connect()) as db:
            db.execute("SELECT event_id FROM events LIMIT 1").fetchone()
        return mac(self.receipt_key, "shadow-probe-ok-v1",
                   hashlib.sha256(raw).hexdigest().encode("ascii"))

    def purge(self, now=None):
        now = int(time.time() * 1000) if now is None else now
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            return db.execute("DELETE FROM events WHERE occurred_ms < ?", (now - RETENTION_MS,)).rowcount

    def accept(self, raw, signature, now=None):
        if not isinstance(signature, str) or not re.fullmatch(r"[0-9a-f]{64}", signature):
            raise PermissionError("invalid authentication")
        if not hmac.compare_digest(mac(self.send_key, "shadow-batch-v1", raw), signature):
            raise PermissionError("invalid authentication")
        now = int(time.time() * 1000) if now is None else now
        rows = parse_batch(raw, self.scope, self.channel, now)
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("DELETE FROM events WHERE occurred_ms < ?", (now - RETENTION_MS,))
            count = db.execute("SELECT COUNT(*) FROM events").fetchone()[0]
            for row in rows:
                count += self.store(db, row, count)
        # Context manager committed successfully before a receipt can be returned.
        digest = hashlib.sha256(raw).hexdigest().encode("ascii")
        return mac(self.receipt_key, "shadow-committed-v1", digest)

    @staticmethod
    def store(db, row, count):
        payload = json.dumps(row, sort_keys=True, ensure_ascii=True, separators=(",", ":"))
        digest = hashlib.sha256(payload.encode("ascii")).hexdigest()
        old = db.execute("SELECT digest FROM events WHERE event_id=?", (row["event_id"],)).fetchone()
        if old is not None:
            if old[0] != digest:
                raise ValueError("conflicting event")
            return 0
        if count >= MAX_ROWS:
            raise OverflowError("intake full")
        db.execute("INSERT INTO events(event_id,occurred_ms,payload,digest) VALUES(?,?,?,?)",
                   (row["event_id"], row["occurred_ms"], payload, digest))
        return 1


def handler(intake):
    class Handler(BaseHTTPRequestHandler):
        timeout = 5

        def log_message(self, *_):
            pass  # no payload, key, identifier or request logging

        def do_POST(self):
            try:
                if self.path not in ("/v1/collect", "/v1/probe") or self.headers.get("Content-Type") != "application/json":
                    self.send_error(400)
                    return
                lengths = self.headers.get_all("Content-Length") or []
                signatures = self.headers.get_all("X-Shadow-MAC") or []
                if (len(lengths) != 1 or len(signatures) != 1
                        or self.headers.get("Transfer-Encoding") is not None
                        or self.headers.get("Content-Encoding") is not None
                        or not re.fullmatch(r"[0-9]{1,6}", lengths[0])):
                    self.send_error(400)
                    return
                size = int(lengths[0])
                if not 1 <= size <= (1024 if self.path == "/v1/probe" else MAX_BODY):
                    self.send_error(413)
                    return
                raw = self.rfile.read(size)
                if len(raw) != size:
                    self.send_error(400)
                    return
                if self.path == "/v1/probe":
                    receipt = intake.probe(raw, signatures[0])
                else:
                    receipt = intake.accept(raw, signatures[0])
                self.send_response(204)
                self.send_header("X-Shadow-Receipt", receipt)
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
            except PermissionError:
                self.send_error(401)
            except (ValueError, UnicodeError, TypeError, RecursionError):
                self.send_error(400)
            except (sqlite3.Error, OverflowError, OSError):
                self.send_error(503)

    return Handler



class IntakeServer(HTTPServer):
    def __init__(self, address, intake):
        self.intake = intake
        self.next_purge = 0.0
        super().__init__(address, handler(intake))

    def service_actions(self):
        if time.monotonic() >= self.next_purge:
            self.next_purge = time.monotonic() + 60
            try:
                self.intake.purge()
            except (sqlite3.Error, ValueError, OSError):
                # Never emit exception bodies, paths or player content.
                print("Shadow intake retention maintenance failed.", flush=True)



CONFIG_FIELDS = {"notice_confirmed", "scope", "channel", "send_key", "receipt_key"}


def load_config(path):
    if not path.is_file() or path.is_symlink() or path.stat().st_size > 4096:
        raise ValueError("invalid private config")
    config = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=strict_object)
    if not isinstance(config, dict) or set(config) != CONFIG_FIELDS:
        raise ValueError("invalid private config fields")
    return config


def intake_from_config(db, config):
    if config.get("notice_confirmed") is not True:
        raise ValueError("public chat notice not confirmed")
    for field in ("send_key", "receipt_key"):
        value = config.get(field)
        if not isinstance(value, str) or not re.fullmatch(r"[0-9a-fA-F]{64}", value):
            raise ValueError("invalid private key")
    return Intake(db, config["scope"], config["channel"],
                  bytes.fromhex(config["send_key"]), bytes.fromhex(config["receipt_key"]))


def environment_config(env):
    return {
        "notice_confirmed": env.get("ROSECHAT_SHADOW_NOTICE_CONFIRMED") == "true",
        "scope": env["ROSECHAT_SHADOW_SCOPE"],
        "channel": env["ROSECHAT_SHADOW_CHANNEL"],
        "send_key": env["ROSECHAT_SHADOW_SEND_KEY"],
        "receipt_key": env["ROSECHAT_SHADOW_RECEIPT_KEY"],
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--db", type=Path, required=True)
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--config", type=Path,
                        help="Private local config file, outside the repository; no secrets in CLI")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--provision", action="store_true")
    modes.add_argument("--check", action="store_true")
    args = parser.parse_args()
    try:
        if not 1 <= args.port <= 65535:
            raise ValueError("invalid port")
        config = load_config(args.config) if args.config else environment_config(os.environ)
        intake = intake_from_config(args.db, config)
        if args.provision:
            intake.provision()
            return
        with closing(intake.connect()):
            pass
        if args.check:
            print("Shadow intake configuration and existing database verified.")
            return
        with IntakeServer(("127.0.0.1", args.port), intake) as server:
            print("Shadow intake loopback listener ready.", flush=True)
            server.serve_forever()
    except (KeyError, TypeError, ValueError, RecursionError, sqlite3.Error, OSError):
        raise SystemExit("Shadow intake unavailable; check private configuration and database.") from None


if __name__ == "__main__":
    main()

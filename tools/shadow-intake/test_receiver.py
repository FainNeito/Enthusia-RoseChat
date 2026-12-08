from pathlib import Path
import hashlib
import json
import sqlite3
import tempfile
import unittest
import uuid
from contextlib import closing
from unittest.mock import patch

from receiver import Intake, mac, MAX_AGE_MS, RETENTION_MS

SEND = bytes([2]) * 32
RECEIPT = bytes([3]) * 32
NOW = 1796558400000


def row(**changes):
    return {
        "event_id": str(uuid.uuid4()), "scope": "fixture", "channel": "global",
        "occurred_ms": NOW, "speaker": "a" * 32, "text": "synthetic hello",
        "source": "minecraft_public_attempt",
    } | changes


def body(*rows):
    return json.dumps(rows, separators=(",", ":")).encode()


class IntakeTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.path = Path(self.directory.name) / "fixture.sqlite"
        self.intake = Intake(self.path, "fixture", "global", SEND, RECEIPT)
        self.intake.provision()

    def accept(self, raw):
        return self.intake.accept(raw, mac(SEND, "shadow-batch-v1", raw), NOW)

    def count(self):
        with closing(sqlite3.connect(self.path)) as db, db:
            return db.execute("SELECT COUNT(*) FROM events").fetchone()[0]

    def test_commit_receipt_and_restart_idempotence(self):
        raw = body(row(), row())
        expected = mac(RECEIPT, "shadow-committed-v1", hashlib.sha256(raw).hexdigest().encode())
        self.assertEqual(expected, self.accept(raw))
        self.assertEqual(2, self.count())
        self.intake = Intake(self.path, "fixture", "global", SEND, RECEIPT)
        self.assertEqual(expected, self.accept(raw))
        self.assertEqual(2, self.count())
        with closing(sqlite3.connect(self.path)) as db, db:
            self.assertEqual(0, db.execute("SELECT SUM(training_approved) FROM events").fetchone()[0])

    def test_conflict_rolls_back_entire_batch(self):
        event = row()
        self.accept(body(event))
        with self.assertRaises(ValueError):
            self.accept(body(row(), event | {"text": "conflicting synthetic content"}))
        self.assertEqual(1, self.count())

    def test_wrong_key_binding_origin_and_duplicate_field(self):
        raw = body(row())
        with self.assertRaises(PermissionError):
            self.intake.accept(raw, "0" * 64, NOW)
        for candidate in (row(channel="staff"), row(scope="other"), row(source="discord"),
                          row(occurred_ms=NOW-MAX_AGE_MS-60_001), row(occurred_ms=NOW+60_001),
                          row(speaker="actual-name"), row(occurred_ms=True)):
            with self.assertRaises(ValueError):
                self.accept(body(candidate))
        bad = raw.replace(b'"text":', b'"text":"duplicate","text":', 1)
        with self.assertRaises(ValueError):
            self.accept(bad)
        self.assertEqual(0, self.count())

    def test_storage_failure_never_acknowledges(self):
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("CREATE TRIGGER fail BEFORE INSERT ON events BEGIN SELECT RAISE(ABORT,'fixture'); END")
        with self.assertRaises(sqlite3.Error):
            self.accept(body(row()))
        self.assertEqual(0, self.count())

    def test_cap_rolls_back_and_retention(self):
        with patch("receiver.MAX_ROWS", 1):
            with self.assertRaises(OverflowError):
                self.accept(body(row(), row()))
            self.assertEqual(0, self.count())
            self.accept(body(row()))
            with self.assertRaises(OverflowError):
                self.accept(body(row()))
        self.assertEqual(1, self.count())
        self.assertEqual(1, self.intake.purge(NOW+RETENTION_MS+1))
        self.assertEqual(0, self.count())

    def test_missing_database_and_wrong_binding_fail_closed(self):
        with self.assertRaises(FileExistsError):
            self.intake.provision()
        wrong = Intake(self.path, "other", "global", SEND, RECEIPT)
        with self.assertRaises(ValueError):
            wrong.connect()
        missing = self.path.with_name("missing.sqlite")
        with self.assertRaises(sqlite3.Error):
            Intake(missing, "fixture", "global", SEND, RECEIPT).connect()
        self.assertFalse(missing.exists())


if __name__ == "__main__":
    unittest.main()

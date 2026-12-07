from contextlib import closing
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
import uuid

from receiver import Intake, mac, RETENTION_MS
from review_export import export

NOW = 1796558400000


class ReviewExportTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.db, self.cfg, self.selection, self.output = (
            self.root / name for name in ("fixture.sqlite", "config.json", "selected.json", "review.jsonl"))
        self.cfg.write_text(json.dumps(dict(notice_confirmed=True, scope="fixture", channel="global",
                                          send_key="02"*32, receipt_key="03"*32)))
        self.intake = Intake(self.db, "fixture", "global", bytes([2])*32, bytes([3])*32)
        self.intake.provision()

    def row(self, stamp, speaker="a", **extra):
        return dict(event_id=str(uuid.uuid4()), scope="fixture", channel="global", occurred_ms=stamp,
                    speaker=speaker*32, text="synthetic public attempt", source="minecraft_public_attempt") | extra

    def store(self, *rows):
        raw = json.dumps(rows).encode()
        self.intake.accept(raw, mac(bytes([2])*32, "shadow-batch-v1", raw), NOW)

    def run_export(self, *rows, now=NOW):
        self.selection.write_text(json.dumps([r["event_id"] for r in rows]))
        return export(self.db, self.cfg, self.selection, self.output, now)

    def test_target_last_only_unambiguous_past_context(self):
        old = self.row(NOW-120_001)
        first = self.row(NOW-500)
        tie_a, tie_b = self.row(NOW-400), self.row(NOW-400, "b")
        second = self.row(NOW-200, "b")
        target = self.row(NOW)
        same = self.row(NOW, "b")
        future = self.row(NOW+1)
        self.store(old, first, tie_a, tie_b, second, target, same, future)
        result = self.run_export(target)
        data = json.loads(self.output.read_text())
        self.assertEqual([first["event_id"], second["event_id"], target["event_id"]],
                         [r["origin_event_id"] for r in data["context"]])
        self.assertEqual(["P1", "P2", "P1"], [r["actor"] for r in data["context"]])
        self.assertEqual("minecraft_public", data["channel_kind"])
        self.assertFalse(result["training_approved"])
        self.assertFalse(result["permission_manifest_created"])
        self.assertFalse(result["publication_verified"])
        self.assertFalse(result["context_complete_verified"])
        with closing(sqlite3.connect(self.db)) as db:
            self.assertEqual((8, 0), db.execute("SELECT COUNT(*), SUM(training_approved) FROM events").fetchone())

    def test_context_bounded_and_new_file_only(self):
        rows = [self.row(NOW-1000+i) for i in range(20)]
        self.store(*rows)
        self.run_export(rows[-1])
        self.assertEqual(12, len(json.loads(self.output.read_text())["context"]))
        before = self.output.read_bytes()
        with self.assertRaises(ValueError):
            self.run_export(rows[0])
        self.assertEqual(before, self.output.read_bytes())

    def test_corrupt_digest_and_scope_refused(self):
        row = self.row(NOW)
        self.store(row)
        with closing(sqlite3.connect(self.db)) as db, db:
            db.execute("UPDATE events SET digest='wrong'")
        with self.assertRaises(ValueError):
            self.run_export(row)
        self.assertFalse(self.output.exists())

    def test_expired_missing_or_duplicate_target_refused(self):
        row = self.row(NOW)
        self.store(row)
        for targets, when in (((row,), NOW+RETENTION_MS+1), ((self.row(NOW),), NOW), ((row,row),NOW)):
            with self.assertRaises(ValueError):
                self.run_export(*targets, now=when)
            self.assertFalse(self.output.exists())


if __name__ == "__main__":
    unittest.main()

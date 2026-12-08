"""Disposable Java sender -> Python receiver restart test. Run after Gradle testClasses."""
import contextlib
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
import sqlite3

from receiver import Intake

ROOT = Path(__file__).resolve().parents[2]
SEND = bytes([2]) * 32
RECEIPT = bytes([3]) * 32
CLASSES = [ROOT / "build/classes/java/main", ROOT / "build/classes/java/test"]
GSON = list((Path.home() / ".gradle/caches/modules-2/files-2.1/com.google.code.gson/gson/2.11.0")
            .rglob("gson-2.11.0.jar"))
assert len(GSON) == 1 and all(p.is_dir() for p in CLASSES), "Compile Gradle testClasses first."
CP = os.pathsep.join(str(p) for p in CLASSES + GSON)


def java(spool, port, mode):
    result = subprocess.run(
        ["java", "-cp", CP, "dev.rosewood.rosechat.shadow.ShadowCaptureFixture", str(spool), str(port), mode],
        cwd=ROOT, capture_output=True, text=True, timeout=20, check=True,
    )
    return tuple(map(int, result.stdout.strip().split()))


@contextlib.contextmanager
def server(db, port, lose_receipt):
    # Test-only separate receiver process, with real intake storage and one
    # deliberate post-commit failure before returning the authenticated receipt.
    code = """
import sys
from receiver import Intake, IntakeServer
intake = Intake(sys.argv[1], 'fixture', 'global', bytes([2])*32, bytes([3])*32)
if sys.argv[3] == 'lost':
    accept = intake.accept
    def lost(*args, **kwargs):
        accept(*args, **kwargs)
        raise OSError('synthetic lost receipt')
    intake.accept = lost
with IntakeServer(('127.0.0.1', int(sys.argv[2])), intake) as server:
    print('ready', flush=True)
    server.serve_forever()
"""
    p = subprocess.Popen([sys.executable, "-c", code, str(db), str(port),
                          "lost" if lose_receipt else "normal"],
                         cwd=Path(__file__).resolve().parent, stdout=subprocess.PIPE,
                         stderr=subprocess.PIPE, text=True)
    try:
        end = time.monotonic() + 10
        while time.monotonic() < end:
            if p.poll() is not None:
                raise RuntimeError("fixture receiver exited")
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=0.2):
                    break
            except OSError:
                time.sleep(0.05)
        else:
            raise RuntimeError("fixture receiver not ready")
        yield
    finally:
        if p.poll() is None:
            p.terminate()
        p.communicate(timeout=10)


def rows(db):
    with contextlib.closing(sqlite3.connect(db)) as conn:
        return conn.execute("SELECT event_id,digest,training_approved FROM events ORDER BY event_id").fetchall()


def main():
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        spool, db = root / "spool", root / "private.sqlite"
        Intake(db, "fixture", "global", SEND, RECEIPT).provision()
        # Reserve a local port without listening: sender cannot connect.
        with socket.socket() as offline:
            offline.bind(("127.0.0.1", 0))
            port = offline.getsockname()[1]
            assert java(spool, port, "offer") == (2, 0, 1)
        assert rows(db) == []
        with server(db, port, True):
            assert java(spool, port, "drain") == (2, 0, 1)
            committed = rows(db)
            assert len(committed) == 2 and all(row[2] == 0 for row in committed)
        with server(db, port, False):
            assert java(spool, port, "drain") == (0, 2, 0)
            assert rows(db) == committed
            assert java(spool, port, "drain") == (0, 0, 0)
        print("Cross-language PASS: offline 2 queued; lost receipt 2 stored/2 queued; receiver restart 2 stored/0 queued; no duplicate or training approval.")


if __name__ == "__main__":
    main()

"""Export explicitly selected, unapproved review candidates from a private intake DB.

No live listener, model calls, training approval or permission manifest generation.
A separate custodian must inspect and approve the exact export before review.
"""
import argparse
from contextlib import closing
from datetime import datetime, UTC
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import time
import uuid

from receiver import load_config, intake_from_config, strict_object, validate_row, RETENTION_MS

ROOT = Path(__file__).resolve().parents[2]
LIMIT = 200
CONTEXT_MS = 120_000


def private_path(path, existing=True):
    path = Path(path)
    if not path.is_absolute() or any(p.is_symlink() for p in (path, *path.parents)):
        raise ValueError("absolute private path required")
    resolved = path.resolve()
    if resolved.is_relative_to(ROOT) or any((p / ".git").exists() for p in resolved.parents):
        raise ValueError("private path outside all worktrees required")
    if existing and not resolved.is_file():
        raise ValueError("existing private file required")
    return resolved


def utc_ms(value):
    return datetime.fromtimestamp(value / 1000, UTC).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def read_selection(path):
    with private_path(path).open("rb") as f:
        raw = f.read(16385)
    if len(raw) > 16384:
        raise ValueError("selection too large")
    ids = json.loads(raw, object_pairs_hook=strict_object)
    if not isinstance(ids, list) or not 1 <= len(ids) <= LIMIT:
        raise ValueError("invalid selection")
    if any(not isinstance(x, str) or str(uuid.UUID(x)) != x for x in ids) or len(set(ids)) != len(ids):
        raise ValueError("invalid selected IDs")
    return ids


def record(raw, intake, now):
    event, stamp, payload, digest, approved = raw
    if approved != 0 or hashlib.sha256(payload.encode("ascii")).hexdigest() != digest:
        raise ValueError("invalid stored candidate")
    row = json.loads(payload, object_pairs_hook=strict_object)
    # Collector's accepted age can be shorter than the review retention. Validate
    # each historic row at its own event time after checking the current retention.
    if type(stamp) is not int or not now - RETENTION_MS <= stamp <= now + 60_000:
        raise ValueError("expired or future candidate")
    validate_row(row, intake.scope, intake.channel, stamp)
    if row["event_id"] != event or row["occurred_ms"] != stamp:
        raise ValueError("stored metadata mismatch")
    if len(row["text"]) > 2000:
        raise ValueError("candidate text outside review limit")
    return row


def case(db, intake, event, now):
    target = db.execute(
        "SELECT event_id,occurred_ms,payload,digest,training_approved FROM events WHERE event_id=?",
        (event,),
    ).fetchone()
    if target is None:
        raise ValueError("selected target missing")
    t = record(target, intake, now)
    stamp = t["occurred_ms"]
    # Same-millisecond ordering is not known. Do not use ties as prior context.
    prior = db.execute(
        "SELECT event_id,occurred_ms,payload,digest,training_approved FROM events "
        "WHERE occurred_ms>=? AND occurred_ms<? ORDER BY occurred_ms DESC,event_id DESC LIMIT 12",
        (max(now - RETENTION_MS, stamp - CONTEXT_MS), stamp),
    ).fetchall()
    # Remove any ambiguous ordering group including a tie at the context boundary.
    counts = {}
    for r in prior:
        counts[r[1]] = counts.get(r[1], 0) + 1
    if len(prior) == 12:
        counts[prior[-1][1]] = 2
    ordered = [record(r, intake, now) for r in reversed(prior) if counts[r[1]] == 1] + [t]
    aliases = {}
    context = []
    for r in ordered:
        alias = aliases.setdefault(r["speaker"], "P" + str(len(aliases) + 1))
        context.append(dict(time=utc_ms(r["occurred_ms"]), actor=alias, text=r["text"],
                            origin_event_id=r["event_id"]))
    return dict(source_id=intake.scope, channel_id=intake.channel,
                channel_kind="minecraft_public", origin_event_id=event,
                target_time=utc_ms(stamp), context=context)


def export(db_path, config_path, selection_path, output, now=None):
    db_path, config_path = private_path(db_path), private_path(config_path)
    output = private_path(output, False)
    if output.exists() or not output.parent.is_dir():
        raise ValueError("unused private output required")
    selected = read_selection(selection_path)
    intake = intake_from_config(db_path, load_config(config_path))
    now = int(time.time() * 1000) if now is None else now
    with closing(sqlite3.connect(db_path.as_uri() + "?mode=ro", uri=True, timeout=2)) as db:
        db.execute("PRAGMA query_only=ON")
        db.execute("BEGIN")
        if db.execute("SELECT fingerprint FROM binding WHERE id=1").fetchone() != (intake.binding,):
            raise ValueError("source binding mismatch")
        rows = [case(db, intake, event, now) for event in selected]
    data = b"".join(json.dumps(row, ensure_ascii=True, separators=(",", ":")).encode("ascii") + b"\n"
                    for row in rows)
    if len(data) > 4 * 1024 * 1024 or any(len(line) > 36000 for line in data.splitlines()):
        raise ValueError("review export exceeds intake limits")
    fd = os.open(output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    return dict(status="PRIVATE_UNAPPROVED_REVIEW_CANDIDATES", cases=len(rows),
                source_sha256=hashlib.sha256(data).hexdigest(), training_approved=False,
                model_inference_performed=False, publication_verified=False,
                context_complete_verified=False, permission_manifest_created=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("db", "config", "selection", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        print(json.dumps(export(args.db, args.config, args.selection, args.output), sort_keys=True))
    except (OSError, ValueError, TypeError, KeyError, sqlite3.Error, RecursionError):
        raise SystemExit("Review export refused; check private inputs and independent source review.") from None


if __name__ == "__main__":
    main()

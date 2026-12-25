"""SQLite store: the server's copy of tasks (for parse context and multi-device sync) and the conflict log.

The phone stays the source of truth for alarms; this copy only exists so sync and update/delete parsing work.
"""

from __future__ import annotations

import json
import sqlite3
import threading
import time
from pathlib import Path
from typing import Any

from .schemas import Conflict, SyncRequest, SyncResponse, TaskRecord

SCHEMA = """
CREATE TABLE IF NOT EXISTS tasks (
    uid         TEXT PRIMARY KEY,
    data        TEXT    NOT NULL,
    updated_utc INTEGER NOT NULL,
    deleted     INTEGER NOT NULL DEFAULT 0,
    device_id   TEXT    NOT NULL,
    seq         INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS tasks_seq ON tasks(seq);
CREATE TABLE IF NOT EXISTS conflicts (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    uid           TEXT    NOT NULL,
    reason        TEXT    NOT NULL,
    winner_device TEXT    NOT NULL,
    loser_device  TEXT    NOT NULL,
    winner        TEXT    NOT NULL,
    loser         TEXT    NOT NULL,
    at_utc        INTEGER NOT NULL
);
"""

ACTIVE_STATUSES = ("PENDING", "SNOOZED")


class Store:
    def __init__(self, path: Path | str):
        self._db = sqlite3.connect(str(path), check_same_thread=False, isolation_level=None)
        self._db.row_factory = sqlite3.Row
        self._db.execute("PRAGMA journal_mode=WAL")
        self._db.executescript(SCHEMA)
        self._lock = threading.Lock()

    def active_tasks(self) -> list[dict[str, Any]]:
        """Non-deleted, still-pending tasks: what update/delete requests can refer to."""
        with self._lock:
            rows = self._db.execute("SELECT uid, data FROM tasks WHERE deleted = 0").fetchall()
        out = []
        for r in rows:
            data = json.loads(r["data"])
            if data.get("status", "PENDING") in ACTIVE_STATUSES:
                out.append({**data, "uid": r["uid"]})
        out.sort(key=lambda t: str(t.get("local_time", "")))
        return out

    def conflicts(self, limit: int = 50) -> list[Conflict]:
        with self._lock:
            rows = self._db.execute("SELECT * FROM conflicts ORDER BY id DESC LIMIT ?", (limit,)).fetchall()
        return [
            Conflict(
                id=r["id"], uid=r["uid"], reason=r["reason"], winner_device=r["winner_device"],
                loser_device=r["loser_device"], winner=json.loads(r["winner"]), loser=json.loads(r["loser"]),
                at_utc=r["at_utc"],
            )
            for r in rows
        ]

    def sync(self, req: SyncRequest, now_ms: int | None = None) -> SyncResponse:
        """Last-write-wins on each record's updated_utc (ties broken by device_id), with a conflict log."""
        now_ms = now_ms or int(time.time() * 1000)
        with self._lock:
            db = self._db
            db.execute("BEGIN IMMEDIATE")
            try:
                seq = db.execute("SELECT COALESCE(MAX(seq), 0) FROM tasks").fetchone()[0]
                written: set[str] = set()
                send_back: set[str] = set()
                conflicts = 0
                for rec in req.changes:
                    cur = db.execute("SELECT * FROM tasks WHERE uid = ?", (rec.uid,)).fetchone()
                    payload = json.dumps(rec.data, sort_keys=True, ensure_ascii=False)
                    if cur is None:
                        seq += 1
                        db.execute(
                            "INSERT INTO tasks(uid, data, updated_utc, deleted, device_id, seq) VALUES (?,?,?,?,?,?)",
                            (rec.uid, payload, rec.updated_utc, int(rec.deleted), req.device_id, seq),
                        )
                        written.add(rec.uid)
                        continue
                    if cur["data"] == payload and bool(cur["deleted"]) == rec.deleted:
                        continue  # same content (e.g. an echo of what this device received earlier)
                    incoming_wins = rec.updated_utc > cur["updated_utc"] or (
                        rec.updated_utc == cur["updated_utc"] and req.device_id > cur["device_id"]
                    )
                    # The server copy changed on another device since this device last synced.
                    concurrent = cur["seq"] > req.cursor and cur["device_id"] != req.device_id
                    incoming = {"updated_utc": rec.updated_utc, "deleted": rec.deleted, "data": rec.data}
                    current = {
                        "updated_utc": cur["updated_utc"], "deleted": bool(cur["deleted"]),
                        "data": json.loads(cur["data"]),
                    }
                    if incoming_wins:
                        seq += 1
                        db.execute(
                            "UPDATE tasks SET data=?, updated_utc=?, deleted=?, device_id=?, seq=? WHERE uid=?",
                            (payload, rec.updated_utc, int(rec.deleted), req.device_id, seq, rec.uid),
                        )
                        written.add(rec.uid)
                        if concurrent:
                            conflicts += 1
                            self._log(rec.uid, "edited on two devices; newer edit kept",
                                      req.device_id, cur["device_id"], incoming, current, now_ms)
                    else:
                        conflicts += 1
                        send_back.add(rec.uid)
                        self._log(rec.uid, "older edit discarded; newer server copy kept",
                                  cur["device_id"], req.device_id, current, incoming, now_ms)
                rows = db.execute("SELECT * FROM tasks WHERE seq > ? ORDER BY seq", (req.cursor,)).fetchall()
                out = {r["uid"]: r for r in rows if r["uid"] not in written}
                for uid in send_back - out.keys():
                    out[uid] = db.execute("SELECT * FROM tasks WHERE uid = ?", (uid,)).fetchone()
                db.execute("COMMIT")
            except BaseException:
                db.execute("ROLLBACK")
                raise
        changes = [
            TaskRecord(uid=r["uid"], updated_utc=r["updated_utc"], deleted=bool(r["deleted"]), data=json.loads(r["data"]))
            for r in out.values()
        ]
        return SyncResponse(cursor=seq, changes=changes, conflicts=conflicts)

    def _log(self, uid: str, reason: str, winner_dev: str, loser_dev: str,
             winner: dict[str, Any], loser: dict[str, Any], now_ms: int) -> None:
        self._db.execute(
            "INSERT INTO conflicts(uid, reason, winner_device, loser_device, winner, loser, at_utc) VALUES (?,?,?,?,?,?,?)",
            (uid, reason, winner_dev, loser_dev, json.dumps(winner, ensure_ascii=False),
             json.dumps(loser, ensure_ascii=False), now_ms),
        )

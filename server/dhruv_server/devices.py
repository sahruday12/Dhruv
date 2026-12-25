"""Device keys and request signatures (Phase 4 owner gate).

Each phone holds an EC P-256 key in the Android Keystore, usable only after the owner authenticated
(fingerprint / device unlock). The phone registers the public key once (with the bearer token), then signs
every request. The server checks the signature, a timestamp window and a one-time nonce, so a stolen
bearer token alone is useless and a captured request can't be replayed.

Canonical string signed by the phone (UTF-8):
    METHOD \n PATH_WITH_QUERY \n TIMESTAMP_MS \n NONCE \n SHA256_HEX(BODY)
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import sqlite3
import threading
import time
from dataclasses import dataclass
from pathlib import Path

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.serialization import load_der_public_key

MAX_SKEW_MS = 5 * 60_000
NONCE_TTL_MS = 2 * MAX_SKEW_MS

SCHEMA = """
CREATE TABLE IF NOT EXISTS devices (
    device_id     TEXT PRIMARY KEY,
    public_key    TEXT    NOT NULL,
    label         TEXT    NOT NULL,
    registered_at INTEGER NOT NULL,
    last_seen     INTEGER,
    revoked       INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS nonces (
    nonce   TEXT PRIMARY KEY,
    seen_at INTEGER NOT NULL
);
"""


class SignatureError(Exception):
    pass


@dataclass(frozen=True)
class Device:
    device_id: str
    label: str
    registered_at: int
    last_seen: int | None
    revoked: bool


def canonical(method: str, path: str, timestamp: str, nonce: str, body: bytes) -> bytes:
    return "\n".join([method.upper(), path, timestamp, nonce, hashlib.sha256(body).hexdigest()]).encode()


def load_public_key(b64: str) -> ec.EllipticCurvePublicKey:
    try:
        key = load_der_public_key(base64.b64decode(b64, validate=True))
    except (ValueError, binascii.Error) as e:
        raise SignatureError("public_key must be base64 DER (X.509 SubjectPublicKeyInfo)") from e
    if not isinstance(key, ec.EllipticCurvePublicKey) or key.curve.name != "secp256r1":
        raise SignatureError("public_key must be an EC P-256 key")
    return key


class DeviceRegistry:
    def __init__(self, path: Path | str):
        self._db = sqlite3.connect(str(path), check_same_thread=False, isolation_level=None)
        self._db.execute("PRAGMA journal_mode=WAL")
        self._db.executescript(SCHEMA)
        self._lock = threading.Lock()

    def register(self, device_id: str, public_key_b64: str, label: str, now_ms: int | None = None) -> None:
        load_public_key(public_key_b64)  # validate
        now_ms = now_ms or int(time.time() * 1000)
        with self._lock:
            self._db.execute(
                "INSERT INTO devices(device_id, public_key, label, registered_at, revoked) VALUES (?,?,?,?,0) "
                "ON CONFLICT(device_id) DO UPDATE SET public_key=excluded.public_key, label=excluded.label, "
                "registered_at=excluded.registered_at, revoked=0",
                (device_id, public_key_b64, label, now_ms),
            )

    def revoke(self, device_id: str) -> bool:
        with self._lock:
            cur = self._db.execute("UPDATE devices SET revoked=1 WHERE device_id=?", (device_id,))
        return cur.rowcount > 0

    def list(self) -> list[Device]:
        with self._lock:
            rows = self._db.execute(
                "SELECT device_id, label, registered_at, last_seen, revoked FROM devices ORDER BY registered_at"
            ).fetchall()
        return [Device(r[0], r[1], r[2], r[3], bool(r[4])) for r in rows]

    def verify(self, *, device_id: str, timestamp: str, nonce: str, signature_b64: str,
               method: str, path: str, body: bytes, now_ms: int | None = None) -> None:
        """Raises SignatureError unless the request is signed by a registered, non-revoked device."""
        now_ms = now_ms or int(time.time() * 1000)
        if not (device_id and timestamp and nonce and signature_b64):
            raise SignatureError("Missing signature headers")
        try:
            ts = int(timestamp)
        except ValueError as e:
            raise SignatureError("Bad timestamp") from e
        if abs(now_ms - ts) > MAX_SKEW_MS:
            raise SignatureError("Request timestamp is too far from the server clock")
        if not 16 <= len(nonce) <= 64:
            raise SignatureError("Bad nonce")
        with self._lock:
            row = self._db.execute("SELECT public_key, revoked FROM devices WHERE device_id=?", (device_id,)).fetchone()
        if row is None:
            raise SignatureError("Unknown device: register this phone first")
        if row[1]:
            raise SignatureError("This device was revoked")
        try:
            signature = base64.b64decode(signature_b64, validate=True)
            load_public_key(row[0]).verify(
                signature, canonical(method, path, timestamp, nonce, body), ec.ECDSA(hashes.SHA256())
            )
        except (InvalidSignature, ValueError, binascii.Error) as e:
            raise SignatureError("Bad signature") from e
        with self._lock:
            self._db.execute("DELETE FROM nonces WHERE seen_at < ?", (now_ms - NONCE_TTL_MS,))
            try:
                self._db.execute("INSERT INTO nonces(nonce, seen_at) VALUES (?,?)", (f"{device_id}:{nonce}", now_ms))
            except sqlite3.IntegrityError as e:
                raise SignatureError("Replayed request (nonce already used)") from e
            self._db.execute("UPDATE devices SET last_seen=? WHERE device_id=?", (now_ms, device_id))

"""Server tests. A fake LLM stands in for Gemini, so these run offline and without an API key."""

from __future__ import annotations

import base64
import json
import secrets
import time
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from dhruv_server import rrule as rr
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from dhruv_server.config import Settings
from dhruv_server.devices import canonical
from dhruv_server.main import create_app
from dhruv_server.prompt import build_user_message, strip_wake_phrase
from dhruv_server.resolve import resolve
from dhruv_server.schemas import LlmResult, ParseRequest, SyncRequest, TaskRecord
from dhruv_server.store import Store

TOKEN = "test-token-0123456789abcdef"
# Saturday 19 Dec 2026, 07:40 in Kolkata.
REQ = ParseRequest(text="x", device_tz="Asia/Kolkata", local_iso="2026-12-19T07:40:00", origin_tz="Asia/Kolkata")
NY_REQ = ParseRequest(text="x", device_tz="America/New_York", local_iso="2026-12-18T21:10:00", origin_tz="Asia/Kolkata")


def llm(**kw) -> LlmResult:
    return LlmResult(**kw)


class FakeLlm:
    def __init__(self, reply: dict | str):
        self.reply = reply
        self.calls: list[str] = []

    async def generate_json(self, system, user, schema):
        self.calls.append(user)
        return self.reply if isinstance(self.reply, str) else json.dumps(self.reply)

    async def transcribe(self, wav):
        self.calls.append(f"wav:{len(wav)}")
        return "amber falcon river remind me to call mom"


class Phone:
    """Plays the Android app: an EC P-256 key (the Keystore key in the app) that signs every request."""

    def __init__(self, device_id="phone-0001"):
        self.device_id = device_id
        self.key = ec.generate_private_key(ec.SECP256R1())
        self.public_b64 = base64.b64encode(self.key.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()

    def headers(self, method, path, body: bytes, *, ts=None, nonce=None):
        ts = str(ts if ts is not None else int(time.time() * 1000))
        nonce = nonce or secrets.token_urlsafe(16)
        sig = self.key.sign(canonical(method, path, ts, nonce, body), ec.ECDSA(hashes.SHA256()))
        return {"X-Dhruv-Device": self.device_id, "X-Dhruv-Time": ts, "X-Dhruv-Nonce": nonce,
                "X-Dhruv-Signature": base64.b64encode(sig).decode()}


class SignedClient:
    """TestClient wrapper: requests carrying the bearer token are also signed by the registered phone."""

    def __init__(self, client: TestClient, phone: Phone | None):
        self.raw, self.phone = client, phone

    def _send(self, method, path, json_body=None, headers=None, sign=True):
        body = b"" if json_body is None else json.dumps(json_body).encode()
        h = dict(headers or {})
        if json_body is not None:
            h["Content-Type"] = "application/json"
        if sign and self.phone and "Authorization" in h:
            h.update(self.phone.headers(method, path, body))
        return self.raw.request(method, path, content=body or None, headers=h)

    def post(self, path, json=None, headers=None, sign=True):
        return self._send("POST", path, json, headers, sign)

    def get(self, path, headers=None, sign=True):
        return self._send("GET", path, None, headers, sign)

    def delete(self, path, headers=None, sign=True):
        return self._send("DELETE", path, None, headers, sign)


@pytest.fixture
def make_client(tmp_path: Path):
    def make(reply: dict | str, register=True):
        fake = FakeLlm(reply)
        settings = Settings(token=TOKEN, gemini_api_key="", gemini_models=["fake"], db_path=tmp_path / "t.sqlite3")
        raw = TestClient(create_app(settings, fake))
        phone = Phone()
        if register:
            r = raw.post("/devices/register", json={"device_id": phone.device_id, "public_key": phone.public_b64},
                         headers={"Authorization": f"Bearer {TOKEN}"})
            assert r.status_code == 200, r.text
        return SignedClient(raw, phone), fake
    return make


AUTH = {"Authorization": f"Bearer {TOKEN}"}
CALL_MOM_TEXT = "Hey Dhruv, remind me to call Mom every Sunday at 9 PM"
CALL_MOM_LLM = {
    "kind": "action", "op": "create", "title": "Call Mom", "date": "2026-12-20", "time": "21:00",
    "tz_policy": "fixed_instant", "anchor_tz": "Asia/Kolkata", "rrule": "FREQ=WEEKLY;BYDAY=SU",
}


# --- the Phase 3 "done when" phrase ----------------------------------------------------------------

def test_call_mom_every_sunday_end_to_end(make_client):
    client, fake = make_client(CALL_MOM_LLM)
    body = {"text": CALL_MOM_TEXT, "device_tz": "Asia/Kolkata", "local_iso": "2026-12-19T07:40:00", "origin_tz": "Asia/Kolkata"}
    r = client.post("/parse", json=body, headers=AUTH)
    assert r.status_code == 200, r.text
    out = r.json()
    assert out["kind"] == "action"
    assert out["heard"] == "remind me to call Mom every Sunday at 9 PM"
    task = out["action"]["task"]
    assert task == {
        "title": "Call Mom", "local_time": "2026-12-20T21:00", "tz_policy": "FIXED_INSTANT",
        "anchor_tz": "Asia/Kolkata", "rrule": "FREQ=WEEKLY;BYDAY=SU", "escalation_minutes": None,
    }
    assert out["action"]["summary"] == "New: “Call Mom” — every Sunday at 9:00 PM IST, from Sun 20 Dec (fixed to Asia/Kolkata time)"
    # The wake phrase never reaches the model; the context has now, zones and the weekday.
    assert "Hey Dhruv" not in fake.calls[0]
    assert "2026-12-19T07:40 (Saturday)" in fake.calls[0]


def test_wake_phrase_variants():
    assert strip_wake_phrase("Hey Dhruv, remind me") == "remind me"
    assert strip_wake_phrase("ok dhruv: list today") == "list today"
    assert strip_wake_phrase("Dhruv remind me") == "remind me"
    assert strip_wake_phrase("remind Dhruv's mom") == "remind Dhruv's mom"


# --- validation turns bad or ambiguous output into questions ---------------------------------------

def test_model_clarification_is_passed_through():
    out = resolve(llm(kind="clarify", question="What time?"), REQ, "remind me to call mom", [])
    assert out.kind == "clarify" and out.question == "What time?"


def test_missing_time_asks():
    out = resolve(llm(kind="action", op="create", title="Call Mom"), REQ, "h", [])
    assert out.kind == "clarify" and "What time" in out.question


def test_past_one_off_asks_instead_of_creating():
    out = resolve(llm(kind="action", op="create", title="Gym", date="2026-12-19", time="06:00"), REQ, "h", [])
    assert out.kind == "clarify" and "already passed" in out.question


def test_one_off_without_date_rolls_to_tomorrow_when_time_passed():
    out = resolve(llm(kind="action", op="create", title="Gym", time="06:00"), REQ, "h", [])
    assert out.action.task.local_time == "2026-12-20T06:00"


def test_unsupported_rrule_asks():
    out = resolve(llm(kind="action", op="create", title="Pay rent", time="09:00", rrule="FREQ=YEARLY"), REQ, "h", [])
    assert out.kind == "clarify" and "daily, weekly" in out.question


def test_bad_zone_asks():
    out = resolve(llm(kind="action", op="create", title="Call", time="09:00", tz_policy="fixed_instant",
                      anchor_tz="Mars/Base"), REQ, "h", [])
    assert out.kind == "clarify"


def test_follow_user_is_anchored_to_device_zone_whatever_model_says():
    out = resolve(llm(kind="action", op="create", title="Gym", date="2026-12-19", time="07:30",
                      tz_policy="follow_user", anchor_tz="Europe/London"), NY_REQ, "h", [])
    assert out.action.task.anchor_tz == "America/New_York"
    assert out.action.task.tz_policy == "FOLLOW_USER"


def test_fixed_instant_past_check_uses_anchor_zone():
    # 21:10 Fri in New York = 07:40 Sat in Kolkata, so "Sat 07:00 IST" is past, "Sat 09:00 IST" is ahead.
    past = resolve(llm(kind="action", op="create", title="Call", date="2026-12-19", time="07:00",
                       tz_policy="fixed_instant"), NY_REQ, "call at 7 am IST", [])
    ahead = resolve(llm(kind="action", op="create", title="Call", date="2026-12-19", time="09:00",
                        tz_policy="fixed_instant"), NY_REQ, "call at 9 am IST", [])
    assert past.kind == "clarify"
    assert ahead.action.task.anchor_tz == "Asia/Kolkata"


EXISTING = [{
    "uid": "u-1", "title": "Call Mom", "local_time": "2026-12-20T21:00", "tz_policy": "FIXED_INSTANT",
    "anchor_tz": "Asia/Kolkata", "rrule": "FREQ=WEEKLY;BYDAY=SU", "status": "PENDING", "escalation_minutes": 5,
}]


def test_update_merges_unchanged_fields():
    out = resolve(llm(kind="action", op="update", target_uid="u-1", time="20:30"), REQ, "h", EXISTING)
    t = out.action.task
    assert (t.title, t.local_time, t.rrule, t.tz_policy, t.anchor_tz, t.escalation_minutes) == (
        "Call Mom", "2026-12-20T20:30", "FREQ=WEEKLY;BYDAY=SU", "FIXED_INSTANT", "Asia/Kolkata", 5)
    assert out.action.target_uid == "u-1"


def test_update_or_delete_of_unknown_task_asks_which():
    for op in ("update", "delete"):
        out = resolve(llm(kind="action", op=op, target_uid="nope"), REQ, "h", EXISTING)
        assert out.kind == "clarify" and "Call Mom" in out.question


def test_delete_and_list():
    d = resolve(llm(kind="action", op="delete", target_uid="u-1"), REQ, "h", EXISTING)
    assert (d.action.op, d.action.target_title) == ("delete", "Call Mom")
    lst = resolve(llm(kind="action", op="list"), REQ, "h", [])
    assert (lst.action.list_from, lst.action.list_to) == ("2026-12-19", "2026-12-25")


def test_context_lists_existing_tasks():
    msg = build_user_message(REQ, "delete call mom", EXISTING)
    assert '"uid": "u-1"' in msg and '"ORIGIN_TZ": "Asia/Kolkata"' in msg


# --- RRULE subset matches the app ------------------------------------------------------------------

def test_rrule_canonical_and_describe():
    assert rr.canonical("RRULE:freq=weekly;byday=fr,mo;wkst=mo") == "FREQ=WEEKLY;BYDAY=MO,FR"
    assert rr.canonical("FREQ=DAILY;INTERVAL=1") == "FREQ=DAILY"
    assert rr.canonical("") is None
    for bad in ("FREQ=YEARLY", "FREQ=DAILY;COUNT=3", "FREQ=DAILY;BYDAY=MO", "INTERVAL=2"):
        with pytest.raises(rr.RruleError):
            rr.canonical(bad)
    assert rr.describe("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR") == "every weekday"
    assert rr.describe("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO") == "every 2 weeks on Monday"


# --- API: auth, bad model output, health -----------------------------------------------------------

def test_auth_required(make_client):
    client, _ = make_client(CALL_MOM_LLM)
    body = {"text": "hi", "device_tz": "Asia/Kolkata", "local_iso": "2026-12-19T07:40:00", "origin_tz": "Asia/Kolkata"}
    assert client.post("/parse", json=body).status_code == 401
    assert client.post("/parse", json=body, headers={"Authorization": "Bearer wrong"}).status_code == 401
    assert client.post("/sync", json={"device_id": "a"}).status_code == 401
    assert client.get("/health").json()["ok"] is True


def test_invalid_model_json_becomes_clarification(make_client):
    client, _ = make_client("not json")
    body = {"text": "hi", "device_tz": "Asia/Kolkata", "local_iso": "2026-12-19T07:40:00", "origin_tz": "Asia/Kolkata"}
    out = client.post("/parse", json=body, headers=AUTH).json()
    assert out["kind"] == "clarify"


def test_bad_request_zone_rejected(make_client):
    client, _ = make_client(CALL_MOM_LLM)
    body = {"text": "hi", "device_tz": "+05:30", "local_iso": "2026-12-19T07:40:00", "origin_tz": "Asia/Kolkata"}
    assert client.post("/parse", json=body, headers=AUTH).status_code == 422


def test_parse_uses_synced_tasks_for_delete(make_client):
    client, _ = make_client({"kind": "action", "op": "delete", "target_uid": "u-1"})
    rec = {"uid": "u-1", "updated_utc": 1, "data": {k: v for k, v in EXISTING[0].items() if k != "uid"}}
    client.post("/sync", json={"device_id": "phone", "changes": [rec]}, headers=AUTH)
    body = {"text": "delete call mom", "device_tz": "Asia/Kolkata", "local_iso": "2026-12-19T07:40:00", "origin_tz": "Asia/Kolkata"}
    out = client.post("/parse", json=body, headers=AUTH).json()
    assert out["action"]["op"] == "delete" and out["action"]["target_title"] == "Call Mom"


# --- sync: last write wins + conflict log ----------------------------------------------------------

def rec(uid, t, title="A", deleted=False):
    return TaskRecord(uid=uid, updated_utc=t, deleted=deleted, data={} if deleted else {"title": title})


def test_sync_first_push_and_pull_to_other_device(tmp_path):
    s = Store(tmp_path / "s.db")
    r1 = s.sync(SyncRequest(device_id="phone", changes=[rec("u", 100)]))
    assert r1.changes == [] and r1.cursor == 1  # own writes aren't echoed back
    r2 = s.sync(SyncRequest(device_id="tablet", cursor=0))
    assert [c.uid for c in r2.changes] == ["u"]
    assert s.sync(SyncRequest(device_id="tablet", cursor=r2.cursor)).changes == []


def test_newer_write_wins_and_concurrent_edit_is_logged(tmp_path):
    s = Store(tmp_path / "s.db")
    s.sync(SyncRequest(device_id="phone", changes=[rec("u", 100, "Old")]))
    s.sync(SyncRequest(device_id="tablet", cursor=1, changes=[rec("u", 200, "Tablet")]))
    # Phone hasn't seen the tablet's edit (cursor 1) and edits later: phone wins, conflict logged.
    r = s.sync(SyncRequest(device_id="phone", cursor=1, changes=[rec("u", 300, "Phone")]))
    assert r.conflicts == 1
    c = s.conflicts()[0]
    assert (c.winner["data"]["title"], c.loser["data"]["title"]) == ("Phone", "Tablet")
    assert s.active_tasks() == [{"title": "Phone", "uid": "u"}]


def test_older_write_loses_and_device_gets_winner(tmp_path):
    s = Store(tmp_path / "s.db")
    s.sync(SyncRequest(device_id="tablet", changes=[rec("u", 500, "Newer")]))
    r = s.sync(SyncRequest(device_id="phone", cursor=1, changes=[rec("u", 400, "Older")]))
    assert r.conflicts == 1
    assert [(c.uid, c.data["title"]) for c in r.changes] == [("u", "Newer")]
    assert s.conflicts()[0].reason.startswith("older edit discarded")


def test_echo_of_received_record_is_not_a_conflict(tmp_path):
    s = Store(tmp_path / "s.db")
    s.sync(SyncRequest(device_id="tablet", changes=[rec("u", 500, "X")]))
    r = s.sync(SyncRequest(device_id="phone", cursor=1, changes=[rec("u", 500, "X")]))
    assert r.conflicts == 0 and s.conflicts() == []


def test_tie_is_broken_deterministically(tmp_path):
    s = Store(tmp_path / "s.db")
    s.sync(SyncRequest(device_id="a-phone", changes=[rec("u", 500, "A")]))
    s.sync(SyncRequest(device_id="b-tablet", cursor=0, changes=[rec("u", 500, "B")]))
    assert s.active_tasks()[0]["title"] == "B"


def test_deletion_tombstone_syncs_and_hides_task(tmp_path):
    s = Store(tmp_path / "s.db")
    s.sync(SyncRequest(device_id="phone", changes=[rec("u", 100)]))
    s.sync(SyncRequest(device_id="phone", cursor=1, changes=[rec("u", 200, deleted=True)]))
    assert s.active_tasks() == []
    r = s.sync(SyncRequest(device_id="tablet", cursor=0))
    assert r.changes[0].deleted is True


def test_done_tasks_are_not_targets(tmp_path):
    s = Store(tmp_path / "s.db")
    s.sync(SyncRequest(device_id="p", changes=[TaskRecord(uid="u", updated_utc=1, data={"title": "X", "status": "DONE"})]))
    assert s.active_tasks() == []


# --- model fallback -----------------------------------------------------------------------------

def test_overloaded_model_falls_back_to_next(monkeypatch):
    import asyncio
    import httpx
    from dhruv_server.llm import GeminiLlm

    seen = []

    def handler(request: httpx.Request) -> httpx.Response:
        model = request.url.path.split("/models/")[1].split(":")[0]
        seen.append(model)
        if model == "busy":
            return httpx.Response(503, json={"error": {"message": "high demand"}})
        return httpx.Response(200, json={"candidates": [{"content": {"parts": [{"text": '{"kind":"clarify"}'}]}}]})

    real = httpx.AsyncClient
    monkeypatch.setattr(httpx, "AsyncClient", lambda **kw: real(transport=httpx.MockTransport(handler), **kw))
    out = asyncio.run(GeminiLlm("k", ["busy", "ok"]).generate_json("s", "u", {}))
    assert out == '{"kind":"clarify"}' and seen == ["busy", "ok"]


def test_bad_request_does_not_fall_back(monkeypatch):
    import asyncio
    import httpx
    from dhruv_server.llm import GeminiLlm, LlmError

    seen = []

    def handler(request):
        seen.append(1)
        return httpx.Response(400, json={"error": {"message": "API key not valid"}})

    real = httpx.AsyncClient
    monkeypatch.setattr(httpx, "AsyncClient", lambda **kw: real(transport=httpx.MockTransport(handler), **kw))
    with pytest.raises(LlmError, match="API key not valid"):
        asyncio.run(GeminiLlm("k", ["a", "b"]).generate_json("s", "u", {}))
    assert seen == [1]


# --- away from home: whose 9 PM? -------------------------------------------------------------------

def test_away_from_home_fixed_time_without_zone_asks_whose_time():
    call = dict(kind="action", op="create", title="Call Mom", time="21:00", tz_policy="fixed_instant", anchor_tz="Asia/Kolkata")
    out = resolve(llm(**call), NY_REQ, "call Mom at 9 pm", [])
    assert out.kind == "clarify" and out.question == "9:00 PM your time (EST) or 9:00 PM IST?"
    # Answering (sent back as "original — answer") names the zone, so it goes through.
    ok = resolve(llm(**call, date="2026-12-19"), NY_REQ, "call Mom at 9 pm — 9 PM IST", [])
    assert ok.kind == "action" and ok.action.task.anchor_tz == "Asia/Kolkata"
    # At home there's nothing to ask.
    assert resolve(llm(**call), REQ, "call Mom at 9 pm", []).kind == "action"



# --- Phase 4: owner gate (device keys + signed requests) -------------------------------------------

PARSE_BODY = {"text": "list today", "device_tz": "Asia/Kolkata", "local_iso": "2026-12-19T07:40:00", "origin_tz": "Asia/Kolkata"}


def test_bearer_token_alone_is_not_enough(make_client):
    client, _ = make_client({"kind": "action", "op": "list"})
    r = client.post("/parse", json=PARSE_BODY, headers=AUTH, sign=False)
    assert r.status_code == 401 and "Signature" in r.json()["detail"]
    assert client.post("/parse", json=PARSE_BODY, headers=AUTH).status_code == 200


def test_unregistered_phone_is_rejected(make_client):
    client, _ = make_client({"kind": "action", "op": "list"}, register=False)
    r = client.post("/parse", json=PARSE_BODY, headers=AUTH)
    assert r.status_code == 401 and "register" in r.json()["detail"]


def test_tampered_body_and_wrong_key_are_rejected(make_client):
    client, _ = make_client({"kind": "action", "op": "list"})
    body = json.dumps(PARSE_BODY).encode()
    h = {**AUTH, "Content-Type": "application/json", **client.phone.headers("POST", "/parse", body)}
    tampered = json.dumps({**PARSE_BODY, "text": "delete everything"}).encode()
    assert client.raw.post("/parse", content=tampered, headers=h).status_code == 401
    impostor = Phone(client.phone.device_id)  # same id, different key (e.g. a cloned token on another phone)
    h2 = {**AUTH, "Content-Type": "application/json", **impostor.headers("POST", "/parse", body)}
    assert client.raw.post("/parse", content=body, headers=h2).status_code == 401


def test_replayed_request_is_rejected(make_client):
    client, _ = make_client({"kind": "action", "op": "list"})
    body = json.dumps(PARSE_BODY).encode()
    h = {**AUTH, "Content-Type": "application/json", **client.phone.headers("POST", "/parse", body)}
    assert client.raw.post("/parse", content=body, headers=h).status_code == 200
    r = client.raw.post("/parse", content=body, headers=h)
    assert r.status_code == 401 and "Replayed" in r.json()["detail"]


def test_old_timestamp_is_rejected(make_client):
    client, _ = make_client({"kind": "action", "op": "list"})
    body = json.dumps(PARSE_BODY).encode()
    old = int(time.time() * 1000) - 6 * 60_000
    h = {**AUTH, "Content-Type": "application/json", **client.phone.headers("POST", "/parse", body, ts=old)}
    r = client.raw.post("/parse", content=body, headers=h)
    assert r.status_code == 401 and "timestamp" in r.json()["detail"]


def test_reinstall_registers_new_key_and_revoked_device_is_locked_out(make_client):
    client, _ = make_client({"kind": "action", "op": "list"})
    # Reinstall = new Keystore key for the same app: registering again replaces the key; the old one stops working.
    old_phone = client.phone
    client.phone = Phone(old_phone.device_id)
    client.raw.post("/devices/register", json={"device_id": old_phone.device_id, "public_key": client.phone.public_b64}, headers=AUTH)
    assert client.post("/parse", json=PARSE_BODY, headers=AUTH).status_code == 200
    stale = SignedClient(client.raw, old_phone)
    assert stale.post("/parse", json=PARSE_BODY, headers=AUTH).status_code == 401
    # Revoke from the device list.
    assert [d["device_id"] for d in client.get("/devices", headers=AUTH).json()] == [old_phone.device_id]
    assert client.delete(f"/devices/{old_phone.device_id}", headers=AUTH).status_code == 200
    r = client.post("/parse", json=PARSE_BODY, headers=AUTH)
    assert r.status_code == 401 and "revoked" in r.json()["detail"]


def test_register_rejects_non_p256_keys(make_client):
    client, _ = make_client({"kind": "action", "op": "list"}, register=False)
    rsa_like = base64.b64encode(b"x" * 80).decode()
    r = client.raw.post("/devices/register", json={"device_id": "phone-0002", "public_key": rsa_like}, headers=AUTH)
    assert r.status_code == 422


def test_transcribe_fallback(make_client):
    client, fake = make_client({"kind": "action", "op": "list"})
    wav = b"RIFF" + b"\0" * 4 + b"WAVE" + b"\0" * 200
    r = client.post("/transcribe", json={"audio_wav_b64": base64.b64encode(wav).decode()}, headers=AUTH)
    assert r.status_code == 200 and r.json()["text"].startswith("amber falcon river")
    bad = client.post("/transcribe", json={"audio_wav_b64": base64.b64encode(b"x" * 200).decode()}, headers=AUTH)
    assert bad.status_code == 422


# --- Public tunnel hardening ---------------------------------------------------------------------------

TUNNEL = {"CF-Connecting-IP": "203.0.113.7"}


def test_no_api_docs(make_client):
    client, _ = make_client(CALL_MOM_LLM)
    for path in ("/docs", "/redoc", "/openapi.json"):
        assert client.raw.get(path).status_code == 404


def test_health_hides_details_without_token(make_client):
    client, _ = make_client(CALL_MOM_LLM)
    assert client.raw.get("/health").json() == {"ok": True}
    assert "model" in client.raw.get("/health", headers=AUTH).json()


def test_register_blocked_through_tunnel(make_client):
    client, _ = make_client(CALL_MOM_LLM)
    body = {"device_id": "phone-0009", "public_key": client.phone.public_b64}
    r = client.raw.post("/devices/register", json=body, headers={**AUTH, **TUNNEL})
    assert r.status_code == 403
    assert client.raw.post("/devices/register", json=body, headers=AUTH).status_code == 200


def test_bad_tokens_get_locked_out_per_address(make_client):
    client, _ = make_client(CALL_MOM_LLM)
    bad = {"Authorization": "Bearer wrong", **TUNNEL}
    codes = [client.raw.post("/sync", json={"device_id": "a"}, headers=bad).status_code for _ in range(11)]
    assert codes[:10] == [401] * 10 and codes[10] == 429
    # Even the right token is refused from that address for a while; other addresses are unaffected.
    assert client.raw.post("/sync", json={"device_id": "a"}, headers={**AUTH, **TUNNEL}).status_code == 429
    assert client.raw.post("/sync", json={"device_id": "a"}, headers={**AUTH, "CF-Connecting-IP": "198.51.100.1"}).status_code == 401

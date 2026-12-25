"""FastAPI app.

Run from the server/ folder:
    .venv\\Scripts\\python -m uvicorn dhruv_server.main:default_app --factory --host 127.0.0.1 --port 8787
"""

from __future__ import annotations

import base64
import binascii
import hmac
import logging
import time

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request
from pydantic import ValidationError

from .config import Settings
from .devices import DeviceRegistry, SignatureError
from .llm import GeminiLlm, Llm, LlmError
from .prompt import SYSTEM, build_user_message, strip_wake_phrase
from .resolve import clarify, resolve
from .schemas import (
    Conflict, DeviceOut, LlmResult, ParseRequest, ParseResponse, RegisterRequest, SyncRequest, SyncResponse,
    TranscribeRequest, TranscribeResponse,
)
from .store import Store

log = logging.getLogger("dhruv")


def via_tunnel(request: Request) -> bool:
    """Cloudflare adds CF-Connecting-IP to every request it forwards; local/USB requests don't have it."""
    return bool(request.headers.get("cf-connecting-ip"))


def client_ip(request: Request) -> str:
    return request.headers.get("cf-connecting-ip") or (request.client.host if request.client else "?")


class AuthFailures:
    """Per-address lockout after repeated bad tokens (in memory; resets on restart)."""

    LIMIT = 10
    WINDOW_S = 600.0

    def __init__(self) -> None:
        self._hits: dict[str, list[float]] = {}

    def _recent(self, who: str) -> list[float]:
        now = time.monotonic()
        hits = [t for t in self._hits.get(who, []) if now - t < self.WINDOW_S]
        self._hits[who] = hits
        return hits

    def blocked(self, who: str) -> bool:
        return len(self._recent(who)) >= self.LIMIT

    def add(self, who: str) -> None:
        self._recent(who).append(time.monotonic())


def create_app(settings: Settings, llm: Llm | None = None) -> FastAPI:
    # No /docs, /redoc or /openapi.json: the server may be reachable from the internet (Cloudflare tunnel).
    app = FastAPI(title="Dhruv", version="0.4.0", docs_url=None, redoc_url=None, openapi_url=None)
    failures = AuthFailures()
    store = Store(settings.db_path)
    devices = DeviceRegistry(settings.db_path)
    llm_error = None
    if llm is None:
        try:
            llm = GeminiLlm(settings.gemini_api_key, settings.gemini_models)
        except LlmError as e:
            llm_error = str(e)
    schema = LlmResult.model_json_schema()

    def token_ok(authorization: str) -> bool:
        scheme, _, token = authorization.partition(" ")
        return scheme.lower() == "bearer" and hmac.compare_digest(token.strip(), settings.token)

    def auth(request: Request, authorization: str = Header(default="")) -> None:
        who = client_ip(request)
        if failures.blocked(who):
            raise HTTPException(status_code=429, detail="Too many bad tokens. Try again later.")
        if not token_ok(authorization):
            failures.add(who)
            raise HTTPException(status_code=401, detail="Bad or missing token")

    async def signed(
        request: Request,
        x_dhruv_device: str = Header(default=""),
        x_dhruv_time: str = Header(default=""),
        x_dhruv_nonce: str = Header(default=""),
        x_dhruv_signature: str = Header(default=""),
    ) -> None:
        """Owner gate: the request must be signed by a registered phone's Keystore key."""
        if not settings.require_signature:
            return
        path = request.url.path + (f"?{request.url.query}" if request.url.query else "")
        try:
            devices.verify(
                device_id=x_dhruv_device, timestamp=x_dhruv_time, nonce=x_dhruv_nonce,
                signature_b64=x_dhruv_signature, method=request.method, path=path, body=await request.body(),
            )
        except SignatureError as e:
            raise HTTPException(status_code=401, detail=f"Signature: {e}") from e

    gated = [Depends(auth), Depends(signed)]

    @app.post("/devices/register", dependencies=[Depends(auth)])
    def register(req: RegisterRequest, request: Request) -> dict:
        """First launch on a phone (after its fingerprint check): store its public key.

        Not through the public tunnel unless DHRUV_ALLOW_REMOTE_REGISTER=1: a leaked token alone must not
        let someone add their own key. Register over USB (adb reverse) instead.
        """
        if via_tunnel(request) and not settings.allow_remote_register:
            raise HTTPException(status_code=403, detail="Register this phone over USB (adb reverse), not the public address.")
        try:
            devices.register(req.device_id, req.public_key, req.label)
        except SignatureError as e:
            raise HTTPException(status_code=422, detail=str(e)) from e
        return {"ok": True}

    @app.get("/devices", response_model=list[DeviceOut], dependencies=gated)
    def list_devices() -> list[DeviceOut]:
        return [DeviceOut(**d.__dict__) for d in devices.list()]

    @app.delete("/devices/{device_id}", dependencies=gated)
    def revoke(device_id: str) -> dict:
        if not devices.revoke(device_id):
            raise HTTPException(status_code=404, detail="No such device")
        return {"ok": True}

    @app.post("/transcribe", response_model=TranscribeResponse, dependencies=gated)
    async def transcribe(req: TranscribeRequest) -> TranscribeResponse:
        if llm is None:
            raise HTTPException(status_code=503, detail=llm_error or "LLM not configured")
        try:
            wav = base64.b64decode(req.audio_wav_b64, validate=True)
        except (ValueError, binascii.Error) as e:
            raise HTTPException(status_code=422, detail="audio_wav_b64 is not base64") from e
        if wav[:4] != b"RIFF" or wav[8:12] != b"WAVE":
            raise HTTPException(status_code=422, detail="Audio must be a WAV file")
        try:
            return TranscribeResponse(text=await llm.transcribe(wav))
        except LlmError as e:
            raise HTTPException(status_code=502, detail=str(e)) from e

    @app.get("/health")
    def health(authorization: str = Header(default="")) -> dict:
        # Model details only for the app (valid token); anyone else just learns it's up.
        if not token_ok(authorization):
            return {"ok": True}
        return {"ok": True, "llm_ready": llm is not None, "model": ", ".join(settings.gemini_models), "problem": llm_error}

    @app.post("/parse", response_model=ParseResponse, dependencies=gated)
    async def parse(req: ParseRequest) -> ParseResponse:
        if llm is None:
            raise HTTPException(status_code=503, detail=llm_error or "LLM not configured")
        heard = strip_wake_phrase(req.text)
        tasks = store.active_tasks()
        try:
            raw = await llm.generate_json(SYSTEM, build_user_message(req, heard, tasks), schema)
        except LlmError as e:
            log.warning("LLM failed: %s", e)
            raise HTTPException(status_code=502, detail=str(e)) from e
        try:
            result = LlmResult.model_validate_json(raw)
        except ValidationError:
            log.warning("LLM returned invalid JSON: %s", raw[:300])
            return clarify("Sorry, I didn't get that. Could you rephrase it?", heard)
        return resolve(result, req, heard, tasks)

    @app.post("/sync", response_model=SyncResponse, dependencies=gated)
    def sync(req: SyncRequest) -> SyncResponse:
        return store.sync(req)

    @app.get("/conflicts", response_model=list[Conflict], dependencies=gated)
    def conflicts(limit: int = Query(50, ge=1, le=500)) -> list[Conflict]:
        return store.conflicts(limit)

    return app


def default_app() -> FastAPI:
    """uvicorn factory: settings are read only when the server actually starts, not on import (tests)."""
    logging.basicConfig(level=logging.INFO)
    return create_app(Settings.from_env())
